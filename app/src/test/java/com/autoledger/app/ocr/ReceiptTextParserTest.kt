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
 * 所有 OCR 文本都是按真机截图的换行顺序手写的**合成 fixture**：
 * 商户名一律是虚构的（`示例食堂`、`测试小吃店`、`快购商城`），
 * 银行卡号、卡尾号、订单号也都是编的占位值，不含任何真实个人数据。
 *
 * 覆盖的版面：
 *  - 微信 / 支付宝单张详情页
 *  - 银行卡 / 云闪付详情页
 *  - 电商小票
 *  - 微信 / 支付宝账单列表长截图
 *  - **支付宝「支付助手」多卡片堆叠**（一屏 3 张卡 + 每卡一堆噪声金额）
 *  - **提现到银行卡**（带 `服务费`）
 *  - **钱包互转**（零钱通 / 余额宝）
 *  - 三种「不是账单」的噪声文本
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
            示例咖啡馆(测试店)
            当前状态
            支付成功
            账单分类
            餐饮美食
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(3580L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("示例咖啡馆(测试店)", bill.merchant)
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
            示例便利店
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(1200L, bill.amountCents)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("微信零钱", bill.accountName)
        assertEquals("示例便利店", bill.merchant)
        assertEquals(TransactionType.EXPENSE, bill.type)
    }

    @Test
    fun `wechat refund screenshot becomes income`() {
        val ocr = """
            退款成功
            微信支付
            +35.80
            收款方
            示例咖啡馆(测试店)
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
            示例生鲜(测试店)
            付款方式
            花呗
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(6800L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("示例生鲜(测试店)", bill.merchant)
        assertEquals("花呗", bill.accountName)
    }

    @Test
    fun `alipay screenshot without huabei falls back to yuebao account`() {
        val ocr = """
            支付宝
            付款成功
            ¥ 25.50
            收款方
            示例地铁出行
            付款方式
            余额宝
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(2550L, bill.amountCents)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("余额宝", bill.accountName)
        assertEquals("示例地铁出行", bill.merchant)
    }

    // ------------------------------------------------------------------ 银行 / 云闪付

    @Test
    fun `bank receipt extracts labeled amount card tail and balance`() {
        val ocr = """
            中国工商银行
            交易成功
            交易金额：CNY 1,280.00
            商户名称：示例某某科技有限公司
            卡号：6222 **** **** 8848
            余额：8,123.45
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(128000L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.BANK_CARD, bill.channel)
        assertEquals("示例某某科技有限公司", bill.merchant)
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
            收款方：示例便利店
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(9800L, bill.amountCents)
        assertEquals(PaymentChannel.UNIONPAY, bill.channel)
        assertEquals("示例便利店", bill.merchant)
        assertEquals("云闪付", bill.accountName)
        assertEquals(TransactionType.EXPENSE, bill.type)
    }

    // ------------------------------------------------------------------ 电商

    @Test
    fun `ecommerce receipt uses actual paid total`() {
        val ocr = """
            示例外卖
            订单已完成
            实付款 ¥32.00
            商品总额 ¥35.00
            配送费 ¥3.00
        """.trimIndent()

        val bill = parseReceipt(ocr)

        assertEquals(3200L, bill.amountCents)
        assertEquals(PaymentChannel.OTHER_APP, bill.channel)
        assertEquals("示例外卖", bill.merchant)
        // 虚构的电商名不在品牌表里，账户名落到「第三方支付」
        assertEquals("第三方支付", bill.accountName)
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
            示例书店
            支付时间
            2026-11-20 09:15:30
        """.trimIndent()

        val bill = requireNotNull(parser.parse(ocr, winterNow))

        assertEquals(5800L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("示例书店", bill.merchant)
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
            示例便利店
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
            示例咖啡馆(测试店)
            -19.90
            13:20
            示例便利店(测试路店)
            -12.00
            09:05
            昨天
            示例外卖
            -32.50
            19:40
            12月3日
            示例书店
            -88.00
            10:15
        """.trimIndent()

        val bills = parser.parseAll(ocr, winterNow)

        assertEquals(4, bills.size)
        assertEquals(listOf(1990L, 1200L, 3250L, 8800L), bills.map { it.amountCents })
        assertEquals(
            listOf("示例咖啡馆(测试店)", "示例便利店(测试路店)", "示例外卖", "示例书店"),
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
            示例生鲜
            -68.00
            18:05
            12月4日 18:30 示例出行 -25.50
            示例商城退款 +88.00
        """.trimIndent()

        val bills = parser.parseAll(ocr, winterNow)

        assertEquals(3, bills.size)
        assertEquals(listOf(6800L, 2550L, 8800L), bills.map { it.amountCents })
        assertEquals(
            listOf(TransactionType.EXPENSE, TransactionType.EXPENSE, TransactionType.INCOME),
            bills.map { it.type }
        )
        assertEquals(listOf("示例生鲜", "示例出行", "示例商城退款"), bills.map { it.merchant })
        assertTrue(bills.all { it.channel == PaymentChannel.ALIPAY })

        // 上一笔靠分组头 `12月2日` + 行内 `18:05`
        assertEquals(millisOf(2026, 12, 2, 18, 5), bills[0].timestamp)
        // 这一笔行内自带完整日期时间
        assertEquals(millisOf(2026, 12, 4, 18, 30), bills[1].timestamp)

        // 月支出汇总不能变成账单
        assertTrue(bills.none { it.amountCents == 25_680L })
    }

    // ------------------------------------------------------------------ 卡片流：支付助手堆叠

    /**
     * 三张堆叠的支付宝「支付助手」卡片。
     *
     * 关键噪声：`抵扣金额 … 0.36`、`下一笔到店支付可减0.36元`、`明天到店支付可减0.36元`、
     * `领2积分`、`领2倍积分`。这些数字一个都不能变成账单金额，也不能顶掉真金额。
     */
    private val threeCardAlipayFeed = """
        示例食堂
        12月2日 18:32
        付款成功
        ¥ 3.14
        查看详情 >
        付款方式 账户余额
        抵扣金额 到店支付立减券 0.36
        服务推荐 下一笔到店支付可减0.36元 去查看
        支付奖励 领2积分，兑加厚加大垃圾袋 >
        测试小吃店
        12月1日 17:19
        付款成功
        ¥ 14.84
        查看详情 >
        付款方式 账户余额
        抵扣金额 到店支付立减券 0.36
        服务推荐 明天到店支付可减0.36元 去查看
        支付奖励 碰一下支付，领2倍积分 >
        快购商城
        12月1日 12:01
        付款成功
        ¥ 28.40
        查看详情 >
        付款方式 账户余额
    """.trimIndent()

    @Test
    fun `three stacked alipay pay assistant cards each yield exactly one bill`() {
        val bills = parser.parseAll(threeCardAlipayFeed, winterNow)

        assertEquals(3, bills.size)

        // 金额必须逐卡精确，且绝不是 0.36 / 36 分这种噪声
        assertEquals(listOf(314L, 1484L, 2840L), bills.map { it.amountCents })
        assertTrue(
            "噪声金额混进了结果：${bills.map { it.amountCents }}",
            bills.none { it.amountCents == 36L }
        )

        // 商户名来自每张卡自己的卡头
        assertEquals(listOf("示例食堂", "测试小吃店", "快购商城"), bills.map { it.merchant })

        // 日期时间来自每张卡自己的表头
        assertEquals(millisOf(2026, 12, 2, 18, 32), bills[0].timestamp)
        assertEquals(millisOf(2026, 12, 1, 17, 19), bills[1].timestamp)
        assertEquals(millisOf(2026, 12, 1, 12, 1), bills[2].timestamp)

        // `账户余额` + `抵扣金额` + `到店支付` + `碰一下` = 支付宝
        assertTrue(bills.all { it.channel == PaymentChannel.ALIPAY })
        assertTrue(bills.all { it.type == TransactionType.EXPENSE })
        assertTrue(bills.all { it.source == CaptureSource.OCR })
    }

    @Test
    fun `single alipay card with discount noise keeps the real amount`() {
        val ocr = """
            示例食堂
            12月2日 18:32
            付款成功
            ¥ 3.14
            查看详情 >
            付款方式 账户余额
            抵扣金额 到店支付立减券 0.36
            服务推荐 下一笔到店支付可减0.36元 去查看
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        // 314 分，不是立减券的 36 分
        assertEquals(314L, bill.amountCents)
        assertEquals("示例食堂", bill.merchant)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals(millisOf(2026, 12, 2, 18, 32), bill.timestamp)
        assertEquals(1, parser.parseAll(ocr, winterNow).size)
    }

    // ------------------------------------------------------------------ 提现到银行卡

    @Test
    fun `wechat withdrawal to bank card is a transfer and ignores the service fee`() {
        val ocr = """
            微信支付
            零钱提现
            提现成功
            ¥500.00
            提现到银行卡
            招商银行(8848)
            服务费 ¥0.50
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        // 主金额是 500.00，不是服务费的 0.50
        assertEquals(50000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("8848", bill.cardLast4)
        assertEquals("微信提现到招商银行(8848)", bill.merchant)
        assertEquals("微信零钱", bill.accountName)
    }

    @Test
    fun `alipay withdrawal to bank card is a transfer`() {
        val ocr = """
            支付宝
            余额提现
            提现成功
            ¥ 1,280.00
            提现到工商银行(1234)
            服务费 ¥1.00
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(128000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("1234", bill.cardLast4)
        assertEquals("支付宝提现到工商银行(1234)", bill.merchant)
    }

    // ------------------------------------------------------------------ 钱包互转

    @Test
    fun `wechat zero wallet transfer into lingqiantong is a transfer`() {
        val ocr = """
            微信支付
            转入成功
            ¥ 200.00
            零钱转入零钱通
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(20000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("零钱转入零钱通", bill.merchant)
        assertEquals("微信零钱通", bill.accountName)
    }

    @Test
    fun `wechat lingqiantong transfer out to zero wallet is a transfer`() {
        val ocr = """
            微信支付
            零钱通
            转出成功
            ¥ 200.00
            零钱通转出到零钱
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(20000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("零钱通转出到零钱", bill.merchant)
        assertEquals("微信零钱通", bill.accountName)
    }

    @Test
    fun `alipay balance transfer into yuebao is a transfer`() {
        val ocr = """
            支付宝
            转入成功
            ¥ 500.00
            余额转入余额宝
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(50000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("余额转入余额宝", bill.merchant)
        assertEquals("余额宝", bill.accountName)
    }

    @Test
    fun `alipay yuebao transfer out to balance is a transfer`() {
        val ocr = """
            支付宝
            余额宝
            转出成功
            ¥ 500.00
            余额宝转出到余额
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(50000L, bill.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("余额宝转出到余额", bill.merchant)
    }

    @Test
    fun `yuebao yield arrival stays income instead of transfer`() {
        val ocr = """
            支付宝
            余额宝
            收益到账
            ¥ 2.35
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(235L, bill.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
    }

    @Test
    fun `ocr misread currency symbols and middle-dot decimals are normalized`() {
        val ocr = """
            微信支付
            支付成功
            Y 35.80
            收款方 示例茶饮店
            支付时间 2026-12-05 14:20:00
        """.trimIndent()

        val bill = parseReceipt(ocr, winterNow)

        assertEquals(3580L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("示例茶饮店", bill.merchant)
    }

    @Test
    fun `ocr middle-dot decimal and multi-column bill list parse cleanly`() {
        val ocr = """
            支付宝
            账单明细
            12月5日
            示例便利店 -¥12·80
            18:10
            示例书屋 -羊45.00
            19:30
        """.trimIndent()

        val bills = parser.parseAll(ocr, winterNow)

        assertEquals(2, bills.size)
        assertEquals(listOf(1280L, 4500L), bills.map { it.amountCents })
        assertEquals(listOf("示例便利店", "示例书屋"), bills.map { it.merchant })
    }

    // ------------------------------------------------------------------ helpers

    private fun parseReceipt(ocr: String, nowMillis: Long = fixedNow): ParsedBill {
        val bill = parser.parse(ocr, nowMillis)
        assertNotNull("应识别为账单：\n$ocr", bill)
        return requireNotNull(bill)
    }
}
