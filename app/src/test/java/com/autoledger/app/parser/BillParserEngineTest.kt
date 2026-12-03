package com.autoledger.app.parser

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 解析链 + 跨通道去重的单元测试。
 *
 * 覆盖：微信 / 支付宝 / 工行·招行·建行短信 / 云闪付 / 京东 / 噪声过滤 / 金额解析 / 去重合并。
 */
class BillParserEngineTest {

    private lateinit var engine: BillParserEngine
    private lateinit var dedup: DeduplicationEngine

    @Before
    fun setUp() {
        engine = BillParserEngine()
        dedup = DeduplicationEngine()
    }

    // ------------------------------------------------------------------ 构造器

    private fun notification(
        pkg: String?,
        title: String,
        content: String,
        timestamp: Long = BASE_TIME
    ): RawPaymentEvent = RawPaymentEvent(
        source = CaptureSource.NOTIFICATION,
        packageName = pkg,
        sender = null,
        title = title,
        content = content,
        timestamp = timestamp
    )

    private fun sms(
        sender: String,
        content: String,
        timestamp: Long = BASE_TIME
    ): RawPaymentEvent = RawPaymentEvent(
        source = CaptureSource.SMS,
        packageName = null,
        sender = sender,
        title = "银行短信",
        content = content,
        timestamp = timestamp
    )

    // ------------------------------------------------------------------ 微信

