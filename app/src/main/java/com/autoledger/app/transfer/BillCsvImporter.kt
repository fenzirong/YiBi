package com.autoledger.app.transfer

import com.autoledger.app.classifier.CategoryClassifier
import com.autoledger.app.classifier.ClassificationResult
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.ImportResult
import com.autoledger.app.model.LedgerRepositoryContract
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.AmountParser
import com.autoledger.app.parser.DeduplicationEngine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * 账单 CSV 导入器：一份入口吃三家格式。
 *
 * | 来源 | 识别方式 | 备注 |
 * | --- | --- | --- |
 * | 微信「账单明细」 | 表头含 `交易类型` / `当前状态` / `支付方式` | 前面有几行导出说明，需要跳过 |
 * | 支付宝「交易记录明细」 | 表头含 `交易分类` / `商品说明` / `收/付款方式` | 前面同样有说明行与 `---` 分隔行 |
 * | YiBi 自己的导出 | 首列是 `时间` / `日期` 且含 `金额` | 出口是 [com.autoledger.app.stats.CsvExporter] |
 *
 * 三家的共同难点：
 *
 *  1. **CSV 不是「按行切」就行** —— 商品名里带英文逗号（`咖啡,大杯`）时，第三方工具会加引号，
 *     所以这里用完整的 RFC-4180 记录解析器，引号内的换行也当做字段内容。
 *  2. **金额是文本** —— `¥35.80` / `35.80` / `1,280.00` 三种写法都要变成 `Long` 分，
 *     全程走 [AmountParser]（内部 `BigDecimal`），不碰 `Double`。
 *  3. **有一批行根本不该入账** —— `已全额退款` / `交易关闭` / `支付失败` 的支出行。
 *
 * 无状态：每次 [importCsvText] 自己读一次分类表、规则表和既有账单，可重复调用。
 */
