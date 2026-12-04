package com.autoledger.app.ocr

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.AmountParser

/**
 * 支付截图 OCR 文本 -> [ParsedBill]。
 *
 * 纯 Kotlin，没有任何 `android.*` 依赖，因此 `app/src/test` 里的 JUnit 用例直接在 JVM 跑。
 *
 * 版面策略（截图 OCR 是按行吐字的，行结构比段落可靠）：
 *  1. **带标签的总额优先**：`实付款 ¥32.00`、`交易金额：CNY 1,280.00`、`合计 260.00`。
 *     电商小票同时出现 `商品总额 / 配送费 / 实付款` 时，按标签优先级取「实付」而不是「商品总额」。
 *  2. **整行就是金额**：微信/支付宝的金额是独立大字号行，形如 `-35.80`、`¥35.80`。
 *     这类行必须有小数点或货币符号才算数，避免把 `8848`（卡尾号）当金额。
 *  3. **兜底**：[AmountParser.parseCents]，先 [AmountParser.removeBalanceSegment] 摘掉余额，
 *     否则 `余额8,123.45元` 会被误当成交易金额。
 *
 * 类型判定：默认 [TransactionType.EXPENSE]；命中退款/到账/入账/收款成功等语义，
 * 或金额行带 `+` 号时为 [TransactionType.INCOME]。`收款方` 是商户标签，判定前先抹掉，
 * 否则一句 `收款方` 会把所有微信支出截图标成收入。
 *
 * 无状态、线程安全。
 */
class ReceiptTextParser {

    /**
     * 解析一张支付截图的 OCR 全文。
     *
     * @param ocrText OCR 原始文本，允许 `\r\n`、多余空格与空行
     * @param timestampMillis 记账时间戳，默认取当前时间
     * @return 识别出的账单；不是账单截图（找不到金额 / 没有支付语境）时返回 `null`
     */
    fun parse(ocrText: String, timestampMillis: Long = System.currentTimeMillis()): ParsedBill? {
        if (ocrText.isBlank()) return null

        val lines = splitLines(ocrText)
        if (lines.isEmpty()) return null
        val flat = lines.joinToString(" ")
        if (!hasReceiptContext(flat)) return null

        val amountHit = findAmount(lines, flat) ?: return null
        if (amountHit.cents <= 0L) return null

        val type = detectType(flat, amountHit.sign)
        val channel = detectChannel(flat)
        val labeledMerchant = findLabeledMerchant(lines)
        val merchant = labeledMerchant ?: fallbackMerchant(lines, channel, flat)
        val cardLast4 = findCardLast4(flat)
        val accountName = resolveAccountName(flat, channel, cardLast4)

        var confidence = BASE_CONFIDENCE
        if (amountHit.labeled) confidence += 0.05f
        if (labeledMerchant != null) confidence += 0.03f else confidence -= 0.12f
        confidence = confidence.coerceIn(MIN_CONFIDENCE, 1.0f)

        return ParsedBill(
            amountCents = amountHit.cents,
            type = type,
            channel = channel,
            merchant = merchant,
            accountName = accountName,
            cardLast4 = cardLast4,
            balanceCents = AmountParser.extractBalanceCents(flat),
            rawText = ocrText.trim(),
            source = CaptureSource.OCR,
            timestamp = timestampMillis,
            confidence = confidence,
            note = ""
        )
    }

    // ------------------------------------------------------------------ 预处理

    private fun splitLines(text: String): List<String> =
        text.replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    /** OCR 噪声（半张截图、纯图标页）没有这些词，直接判为「不是账单」。 */
    private fun hasReceiptContext(flat: String): Boolean = RECEIPT_KEYWORDS.any { flat.contains(it) }

    // ------------------------------------------------------------------ 金额

    private data class AmountHit(val cents: Long, val sign: Char?, val labeled: Boolean)

    private fun findAmount(lines: List<String>, flat: String): AmountHit? {
        findLabeledAmount(flat)?.let { return it }
        findStandaloneAmount(lines)?.let { return it }
        val withoutBalance = AmountParser.removeBalanceSegment(flat)
        val cents = AmountParser.parseCents(withoutBalance) ?: return null
        return AmountHit(cents, null, false)
    }

