package com.autoledger.app.ocr

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.AmountParser
import com.autoledger.app.parser.OrderDateParser
import java.time.LocalDate

/**
 * 支付截图 OCR 文本 -> [ParsedBill]，支持三种版面：
 *
 *  1. **卡片流**（支付宝「支付助手」/ 微信「微信支付」堆叠通知卡）：一屏 2~N 张卡，
 *     每张卡的版面是 `商户 / 月日 时:分 / 状态锚点 / 金额 / 查看详情 / 付款方式 …`。
 *     卡与卡之间还会夹着 `抵扣金额`、`服务推荐`、`支付奖励` 这些**噪声金额**。
 *  2. **账单列表长截图**（微信账单 / 支付宝账单 / 银行交易明细）：一屏几十行，每行一笔。
 *  3. **单张详情页**：只有一笔。
 *
 * 纯 Kotlin，没有任何 `android.*` 依赖，因此 `app/src/test` 里的 JUnit 用例直接在 JVM 跑。
 *
 * 入口有两个：
 *  - [parse]：老接口，返回第一条账单，内部就是 [parseAll] 的第一项。
 *  - [parseAll]：先判版面，再分别解析；一张截图可能有多笔，不能只留第一笔。
 *
 * 卡片流策略（[parseCardFeed]）：
 *  - 状态锚点出现 **2 次以上**，且全文带卡片流标记（`付款方式` / `抵扣金额` / `服务推荐`…）才判定为卡片流。
 *  - 以每个锚点为界切卡：锚点上方 1~3 行里的「商户 + 日期」并进同一张卡，
 *    卡体到下一张卡的**表头第一行**为止，绝不把上一张卡的 `支付奖励` 吞进下一张卡。
 *  - 每张卡单独走 [parseSingle]，噪声金额行在金额抽取与商户兜底里都被排除。
 *
 * 单张 / 单卡策略（OCR 是按行吐字的，行结构比段落可靠）：
 *  1. **状态锚点后紧跟的独立金额行优先**：`付款成功` 下面那行 `¥ 3.14`、`￥ 1,280.00` 才是本笔金额。
 *     允许 `¥` 与数字之间有空格，允许千分位逗号。提现/转入/转出的 `服务费`、`手续费` 不是本笔金额。
 *  2. **带标签的总额次之**：`实付款 ¥32.00`、`交易金额：CNY 1,280.00`、`合计 260.00`。
 *     电商小票同时出现 `商品总额 / 配送费 / 实付款` 时按标签优先级取「实付」。
 *  3. **兜底**：[AmountParser.parseCents]，先 [AmountParser.removeBalanceSegment] 摘掉余额。
 *  4. **噪声行一律排除**：`抵扣金额`、`立减券`、`服务推荐`、`下一笔…可减0.36元`、`支付奖励`、`领2积分`、
 *     `去查看`、`查看详情`、`碰一下`、`服务费`、`手续费`、`原价`、`去评价`、`账单详情`；
 *     既不能当金额，也不能当商户名。
 *  5. **商户**：标签行（`收款方：…`）> 转账语义生成名（`零钱转入零钱通`）> 锚点上方表头行 > 兜底首行。
 *  6. **时间**：详情页上的 `支付时间 2026-11-20 09:15:30`、卡片上的 `12月2日 18:32`
 *     用 [OrderDateParser.extractTimestamp] 抠出来覆盖调用方传入的「现在」。
 *
 * 类型判定（[detectType]）：默认 [TransactionType.EXPENSE]；
 *  - `提现` / `零钱提现` / `余额提现` / `提现到银行卡` / `提现成功` / `提现已到账` / `提现申请已提交`
 *    -> [TransactionType.TRANSFER]（`服务费`/`手续费` 行金额不参与本笔金额）；
 *  - `转入` / `转出` / `转账` / `充值` / `转存`（`零钱通`、`余额宝`、`余利宝` 等钱包互转）
 *    -> [TransactionType.TRANSFER]；带 `收益` / `收益到账` 时仍是 [TransactionType.INCOME]；
 *  - 退款/到账/入账/收款成功等语义，或金额行带 `+` 号 -> [TransactionType.INCOME]。
 *  `收款方` 是商户标签，判定前先抹掉，否则一句 `收款方` 会把所有微信支出截图标成收入。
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
     * 卡片流返回每一张卡；账单列表长截图返回每一笔；单张详情页返回 0~1 条。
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

        // 1) 卡片流（支付助手 / 微信支付 堆叠通知卡）必须最先判，否则会被当成列表页
        if (looksLikeCardFeed(lines, flat)) {
            val cards = parseCardFeed(lines, nowMillis)
            if (cards.size >= 2) return cards
        }

        // 2) 一屏多笔的账单列表长截图
        if (isMultiBillList(lines)) {
            val bills = parseMultiBill(lines, nowMillis)
            if (bills.isNotEmpty()) return bills
        }

        // 3) 单张详情页 / 单张卡片
        val single = parseSingle(ocrText, lines, flat, nowMillis)
        return if (single == null) emptyList() else listOf(single)
    }

    // ------------------------------------------------------------------ 卡片流

    /**
     * 版面判定：是不是「一屏堆着好几张通知卡」。
     *
     * 两个条件同时成立才认：
     *  - 状态锚点（`付款成功` / `提现成功` / `转入成功`…）出现 2 次以上；
     *  - 全文里带卡片流专属标记（`付款方式`、`抵扣金额`、`服务推荐`、`支付奖励`、`查看详情`…）。
     *
     * 单张详情页偶尔会重复出现两次 `支付成功`（一次是横幅、一次是「当前状态」），
     * 但它没有卡片流标记，所以不会被误判。
     */
    private fun looksLikeCardFeed(lines: List<String>, flat: String): Boolean {
        var anchors = 0
        for (line in lines) {
            if (isCardStatusAnchorLine(line)) {
                anchors++
                if (anchors >= 2) break
            }
        }
        if (anchors < 2) return false
        return CARD_FEED_MARKERS.any { flat.contains(it) }
    }

    /**
     * 把卡片流切成一张张卡，再逐卡调用 [parseSingle]。
     *
     * 切法：先算出每个锚点的「卡头起始行」（锚点上方连续的 1~3 行表头），
     * 然后第 i 张卡的正文范围是 `[cardStart[i], cardStart[i+1])`。
     */
    private fun parseCardFeed(lines: List<String>, nowMillis: Long): List<ParsedBill> {
        val slices = sliceCards(lines) ?: return emptyList()
        val pageChannel = detectPageChannel(lines, lines.joinToString(" "))
        val bills = mutableListOf<ParsedBill>()
        for (slice in slices) {
            val sliceFlat = slice.joinToString(" ")
            if (!hasReceiptContext(sliceFlat)) continue
            val bill = parseSingle(slice.joinToString("\n"), slice, sliceFlat, nowMillis, pageChannel)
                ?: continue
            bills.add(bill)
        }
        return bills
    }

    private fun sliceCards(lines: List<String>): List<List<String>>? {
        val anchors = mutableListOf<Int>()
        for ((index, line) in lines.withIndex()) {
            if (isCardStatusAnchorLine(line)) anchors.add(index)
        }
        if (anchors.size < 2) return null

        val starts = anchors.map { cardStartIndex(lines, it) }
        val slices = mutableListOf<List<String>>()
        for (i in anchors.indices) {
            val from = starts[i]
            val to = if (i + 1 < anchors.size) starts[i + 1] else lines.size
            val end = maxOf(to, anchors[i] + 1)
            if (from >= end || from >= lines.size) continue
            slices.add(lines.subList(from, minOf(end, lines.size)).toList())
        }
        return if (slices.isEmpty()) null else slices
    }

    /** 卡头起始行：从锚点往上，连续的表头行（商户、日期、时间）都算进这张卡。 */
    private fun cardStartIndex(lines: List<String>, anchorIndex: Int): Int {
        var start = anchorIndex
        var taken = 0
        var cursor = anchorIndex - 1
        while (cursor >= 0 && taken < MAX_CARD_HEADER_LINES) {
            val line = lines[cursor]
            if (!isCardHeaderLine(line)) break
            start = cursor
            taken++
            cursor--
        }
        return start
    }

    /**
     * 能当卡头的行：不是锚点、不是金额、不是卡片噪声、也不是长正文。
     *
     * 纯日期行（`12月2日`）也算卡头的一部分 —— 它只是不能当商户名，
     * 但向上回溯必须能越过它才能摸到商户那一行。
     */
    private fun isCardHeaderLine(line: String): Boolean {
        if (line.isBlank()) return false
        if (line.length > MAX_MERCHANT_LENGTH) return false
        if (isCardStatusAnchorLine(line)) return false
        if (isStandaloneAmountLine(line)) return false
        if (isAmountNoiseLine(line)) return false
        if (isCardFeedNoise(line)) return false
        if (line in NOISE_EXACT) return false
        if (DATE_LIKE.matches(line) || TIME_LIKE.matches(line)) return false
        return true
    }

    /**
     * 锚点上方最近的一行「可读文本」就是商户名。
     *
     * 往上第一行往往就是日期（`12月2日 18:32`），剥掉日期时间后是空的，跳过继续往上；
     * 命中的第一行立刻返回 —— 再往上就是页面标题（`支付宝 支付助手`），不属于这张卡。
     */
    private fun findCardHeaderMerchant(lines: List<String>, anchorIndex: Int): String? {
        var taken = 0
        var cursor = anchorIndex - 1
        while (cursor >= 0 && taken < MAX_CARD_HEADER_LINES) {
            val line = lines[cursor]
            if (!isCardHeaderLine(line)) break
            val candidate = cleanMerchant(scrubDateAndTime(line))
            if (candidate.isNotEmpty() && containsWordChar(candidate) && !isAmountNoiseLine(candidate)) {
                return candidate
            }
            taken++
            cursor--
        }
        return null
    }

    // ------------------------------------------------------------------ 单张详情页

    private fun parseSingle(
        ocrText: String,
        lines: List<String>,
        flat: String,
        nowMillis: Long,
        channelHint: PaymentChannel? = null
    ): ParsedBill? {
        val amountHit = findAmount(lines, flat) ?: return null
        if (amountHit.cents <= 0L) return null

        val type = detectType(flat, amountHit.sign)
        var channel = detectChannel(flat)
        if (channel == PaymentChannel.OTHER_APP && channelHint != null) channel = channelHint
        val cardLast4 = findCardLast4(flat)

        val labeledMerchant = findLabeledMerchant(lines)
        val transferMerchant =
            if (type == TransactionType.TRANSFER) resolveTransferMerchant(flat, channel, cardLast4) else null
        val anchorIndex = findAnchorIndex(lines)
        val headerMerchant =
            if (anchorIndex != null) findCardHeaderMerchant(lines, anchorIndex) else null
        val merchant = labeledMerchant
            ?: transferMerchant
            ?: headerMerchant
            ?: fallbackMerchant(lines, channel, flat)

        val accountName = resolveAccountName(flat, channel, cardLast4)

        var confidence = BASE_CONFIDENCE
        if (amountHit.labeled) confidence += 0.05f
        if (labeledMerchant != null || transferMerchant != null || headerMerchant != null) {
            confidence += 0.03f
        } else {
            confidence -= 0.12f
        }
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

    private fun resolveRowType(blockText: String, sign: Char?): TransactionType =
        detectType(blockText, sign)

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
     * 两种形态：整行只有金额（`-19.90`、`¥ 25.50`），或行尾带符号金额（`示例食堂 -19.90`）。
     * 余额、卡号、优惠、手续费、积分奖励这类行先被排除，避免合计/噪声被当成单笔。
     */
    private fun matchRowAmount(line: String): RowAmountHit? {
        if (line.isBlank()) return null
        if (NON_ANCHOR_LINE.containsMatchIn(line)) return null
        if (isAmountNoiseLine(line)) return null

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
            if (isAmountNoiseLine(candidate)) continue
            if (OrderDateParser.extractDateHeader(candidate, nowMillis) != null) continue
            return candidate
        }
        return defaultMerchantName(channel, blockText)
    }

    /** 把商户候选里夹带的日期与时间切掉：`12月4日 18:30 示例出行` 只留 `示例出行`。 */
    private fun scrubDateAndTime(text: String): String {
        var s = text
        s = FULL_DATE_TOKEN.replace(s, " ")
        s = MONTH_DAY_TOKEN.replace(s, " ")
        s = YEAR_MONTH_TOKEN.replace(s, " ")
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
        if (isAmountNoiseLine(line)) return true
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
            .map { OcrSpatialLayoutReconstructor.normalizeOcrArtifacts(it) }
            .filter { it.isNotEmpty() }

    /** OCR 噪声（半张截图、纯图标页）没有这些词，直接判为「不是账单」。 */
    private fun hasReceiptContext(flat: String): Boolean = RECEIPT_KEYWORDS.any { flat.contains(it) }

    // ------------------------------------------------------------------ 金额

    private data class AmountHit(val cents: Long, val sign: Char?, val labeled: Boolean)

    private fun findAmount(lines: List<String>, flat: String): AmountHit? {
        // 1) 状态锚点后紧跟的独立金额行：卡片流里这一行才是本笔金额
        findAnchorAmount(lines)?.let { return it }

        // 2) 带标签的金额（先剔掉优惠/服务费/积分等噪声行与多余的「订单金额」）
        val amountText = buildAmountText(lines, flat)
        findLabeledAmount(amountText)?.let { return it }

        // 3) 整行就是金额
        findStandaloneAmount(lines)?.let { return it }

        // 4) 兜底
        val withoutBalance = AmountParser.removeBalanceSegment(amountText)
        val cents = AmountParser.parseCents(withoutBalance) ?: return null
        return AmountHit(cents, null, false)
    }

    /**
     * 状态锚点（`付款成功` / `提现成功` / `转入成功`…）下一行的独立金额。
     *
     * 只看紧跟的若干行，跳过噪声行；遇到第一行「有效但不是金额」的内容就放弃，
     * 交给标签/兜底路径，避免把下面别的卡片或别的字段捡成金额。
     */
    private fun findAnchorAmount(lines: List<String>): AmountHit? {
        val anchorIndex = findAnchorIndex(lines) ?: return null
        var cursor = anchorIndex + 1
        var scanned = 0
        while (cursor < lines.size && scanned < MAX_ANCHOR_LOOKAHEAD) {
            val line = lines[cursor]
            if (line.isBlank()) {
                cursor++
                continue
            }
            if (isAmountNoiseLine(line) || isCardFeedNoise(line)) {
                cursor++
                scanned++
                continue
            }
            val match = STANDALONE_AMOUNT.find(line)
            if (match != null) {
                val currency = match.groupValues[2]
                val number = match.groupValues[3]
                if (currency.isNotEmpty() || number.contains('.')) {
                    val cents = AmountParser.toCents(number)
                    if (cents != null && cents > 0L) {
                        return AmountHit(cents, normalizeSign(match.groupValues[1]), true)
                    }
                }
            }
            return null
        }
        return null
    }

    private fun findAnchorIndex(lines: List<String>): Int? {
        for ((index, line) in lines.withIndex()) {
            if (isCardStatusAnchorLine(line)) return index
        }
        return null
    }

    /** 抽金额时用的文本：把噪声行整行删掉，剩下的再跑标签正则。 */
    private fun buildAmountText(lines: List<String>, flat: String): String {
        val dropOrderAmount =
            ORDER_AMOUNT_MARKER.containsMatchIn(flat) && ACTUAL_PAID_MARKER.containsMatchIn(flat)
        val kept = lines.filterNot { line ->
            isAmountNoiseLine(line) || (dropOrderAmount && line.contains("订单金额"))
        }
        return if (kept.isEmpty()) flat else kept.joinToString(" ")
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
            if (isAmountNoiseLine(line)) continue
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

    private fun isStandaloneAmountLine(line: String): Boolean {
        val match = STANDALONE_AMOUNT.find(line) ?: return false
        val currency = match.groupValues[2]
        val number = match.groupValues[3]
        return currency.isNotEmpty() || number.contains('.')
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

        // 提现：本身就是「账户 -> 银行卡」的资金搬移，服务费/手续费不改变类型
        if (WITHDRAW_MARKERS.any { scrubbed.contains(it) }) return TransactionType.TRANSFER

        // 收益到账：理财收益是收入，不是转账
        if (YIELD_MARKERS.any { scrubbed.contains(it) }) return TransactionType.INCOME

        // 钱包互转（零钱通 / 余额宝 / 余利宝 / 充值）
        if (TRANSFER_VERB_MARKERS.any { scrubbed.contains(it) }) return TransactionType.TRANSFER

        if (INCOME_MARKERS.any { scrubbed.contains(it) }) return TransactionType.INCOME
        if (sign == '+') return TransactionType.INCOME
        return TransactionType.EXPENSE
    }

    private fun detectChannel(flat: String): PaymentChannel {
        if (UNIONPAY_MARKERS.any { flat.contains(it) }) return PaymentChannel.UNIONPAY

        val wechat = WECHAT_MARKERS.any { flat.contains(it) }
        val alipay = ALIPAY_MARKERS.any { flat.contains(it) }

        return when {
            wechat && alipay ->
                if (ALIPAY_EXPLICIT_MARKERS.any { flat.contains(it) }) PaymentChannel.ALIPAY
                else PaymentChannel.WECHAT

            wechat -> PaymentChannel.WECHAT
            alipay -> PaymentChannel.ALIPAY
            BANK_MARKERS.any { flat.contains(it) } -> PaymentChannel.BANK_CARD
            ECOMMERCE_MARKERS.any { flat.contains(it) } -> PaymentChannel.OTHER_APP
            else -> PaymentChannel.OTHER_APP
        }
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
            flat.contains("余利宝") -> "余利宝"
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

    // ------------------------------------------------------------------ 转账 / 提现的商户名

    /**
     * 提现与钱包互转没有「商户」，生成一个能看懂的名字：
     * `微信提现到招商银行(8848)`、`支付宝提现到工商银行(1234)`、`微信提现到银行卡`、
     * `零钱转入零钱通`、`零钱通转出到零钱`、`余额转入余额宝`、`余额宝转出到余额`。
     */
    private fun resolveTransferMerchant(
        flat: String,
        channel: PaymentChannel,
        cardLast4: String?
    ): String? {
        if (flat.contains("提现")) return withdrawMerchantName(flat, channel, cardLast4)

        val product = when {
            flat.contains("零钱通") -> "零钱通"
            flat.contains("余利宝") -> "余利宝"
            flat.contains("余额宝") -> "余额宝"
            else -> null
        } ?: return null

        if (TRANSFER_OUT_MARKER.containsMatchIn(flat)) {
            val dest = TRANSFER_DEST_MARKER.find(flat)?.groupValues?.getOrNull(1)
            return if (dest.isNullOrEmpty()) "${product}转出" else "${product}转出到$dest"
        }

        val source = if (product == "零钱通") "零钱" else "余额"
        return "${source}转入$product"
    }

    private fun withdrawMerchantName(
        flat: String,
        channel: PaymentChannel,
        cardLast4: String?
    ): String {
        val actor = when (channel) {
            PaymentChannel.WECHAT -> "微信"
            PaymentChannel.ALIPAY -> "支付宝"
            else -> ""
        }
        val bank = detectBankName(flat)
        val base = when {
            bank != null -> "${actor}提现到$bank"
            flat.contains("银行卡") -> "${actor}提现到银行卡"
            else -> "${actor}提现"
        }
        return if (cardLast4 != null) "$base($cardLast4)" else base
    }

    // ------------------------------------------------------------------ 商户

    private fun findLabeledMerchant(lines: List<String>): String? {
        for ((index, line) in lines.withIndex()) {
            val match = MERCHANT_LABEL_LINE.find(line) ?: continue
            val inline = cleanMerchant(match.groupValues[1])
            if (inline.isNotEmpty() && !isAmountNoiseLine(inline)) return inline
            // 截图版式常把标签与值拆成上下两行。
            for (next in lines.drop(index + 1).take(MAX_LOOKAHEAD_LINES)) {
                if (isNoiseLine(next)) continue
                if (isAmountNoiseLine(next)) continue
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
            if (isAmountNoiseLine(line)) continue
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

    /** 噪声行：优惠、积分、服务费、推荐位上那些「0.36」既不是金额，也不是商户名。 */
    private fun isAmountNoiseLine(line: String): Boolean {
        if (AMOUNT_NOISE_MARKERS.any { line.contains(it) }) return true
        return NON_AMOUNT_LINE.containsMatchIn(line)
    }

    /** 卡片流专属噪声：`付款方式 账户余额`、`抵扣金额 …`、`服务推荐 …`、`支付奖励 …`。 */
    private fun isCardFeedNoise(line: String): Boolean =
        CARD_FEED_NOISE_MARKERS.any { line.contains(it) }

    private fun isCardStatusAnchorLine(line: String): Boolean {
        val trimmed = scrubAnchorDecorations(line)
        if (trimmed.isEmpty()) return false
        for (anchor in CARD_STATUS_ANCHORS) {
            if (trimmed == anchor) return true
            if (trimmed.startsWith(anchor) && trimmed.length <= anchor.length + 6) return true
        }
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

        /** 卡片流参数：一张卡的卡头最多往上带几行、锚点后面最多看几行找金额。 */
        private const val MAX_CARD_HEADER_LINES = 3
        private const val MAX_ANCHOR_LOOKAHEAD = 6

        /** 判定页面渠道时只看开头这几行，避免商户名里的「京东」「美团」把渠道带偏。 */
        private const val HEADER_SCAN_LINES = 8

        /** 数字主体：允许千分位逗号，最多两位小数（与 [AmountParser] 保持一致）。 */
        private const val NUM =
            "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?"

        /** 账单语境关键词：一个都不命中就认为「这不是支付截图」。 */
        private val RECEIPT_KEYWORDS = listOf(
            "支付", "付款", "交易", "收款", "到账", "退款", "实付", "合计", "总计",
            "账单", "消费", "订单", "收据", "小票", "发票", "云闪付", "银联", "微信",
            "支付宝", "花呗", "余额宝", "余利宝", "零钱", "零钱通", "商户", "收款方",
            "扫码", "二维码", "扣款", "金额", "钱包", "付款码", "明细",
            "提现", "转账", "转入", "转出", "充值"
        )

        /**
         * 卡片流的状态锚点。一张卡上可能只出现一次，出现 2 次以上就说明一屏堆了多张卡。
         */
        private val CARD_STATUS_ANCHORS = listOf(
            "付款成功", "支付成功", "收款成功", "退款成功",
            "提现成功", "提现已到账",
            "转入成功", "转出成功", "转账成功"
        )

        /** 卡片流专属标记：有它们才说明「这是堆叠通知卡」而不是详情页里的重复状态文案。 */
        private val CARD_FEED_MARKERS = listOf(
            "抵扣金额", "立减券", "立减金", "服务推荐", "支付奖励", "去查看",
            "查看详情", "碰一下", "付款方式", "账户余额", "到店支付"
        )

        /** 卡片流里的噪声行片段：既不能当金额，也不能当商户名或卡头。 */
        private val CARD_FEED_NOISE_MARKERS = listOf(
            "付款方式", "支付方式", "账户余额", "抵扣金额", "立减券", "立减金",
            "服务推荐", "支付奖励", "去查看", "查看详情", "碰一下",
            "领积分", "倍积分", "下一笔", "明天到店", "可减"
        )

        /** 噪声行标记：出现在这些行里的数字（0.36、2 积分…）都不是本笔金额。 */
        private val AMOUNT_NOISE_MARKERS = listOf(
            "抵扣金额", "立减券", "立减金", "优惠金额", "优惠", "满减",
            "服务推荐", "下一笔", "明天到店", "可减",
            "支付奖励", "领积分", "倍积分", "积分", "去查看", "查看详情", "碰一下",
            "服务费", "手续费", "原价", "去评价", "账单详情"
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

        private val ORDER_AMOUNT_MARKER = Regex("订单金额")
        private val ACTUAL_PAID_MARKER = Regex("实付")

        /** 整行是金额：`-35.80` / `¥35.80` / `¥ 3.14` / `￥ 1,280.00` / `+12.00` / `1280元`。 */
        private val STANDALONE_AMOUNT =
            Regex("^([-\\u2212+\\uFF0D]?)\\s*([¥￥])?\\s*($NUM)\\s*(?:元|圆)?$")

        /** 行尾带符号金额：`示例食堂 -19.90`、`示例商城退款 +88.00`。第 1 组 = 金额左侧文本。 */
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

        /** 提现语义：一律 [TransactionType.TRANSFER]。 */
        private val WITHDRAW_MARKERS = listOf(
            "提现", "零钱提现", "余额提现", "提现到银行卡", "提现成功",
            "提现已到账", "提现申请已提交"
        )

        /** 理财收益语义：`收益到账` 是收入，不能被钱包互转规则带成转账。 */
        private val YIELD_MARKERS = listOf("收益到账", "收益")

        /** 钱包互转动词：`转入零钱通`、`余额宝转出`、`零钱充值`。 */
        private val TRANSFER_VERB_MARKERS = listOf("转入", "转出", "转账", "充值", "转存")

        private val TRANSFER_OUT_MARKER = Regex("转出")

        private val TRANSFER_DEST_MARKER =
            Regex("转出到\\s*(银行卡|零钱通|零钱|余额宝|余利宝|余额|支付宝|微信|卡)")

        private val INCOME_MARKERS = listOf(
            "退款", "退回", "已到账", "到账", "入账", "收款成功", "收入", "收到", "转入", "报销到账"
        )

        private val UNIONPAY_MARKERS = listOf("云闪付", "银联", "UnionPay", "unionpay")
        private val WECHAT_MARKERS = listOf("微信支付", "微信", "零钱", "WeChat", "wechat")

        /** 支付宝标记：显式品牌词 + 支付助手卡片流的专属文案（`账户余额`、`到店支付`、`碰一下`…）。 */
        private val ALIPAY_MARKERS = listOf(
            "支付宝", "花呗", "余额宝", "余利宝", "Alipay", "alipay",
            "账户余额", "支付奖励", "抵扣金额", "到店支付", "碰一下"
        )

        /** 两个渠道都命中时用来定胜负的显式品牌词。 */
        private val ALIPAY_EXPLICIT_MARKERS = listOf("支付宝", "花呗", "余额宝", "余利宝")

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
        private val YEAR_MONTH_TOKEN = Regex("[0-9]{4}\\s*年(?:\\s*[0-9]{1,2}\\s*月)?|月份?")
        private val LEADING_DASH_DATE = Regex("^\\s*[0-9]{1,2}\\s*[-/]\\s*[0-9]{1,2}(?=\\s|$)")
        private val TIME_TOKEN =
            Regex("[0-9]{1,2}\\s*[:：时]\\s*[0-9]{1,2}(?:\\s*[:：分]\\s*[0-9]{1,2})?")
        private val RELATIVE_TOKEN = Regex("大前天|前天|今天|今日|昨天|昨日")
        private val WEEKDAY_TOKEN = Regex("周[一二三四五六日天]")

        private val NOISE_EXACT = setOf(
            "支付成功", "付款成功", "交易成功", "转账成功", "收款成功", "退款成功",
            "提现成功", "提现已到账", "转入成功", "转出成功",
            "完成", "已完成", "查看账单", "查看详情", "电子回单", "详情", "更多", "返回",
            "确定", "关闭", "我知道了", "当前状态", "账单分类", "备注", "微信支付", "支付宝",
            "云闪付", "零钱", "零钱通", "余额宝", "余利宝", "花呗", "服务", "全部账单",
            "支付设置", "账单", "收支明细"
        )

        private val NOISE_CONTAINS = listOf(
            "支付成功", "付款成功", "交易成功", "转账成功", "收款成功", "退款成功",
            "提现成功", "转入成功", "转出成功",
            "查看账单", "查看详情", "电子回单", "账单详情", "交易详情", "当前状态",
            "付款方式", "支付方式", "交易单号",
            "商户单号", "订单编号", "订单号", "账单分类", "支付时间", "交易时间", "创建时间",
            "完成", "返回", "确定", "更多", "请点击", "二维码", "扫码", "已优惠", "优惠",
            "配送费", "打包费", "商品总额", "订单金额", "实付款", "合计", "小计", "备注",
            "尾号", "卡号", "余额", "额度", "积分", "发票", "开票", "客服", "投诉",
            "收款方", "商户", "商家", "门店", "店铺", "邮箱", "手机号", "电话", "地址",
            "立减", "立减券", "立减金", "红包", "抵扣", "抵扣金额", "手续费", "服务费",
            "服务推荐", "下一笔", "明天到店", "可减", "支付奖励", "领积分", "倍积分",
            "去查看", "碰一下", "原价", "去评价", "满减", "优惠金额"
        )

        private val CARD_LAST4_PATTERNS = listOf(
            Regex("尾号\\s*([0-9]{4})"),
            Regex("末四位\\s*[:：]?\\s*([0-9]{4})"),
            Regex("\\*{2,}\\s*([0-9]{4})"),
            Regex("卡号\\s*[:：]?\\s*[0-9\\s*]{8,}?([0-9]{4})"),
            Regex("[（(]\\s*([0-9]{4})\\s*[)）]")
        )

        private val MERCHANT_TRIM_CHARS = charArrayOf(
            '，', ',', '。', '.', '；', ';', '：', ':', '、', '-', '~', '#', '!', '?',
            '"', '\'', '【', '】', '「', '」', '¥', '￥'
        )

        /** 锚点行的装饰字符：`· 付款成功 ·`、`付款成功 >`、`付款成功（已完成）`。 */
        private val ANCHOR_DECORATION = Regex(
            "^[\\s\\u00B7\\u2022\\u25CF\\u2014|\\uFF5C「」【】:：,，（()）>›]+|" +
                "[\\s\\u00B7\\u2022\\u25CF\\u2014|\\uFF5C「」【】:：,，（()）>›]+$"
        )

        private fun scrubAnchorDecorations(line: String): String =
            ANCHOR_DECORATION.replace(line, "")
    }
}
