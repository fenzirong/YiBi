package com.autoledger.app.parser

import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import kotlin.math.abs

/**
 * 跨通道去重引擎。
 *
 * 典型场景：微信绑定招商银行卡付款时，几秒内会先后冒出来两条消息 ——
 *
 *  1. 微信通知：`微信支付：付款金额35.50元，收款方：瑞幸咖啡`
 *  2. 招行短信：`您尾号8848的储蓄卡消费支出35.50元，余额12,345.67元`
 *
 * 二者是同一笔钱，必须只落一条账。判定顺序：
 *
 *  1. **指纹精确命中** —— 同通道、同金额、同方向、同商户且落在同一时间桶，直接判重。
 *  2. **窗口 + 金额 + 方向** —— 在 `windowSeconds` 内、金额与方向一致的候选里，
 *     优先挑「钱包通道 <-> 银行卡」的跨通道配对。
 *  3. **同通道重复推送** —— 同一通道重复推送，且商户名互相包含时才算重复
 *     （避免把「30 秒内买了两杯同价咖啡」错误合并）。
 *
 * 无状态、线程安全。
 */
class DeduplicationEngine {

    // ------------------------------------------------------------------ 指纹

    /**
     * 生成去重指纹：`通道|方向|金额|归一化商户|时间桶`。
     *
     * 时间桶默认 60 秒，因此同一条通知被系统重复投递时指纹完全一致。
     */
    fun buildFingerprint(bill: ParsedBill): String {
        val bucket = bill.timestamp / FINGERPRINT_BUCKET_MILLIS
        return buildString {
            append(bill.channel.name)
            append('|')
            append(bill.type.name)
            append('|')
            append(bill.amountCents)
            append('|')
            append(normalizeMerchant(bill.merchant))
            append('|')
            append(bucket)
        }
    }

    // ------------------------------------------------------------------ 查重

    /**
     * 在 [recentTransactions]（通常是最近若干分钟的交易）中寻找 [candidate] 的重复记录。
     *
     * @param windowSeconds 去重窗口，通常取 `AppSettings.dedupWindowSeconds`
     * @return 命中的既有交易；没有重复返回 `null`
     */
    fun findDuplicate(
        candidate: ParsedBill,
        recentTransactions: List<Transaction>,
        windowSeconds: Int
    ): Transaction? {
        if (recentTransactions.isEmpty()) return null

        val fingerprint = buildFingerprint(candidate)

        // 1. 指纹精确命中
        recentTransactions.firstOrNull {
            it.fingerprint.isNotBlank() && it.fingerprint == fingerprint
        }?.let { return it }

        val windowMillis = windowSeconds.coerceAtLeast(0).toLong() * 1000L
        val sameAmount = recentTransactions.filter { existing ->
            existing.amountCents == candidate.amountCents &&
                sameDirection(existing.type, candidate.type) &&
                abs(existing.timestamp - candidate.timestamp) <= windowMillis
        }
        if (sameAmount.isEmpty()) return null

        // 2. 跨通道（钱包 <-> 银行卡）优先
        sameAmount.firstOrNull { isCrossChannelPair(it.channel, candidate.channel) }?.let {
            return it
        }

        // 3. 同通道重复推送：还要求商户名相近，避免误合并两笔同价消费
        return sameAmount.firstOrNull { existing ->
            existing.channel == candidate.channel &&
                merchantRelated(existing.merchant, candidate.merchant)
        }
    }

    // ------------------------------------------------------------------ 合并

    /**
     * 把 [incoming] 的信息合并进既有 [existing]，返回新的交易对象。
     *
     * 规则：
     *  - 金额、方向、通道以 [existing]（先落库的那条）为准
     *  - 商户名取「更具体」的那个：微信/支付宝给的是真实商户名，银行短信往往只有「银行卡消费」
     *  - `cardLast4` / `accountName` 优先取银行侧信息（银行才知道尾号和账户名）
     *  - 时间取更早的一条，原始文本保留两份，便于事后核对
     */
    fun mergeDetails(existing: Transaction, incoming: ParsedBill): Transaction {
        val merchant = if (isRicherMerchant(incoming.merchant, existing.merchant)) {
            incoming.merchant
        } else {
            existing.merchant
        }

        val cardLast4 = existing.cardLast4 ?: incoming.cardLast4

        val accountName = when {
            existing.channel == PaymentChannel.BANK_CARD -> existing.accountName
            incoming.channel == PaymentChannel.BANK_CARD -> incoming.accountName
            else -> existing.accountName
        }

        val timestamp = minOf(existing.timestamp, incoming.timestamp)
        val note = when {
            existing.note.isNotBlank() -> existing.note
            incoming.note.isNotBlank() -> incoming.note
            else -> CROSS_CHANNEL_NOTE
        }

        return existing.copy(
            merchant = merchant,
            cardLast4 = cardLast4,
            accountName = accountName,
            timestamp = timestamp,
            rawText = mergeRawText(existing.rawText, incoming.rawText),
            note = note,
            fingerprint = existing.fingerprint.ifBlank { buildFingerprint(incoming) }
        )
    }

