package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.RawPaymentEvent

/**
 * 一次解析尝试的结果。
 *
 * 二者互斥地表达「为什么入库 / 为什么没入库」：
 *  - [bill] 非空 -> 解析成功，可以去分类与去重
 *  - [filteredReason] 非空 -> 被噪声过滤器拦下或没有解析器命中
 */
data class ParseAttempt(
    val bill: ParsedBill? = null,
    val filteredReason: String? = null
)

/**
 * 解析编排器：`NoiseFilter -> 有序 List<BillParser>`。
 *
 * 顺序是有意义的：微信、支付宝的文案里可能出现「银行」「卡」等字眼，银行短信里也可能出现
 * 「支付宝」转账，所以按「专用 -> 通用」排列，先到先得。任一解析器内部抛异常都会被吞掉并
 * 继续尝试下一个，保证通知监听线程不会因为一条脏数据挂掉。
 *
 * 命中解析器之后还有一步「时间纠偏」：微信/支付宝/银行文案里经常自带真实的交易时间
 * （`您尾号8848卡12月04日18:22消费35.80元`），而 [RawPaymentEvent.timestamp] 只是**收到通知**
 * 的时刻，延迟推送、锁屏积压、手动补录都会让它偏出去。所以命中后统一用
 * [OrderDateParser.extractTimestamp] 从 `title + content` 里再抠一次；抠到就覆盖时间戳，
 * 抠不到（文案里没有日期）就保持原样。
 *
 * 无状态、线程安全。
 */
class BillParserEngine(parsers: List<BillParser>) {

    /** 使用默认解析器链（微信 -> 支付宝 -> 银行 -> 通用第三方支付）。 */
    constructor() : this(defaultParsers())

    /** 解析器链，顺序即优先级。 */
    val parsers: List<BillParser> = parsers.toList()

    /**
     * 跑完整条解析链。
     *
     * @return [ParseAttempt]；被过滤时 `bill == null` 且 [ParseAttempt.filteredReason] 有值
     */
    fun parse(event: RawPaymentEvent): ParseAttempt {
        NoiseFilter.checkNoise(event)?.let { reason ->
            return ParseAttempt(filteredReason = reason)
        }

        for (parser in parsers) {
            val bill = try {
                if (parser.canHandle(event)) parser.parse(event) else null
            } catch (e: Exception) {
                null
            }
            if (bill != null && bill.amountCents > 0L) {
                return ParseAttempt(bill = withOrderTimestamp(bill, event))
            }
        }
        return ParseAttempt(filteredReason = REASON_NO_MATCH)
    }

    /**
     * 用文案里的真实交易时间覆盖「收到通知的时间」。
     *
     * 文案里没有可信日期时原样返回，绝不让一次失败的日期解析影响已经成功的账单解析。
     */
    private fun withOrderTimestamp(bill: ParsedBill, event: RawPaymentEvent): ParsedBill {
        val extracted = try {
            OrderDateParser.extractTimestamp(event.title + "\n" + event.content, event.timestamp)
        } catch (e: Exception) {
            null
        }
        return if (extracted == null) bill else bill.copy(timestamp = extracted)
    }

    companion object {

        const val REASON_NO_MATCH: String = "未能识别到有效的交易信息"

        /** 默认解析器链：微信 -> 支付宝 -> 银行 -> 通用第三方支付。 */
        fun defaultParsers(): List<BillParser> = listOf(
            WeChatBillParser(),
            AlipayBillParser(),
            BankBillParser(),
            GenericPaymentParser()
        )
    }
}