class BillCsvImporter(
    private val repository: LedgerRepositoryContract,
    private val classifier: CategoryClassifier,
    private val dedupEngine: DeduplicationEngine
) {

    /** 账单来源格式。`ImportResult.sourceFormat` 直接用 [displayName]。 */
    enum class BillFormat(val displayName: String) {
        WECHAT("微信账单"),
        ALIPAY("支付宝账单"),
        FLOW_LEDGER("一笔 CSV"),
        UNKNOWN("未能识别格式")
    }

    // ------------------------------------------------------------------ 主入口

    /**
     * 解析并导入一份 CSV 文本。
     *
     * @param csvContent 整个文件内容（带不带 UTF-8 BOM 都行，`\r\n` / `\n` 都行）
     * @param ledgerId 落库到哪个账本，默认主账本
     * @return 导入统计；[ImportResult.failedRows] 同时包含「解析失败」和「退款 / 关闭等主动跳过」的行
     */
    suspend fun importCsvText(csvContent: String, ledgerId: Long = 1L): ImportResult {
        val records = parseCsvRecords(csvContent)
        val header = findHeader(records)
        if (header == null) {
            val dataRows = records.count { it.count { cell -> cell.isNotBlank() } >= MIN_MEANINGFUL_CELLS }
            return ImportResult(
                sourceFormat = BillFormat.UNKNOWN.displayName,
                totalRows = dataRows,
                importedCount = 0,
                skippedDuplicates = 0,
                failedRows = dataRows
            )
        }

        val layout = ColumnLayout(header.columns)
        val categories = repository.getAllCategories()
        val rules = repository.getAllRules()
        val duplicates = DuplicateIndex(repository.getAllTransactions())

        var totalRows = 0
        var imported = 0
        var skipped = 0
        var failed = 0

        for (index in (header.index + 1) until records.size) {
            val cells = records[index]
            // 页脚（`---------------------微信支付账单明细列表--------------------`）和全空行只有 1~2 个单元格
            if (cells.count { it.isNotBlank() } < MIN_MEANINGFUL_CELLS) continue
            totalRows++

            val row = when (header.format) {
                BillFormat.WECHAT, BillFormat.ALIPAY -> parsePaymentAppRow(cells, layout, header.format)
                BillFormat.FLOW_LEDGER -> parseYiBiRow(cells, layout)
                BillFormat.UNKNOWN -> null
            }
            if (row == null) {
                failed++
                continue
            }

            val bill = row.toParsedBill()
            val fingerprint = dedupEngine.buildFingerprint(bill)
            if (duplicates.contains(row.timestamp, row.amountCents, row.merchant, fingerprint)) {
                skipped++
                continue
            }

            val classification = classifier.classify(bill, categories, rules)
            val category = resolveCategory(classification, categories, row.type)

            repository.insertTransaction(
                Transaction(
                    amountCents = row.amountCents,
                    type = row.type,
                    categoryId = category?.id ?: 0L,
                    categoryName = category?.name ?: classification.categoryName,
                    categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
                    categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
                    merchant = row.merchant,
                    channel = row.channel,
                    source = CaptureSource.CSV_IMPORT,
                    accountName = row.accountName,
                    cardLast4 = row.cardLast4,
                    rawText = row.rawLine,
                    note = row.note,
                    timestamp = row.timestamp,
                    isConfirmed = true,
                    fingerprint = fingerprint,
                    ledgerId = ledgerId
                )
            )

            duplicates.add(row.timestamp, row.amountCents, row.merchant, fingerprint)
            imported++
        }

        return ImportResult(
            sourceFormat = header.format.displayName,
            totalRows = totalRows,
            importedCount = imported,
            skippedDuplicates = skipped,
            failedRows = failed
        )
    }

    // ------------------------------------------------------------------ 单行解析

    /** 微信 / 支付宝：表头字段名不同，但语义一一对应，共用一套逻辑。 */
    private fun parsePaymentAppRow(
        cells: List<String>,
        layout: ColumnLayout,
        format: BillFormat
    ): CsvRow? {
        val timestamp = parseTimestamp(cell(cells, layout.tradeTime)) ?: return null
        val type = resolveType(cell(cells, layout.direction), cell(cells, layout.tradeType))
        val status = cell(cells, layout.status)
        // 退回 / 关闭 / 失败 的支出行不产生真实开销；收入侧的「退款成功」要留下
        if (type != TransactionType.INCOME && isFailedStatus(status)) return null

        val amountCents = parseAmountCents(cell(cells, layout.amount)) ?: return null
        if (amountCents <= 0L) return null

        val seller = cell(cells, layout.counterparty)
        val product = cell(cells, layout.product)
        val merchant = combineMerchant(seller, product).ifBlank { format.displayName }
        val accountName = cell(cells, layout.payMethod).ifBlank { format.displayName }

        return CsvRow(
            timestamp = timestamp,
            type = type,
            merchant = merchant,
            note = product.takeIf { it.isMeaningful() }.orEmpty(),
            amountCents = amountCents,
            accountName = accountName,
            channel = detectChannel(accountName, format),
            cardLast4 = extractCardLast4(accountName),
            rawLine = cells.joinToString(SEPARATOR)
        )
    }

    /** YiBi 自己的导出：按列名取值，所以表头多一列少一列都不怕。 */
    private fun parseYiBiRow(cells: List<String>, layout: ColumnLayout): CsvRow? {
        val timestamp = parseYiBiTimestamp(cells, layout) ?: return null
        val type = parseTypeLabel(cell(cells, layout.type))
        val rawAmount = parseAmountCents(cell(cells, layout.amount)) ?: return null
        val amountCents = if (rawAmount < 0L) -rawAmount else rawAmount
        if (amountCents <= 0L) return null

        val merchant = cell(cells, layout.counterparty)
            .ifBlank { cell(cells, layout.note) }
            .ifBlank { DEFAULT_MERCHANT }
        val accountName = cell(cells, layout.account)
        val channel = channelFromLabel(cell(cells, layout.channelLabel))
            ?: channelFromLabel(cell(cells, layout.payMethod))
            ?: detectChannel(accountName, BillFormat.FLOW_LEDGER)
        val cardLast4 = cell(cells, layout.cardLast4).ifBlank { extractCardLast4(accountName).orEmpty() }

        return CsvRow(
            timestamp = timestamp,
            type = type,
            merchant = merchant,
            note = cell(cells, layout.note),
            amountCents = amountCents,
            accountName = accountName,
            channel = channel,
            cardLast4 = cardLast4.ifBlank { null },
            rawLine = cells.joinToString(SEPARATOR)
        )
    }

    /**
     * 导出行的日期与时间通常分两列（`2024-05-20` + `08:15:32`），也可能挤在一列，
     * 甚至已经是毫秒时间戳 —— 按「信息最全」到「最粗糙」逐级降级。
     */
    private fun parseYiBiTimestamp(cells: List<String>, layout: ColumnLayout): Long? {
        val epochRaw = cell(cells, layout.epochMillis)
        if (epochRaw.isNotBlank()) {
            parseTimestamp(epochRaw)?.let { return it }
        }
        val date = cell(cells, layout.date)
        val clock = cell(cells, layout.timeOfDay)
        if (date.isNotBlank() && clock.isNotBlank()) {
            parseTimestamp("$date $clock")?.let { return it }
        }
        if (date.isNotBlank()) {
            parseTimestamp(date)?.let { return it }
        }
        if (clock.isNotBlank()) {
            parseTimestamp(clock)?.let { return it }
        }
        return parseTimestamp(cells.firstOrNull().orEmpty())
    }

    // ------------------------------------------------------------------ 表头识别

    /**
     * 找出表头所在行（前面的元信息行要跳过），并判断格式。
     *
     * 支付宝排在微信前面判断：两家都有 `交易对方` / `收/支`，但只有支付宝用 `交易分类` /
     * `商品说明` / `收/付款方式` 这套字段名。
     */
    private fun findHeader(records: List<List<String>>): HeaderInfo? {
        for (index in records.indices) {
            val cells = records[index]
            if (cells.count { it.isNotBlank() } < 2) continue
            val line = cells.joinToString(SEPARATOR)
            val format = when {
                line.contains("交易分类") ||
                    line.contains("商品说明") ||
                    line.contains("对方账号") ||
                    line.contains("收/付款方式") -> BillFormat.ALIPAY
                line.contains("交易类型") ||
                    line.contains("当前状态") ||
                    line.contains("支付方式") -> BillFormat.WECHAT
                isYiBiHeader(cells, line) -> BillFormat.FLOW_LEDGER
                else -> null
            }
            if (format != null) {
                return HeaderInfo(format, index, cells.map { it.trim() })
            }
        }
        return null
    }

    private fun isYiBiHeader(cells: List<String>, line: String): Boolean {
        val first = cells.firstOrNull()?.trim().orEmpty()
        val looksLikeTimeColumn = first == "时间" || first == "日期"
        return looksLikeTimeColumn && line.contains("金额")
    }

    // ------------------------------------------------------------------ 单元格取值

    /** 按列名安全取值，缺列返回空串。 */
    private fun cell(cells: List<String>, index: Int): String =
        if (index in cells.indices) cells[index].trim() else ""

    /**
     * 金额：先交给 [AmountParser]（能识别 `¥35.80` / `1,280.00元`），
     * 再退化到「纯数字」（导出 CSV 的 `35.80` 不带货币符号）。
     */
    private fun parseAmountCents(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        AmountParser.parseCents(text)?.let { return it }
        val cleaned = text
            .replace("¥", "")
            .replace("￥", "")
            .replace("，", "")
            .replace(",", "")
            .replace("元", "")
            .trim()
        if (cleaned.isEmpty()) return null
        return AmountParser.toCents(cleaned)
    }

    /**
     * 时间：`yyyy-MM-dd HH:mm:ss` 为主，兼容 `/`、`T`、分钟精度、纯日期，
     * 以及「秒 / 毫秒」两种 epoch 数字。
     */
    private fun parseTimestamp(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { epoch ->
            val millis = if (epoch > EPOCH_SECONDS_THRESHOLD) epoch else epoch * 1000L
            return millis
        }
        for (formatter in DATE_TIME_FORMATTERS) {
            try {
                return LocalDateTime.parse(text, formatter)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            } catch (e: DateTimeParseException) {
                // 换下一种格式继续试
            }
        }
        for (formatter in DATE_FORMATTERS) {
            try {
                return LocalDate.parse(text, formatter)
                    .atStartOfDay(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            } catch (e: DateTimeParseException) {
                // 换下一种格式继续试
            }
        }
        return null
    }

    /** 微信 / 支付宝的「收/支」列。 */
    private fun parseDirection(raw: String): TransactionType {
        val text = raw.trim()
        return when {
            text == "收入" || text == "收" -> TransactionType.INCOME
            text == "支出" || text == "支" -> TransactionType.EXPENSE
            text.isEmpty() -> TransactionType.EXPENSE
            // 「/」「不计收支」「转账」：钱只是从左口袋到右口袋
            else -> TransactionType.TRANSFER
        }
    }

    /**
     * 「收/支」给方向，微信的 `交易类型` 只在它是内部资金搬运时才覆盖成转账。
     *
     * 「转账」「提现」「充值」「还款」这些行的「收/支」列同样写「支出」，但钱并没有真的花掉，
     * 记成支出会把统计口径顶高，所以单独认出来。
     */
    private fun resolveType(direction: String, tradeType: String): TransactionType {
        val base = parseDirection(direction)
        if (base != TransactionType.EXPENSE) return base
        val label = tradeType.trim()
        if (label.isEmpty()) return base
        return if (TRANSFER_TRADE_TYPES.any { label.contains(it) }) {
            TransactionType.TRANSFER
        } else {
            base
        }
    }

    /** YiBi 导出的「类型」列：`支出` / `收入` / `转账`，也接受枚举名。 */
    private fun parseTypeLabel(raw: String): TransactionType {
        val text = raw.trim()
        return when {
            text.contains("支出") || text.equals(TransactionType.EXPENSE.name, ignoreCase = true) ->
                TransactionType.EXPENSE
            text.contains("转账") || text.contains("内部") ||
                text.equals(TransactionType.TRANSFER.name, ignoreCase = true) -> TransactionType.TRANSFER
            text.contains("收入") || text.equals(TransactionType.INCOME.name, ignoreCase = true) ->
                TransactionType.INCOME
            text == "支" -> TransactionType.EXPENSE
            text == "收" -> TransactionType.INCOME
            else -> TransactionType.EXPENSE
        }
    }

    private fun isFailedStatus(status: String): Boolean {
        if (status.isBlank()) return false
        return FAILED_STATUS_TOKENS.any { status.contains(it) }
    }

    /** 支付方式 -> 通道。`零钱` / `余额宝` / `花呗` / `招商银行储蓄卡(8848)` 都能认出来。 */
    private fun detectChannel(method: String, format: BillFormat): PaymentChannel {
        val text = method.trim()
        if (text.isNotEmpty()) {
            channelFromLabel(text)?.let { return it }
            if (text.contains("微信") || text.contains("零钱")) return PaymentChannel.WECHAT
            if (text.contains("支付宝") ||
                text.contains("余额宝") ||
                text.contains("花呗") ||
                text.contains("借呗") ||
                text.contains("余额")
            ) {
                return PaymentChannel.ALIPAY
            }
            if (text.contains("云闪付")) return PaymentChannel.UNIONPAY
            if (text.contains("银行") ||
                text.contains("储蓄卡") ||
                text.contains("信用卡")
            ) {
                return PaymentChannel.BANK_CARD
            }
        }
        return when (format) {
            BillFormat.WECHAT -> PaymentChannel.WECHAT
            BillFormat.ALIPAY -> PaymentChannel.ALIPAY
            BillFormat.FLOW_LEDGER, BillFormat.UNKNOWN -> PaymentChannel.MANUAL
        }
    }

    private fun channelFromLabel(label: String): PaymentChannel? {
        val text = label.trim()
        if (text.isEmpty()) return null
        return PaymentChannel.entries.firstOrNull {
            it.displayName == text || it.name.equals(text, ignoreCase = true)
        }
    }

    /** `招商银行储蓄卡(8848)` -> `8848`；没有尾号返回 `null`。 */
    private fun extractCardLast4(text: String): String? {
        if (text.isBlank()) return null
        return CARD_LAST4_PATTERN.find(text)?.groupValues?.getOrNull(1)
    }

    /** `交易对方` + `商品`：商品是占位符（`/`、`无`）时只留对方。 */
    private fun combineMerchant(seller: String, product: String): String {
        val left = seller.trim()
        val right = product.trim()
        return when {
            !left.isMeaningful() -> if (right.isMeaningful()) right else ""
            !right.isMeaningful() -> left
            left == right -> left
            left.contains(right) -> left
            else -> left + MERCHANT_JOINER + right
        }
    }

    private fun String.isMeaningful(): Boolean {
        if (isBlank()) return false
        val text = trim()
        return text != "/" && text != "-" && text != "无" && !text.equals("null", ignoreCase = true)
    }

    /** 分类器可能返回合成分类（id = -1），这里一定落成真实分类 id。 */
    private fun resolveCategory(
        classification: ClassificationResult,
        categories: List<Category>,
        type: TransactionType
    ): Category? {
        categories.firstOrNull { it.id == classification.categoryId }?.let { return it }
        categories.firstOrNull { it.name == classification.categoryName }?.let { return it }
        val preferredName = when (type) {
            TransactionType.EXPENSE -> CategoryClassifier.NAME_OTHER_EXPENSE
            TransactionType.INCOME -> CategoryClassifier.NAME_OTHER_INCOME
            TransactionType.TRANSFER -> CategoryClassifier.NAME_TRANSFER
        }
        categories.firstOrNull { it.name == preferredName }?.let { return it }
        return categories.firstOrNull { it.type == type } ?: categories.firstOrNull()
    }

    // ------------------------------------------------------------------ 内部结构

    /** 表头所在行 + 判定出的格式。 */
    private data class HeaderInfo(val format: BillFormat, val index: Int, val columns: List<String>)

    /** 一行账单的中间形态。 */
    private data class CsvRow(
        val timestamp: Long,
        val type: TransactionType,
        val merchant: String,
        val note: String,
        val amountCents: Long,
        val accountName: String,
        val channel: PaymentChannel,
        val cardLast4: String?,
        val rawLine: String
    ) {
        /** 交给分类器与去重引擎的标准账单对象。 */
        fun toParsedBill(): ParsedBill = ParsedBill(
            amountCents = amountCents,
            type = type,
            channel = channel,
            merchant = merchant,
            accountName = accountName,
            cardLast4 = cardLast4,
            balanceCents = null,
            rawText = rawLine,
            source = CaptureSource.CSV_IMPORT,
            timestamp = timestamp,
            confidence = 1.0f,
            note = note
        )
    }

    /**
     * 列名 -> 列下标。先精确匹配再包含匹配，所以 `金额(元)` 不会被 `金额` 抢走，
     * 也不怕导出工具给表头加空格或换别名。
     */
    private class ColumnLayout(columns: List<String>) {

        val tradeTime = lookup(columns, "交易时间")
        val counterparty = lookup(columns, "交易对方", "商户/对方", "商户", "对方")
        val product = lookup(columns, "商品", "商品说明", "商品名称")
        val direction = lookup(columns, "收/支")

        /** 微信 `交易类型` / 支付宝 `交易分类`：把「转账」这类行从支出里摘出来。 */
        val tradeType = lookup(columns, "交易类型", "交易分类")
        val amount = lookup(columns, "金额(元)", "金额（元）", "金额")
        val payMethod = lookup(columns, "支付方式", "收/付款方式", "付款方式")
        val status = lookup(columns, "当前状态", "交易状态", "状态")
        val date = lookup(columns, "日期")
        val timeOfDay = lookup(columns, "时间")
        val type = lookup(columns, "类型")
        val channelLabel = lookup(columns, "支付渠道")
        val account = lookup(columns, "账户")
        val cardLast4 = lookup(columns, "卡号后四位")
        val note = lookup(columns, "备注")
        val epochMillis = lookup(columns, "时间戳", "timestamp")

        private companion object {
            fun lookup(columns: List<String>, vararg names: String): Int {
                for (name in names) {
                    val exact = columns.indexOfFirst { it == name }
                    if (exact >= 0) return exact
                }
                for (name in names) {
                    val partial = columns.indexOfFirst { it.contains(name) }
                    if (partial >= 0) return partial
                }
                return -1
            }
        }
    }

    companion object {

        private const val SEPARATOR = ","

        /** 少于 3 个非空单元格的行是导出说明 / 分隔线 / 页脚，不是账单。 */
        private const val MIN_MEANINGFUL_CELLS = 3

        private const val MERCHANT_JOINER = "·"

        private const val DEFAULT_MERCHANT = "账单导入"

        private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B

        private const val DEFAULT_CATEGORY_ICON = "category"

        /** 秒级时间戳的上界（约 5138 年），超过它说明单位是毫秒。 */
        private const val EPOCH_SECONDS_THRESHOLD = 100_000_000_000L

        private val CARD_LAST4_PATTERN = Regex("(\\d{4})\\)?\\s*$")

        /** 微信 `交易类型` 里表示「钱只是换了个口袋」的取值。 */
        private val TRANSFER_TRADE_TYPES = listOf(
            "转账",
            "提现",
            "充值",
            "还款",
            "零钱通",
            "资金划转"
        )

        /** 这些状态说明「钱没真的出去」，对应的支出行跳过。 */
        private val FAILED_STATUS_TOKENS = listOf(
            "已全额退款",
            "全额退款",
            "退款成功",
            "已退款",
            "交易关闭",
            "已关闭",
            "支付失败",
            "已取消",
            "已撤销",
            "对方已退还"
        )

        /** 用 `uuuu`（proleptic year）而不是 `yyyy`，纯日期解析更稳。 */
        private val DATE_TIME_FORMATTERS: List<DateTimeFormatter> = listOf(
            "uuuu-MM-dd HH:mm:ss",
            "uuuu/MM/dd HH:mm:ss",
            "uuuu-MM-dd HH:mm",
            "uuuu/MM/dd HH:mm",
            "uuuu-MM-dd'T'HH:mm:ss",
            "uuuu-MM-dd'T'HH:mm"
        ).map { DateTimeFormatter.ofPattern(it) }

        private val DATE_FORMATTERS: List<DateTimeFormatter> = listOf(
            "uuuu-MM-dd",
            "uuuu/MM/dd",
            "uuuuMMdd"
        ).map { DateTimeFormatter.ofPattern(it) }
    }
}

/**
 * 极简 RFC-4180 记录解析器。
 *
 * 三条规则缺一不可（微信 / 支付宝的商品名里都真的出现过逗号）：
 *  - 字段内出现 `,` 时整段被 `"` 包住
 *  - 字段内的 `"` 写成 `""`
 *  - 引号内的换行属于字段内容，不是记录结束
 *
 * 空行会被忽略；`\r\n` / `\n` / `\r` 都当行结束；开头的 UTF-8 BOM 会被去掉。
 */
internal fun parseCsvRecords(text: String): List<List<String>> {
    val clean = text.removePrefix("\uFEFF")
    val records = mutableListOf<List<String>>()
    var record = mutableListOf<String>()
    var field = StringBuilder()
    var inQuotes = false
    var index = 0

    while (index < clean.length) {
        val ch = clean[index]
        when {
            inQuotes -> {
                if (ch == '"') {
                    if (index + 1 < clean.length && clean[index + 1] == '"') {
                        field.append('"')
                        index++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            }

            ch == '"' -> inQuotes = true

            ch == ',' -> {
                record.add(field.toString())
                field = StringBuilder()
            }

            ch == '\r' -> {
                if (index + 1 < clean.length && clean[index + 1] == '\n') index++
                record.add(field.toString())
                field = StringBuilder()
                records.add(record)
                record = mutableListOf()
            }

            ch == '\n' -> {
                record.add(field.toString())
                field = StringBuilder()
                records.add(record)
                record = mutableListOf()
            }

            else -> field.append(ch)
        }
        index++
    }

    if (field.isNotEmpty() || record.isNotEmpty()) {
        record.add(field.toString())
        records.add(record)
    }

    return records
}