    private fun findLabeledAmount(flat: String): AmountHit? {
        var bestCents: Long? = null
        var bestSign: Char? = null
        var bestPriority = Int.MAX_VALUE

        LABELED_AMOUNT.findAll(flat).forEach { match ->
            val label = match.groupValues[1]
            val priority = LABEL_PRIORITY[label] ?: (Int.MAX_VALUE - 1)
            if (priority >= bestPriority) return@forEach
            val cents = AmountParser.toCents(match.groupValues[3]) ?: return@forEach
            if (cents <= 0L) return@forEach
            bestPriority = priority
            bestCents = cents
            bestSign = normalizeSign(match.groupValues[2])
        }

        val cents = bestCents ?: return null
        return AmountHit(cents, bestSign, true)
    }

    private fun findStandaloneAmount(lines: List<String>): AmountHit? {
        for (line in lines) {
            if (NON_AMOUNT_LINE.containsMatchIn(line)) continue
            val match = STANDALONE_AMOUNT.find(line) ?: continue
            val currency = match.groupValues[2]
            val number = match.groupValues[3]
            // 没有小数点也没有货币符号的整行数字（卡号、流水号、年份）不算金额。
            if (currency.isEmpty() && !number.contains('.')) continue
            val cents = AmountParser.toCents(number) ?: continue
            if (cents <= 0L) continue
            return AmountHit(cents, normalizeSign(match.groupValues[1]), false)
        }
        return null
    }

    private fun normalizeSign(raw: String): Char? = when (raw) {
        "+" -> '+'
        "-", "\u2212", "\uFF0D" -> '-'
        else -> null
    }

    // ------------------------------------------------------------------ 类型 / 渠道

    private fun detectType(flat: String, sign: Char?): TransactionType {
        // `收款方` / `收款人` 是商户标签而非收入语义，先抹掉再判收入。
        val scrubbed = flat
            .replace("收款方", " ")
            .replace("收款人", " ")
            .replace("收款账户", " ")
        if (INCOME_MARKERS.any { scrubbed.contains(it) }) return TransactionType.INCOME
        if (sign == '+') return TransactionType.INCOME
        return TransactionType.EXPENSE
    }

    private fun detectChannel(flat: String): PaymentChannel = when {
        UNIONPAY_MARKERS.any { flat.contains(it) } -> PaymentChannel.UNIONPAY
        WECHAT_MARKERS.any { flat.contains(it) } -> PaymentChannel.WECHAT
        ALIPAY_MARKERS.any { flat.contains(it) } -> PaymentChannel.ALIPAY
        BANK_MARKERS.any { flat.contains(it) } -> PaymentChannel.BANK_CARD
        ECOMMERCE_MARKERS.any { flat.contains(it) } -> PaymentChannel.OTHER_APP
        else -> PaymentChannel.OTHER_APP
    }

    private fun detectBankName(flat: String): String? = BANK_NAMES.firstOrNull { flat.contains(it) }

    private fun detectEcommerceApp(flat: String): String? {
        for ((marker, name) in ECOMMERCE_APPS) {
            if (flat.contains(marker)) return name
        }
        return null
    }

    private fun resolveAccountName(
        flat: String,
        channel: PaymentChannel,
        cardLast4: String?
    ): String = when (channel) {
        PaymentChannel.WECHAT -> when {
            flat.contains("零钱通") -> "微信零钱通"
            flat.contains("零钱") -> "微信零钱"
            else -> "微信支付"
        }

        PaymentChannel.ALIPAY -> when {
            flat.contains("花呗") -> "花呗"
            flat.contains("余额宝") -> "余额宝"
            else -> "支付宝余额"
        }

        PaymentChannel.UNIONPAY -> "云闪付"

        PaymentChannel.BANK_CARD -> {
            val bank = detectBankName(flat) ?: "银行卡"
            val kind = when {
                flat.contains("信用卡") -> "信用卡"
                flat.contains("储蓄卡") || flat.contains("借记卡") -> "储蓄卡"
                else -> ""
            }
            val base = bank + kind
            if (cardLast4 != null) "$base(尾号$cardLast4)" else base
        }

        PaymentChannel.OTHER_APP -> detectEcommerceApp(flat) ?: "第三方支付"

        PaymentChannel.MANUAL -> "手动记账"
    }

    // ------------------------------------------------------------------ 商户

    private fun findLabeledMerchant(lines: List<String>): String? {
        for ((index, line) in lines.withIndex()) {
            val match = MERCHANT_LABEL_LINE.find(line) ?: continue
            val inline = cleanMerchant(match.groupValues[1])
            if (inline.isNotEmpty()) return inline
            // 截图版式常把标签与值拆成上下两行。
            for (next in lines.drop(index + 1).take(MAX_LOOKAHEAD_LINES)) {
                if (isNoiseLine(next)) continue
                val candidate = cleanMerchant(next)
                if (candidate.isNotEmpty()) return candidate
            }
        }
        return null
    }

