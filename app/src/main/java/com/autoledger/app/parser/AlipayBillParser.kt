package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.TransactionType

/**
 * 支付宝（`com.eg.android.AlipayGphone`）通知 / 无障碍文本解析器。
 *
 * 覆盖的报文形态：
 *  - 付款成功：`你通过花呗/余额宝/招行信用卡(8848)向美团外卖付款32.50元`
 *  - 交易提醒：`支付宝交易提醒：支出45.00元`
 *  - 收钱码到账：`支付宝收钱码到账5.00元`
 *  - 转账收款：`张三向你转账100.00元`
 *  - 自动扣款 / 免密支付：`自动扣款成功，扣款金额15.00元，商户：爱奇艺`
 *  - 退款通知：`退款成功，退款金额25.00元`
 *  - 提现到卡：`余额提现200.00元已到账工商银行(尾号1234)，服务费0.20元`
 *  - 理财钱包：`已成功转入余额宝800.00元`、`余额宝转出到余额300.00元`、
 *    `余额宝转出到招商银行(8848)500.00元`、`余利宝转入1,000.00元`
 *  - 余额充值：`支付宝余额充值500.00元`
 *
 * 类型判定的**顺序**很关键：提现与理财钱包搬运往往带着「已到账」这类字眼，
 * 若先跑通用的 `到账 -> INCOME`，提现就被错记成收入。因此
 * `提现` 与 `余额宝/余利宝 的转入转出买入取出` 必须排在 `到账` 之前。
 * 唯一例外是 `收益`（`余额宝收益到账0.52元`），它是真收入。
 *
 * 金额抽取前会先摘掉「服务费 / 手续费 / 抵扣 / 立减 / 优惠 / 可减」这些**配角金额**，
 * 否则 `付款成功¥3.14，抵扣金额0.36元，下一笔可减0.36元` 会把 0.36 当成交易金额。
 *
 * 无状态、线程安全。
 */
class AlipayBillParser : BillParser {

    override val name: String = "AlipayParser"

    override fun canHandle(event: RawPaymentEvent): Boolean {
        val pkg = event.packageName.orEmpty()
        if (pkg.equals(PACKAGE_ALIPAY, ignoreCase = true)) return true
        val text = combinedText(event)
        if (text.isBlank()) return false
        return HANDLE_KEYWORDS.any { text.contains(it) }
    }

    override fun parse(event: RawPaymentEvent): ParsedBill? {
        val text = combinedText(event)
        if (text.isBlank()) return null

        // 手续费 / 抵扣等配角金额必须先摘掉，再抽交易金额
        val amountText = stripFeeSegments(text)
        val amountCents = AmountParser.parseCents(amountText) ?: return null
        if (amountCents <= 0L) return null

        val type = detectType(text)
        val extractedMerchant = extractMerchant(text)
        val merchant = extractedMerchant ?: defaultMerchant(text, type)
        val cardLast4 = extractCardLast4(text)
        val accountName = resolveAccountName(text)

        return ParsedBill(
            amountCents = amountCents,
            type = type,
            channel = PaymentChannel.ALIPAY,
            merchant = merchant,
            accountName = accountName,
            cardLast4 = cardLast4,
            balanceCents = null,
            rawText = event.content.ifBlank { event.title },
            source = event.source,
            timestamp = event.timestamp,
            confidence = if (extractedMerchant != null) CONFIDENCE_WITH_MERCHANT else CONFIDENCE_FALLBACK,
            note = ""
        )
    }

    // ------------------------------------------------------------------ 类型

    private fun detectType(text: String): TransactionType = when {
        // 退款永远最优先
        text.contains("退款") || text.contains("退回") || text.contains("退货") ->
            TransactionType.INCOME

        // 提现必须排在通用 `到账` 之前：`提现已到账` 是账户搬运，不是收入
        text.contains("提现") ->
            TransactionType.TRANSFER

        // 理财钱包搬运：`余额宝`/`余利宝` 的转入转出买入取出都是自有账户间搬钱；
        // 但 `余额宝收益到账` 是真收益，保持 INCOME
        isFundWalletMove(text) ->
            if (text.contains("收益")) TransactionType.INCOME else TransactionType.TRANSFER

        // 余额充值 / 充值成功：往余额里补钱，属于搬运
        text.contains("余额充值") || text.contains("充值成功") ->
            TransactionType.TRANSFER

        text.contains("转账") ->
            if (text.contains("向你") || text.contains("向您") || text.contains("收到") ||
                text.contains("已收款") || text.contains("到账")
            ) {
                TransactionType.INCOME
            } else {
                TransactionType.TRANSFER
            }

        text.contains("到账") ||
            (text.contains("收款") && !text.contains("收款方")) ||
            text.contains("收入") || text.contains("收益") -> TransactionType.INCOME

        else -> TransactionType.EXPENSE
    }

