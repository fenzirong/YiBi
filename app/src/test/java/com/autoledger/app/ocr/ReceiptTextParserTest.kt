package com.autoledger.app.ocr

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 截图账单解析的版面回归用例。
 *
 * 所有 OCR 文本都是按真机截图的换行顺序手写的合成 fixture（不含真实订单号/卡号），
 * 覆盖微信、支付宝、银行卡/云闪付三类主版面 + 电商小票 + 三种「不是账单」的噪声文本。
 */
class ReceiptTextParserTest {

    private val parser = ReceiptTextParser()

    /** 固定时间戳，避免断言依赖当前时间。1700000000000 == 2023-11-15T06:13:20 北京。 */
    private val fixedNow = 1_700_000_000_000L

    /** 时区必须先于依赖它的属性初始化，否则读取时还是未赋值状态。 */
    private val zone: ZoneId = ZoneId.systemDefault()

    /** 订单时间用例的基准：2026-12-06 15:50:51。 */
    private val winterNow: Long = millisOf(2026, 12, 6, 15, 50, 51)

    private fun millisOf(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0
    ): Long = LocalDateTime.of(year, month, day, hour, minute, second)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    // ------------------------------------------------------------------ 微信

    @Test
    fun `wechat pay screenshot extracts amount merchant and channel`() {
        val ocr = """
            支付成功
            微信支付
            -35.80
            收款方
            瑞幸咖啡(国贸店)
            当前状态
            支付成功
            账单分类
            餐饮美食
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(3580L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("瑞幸咖啡(国贸店)", bill.merchant)
        assertEquals("微信支付", bill.accountName)
        assertEquals(CaptureSource.OCR, bill.source)
        assertEquals(fixedNow, bill.timestamp)
        assertNull(bill.cardLast4)
        assertTrue("识别置信度应偏高", bill.confidence >= 0.8f)
    }

    @Test
    fun `wechat pay screenshot with wallet balance uses wallet as account`() {
        val ocr = """
            微信支付
            支付成功
            -12.00
            零钱
            收款方
            便利蜂
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(1200L, bill.amountCents)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("微信零钱", bill.accountName)
        assertEquals("便利蜂", bill.merchant)
        assertEquals(TransactionType.EXPENSE, bill.type)
    }