    // ------------------------------------------------------------------ 内部判定

    /** 资金方向分组：支出与转账都是「钱出去了」。 */
    private fun sameDirection(a: TransactionType, b: TransactionType): Boolean =
        directionOf(a) == directionOf(b)

    private fun directionOf(type: TransactionType): Int = when (type) {
        TransactionType.EXPENSE -> DIRECTION_OUT
        TransactionType.TRANSFER -> DIRECTION_OUT
        TransactionType.INCOME -> DIRECTION_IN
    }

    /** 一侧是钱包（微信/支付宝/云闪付/其他 App），另一侧是银行卡。 */
    private fun isCrossChannelPair(a: PaymentChannel, b: PaymentChannel): Boolean {
        if (a == b) return false
        return (isWallet(a) && b == PaymentChannel.BANK_CARD) ||
            (a == PaymentChannel.BANK_CARD && isWallet(b))
    }

    private fun isWallet(channel: PaymentChannel): Boolean = when (channel) {
        PaymentChannel.WECHAT,
        PaymentChannel.ALIPAY,
        PaymentChannel.UNIONPAY,
        PaymentChannel.OTHER_APP -> true

        PaymentChannel.BANK_CARD,
        PaymentChannel.MANUAL -> false
    }

    private fun merchantRelated(a: String, b: String): Boolean {
        val left = normalizeMerchant(a)
        val right = normalizeMerchant(b)
        if (left.isEmpty() || right.isEmpty()) return false
        if (left == right) return true
        return left.contains(right) || right.contains(left)
    }

    /** 「更具体」= 非通用占位名，且（原商户是占位名 或 名字更长）。 */
    private fun isRicherMerchant(candidate: String, current: String): Boolean {
        val candidateText = candidate.trim()
        if (candidateText.isEmpty()) return false
        if (candidateText in GENERIC_MERCHANTS) return false
        if (current.trim() in GENERIC_MERCHANTS) return true
        return candidateText.length > current.trim().length
    }

    private fun mergeRawText(existing: String, incoming: String): String = when {
        existing.isBlank() -> incoming
        incoming.isBlank() -> existing
        existing.contains(incoming) -> existing
        incoming.contains(existing) -> incoming
        else -> "$existing ｜ $incoming"
    }

    /**
     * 商户名归一化：去空白、去标点、小写，只保留可用于比较的字符。
     */
    private fun normalizeMerchant(merchant: String): String {
        val builder = StringBuilder(merchant.length)
        for (ch in merchant) {
            if (ch.isWhitespace()) continue
            if (ch.isLetterOrDigit()) {
                builder.append(ch.lowercaseChar())
            }
        }
        return builder.toString()
    }

    companion object {

        /** 指纹时间桶：60 秒。 */
        const val FINGERPRINT_BUCKET_MILLIS: Long = 60_000L

        const val CROSS_CHANNEL_NOTE: String = "已与另一通道的相同金额记录合并"

        private const val DIRECTION_OUT = 0
        private const val DIRECTION_IN = 1

        /** 没有辨识度的兜底商户名，合并时优先被真实商户名替换。 */
        private val GENERIC_MERCHANTS = setOf(
            "微信支付", "微信收款", "微信转账", "微信红包",
            "支付宝", "支付宝收款", "支付宝退款", "支付宝交易", "自动扣款",
            "银行卡消费", "银行卡收入", "银行卡转账", "银行交易", "银行",
            "云闪付", "云闪付收款", "美团", "美团收款", "京东", "京东购物",
            "抖音", "抖音支付", "第三方支付", "收款", "付款"
        )
    }
}