    /** 余额宝 / 余利宝的转入转出买入取出：自有账户之间搬钱。 */
    private fun isFundWalletMove(text: String): Boolean {
        val isFundWallet = text.contains("余额宝") || text.contains("余利宝")
        if (!isFundWallet) return false
        return FUND_MOVE_KEYWORDS.any { text.contains(it) }
    }

    // ------------------------------------------------------------------ 商户

    private fun extractMerchant(text: String): String? {
        // 提现与理财钱包搬运有固定话术，先于通用商户正则处理
        if (text.contains("提现")) return withdrawalMerchant(text)

        if (text.contains("余额宝") || text.contains("余利宝")) {
            fundWalletMerchant(text)?.let { return it }
        }

        if (text.contains("余额充值")) return MERCHANT_BALANCE_RECHARGE

        for (pattern in MERCHANT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty().trimMerchantPadding()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    /** 提现商户：`支付宝提现到招商银行(8848)` / `支付宝提现到银行卡`。 */
    private fun withdrawalMerchant(text: String): String {
        val bank = BANK_HINTS.firstOrNull { text.contains(it) }
        val last4 = extractCardLast4(text)
        return when {
            bank != null && last4 != null -> "支付宝提现到$bank($last4)"
            bank != null -> "支付宝提现到$bank"
            last4 != null -> "支付宝提现到银行卡($last4)"
            else -> MERCHANT_WITHDRAWAL
        }
    }

    /**
     * 理财钱包商户。
     *
     * @return 命中理财搬运语义时返回固定话术；否则返回 `null` 交给通用商户正则。
     */
    private fun fundWalletMerchant(text: String): String? {
        // 收益不是搬运，走通用逻辑
        if (text.contains("收益")) return null

        val isYulibao = text.contains("余利宝")
        val wallet = if (isYulibao) "余利宝" else "余额宝"
        val moveOut = FUND_OUT_KEYWORDS.any { text.contains(it) }
        val moveIn = FUND_IN_KEYWORDS.any { text.contains(it) }
        if (!moveOut && !moveIn) return null

        if (moveOut) {
            val bank = BANK_HINTS.firstOrNull { text.contains(it) }
            val last4 = extractCardLast4(text)
            return when {
                bank != null && last4 != null -> "${wallet}转出到$bank($last4)"
                bank != null -> "${wallet}转出到$bank"
                text.contains("银行卡") || text.contains("储蓄卡") -> "${wallet}转出到银行卡"
                else -> "${wallet}转出到余额"
            }
        }

        // 转入方向
        return if (isYulibao) MERCHANT_YULIBAO_IN else MERCHANT_YUEBAO_IN
    }

    private fun defaultMerchant(text: String, type: TransactionType): String = when {
        text.contains("提现") -> withdrawalMerchant(text)
        text.contains("余额充值") -> MERCHANT_BALANCE_RECHARGE
        text.contains("余利宝") -> "余利宝"
        text.contains("余额宝") -> "余额宝"
        text.contains("收钱码") -> "支付宝收钱码"
        text.contains("退款") -> "支付宝退款"
        text.contains("自动扣款") || text.contains("免密支付") -> "自动扣款"
        type == TransactionType.INCOME -> "支付宝收款"
        else -> "支付宝"
    }

    // ------------------------------------------------------------------ 账户

    private fun resolveAccountName(text: String): String {
        PAY_ACCOUNT.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        val bank = BANK_HINTS.firstOrNull { text.contains(it) }
        val last4 = extractCardLast4(text)
        return when {
            // 提现落点：账户是那张卡
            text.contains("提现") && bank != null && last4 != null -> "$bank($last4)"
            text.contains("提现") && bank != null -> bank
            text.contains("余利宝") -> "余利宝"
            text.contains("余额宝") -> "余额宝"
            text.contains("花呗") -> "花呗"
            text.contains("信用卡") -> "支付宝绑定信用卡"
            text.contains("余额") -> "支付宝余额"
            else -> "支付宝"
        }
    }

    // ------------------------------------------------------------------ 工具

    private fun extractCardLast4(text: String): String? {
        for (pattern in CARD_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.drop(1).firstOrNull { it.length == 4 } ?: continue
            return value
        }
        return null
    }

    private fun String.trimMerchantPadding(): String =
        trim().trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】', '“', '”', '"')

    companion object {

        const val PACKAGE_ALIPAY: String = "com.eg.android.AlipayGphone"

        private const val CONFIDENCE_WITH_MERCHANT = 0.96f
        private const val CONFIDENCE_FALLBACK = 0.82f

        private const val MERCHANT_WITHDRAWAL = "支付宝提现到银行卡"
        private const val MERCHANT_YUEBAO_IN = "余额转入余额宝"
        private const val MERCHANT_YULIBAO_IN = "余利宝转入"
        private const val MERCHANT_BALANCE_RECHARGE = "支付宝余额充值"

        private val HANDLE_KEYWORDS = listOf(
            "支付宝", "花呗", "余额宝", "收钱码", "蚂蚁", "支付宝交易提醒",
            // 理财钱包 / 提现 / 充值。提现只收支付宝侧的落点话术，
            // 不收裸「提现」——否则会把微信的「零钱提现」抢进来。
            "余利宝", "余额提现", "提现到银行卡", "转入余额宝", "余额宝转出",
            "余额充值", "充值成功"
        )

        /** 理财钱包「搬出去」的动词。 */
        private val FUND_OUT_KEYWORDS = listOf("转出", "取出", "赎回")

        /** 理财钱包「搬进来」的动词。 */
        private val FUND_IN_KEYWORDS = listOf("转入", "买入", "转存")

        /** 理财钱包搬运判定用的全集。 */
        private val FUND_MOVE_KEYWORDS = FUND_OUT_KEYWORDS + FUND_IN_KEYWORDS

        /** 卡号后四位：`尾号1234`、`招商银行信用卡(8848)`、`（8848）`。 */
        private val CARD_PATTERNS = listOf(
            Regex("(?:尾号|末四位|后四位)[:：]?\\s*([0-9]{4})(?![0-9])"),
            Regex("[\\\\(（]([0-9]{4})[）\\\\)]")
        )

        /** 银行名提示，按「长名优先」排列，用于把提现落点写成可读商户。 */
        private val BANK_HINTS = listOf(
            "工商银行", "建设银行", "招商银行", "农业银行", "中国银行", "交通银行",
            "邮储银行", "邮政储蓄", "广发银行", "平安银行", "民生银行", "兴业银行",
            "中信银行", "浦发银行", "光大银行", "华夏银行", "北京银行", "上海银行"
        )

        /**
         * 配角金额片段：`服务费0.20元`、`手续费1.00元`、`抵扣金额0.36元`、`立减2元`、
         * `优惠3.00元`、`可减0.36元`。
         *
         * 关键词与数字之间只允许「金额」二字与冒号，**必须紧邻**，
         * 这样 `优惠后实付35.00元` 里的真实金额不会被误摘。整段替换成无数字的占位符。
         */
        private val FEE_SEGMENT = Regex(
            "(?:服务费|手续费|抵扣金额|优惠金额|减免金额|红包抵扣|抵扣|立减|优惠|可减)" +
                "[:：]?\\s*(?:金额)?[:：]?\\s*[¥￥]?\\s*[0-9]+(?:\\.[0-9]{1,2})?\\s*(?:元|圆|块)?"
        )

        /**
         * 付款账户：`通过花呗向…`、`通过招行信用卡(8848)向…`、`付款方式：余额宝`。
         *
         * 用惰性量词 + 右界前瞻，避免把「向美团外卖付款32.50元」整段吞进账户名。
         */
        private val PAY_ACCOUNT = Regex(
            """(?:通过|付款方式[:：]|支付方式[:：])\s*([^，,。；;\s]{1,16}?)(?:向|付款|支付|转账|[，,。；;]|$)"""
        )

        private val MERCHANT_PATTERNS = listOf(
            Regex("向(.{1,24}?)(?:付款|支付|转账)"),
            Regex("(?:商户|收款方|收款人)[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("付款给(.{1,24}?)(?:[，,。；;]|$)"),
            Regex("(.{1,24}?)(?:向你|向您)转账"),
            Regex("来自(.{1,24}?)(?:的)?(?:付款|转账|收款)")
        )

        private fun combinedText(event: RawPaymentEvent): String =
            buildString {
                append(event.title)
                append(' ')
                append(event.content)
            }.replace(Regex("\\s+"), " ").trim()

        /** 摘掉手续费 / 抵扣 / 立减等配角金额，避免它们抢走交易金额。 */
        private fun stripFeeSegments(text: String): String =
            FEE_SEGMENT.replace(text, " 费用 ")
    }
}