    private fun fallbackMerchant(
        lines: List<String>,
        channel: PaymentChannel,
        flat: String
    ): String {
        for (line in lines) {
            if (isNoiseLine(line)) continue
            if (STANDALONE_AMOUNT.matches(line)) continue
            if (!containsWordChar(line)) continue
            return cleanMerchant(line)
        }
        return defaultMerchantName(channel, flat)
    }

    private fun defaultMerchantName(channel: PaymentChannel, flat: String): String =
        when (channel) {
            PaymentChannel.WECHAT -> "微信支付"
            PaymentChannel.ALIPAY -> "支付宝"
            PaymentChannel.UNIONPAY -> "云闪付"
            PaymentChannel.BANK_CARD -> detectBankName(flat) ?: "银行卡消费"
            PaymentChannel.OTHER_APP -> detectEcommerceApp(flat) ?: "第三方支付"
            PaymentChannel.MANUAL -> "手动记账"
        }

    private fun isNoiseLine(line: String): Boolean {
        if (line.length > MAX_MERCHANT_LENGTH) return true
        if (line in NOISE_EXACT) return true
        if (NOISE_CONTAINS.any { line.contains(it) }) return true
        if (DATE_LIKE.containsMatchIn(line)) return true
        if (TIME_LIKE.containsMatchIn(line)) return true
        if (DIGIT_RUN.matches(line)) return true
        return false
    }

    private fun containsWordChar(line: String): Boolean =
        line.any { it.isLetter() || it.code in 0x4E00..0x9FFF }

    private fun cleanMerchant(raw: String): String = raw
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim(*MERCHANT_TRIM_CHARS)

    // ------------------------------------------------------------------ 卡尾号

    private fun findCardLast4(text: String): String? {
        for (pattern in CARD_LAST4_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val digits = match.groupValues[1]
            if (digits.length == 4) return digits
        }
        return null
    }