    @Test
    fun `wechat income notification is parsed`() {
        val event = notification("com.tencent.mm", "微信支付", "微信支付收款12.00元")
        val attempt = engine.parse(event)

        assertNull(attempt.filteredReason)
        val bill = attempt.bill
        assertNotNull(bill)
        assertEquals(1200L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("微信收款", bill.merchant)
    }

    @Test
    fun `wechat expense with payee field is parsed`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "微信支付：付款金额35.50元，收款方：瑞幸咖啡"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(3550L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("瑞幸咖啡", bill.merchant)
    }

    @Test
    fun `wechat aggregated notification prefix is stripped`() {
        val event = notification("com.tencent.mm", "微信支付", "[2条]微信支付: 向瑞幸咖啡付款¥28.00")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(2800L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals("瑞幸咖啡", bill.merchant)
    }

    @Test
    fun `wechat transfer to a person is treated as transfer`() {
        val event = notification("com.tencent.mm", "微信转账", "微信转账：向张三转账100.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(10000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("张三", bill.merchant)
    }

    @Test
    fun `wechat refund is income`() {
        val event = notification("com.tencent.mm", "微信支付", "微信支付退款到账35.80元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(3580L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
    }

    // ------------------------------------------------------------------ 支付宝

    @Test
    fun `alipay huabei payment is parsed with account name`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "你通过花呗向美团外卖付款32.50元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(3250L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("美团外卖", bill.merchant)
        assertEquals("花呗", bill.accountName)
    }

    @Test
    fun `alipay auto deduction parses merchant`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "自动扣款成功，扣款金额15.00元，商户：爱奇艺"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(1500L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals("爱奇艺", bill.merchant)
    }

    @Test
    fun `alipay qr code income`() {
        val event = notification("com.eg.android.AlipayGphone", "支付宝", "支付宝收钱码到账5.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(500L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
    }

    // ------------------------------------------------------------------ 银行短信

    @Test
    fun `icbc sms expense with balance is parsed`() {
        val event = sms(
            "95588",
            "【工商银行】您尾号1234卡12月2日15:30消费支出(消费)35.00元，余额8,123.45元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(3500L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(PaymentChannel.BANK_CARD, bill.channel)
        assertEquals("1234", bill.cardLast4)
        assertEquals(812345L, bill.balanceCents)
        assertTrue(bill.accountName.contains("工商银行"))
    }

    @Test
    fun `cmb sms income is parsed`() {
        val event = sms(
            "95555",
            "您尾号8848的招商银行储蓄卡于12月02日收入人民币8,500.00元，余额12,345.67元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(850000L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
        assertEquals("8848", bill.cardLast4)
        assertEquals(1234567L, bill.balanceCents)
        assertTrue(bill.accountName.contains("招商银行"))
    }

    @Test
    fun `ccb sms transfer out is expense`() {
        val event = sms(
            "95533",
            "【建设银行】您尾号6688的储蓄卡12月2日向张三转账支出2,000.00元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(200000L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals("6688", bill.cardLast4)
        assertTrue(bill.accountName.contains("建设银行"))
    }

    @Test
    fun `bank app notification with unknown sender is still parsed`() {
        val event = notification(
            "com.icbc",
            "工商银行",
            "您尾号4321的卡消费88.00元，余额1,000.00元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(8800L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals("4321", bill.cardLast4)
        assertEquals(100000L, bill.balanceCents)
    }

    // ------------------------------------------------------------------ 第三方

    @Test
    fun `unionpay notification is parsed`() {
        val event = notification(
            "com.unionpay",
            "云闪付",
            "云闪付支付成功，金额25.00元，商户：星巴克"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(2500L, bill!!.amountCents)
        assertEquals(PaymentChannel.UNIONPAY, bill.channel)
        assertEquals("星巴克", bill.merchant)
    }

    @Test
    fun `jd notification without merchant falls back to app name`() {
        val event = notification("com.jingdong.app.mall", "京东", "京东支付-白条支付成功¥99.00")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(9900L, bill!!.amountCents)
        assertEquals(PaymentChannel.OTHER_APP, bill.channel)
        assertEquals("京东购物", bill.merchant)
    }

    // ------------------------------------------------------------------ 噪声过滤

    @Test
    fun `verification code sms is filtered`() {
        val event = sms("95566", "【中国银行】您的验证码是345678，5分钟内有效，请勿泄露")
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
        assertTrue(attempt.filteredReason!!.contains("验证码"))
    }

    @Test
    fun `logistics notification is filtered`() {
        val event = notification(null, "菜鸟", "您的快件已到菜鸟驿站，取件码 3-2-1234")
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
        assertTrue(attempt.filteredReason!!.contains("物流"))
    }

    @Test
    fun `coupon ad is filtered even with payment keywords`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "【微信支付】周末消费满50元立减10元，快来领券"
        )
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
        assertTrue(attempt.filteredReason!!.contains("营销"))
    }

    @Test
    fun `insufficient balance warning is filtered`() {
        val event = notification("com.icbc", "工商银行", "您的信用卡可用余额不足，请尽快还款")
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
        assertTrue(attempt.filteredReason!!.contains("余额不足"))
    }

    @Test
    fun `unrelated message yields no match reason`() {
        val event = notification(null, "", "今天天气不错，出去走走")
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertEquals(BillParserEngine.REASON_NO_MATCH, attempt.filteredReason)
    }

    @Test
    fun `noise filter returns null for a real payment`() {
        val event = notification("com.tencent.mm", "微信支付", "微信支付收款12.00元")
        assertNull(NoiseFilter.checkNoise(event))
    }

    // ------------------------------------------------------------------ 金额解析

    @Test
    fun `amount parser handles all documented formats`() {
        assertEquals(3850L, AmountParser.parseCents("¥38.50"))
        assertEquals(128000L, AmountParser.parseCents("￥1,280.00"))
        assertEquals(5680L, AmountParser.parseCents("人民币56.8元"))
        assertEquals(3850L, AmountParser.parseCents("38.5元"))
        assertEquals(3549L, AmountParser.parseCents("已支付¥35.49"))
    }

    @Test
    fun `amount parser ignores card digits`() {
        assertNull(AmountParser.parseCents("尾号8848"))
        assertNull(AmountParser.parseCents("卡号6222021234567890"))
    }

    @Test
    fun `balance segment is separated from transaction amount`() {
        val text = "消费支出35.00元，余额8,123.45元"
        assertEquals(812345L, AmountParser.extractBalanceCents(text))
        assertEquals(3500L, AmountParser.parseCents(AmountParser.removeBalanceSegment(text)))
    }

    @Test
    fun `amount parser does not lose precision`() {
        assertEquals(1L, AmountParser.parseCents("¥0.01"))
        assertEquals(999999L, AmountParser.parseCents("¥9999.99"))
        assertEquals("35.80", AmountParser.formatCents(3580L))
    }

    // ------------------------------------------------------------------ 去重

    @Test
    fun `duplicate fingerprint is stable for same bill`() {
        val bill = wechatBill()
        assertEquals(dedup.buildFingerprint(bill), dedup.buildFingerprint(bill))
        assertTrue(dedup.buildFingerprint(bill).contains("3550"))
        assertTrue(dedup.buildFingerprint(bill).contains(PaymentChannel.WECHAT.name))
    }

    @Test
    fun `cross channel wechat and bank card are deduplicated`() {
        val wechat = wechatBill()
        val bankTx = bankTransaction()

        val duplicate = dedup.findDuplicate(wechat, listOf(bankTx), windowSeconds = 90)

        assertNotNull(duplicate)
        assertEquals(bankTx.id, duplicate!!.id)
    }

    @Test
    fun `same amount outside window is not a duplicate`() {
        val wechat = wechatBill()
        val bankTx = bankTransaction(timestamp = BASE_TIME + 200_000L)

        assertNull(dedup.findDuplicate(wechat, listOf(bankTx), windowSeconds = 90))
    }

    @Test
    fun `different amount is not a duplicate`() {
        val wechat = wechatBill()
        val bankTx = bankTransaction(amountCents = 3560L)

        assertNull(dedup.findDuplicate(wechat, listOf(bankTx), windowSeconds = 90))
    }

    @Test
    fun `incoming and outgoing are not duplicates`() {
        val wechat = wechatBill().copy(type = TransactionType.INCOME)
        val bankTx = bankTransaction()

        assertNull(dedup.findDuplicate(wechat, listOf(bankTx), windowSeconds = 90))
    }

    @Test
    fun `merge keeps rich merchant and bank card details`() {
        val bankTx = bankTransaction()
        val merged = dedup.mergeDetails(bankTx, wechatBill())

        assertEquals("瑞幸咖啡", merged.merchant)
        assertEquals("8848", merged.cardLast4)
        assertEquals("招商银行(8848)", merged.accountName)
        assertEquals(3550L, merged.amountCents)
        assertEquals(BASE_TIME, merged.timestamp)
        assertTrue(merged.rawText.contains("35.50"))
        assertFalse(merged.fingerprint.isBlank())
    }

    // ------------------------------------------------------------------ 夹具

    private fun wechatBill(): ParsedBill = ParsedBill(
        amountCents = 3550L,
        type = TransactionType.EXPENSE,
        channel = PaymentChannel.WECHAT,
        merchant = "瑞幸咖啡",
        accountName = "微信零钱",
        cardLast4 = null,
        balanceCents = null,
        rawText = "微信支付：付款金额35.50元，收款方：瑞幸咖啡",
        source = CaptureSource.NOTIFICATION,
        timestamp = BASE_TIME,
        confidence = 0.96f,
        note = ""
    )

    private fun bankTransaction(
        amountCents: Long = 3550L,
        timestamp: Long = BASE_TIME + 3_000L
    ): Transaction = Transaction(
        id = 7L,
        amountCents = amountCents,
        type = TransactionType.EXPENSE,
        categoryId = 1L,
        categoryName = "餐饮美食",
        merchant = "银行卡消费",
        channel = PaymentChannel.BANK_CARD,
        source = CaptureSource.SMS,
        accountName = "招商银行(8848)",
        cardLast4 = "8848",
        rawText = "您尾号8848的储蓄卡消费支出35.50元",
        note = "",
        timestamp = timestamp,
        isConfirmed = true,
        fingerprint = ""
    )

    private companion object {
        /** 固定时间戳，保证测试可重现。 */
        const val BASE_TIME: Long = 1_700_000_000_000L
    }
}
