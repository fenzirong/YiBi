package com.autoledger.app.ocr

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.AmountParser
import com.autoledger.app.parser.OrderDateParser
import java.time.LocalDate

/**
 * 支付截图 OCR 文本 -> [ParsedBill]，支持「单张详情页」与「整屏账单列表」两种版面。
 *
 * 纯 Kotlin，没有任何 `android.*` 依赖，因此 `app/src/test` 里的 JUnit 用例直接在 JVM 跑。
 *
 * 入口有两个：
 *  - [parse]：老接口，返回第一条账单，内部就是 [parseAll] 的第一项。
 *  - [parseAll]：先判版面，再分别解析。长截图（微信 账单 / 支付宝 账单 / 银行 交易明细）
 *    一屏几十笔，必须返回列表，不能只留第一笔。
 *
 * 单张详情页的版面策略（截图 OCR 是按行吐字的，行结构比段落可靠）：
 *  1. **带标签的总额优先**：`实付款 ¥32.00`、`交易金额：CNY 1,280.00`、`合计 260.00`。
 *     电商小票同时出现 `商品总额 / 配送费 / 实付款` 时，按标签优先级取「实付」而不是「商品总额」。
 *  2. **整行就是金额**：微信/支付宝的金额是独立大字号行，形如 `-35.80`、`¥35.80`。
 *     这类行必须有小数点或货币符号才算数，避免把 `8848`（卡尾号）当金额。
 *  3. **兜底**：[AmountParser.parseCents]，先 [AmountParser.removeBalanceSegment] 摘掉余额，
 *     否则 `余额8,123.45元` 会被误当成交易金额。
 *  4. **时间**：详情页上的 `支付时间 2026-11-20 09:15:30` 才是真实下单时间，
 *     用 [OrderDateParser.extractTimestamp] 抠出来覆盖调用方传进来的「现在」。
 *
 * 多笔列表的版面策略：
 *  - 版面判定：出现 2 个以上金额锚点（独立金额行，或行尾带符号金额）才算列表页；
 *    单张详情页最多一个锚点，优惠、手续费、商品总额等行都被排除在锚点之外。
 *  - 分组头（`今天`、`昨天`、`前天`、`12月5日`、`2026年11月`）交给
 *    [OrderDateParser.extractDateHeader]，行内只有 `18:22` 时用 [OrderDateParser.combineDateAndTime]
 *    把日期继承下来。
 *  - 行内自带日期（`12月4日 18:30 滴滴出行 -25.50`）优先用行自己的日期。
 *  - 顶部汇总行（`支出 ¥1,234.50 收入 ¥5,000.00`、`本月支出 ¥256.80`、`共 12 笔`）整体跳过，
 *    月合计永远不能变成一笔账单。
 *
 * 类型判定：默认 [TransactionType.EXPENSE]；命中退款/到账/入账/收款成功等语义，
 * 或金额行带 `+` 号时为 [TransactionType.INCOME]。`收款方` 是商户标签，判定前先抹掉，
 * 否则一句 `收款方` 会把所有微信支出截图标成收入。
 *
 * 无状态、线程安全。
 */
class ReceiptTextParser {

    /**
     * 解析一张支付截图的 OCR 全文，返回第一条账单。
     *
     * @param ocrText OCR 原始文本，允许 `\r\n`、多余空格与空行
     * @param timestampMillis 记账时间戳兜底值，默认取当前时间
     * @return 识别出的账单；不是账单截图（找不到金额 / 没有支付语境）时返回 `null`
     */
    fun parse(ocrText: String, timestampMillis: Long = System.currentTimeMillis()): ParsedBill? =
        parseAll(ocrText, timestampMillis).firstOrNull()

    /**
     * 解析一张支付截图的 OCR 全文，返回其中全部账单。
     *
     * 单张详情页返回 0~1 条；账单列表长截图返回每一笔。
     *
     * @param ocrText OCR 原始文本
     * @param nowMillis 基准时间，用于补年份、补绝对日期缺失的时:分
     */
    fun parseAll(ocrText: String, nowMillis: Long = System.currentTimeMillis()): List<ParsedBill> {
        if (ocrText.isBlank()) return emptyList()

        val lines = splitLines(ocrText)
        if (lines.isEmpty()) return emptyList()
        val flat = lines.joinToString(" ")
        if (!hasReceiptContext(flat)) return emptyList()

        if (isMultiBillList(lines)) {
            val bills = parseMultiBill(lines, nowMillis)
            if (bills.isNotEmpty()) return bills
        }

        val single = parseSingle(ocrText, lines, flat, nowMillis)
        return if (single == null) emptyList() else listOf(single)
    }

