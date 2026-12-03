package com.autoledger.app.stats

import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renders the ledger as a spreadsheet-friendly CSV.
 *
 * The output targets Excel / WPS / Numbers opened by a plain "share text" intent, so three details
 * matter:
 *  - a leading UTF-8 BOM, without which Excel on Windows reads the Chinese headers as mojibake
 *  - `\r\n` line endings, the only separator old Excel versions agree on
 *  - RFC 4180 quoting for any field containing a comma, quote or newline
 *
 * Amounts are formatted from integer cents (never `Double` arithmetic), so `1234` always becomes
 * `12.34` and nothing drifts by a fen.
 */
class CsvExporter {

    /**
     * Full CSV document (BOM + header + one line per transaction).
     *
     * Rows are exported in the order given — the caller passes the newest-first list straight from the
     * repository, so the file matches what the user sees on screen.
     */
    fun exportToCsv(transactions: List<Transaction>): String {
        val builder = StringBuilder()
        builder.append(UTF8_BOM)
        builder.append(HEADER.joinToString(SEPARATOR) { escape(it) }).append(LINE_BREAK)

        // Created per call: SimpleDateFormat is not thread-safe, and an export is a rare action.
        val dateFormat = SimpleDateFormat(DATE_PATTERN, Locale.US)
        val timeFormat = SimpleDateFormat(TIME_PATTERN, Locale.US)

        transactions.forEach { transaction ->
            val row = listOf(
                dateFormat.format(Date(transaction.timestamp)),
                timeFormat.format(Date(transaction.timestamp)),
                typeLabel(transaction.type),
                formatYuan(transaction.amountCents),
                transaction.categoryName.ifBlank { UNCATEGORIZED_NAME },
                transaction.merchant,
                transaction.channel.displayName,
                transaction.source.displayName,
                transaction.accountName,
                transaction.cardLast4.orEmpty(),
                transaction.note,
                if (transaction.isConfirmed) CONFIRMED_YES else CONFIRMED_NO
            )
            builder.append(row.joinToString(SEPARATOR) { escape(it) }).append(LINE_BREAK)
        }

        return builder.toString()
    }

    // ---------------------------------------------------------------------------------------
    // Field formatting
    // ---------------------------------------------------------------------------------------

    /** Exact cents -> yuan string; avoids `Double` rounding for amounts like `1234` -> `12.34`. */
    private fun formatYuan(cents: Long): String {
        val negative = cents < 0L
        val absolute = if (negative) -cents else cents
        val yuan = absolute / 100L
        val fen = absolute % 100L
        val sign = if (negative) "-" else ""
        return sign + yuan.toString() + "." + fen.toString().padStart(2, '0')
    }

    private fun typeLabel(type: TransactionType): String = when (type) {
        TransactionType.EXPENSE -> "支出"
        TransactionType.INCOME -> "收入"
        TransactionType.TRANSFER -> "转账"
    }

    /**
     * RFC 4180 escaping: wrap the field in quotes when it holds a separator, a quote or a line break,
     * and double every embedded quote.
     */
    private fun escape(value: String): String {
        val needsQuotes = value.indexOf(SEPARATOR_CHAR) >= 0 ||
            value.contains(QUOTE) ||
            value.contains('\n') ||
            value.contains('\r')

        if (!needsQuotes) return value
        return QUOTE + value.replace(QUOTE.toString(), DOUBLE_QUOTE) + QUOTE
    }

    private companion object {
        /** Byte order mark; keeps Excel from decoding the file as GBK. */
        const val UTF8_BOM = "\uFEFF"

        const val SEPARATOR = ","
        const val SEPARATOR_CHAR = ','
        const val LINE_BREAK = "\r\n"

        const val QUOTE = "\""
        const val DOUBLE_QUOTE = "\"\""

        const val DATE_PATTERN = "yyyy-MM-dd"
        const val TIME_PATTERN = "HH:mm:ss"

        const val UNCATEGORIZED_NAME = "未分类"
        const val CONFIRMED_YES = "是"
        const val CONFIRMED_NO = "否"

        val HEADER: List<String> = listOf(
            "日期",
            "时间",
            "类型",
            "金额(元)",
            "分类",
            "商户/对方",
            "支付渠道",
            "捕获来源",
            "账户",
            "卡号后四位",
            "备注",
            "是否已确认"
        )
    }
}