    @Test
    fun `wechat refund screenshot becomes income`() {
        val ocr = """
            退款成功
            微信支付
            +35.80
            收款方
            瑞幸咖啡(国贸店)
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(3580L, bill.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
    }

    // ------------------------------------------------------------------ 支付宝

    @Test
    fun `alipay screenshot uses huabei as account name`() {
        val ocr = """
            付款成功
            支付宝
            -68.00
            收款方
            盒马鲜生(望京店)
            付款方式
            花呗
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(6800L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("盒马鲜生(望京店)", bill.merchant)
        assertEquals("花呗", bill.accountName)
    }

    @Test
    fun `alipay screenshot without huabei falls back to yu_e_bao account`() {
        val ocr = """
            支付宝
            付款成功
            ¥ 25.50
            收款方
            地铁出行
            付款方式
            余额宝
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(2550L, bill.amountCents)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("余额宝", bill.accountName)
        assertEquals("地铁出行", bill.merchant)
    }

    // ------------------------------------------------------------------ 银行 / 云闪付

    @Test
    fun `bank receipt extracts labeled amount card tail and balance`() {
        val ocr = """
            中国工商银行
            交易成功
            交易金额：CNY 1,280.00
            商户名称：北京某某科技有限公司
            卡号：6222 **** **** 8848
            余额：8,123.45
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(128000L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.BANK_CARD, bill.channel)
        assertEquals("北京某某科技有限公司", bill.merchant)
        assertEquals("8848", bill.cardLast4)
        assertEquals(812345L, bill.balanceCents ?: -1L)
        assertTrue(
            "账户名应带银行名，实际：" + bill.accountName,
            bill.accountName.contains("工商银行")
        )
    }

    @Test
    fun `unionpay receipt prefers actual paid amount over goods total`() {
        val ocr = """
            云闪付
            付款成功
            商品总额 ¥120.00
            实付款 ¥98.00
            收款方：罗森便利店
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(9800L, bill.amountCents)
        assertEquals(PaymentChannel.UNIONPAY, bill.channel)
        assertEquals("罗森便利店", bill.merchant)
        assertEquals("云闪付", bill.accountName)
        assertEquals(TransactionType.EXPENSE, bill.type)
    }

    // ------------------------------------------------------------------ 电商

    @Test
    fun `ecommerce receipt uses actual paid total`() {
        val ocr = """
            美团外卖
            订单已完成
            实付款 ¥32.00
            商品总额 ¥35.00
            配送费 ¥3.00
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(3200L, bill.amountCents)
        assertEquals(PaymentChannel.OTHER_APP, bill.channel)
        assertEquals("美团外卖", bill.merchant)
        assertEquals("美团外卖", bill.accountName)
    }

    // ------------------------------------------------------------------ 反例

    @Test
    fun `non receipt text returns null`() {
        val ocr = """
            今天天气不错
            下午三点开会
            记得买牛奶
        """.trimIndent()

        assertNull(parser.parse(ocr, fixedNow))
    }

    @Test
    fun `english paragraph without payment context returns null`() {
        assertNull(parser.parse("The quick brown fox jumps over 38.5", fixedNow))
    }

    @Test
    fun `blank text returns null`() {
        assertNull(parser.parse("   \n\n  ", fixedNow))
    }

    // ------------------------------------------------------------------ 订单真实时间

    @Test
    fun `single receipt with explicit order date uses the real timestamp`() {
        val ocr = """
            支付成功
            微信支付
            -58.00
            收款方
            西西弗书店
            支付时间
            2026-11-20 09:15:30
        """.trimIndent()

        val bill = requireNotNull(parser.parse(ocr, winterNow))

        assertEquals(5800L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("西西弗书店", bill.merchant)
        // 详情页上的支付时间应覆盖调用方传入的时间
        assertEquals(millisOf(2026, 11, 20, 9, 15, 30), bill.timestamp)
    }

    @Test
    fun `single receipt without order date keeps the supplied timestamp`() {
        val ocr = """
            支付成功
            微信支付
            -12.00
            收款方
            便利蜂
        """.trimIndent()

        val bill = requireNotNull(parser.parse(ocr, winterNow))

        assertEquals(winterNow, bill.timestamp)
        assertEquals(1, parser.parseAll(ocr, winterNow).size)
    }

    // ------------------------------------------------------------------ 多笔长截图

    @Test
    fun `wechat bill list long screenshot parses every row and skips the monthly summary`() {
        val ocr = """
            微信支付
            账单
            2026年11月
            支出 ¥1,234.50 收入 ¥5,000.00
            今天
            瑞幸咖啡(国贸店)
            -19.90
            13:20
            便利蜂(建国路店)
            -12.00
            09:05
            昨天
            美团外卖
            -32.50
            19:40
            12月3日
            西西弗书店
            -88.00
            10:15
        """.trimIndent()

        val bills = parser.parseAll(ocr, winterNow)

        assertEquals(4, bills.size)
        assertEquals(listOf(1990L, 1200L, 3250L, 8800L), bills.map { it.amountCents })
        assertEquals(
            listOf("瑞幸咖啡(国贸店)", "便利蜂(建国路店)", "美团外卖", "西西弗书店"),
            bills.map { it.merchant }
        )
        assertTrue(bills.all { it.type == TransactionType.EXPENSE })
        assertTrue(bills.all { it.channel == PaymentChannel.WECHAT })
        assertTrue(bills.all { it.source == CaptureSource.OCR })

        // 分组头 `今天` + 行内 `13:20`
        assertEquals(millisOf(2026, 12, 6, 13, 20), bills[0].timestamp)
        assertEquals(millisOf(2026, 12, 6, 9, 5), bills[1].timestamp)
        // 分组头 `昨天`
        assertEquals(millisOf(2026, 12, 5, 19, 40), bills[2].timestamp)
        // 分组头 `12月3日`
        assertEquals(millisOf(2026, 12, 3, 10, 15), bills[3].timestamp)

        // 月合计与月收入绝不能被当成一笔账单
        assertTrue(
            "汇总行被误解析成账单：${bills.map { it.amountCents }}",
            bills.none { it.amountCents == 123_450L || it.amountCents == 500_000L }
        )
    }

    @Test
    fun `alipay bill list long screenshot parses expenses and a refund`() {
        val ocr = """
            支付宝
            账单明细
            2026年11月
            本月支出 ¥256.80
            12月2日
            盒马鲜生
            -68.00
            18:05
            12月4日 18:30 滴滴出行 -25.50
            淘宝退款 +88.00
        """.trimIndent()

        val bills = parser.parseAll(ocr, winterNow)

        assertEquals(3, bills.size)
        assertEquals(listOf(6800L, 2550L, 8800L), bills.map { it.amountCents })
        assertEquals(
            listOf(TransactionType.EXPENSE, TransactionType.EXPENSE, TransactionType.INCOME),
            bills.map { it.type }
        )
        assertEquals(listOf("盒马鲜生", "滴滴出行", "淘宝退款"), bills.map { it.merchant })
        assertTrue(bills.all { it.channel == PaymentChannel.ALIPAY })

        // 上一笔靠分组头 `12月2日` + 行内 `18:05`
        assertEquals(millisOf(2026, 12, 2, 18, 5), bills[0].timestamp)
        // 这一笔行内自带完整日期时间
        assertEquals(millisOf(2026, 12, 4, 18, 30), bills[1].timestamp)

        // 月支出汇总不能变成账单
        assertTrue(bills.none { it.amountCents == 25_680L })
    }

    // ------------------------------------------------------------------ helpers

    private fun parseReceipt(ocr: String): ParsedBill {
        val bill = parser.parse(ocr, fixedNow)
        assertNotNull("应识别为账单：\n$ocr", bill)
        return requireNotNull(bill)
    }
}