    companion object {

        private const val BASE_CONFIDENCE = 0.90f
        private const val MIN_CONFIDENCE = 0.50f
        private const val MAX_MERCHANT_LENGTH = 30
        private const val MAX_LOOKAHEAD_LINES = 3

        /** 数字主体：允许千分位逗号，最多两位小数（与 [AmountParser] 保持一致）。 */
        private const val NUM =
            "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?"

        /** 账单语境关键词：一个都不命中就认为「这不是支付截图」。 */
        private val RECEIPT_KEYWORDS = listOf(
            "支付", "付款", "交易", "收款", "到账", "退款", "实付", "合计", "总计",
            "账单", "消费", "订单", "收据", "小票", "发票", "云闪付", "银联", "微信",
            "支付宝", "花呗", "余额宝", "零钱", "商户", "收款方", "扫码", "二维码",
            "扣款", "金额", "钱包", "付款码"
        )

        /** 标签金额：一个正则扫全文，再用标签优先级挑「实付类」而不是「商品总额」。 */
        private val LABELED_AMOUNT = Regex(
            "(实付款|实付金额|实付|付款金额|支付金额|交易金额|订单金额|消费金额|合计金额|合计|总计|应付金额|应付|小计|金额)" +
                "\\s*[:：]?\\s*(?:人民币|RMB|CNY)?\\s*([-\\u2212+\\uFF0D]?)\\s*[¥￥]?\\s*($NUM)\\s*(?:元|圆)?"
        )

        private val LABEL_PRIORITY: Map<String, Int> = listOf(
            "实付款", "实付金额", "实付", "付款金额", "支付金额", "交易金额",
            "订单金额", "消费金额", "合计金额", "合计", "总计", "应付金额", "应付", "小计", "金额"
        ).withIndex().associate { (index, label) -> label to index }

        /** 整行是金额：`-35.80` / `¥35.80` / `+12.00` / `1280元`。 */
        private val STANDALONE_AMOUNT =
            Regex("^([-\\u2212+\\uFF0D]?)\\s*([¥￥])?\\s*($NUM)\\s*(?:元|圆)?$")

        /** 含这些词的整行一定不是交易金额行（余额、卡号、单号…）。 */
        private val NON_AMOUNT_LINE = Regex("余额|额度|积分|单号|编号|尾号|卡号|第[0-9]+笔|共[0-9]+笔")

        private val INCOME_MARKERS = listOf(
            "退款", "退回", "已到账", "到账", "入账", "收款成功", "收入", "收到", "转入", "报销到账"
        )

        private val UNIONPAY_MARKERS = listOf("云闪付", "银联", "UnionPay", "unionpay")
        private val WECHAT_MARKERS = listOf("微信支付", "微信", "零钱", "WeChat", "wechat")
        private val ALIPAY_MARKERS = listOf("支付宝", "花呗", "余额宝", "Alipay", "alipay")

        private val BANK_NAMES = listOf(
            "中国工商银行", "工商银行", "中国建设银行", "建设银行", "中国农业银行", "农业银行",
            "中国银行", "招商银行", "交通银行", "邮储银行", "邮政储蓄银行", "中信银行",
            "中国民生银行", "民生银行", "光大银行", "兴业银行", "浦发银行", "浦东发展银行",
            "平安银行", "广发银行", "华夏银行", "北京银行", "上海银行", "宁波银行", "江苏银行"
        )

        private val BANK_MARKERS = BANK_NAMES + listOf(
            "储蓄卡", "信用卡", "借记卡", "银行卡", "手机银行", "网上银行", "转账凭证"
        )

        private val ECOMMERCE_APPS = listOf(
            "美团外卖" to "美团外卖",
            "美团" to "美团",
            "饿了么" to "饿了么",
            "京东" to "京东",
            "拼多多" to "拼多多",
            "淘宝" to "淘宝",
            "天猫" to "天猫",
            "抖音商城" to "抖音商城",
            "抖音" to "抖音",
            "盒马" to "盒马"
        )

        private val ECOMMERCE_MARKERS = ECOMMERCE_APPS.map { it.first } +
            listOf("外卖", "小票", "自提", "到店")

        private val MERCHANT_LABEL_LINE = Regex(
            "^(?:收款账户名|收款账户|收款方|收款人|商户全称|商户名称|商户名|商户|商家名称|商家|" +
                "门店名称|门店|店铺名称|店铺|卖家名称|卖家|付款给|对方|转账给)\\s*[:：]?\\s*(.*)$"
        )

        private val DATE_LIKE = Regex("[0-9]{4}\\s*[-/年]\\s*[0-9]{1,2}\\s*[-/月]\\s*[0-9]{1,2}")
        private val TIME_LIKE = Regex("[0-9]{1,2}\\s*[:：]\\s*[0-9]{2}")
        private val DIGIT_RUN = Regex("[0-9]{4,}")

        private val NOISE_EXACT = setOf(
            "支付成功", "付款成功", "交易成功", "转账成功", "收款成功", "完成", "已完成",
            "查看账单", "查看详情", "电子回单", "详情", "更多", "返回", "确定", "关闭",
            "我知道了", "当前状态", "账单分类", "备注", "微信支付", "支付宝", "云闪付",
            "零钱", "余额宝", "花呗", "服务", "全部账单", "支付设置", "账单", "收支明细"
        )

        private val NOISE_CONTAINS = listOf(
            "支付成功", "付款成功", "交易成功", "转账成功", "收款成功", "查看账单", "查看详情",
            "电子回单", "账单详情", "交易详情", "当前状态", "付款方式", "支付方式", "交易单号",
            "商户单号", "订单编号", "订单号", "账单分类", "支付时间", "交易时间", "创建时间",
            "完成", "返回", "确定", "更多", "请点击", "二维码", "扫码", "已优惠", "优惠",
            "配送费", "打包费", "商品总额", "订单金额", "实付款", "合计", "小计", "备注",
            "尾号", "卡号", "余额", "额度", "积分", "发票", "开票", "客服", "投诉",
            "收款方", "商户", "商家", "门店", "店铺", "邮箱", "手机号", "电话", "地址",
            "立减", "红包", "抵扣", "手续费", "服务费"
        )

        private val CARD_LAST4_PATTERNS = listOf(
            Regex("尾号\\s*([0-9]{4})"),
            Regex("末四位\\s*[:：]?\\s*([0-9]{4})"),
            Regex("\\*{2,}\\s*([0-9]{4})"),
            Regex("卡号\\s*[:：]?\\s*[0-9\\s*]{8,}?([0-9]{4})")
        )

        private val MERCHANT_TRIM_CHARS = charArrayOf(
            '，', ',', '。', '.', '；', ';', '：', ':', '、', '-', '~', '#', '!', '?',
            '"', '\'', '【', '】', '「', '」', '¥', '￥'
        )
    }
}