    // ------------------------------------------------------------------ 单张详情页

    private fun parseSingle(
        ocrText: String,
        lines: List<String>,
        flat: String,
        nowMillis: Long
    ): ParsedBill? {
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
            timestamp = OrderDateParser.extractTimestamp(ocrText, nowMillis) ?: nowMillis,
            confidence = confidence,
            note = ""
        )
    }

    // ------------------------------------------------------------------ 多笔列表页

    /** 一行里抽出的金额锚点：[prefix] 是同一行金额左边的内容（可能就是商户名）。 */
    private data class RowAmountHit(val cents: Long, val sign: Char?, val prefix: String)

    /**
     * 版面判定：是不是「一屏多笔」的账单列表。
     *
     * 判据是「至少 2 个金额锚点」且「金额不同或有 2 行自带日期」：
     *  - 单张详情页最多一个锚点（优惠、手续费、商品总额都不算锚点）；
     *  - 同额的两笔（比如两杯 19.90 的咖啡）靠「行内日期」也能认出来。
     */
    private fun isMultiBillList(lines: List<String>): Boolean {
        val amounts = mutableListOf<Long>()
        var datedRows = 0
        var rows = 0

        for (line in lines) {
            if (isSummaryLine(line)) continue
            val hit = matchRowAmount(line) ?: continue
            if (hit.prefix.isNotEmpty() && !containsWordChar(hit.prefix)) continue
            rows++
            amounts.add(hit.cents)
            if (TIME_LIKE.containsMatchIn(line) || DATE_LIKE.containsMatchIn(line)) datedRows++
            if (rows >= MAX_MULTI_SCAN_ROWS) break
        }

        if (rows < 2) return false
        return amounts.distinct().size >= 2 || datedRows >= 2
    }

    /**
     * 逐行扫账单列表。
     *
     * 状态只有两个：当前分组头日期 [headerDate]、以及「已经攒到的商户候选行」[buffer]。
     * 命中金额锚点即结算一笔并清空缓冲，所以一笔账单不会被算两次。
     */
    private fun parseMultiBill(lines: List<String>, nowMillis: Long): List<ParsedBill> {
        val pageChannel = detectPageChannel(lines, lines.joinToString(" "))
        val bills = mutableListOf<ParsedBill>()
        val buffer = mutableListOf<String>()
        var headerDate: LocalDate? = null

        var index = 0
        while (index < lines.size) {
            val line = lines[index]

            if (isSummaryLine(line)) {
                index++
                continue
            }

            val hit = matchRowAmount(line)
            val asHeader = if (hit == null) OrderDateParser.extractDateHeader(line, nowMillis) else null
            if (hit == null && asHeader != null) {
                headerDate = asHeader
                buffer.clear()
                index++
                continue
            }

            if (hit == null) {
                if (!isRowNoise(line, nowMillis)) {
                    buffer.add(line)
                    if (buffer.size > MAX_BUFFER_LINES) buffer.removeAt(0)
                }
                index++
                continue
            }

            // 金额行后面常紧跟一行 `18:22`（列表右侧的时间），一起算进这一笔。
            val trailing = mutableListOf<String>()
            var next = index + 1
            while (next < lines.size && trailing.size < MAX_ROW_LOOKAHEAD) {
                val candidate = lines[next]
                if (matchRowAmount(candidate) != null) break
                if (isSummaryLine(candidate)) break
                if (OrderDateParser.extractDateHeader(candidate, nowMillis) != null) break
                val interesting = TIME_LIKE.containsMatchIn(candidate) || isNoiseLine(candidate)
                if (!interesting) break
                trailing.add(candidate)
                next++
            }

            val blockLines = buffer + listOf(line) + trailing
            val blockText = blockLines.joinToString("\n")
            val channel = resolveRowChannel(blockText, pageChannel)
            val cardLast4 = findCardLast4(blockText)

            bills.add(
                ParsedBill(
                    amountCents = hit.cents,
                    type = resolveRowType(blockText, hit.sign),
                    channel = channel,
                    merchant = pickMerchant(buffer, hit.prefix, channel, blockText, nowMillis),
                    accountName = resolveAccountName(blockText, channel, cardLast4),
                    cardLast4 = cardLast4,
                    balanceCents = null,
                    rawText = blockText.trim(),
                    source = CaptureSource.OCR,
                    timestamp = resolveRowTimestamp(blockText, headerDate, nowMillis),
                    confidence = MULTI_CONFIDENCE,
                    note = ""
                )
            )

            buffer.clear()
            index = next
        }

        return bills
    }

    /** 页面级渠道：先看头部若干行（标题一般写「微信支付账单」「支付宝账单」「交易明细」）。 */
    private fun detectPageChannel(lines: List<String>, flat: String): PaymentChannel {
        val header = lines.take(HEADER_SCAN_LINES).joinToString(" ")
        val fromHeader = detectChannel(header)
        if (fromHeader != PaymentChannel.OTHER_APP) return fromHeader
        return detectChannel(flat)
    }

    /** 行级渠道：单行里出现明确的另一渠道标记时以行为准，否则继承页面渠道。 */
    private fun resolveRowChannel(blockText: String, fallback: PaymentChannel): PaymentChannel = when {
        UNIONPAY_MARKERS.any { blockText.contains(it) } -> PaymentChannel.UNIONPAY
        blockText.contains("花呗") || blockText.contains("余额宝") -> PaymentChannel.ALIPAY
        else -> fallback
    }

    private fun resolveRowType(blockText: String, sign: Char?): TransactionType {
        val scrubbed = blockText
            .replace("收款方", " ")
            .replace("收款人", " ")
            .replace("收款账户", " ")
        if (INCOME_MARKERS.any { scrubbed.contains(it) }) return TransactionType.INCOME
        if (sign == '+') return TransactionType.INCOME
        return TransactionType.EXPENSE
    }

    /** 行的时间戳：行内自带日期 > 分组头日期加行内时间 > 分组头日期 > 基准时间。 */
    private fun resolveRowTimestamp(
        blockText: String,
        headerDate: LocalDate?,
        nowMillis: Long
    ): Long {
        OrderDateParser.extractTimestamp(blockText, nowMillis)?.let { return it }
        if (headerDate != null) {
            return OrderDateParser.combineDateAndTime(headerDate, findTimeText(blockText), nowMillis)
        }
        return nowMillis
    }

    private fun findTimeText(text: String): String = TIME_TEXT.find(text)?.value ?: ""

    /**
     * 一行里的金额锚点。
     *
     * 两种形态：整行只有金额（`-19.90`、`¥ 25.50`），或行尾带符号金额（`星巴克 -19.90`）。
     * 余额、卡号、优惠、手续费这类行先被 [NON_ANCHOR_LINE] 排除，避免合计被当成单笔。
     */
    private fun matchRowAmount(line: String): RowAmountHit? {
        if (line.isBlank()) return null
        if (NON_ANCHOR_LINE.containsMatchIn(line)) return null

        val whole = STANDALONE_AMOUNT.find(line)
        if (whole != null) {
            val currency = whole.groupValues[2]
            val number = whole.groupValues[3]
            if (currency.isNotEmpty() || number.contains('.')) {
                val cents = AmountParser.toCents(number)
                if (cents != null && cents > 0L) {
                    return RowAmountHit(cents, normalizeSign(whole.groupValues[1]), "")
                }
            }
        }

        // 纯日期/时间行（`2026-11-20`、`18:22`）不是金额行。
        if (DATE_LIKE.matches(line) || TIME_LIKE.matches(line)) return null

        val trailing = TRAILING_AMOUNT.find(line)
        if (trailing != null) {
            val prefix = trailing.groupValues[1].trim()
            if (prefix.isNotEmpty() && !containsWordChar(prefix)) return null
            val cents = AmountParser.toCents(trailing.groupValues[3])
            if (cents != null && cents > 0L) {
                return RowAmountHit(cents, normalizeSign(trailing.groupValues[2]), prefix)
            }
        }

        return null
    }

    /** 挑这一笔的商户名：同行金额左侧文本 > 缓冲区里最近的可读行 > 渠道默认名。 */
    private fun pickMerchant(
        buffer: List<String>,
        prefix: String,
        channel: PaymentChannel,
        blockText: String,
        nowMillis: Long
    ): String {
        val fromPrefix = cleanMerchant(scrubDateAndTime(prefix))
        if (fromPrefix.isNotEmpty() && containsWordChar(fromPrefix) && !isMultiNoise(fromPrefix)) {
            return fromPrefix
        }
        for (line in buffer.asReversed()) {
            val candidate = cleanMerchant(scrubDateAndTime(line))
            if (candidate.isEmpty()) continue
            if (!containsWordChar(candidate)) continue
            if (isMultiNoise(candidate)) continue
            if (isNoiseLine(candidate)) continue
            if (OrderDateParser.extractDateHeader(candidate, nowMillis) != null) continue
            return candidate
        }
        return defaultMerchantName(channel, blockText)
    }

    /** 把商户候选里夹带的日期与时间切掉：`12月4日 18:30 滴滴出行` 只留 `滴滴出行`。 */
    private fun scrubDateAndTime(text: String): String {
        var s = text
        s = FULL_DATE_TOKEN.replace(s, " ")
        s = MONTH_DAY_TOKEN.replace(s, " ")
        s = LEADING_DASH_DATE.replace(s, " ")
        s = TIME_TOKEN.replace(s, " ")
        s = RELATIVE_TOKEN.replace(s, " ")
        s = WEEKDAY_TOKEN.replace(s, " ")
        return s
    }

    /**
     * 顶部汇总行：月合计、笔数统计、`支出 ¥1,234.50 收入 ¥5,000.00` 这种双列汇总。
     *
     * 这类行整体跳过，绝不能被当成一笔账单。
     */
    private fun isSummaryLine(line: String): Boolean {
        if (SUMMARY_TOTAL.containsMatchIn(line)) return true
        if (SUMMARY_COUNT.containsMatchIn(line)) return true
        if (line.contains("支出") && line.contains("收入")) return true
        return false
    }

    /** 列表页里不该当商户名的行：标题、筛选器、标签、日期时间行。 */
    private fun isRowNoise(line: String, nowMillis: Long): Boolean {
        if (isNoiseLine(line)) return true
        if (isMultiNoise(line)) return true
        if (OrderDateParser.extractDateHeader(line, nowMillis) != null) return true
        return false
    }

    private fun isMultiNoise(line: String): Boolean {
        if (line in MULTI_NOISE_EXACT) return true
        return MULTI_NOISE_CONTAINS.any { line.contains(it) }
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
        private const val MULTI_CONFIDENCE = 0.86f
        private const val MAX_MERCHANT_LENGTH = 30
        private const val MAX_LOOKAHEAD_LINES = 3

        /** 列表页解析参数：缓冲区最多留几行商户候选、金额行后面最多再吞几行时间。 */
        private const val MAX_BUFFER_LINES = 3
        private const val MAX_ROW_LOOKAHEAD = 2
        private const val MAX_MULTI_SCAN_ROWS = 200

        /** 判定页面渠道时只看开头这几行，避免商户名里的「京东」「美团」把渠道带偏。 */
        private const val HEADER_SCAN_LINES = 8

        /** 数字主体：允许千分位逗号，最多两位小数（与 [AmountParser] 保持一致）。 */
        private const val NUM =
            "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?"

        /** 账单语境关键词：一个都不命中就认为「这不是支付截图」。 */
        private val RECEIPT_KEYWORDS = listOf(
            "支付", "付款", "交易", "收款", "到账", "退款", "实付", "合计", "总计",
            "账单", "消费", "订单", "收据", "小票", "发票", "云闪付", "银联", "微信",
            "支付宝", "花呗", "余额宝", "零钱", "商户", "收款方", "扫码", "二维码",
            "扣款", "金额", "钱包", "付款码", "明细"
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

        /** 行尾带符号金额：`星巴克 -19.90`、`淘宝退款 +88.00`。第 1 组 = 金额左侧文本。 */
        private val TRAILING_AMOUNT =
            Regex("^(.*?)\\s*([-\\u2212+\\uFF0D])\\s*[¥￥]?\\s*($NUM)\\s*(?:元|圆)?$")

        /** 含这些词的整行一定不是交易金额行（余额、卡号、单号…）。 */
        private val NON_AMOUNT_LINE = Regex(
            "余额|额度|积分|单号|编号|尾号|卡号|第[0-9]+笔|共[0-9]+笔"
        )

        /**
         * 列表页里不能当金额锚点的行：合计、优惠、手续费、商品总额等。
         * 少一个都可能让「商品总额 ¥120.00」变成一笔 120 元的账单。
         */
        private val NON_ANCHOR_LINE = Regex(
            "余额|额度|积分|单号|编号|尾号|卡号|第[0-9]+笔|共[0-9]+笔|" +
                "优惠|立减|红包|抵扣|手续费|服务费|运费|配送费|打包费|商品总额|小计|合计|总计|实付|应付"
        )

        /** 顶部汇总行：`支出 ¥1,234.50`、`本月支出 ¥256.80`、`总收入 ¥5,000.00`。 */
        private val SUMMARY_TOTAL = Regex(
            "(本月|上月|近[0-9]+天|近一周|本周)?\\s*(支出|收入|总支出|总收入|共计|合计|节余|结余)" +
                "\\s*[:：]?\\s*[¥￥]"
        )

        /** 笔数统计：`共 12 笔`、`共12笔交易`、`共 12 笔账单`。 */
        private val SUMMARY_COUNT = Regex(
            "共\\s*[0-9]+\\s*笔|[0-9]+\\s*笔交易|[0-9]+\\s*笔账单"
        )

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
            "储蓄卡", "信用卡", "借记卡", "银行卡", "手机银行", "网上银行", "转账凭证", "交易明细"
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

        /** 列表页里的固定噪声：标题、筛选器、分组标签。 */
        private val MULTI_NOISE_EXACT = setOf(
            "账单", "全部账单", "账单明细", "收支明细", "交易明细", "筛选", "统计",
            "微信支付账单", "支付宝账单", "银行账单", "本月", "全部", "查看全部",
            "近30天", "近一周", "近一月"
        )

        private val MULTI_NOISE_CONTAINS = listOf(
            "账单明细", "收支明细", "交易明细", "全部账单", "筛选", "统计", "时间范围",
            "查看全部", "笔交易", "导出", "对账单"
        )

        private val DATE_LIKE = Regex("[0-9]{4}\\s*[-/年]\\s*[0-9]{1,2}\\s*[-/月]\\s*[0-9]{1,2}")

        /** 行内出现时间即视为「含时间」的行（商户名不能是这种行）；判断「整行就是时间」用 matches。 */
        private val TIME_LIKE = Regex("[0-9]{1,2}\\s*[:：]\\s*[0-9]{2}(?:\\s*[:：]\\s*[0-9]{2})?")
        private val TIME_TEXT = Regex("[0-9]{1,2}\\s*[:：]\\s*[0-9]{2}(?:\\s*[:：]\\s*[0-9]{2})?")
        private val DIGIT_RUN = Regex("[0-9]{4,}")

        /** 商户清洗用的日期与时间片段。 */
        private val FULL_DATE_TOKEN =
            Regex("[0-9]{4}\\s*[-/.年]\\s*[0-9]{1,2}\\s*[-/.月]\\s*[0-9]{1,2}\\s*日?")
        private val MONTH_DAY_TOKEN = Regex("[0-9]{1,2}\\s*月\\s*[0-9]{1,2}\\s*日?")
        private val LEADING_DASH_DATE = Regex("^\\s*[0-9]{1,2}\\s*[-/]\\s*[0-9]{1,2}(?=\\s|$)")
        private val TIME_TOKEN =
            Regex("[0-9]{1,2}\\s*[:：时]\\s*[0-9]{1,2}(?:\\s*[:：分]\\s*[0-9]{1,2})?")
        private val RELATIVE_TOKEN = Regex("大前天|前天|今天|今日|昨天|昨日")
        private val WEEKDAY_TOKEN = Regex("周[一二三四五六日天]")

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
