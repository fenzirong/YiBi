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
 * 覆盖：微信 / 支付宝 / 工行·招行·建行短信 / 云闪付 / 京东 / 噪声过滤 / 金额解析 / 去重合并，
 * 以及提现到银行卡、零钱通 / 余额宝 / 余利宝搬运、手续费与抵扣金额剥离。
 *
 * 全部用例文案均为虚构的合成数据。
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

    // ------------------------------------------------------------------ 微信：提现到银行卡

    @Test
    fun `wechat withdrawal to bank card ignores service fee amount`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "零钱提现500.00元已到账，招商银行(8848)，服务费0.50元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        // 交易金额必须是 500.00 元，不能是服务费 0.50 元
        assertEquals(50000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.WECHAT, bill.channel)
        assertEquals("8848", bill.cardLast4)
        assertEquals("零钱提现到招商银行(8848)", bill.merchant)
    }

    @Test
    fun `wechat withdrawal without amount is not recorded`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱提现已到账")
        val attempt = engine.parse(event)

        // 没有金额，不是一笔可入库的交易
        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
    }

    @Test
    fun `wechat withdrawal with labelled bank line is parsed`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "提现金额¥1000.00，到账银行：工商银行(尾号1234)"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(100000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("1234", bill.cardLast4)
        assertEquals("零钱提现到工商银行(1234)", bill.merchant)
    }

    // ------------------------------------------------------------------ 微信：零钱通

    @Test
    fun `wechat transfer into lingqiantong is transfer`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱转入零钱通¥1000.00")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(100000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("零钱转入零钱通", bill.merchant)
    }

    @Test
    fun `wechat lingqiantong out to balance is transfer`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱通转出到零钱500.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(50000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("零钱通转出到零钱", bill.merchant)
    }

    @Test
    fun `wechat lingqiantong out to bank card is transfer`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱通转出到银行卡100.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(10000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("零钱通转出到银行卡", bill.merchant)
    }

    @Test
    fun `wechat lingqiantong profit stays income`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱通收益到账0.52元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(52L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
    }

    @Test
    fun `wechat wallet recharge is transfer`() {
        val event = notification("com.tencent.mm", "微信支付", "零钱充值200.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(20000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("零钱充值", bill.merchant)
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

    // ------------------------------------------------------------------ 支付宝：提现到银行卡

    @Test
    fun `alipay withdrawal is transfer not income despite arrival wording`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "余额提现200.00元已到账工商银行(尾号1234)，服务费0.20元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        // 「已到账」不能把提现判成收入
        assertEquals(20000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals(PaymentChannel.ALIPAY, bill.channel)
        assertEquals("1234", bill.cardLast4)
        assertEquals("支付宝提现到工商银行(1234)", bill.merchant)
    }

    @Test
    fun `alipay withdrawal to bank card in merchant name`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "支付宝提现到招商银行(8848)300.00元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(30000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("8848", bill.cardLast4)
        assertEquals("支付宝提现到招商银行(8848)", bill.merchant)
    }

    // ------------------------------------------------------------------ 支付宝：余额宝 / 余利宝

    @Test
    fun `alipay transfer into yuebao is transfer`() {
        val event = notification("com.eg.android.AlipayGphone", "支付宝", "已成功转入余额宝800.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(80000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("余额转入余额宝", bill.merchant)
    }

    @Test
    fun `alipay yuebao out to balance is transfer`() {
        val event = notification("com.eg.android.AlipayGphone", "支付宝", "余额宝转出到余额300.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(30000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("余额宝转出到余额", bill.merchant)
    }

    @Test
    fun `alipay yuebao out to bank card is transfer`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "余额宝转出到招商银行(8848)500.00元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(50000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("8848", bill.cardLast4)
        assertEquals("余额宝转出到招商银行(8848)", bill.merchant)
    }

    @Test
    fun `alipay yulibao in and out are transfer`() {
        val into = notification("com.eg.android.AlipayGphone", "支付宝", "余利宝转入1,000.00元")
        val intoBill = engine.parse(into).bill
        assertNotNull(intoBill)
        assertEquals(100000L, intoBill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, intoBill.type)
        assertEquals("余利宝转入", intoBill.merchant)

        val out = notification("com.eg.android.AlipayGphone", "支付宝", "余利宝转出200.00元到余额")
        val outBill = engine.parse(out).bill
        assertNotNull(outBill)
        assertEquals(20000L, outBill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, outBill.type)
        assertEquals("余利宝转出到余额", outBill.merchant)
    }

    @Test
    fun `alipay yuebao profit stays income`() {
        val event = notification("com.eg.android.AlipayGphone", "支付宝", "余额宝收益到账0.52元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(52L, bill!!.amountCents)
        assertEquals(TransactionType.INCOME, bill.type)
    }

    @Test
    fun `alipay balance recharge is transfer`() {
        val event = notification("com.eg.android.AlipayGphone", "支付宝", "支付宝余额充值500.00元")
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(50000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("支付宝余额充值", bill.merchant)
    }

    // ------------------------------------------------------------------ 费用 / 抵扣剥离

    @Test
    fun `alipay payment discount segments do not hijack the amount`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "付款成功¥3.14，抵扣金额0.36元，下一笔可减0.36元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        // 必须是实付 3.14 元，不能是抵扣的 0.36 元
        assertEquals(314L, bill!!.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
    }

    @Test
    fun `wechat payment discount segment does not hijack the amount`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "微信支付扣款成功35.00元，抵扣0.36元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(3500L, bill!!.amountCents)
    }

    @Test
    fun `wechat fee segment is stripped before amount extraction`() {
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "零钱提现1000.00元已到账建设银行(6688)，手续费1.00元"
        )
        val bill = engine.parse(event).bill

        assertNotNull(bill)
        assertEquals(100000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
        assertEquals("6688", bill.cardLast4)
        assertEquals("零钱提现到建设银行(6688)", bill.merchant)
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

    @Test
    fun `noise filter keeps withdrawal with soft words`() {
        // 真实回执里带「查看详情」「推荐」这类中性尾巴，绝不能被当成广告拦掉
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "零钱提现500.00元已到账招商银行(8848)，服务费0.50元，查看详情"
        )
        assertNull(NoiseFilter.checkNoise(event))

        val bill = engine.parse(event).bill
        assertNotNull(bill)
        assertEquals(50000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
    }

    @Test
    fun `noise filter keeps wallet transfer with soft words`() {
        val event = notification(
            "com.eg.android.AlipayGphone",
            "支付宝",
            "已成功转入余额宝800.00元，推荐查看详情"
        )
        assertNull(NoiseFilter.checkNoise(event))

        val bill = engine.parse(event).bill
        assertNotNull(bill)
        assertEquals(80000L, bill!!.amountCents)
        assertEquals(TransactionType.TRANSFER, bill.type)
    }

    @Test
    fun `noise filter still blocks pure promo with soft words`() {
        // 没有任何资金变动痕迹的纯推广，仍然要被拦
        val event = notification(
            "com.tencent.mm",
            "微信支付",
            "推荐你开通会员，专属权益查看详情"
        )
        val attempt = engine.parse(event)

        assertNull(attempt.bill)
        assertNotNull(attempt.filteredReason)
        assertTrue(attempt.filteredReason!!.contains("营销"))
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
