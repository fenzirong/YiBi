package com.autoledger.app.parser

import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.TransactionType
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一句话速记的语料回归用例。
 *
 * 用的都是用户真实会敲的连写句子（金额与商户之间有没有空格、带不带「元」都要过），
 * 断言重点在「金额分」与「洗干净的商户名」，因为这两项错了整条记账就废了。
 */
class NaturalLanguageBillParserTest {

    private val parser = NaturalLanguageBillParser()

    /** 固定基准时间，便于断言 `昨天`/`前天` 的偏移。 */
    private val fixedNow = 1_700_000_000_000L

    /** 时区必须先于依赖它的属性初始化。 */
    private val zone: ZoneId = ZoneId.systemDefault()

    /** 显式日期用例的基准：2026-12-06 15:50:51。 */
    private val winterNow: Long = millisOf(2026, 12, 6, 15, 50, 51)

    private val oneDay = 24L * 60L * 60L * 1000L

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

    // ------------------------------------------------------------------ 基础

    @Test
    fun `colloquial sentence with wechat and decimal amount`() {
        val draft = parseDraft("刚才瑞幸咖啡 19.9 微信")

        assertEquals(1990L, draft.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("瑞幸咖啡", draft.merchant)
        assertEquals(PaymentChannel.WECHAT, draft.channel)
        assertEquals(fixedNow, draft.timestamp)
        assertTrue(draft.tags.isEmpty())
        assertEquals(ReimbursementStatus.NONE, draft.reimbursementStatus)
    }

    @Test
    fun `sentence with tag and pending reimbursement`() {
        val draft = parseDraft("打车回家 32.5 支付宝 #出差 待报销")

        assertEquals(3250L, draft.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("打车回家", draft.merchant)
        assertEquals(PaymentChannel.ALIPAY, draft.channel)
        assertEquals(listOf("出差"), draft.tags)
        assertEquals(ReimbursementStatus.PENDING, draft.reimbursementStatus)
    }

    @Test
    fun `income verb switches type and keeps merchant`() {
        val draft = parseDraft("收到工资 15000 银行卡")

        assertEquals(1_500_000L, draft.amountCents)
        assertEquals(TransactionType.INCOME, draft.type)
        assertEquals("工资", draft.merchant)
        assertEquals(PaymentChannel.BANK_CARD, draft.channel)
    }

    @Test
    fun `yesterday shifts timestamp back one day and huabei sets account hint`() {
        val draft = parseDraft("昨天星巴克38元花呗")

        assertEquals(3800L, draft.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("星巴克", draft.merchant)
        assertEquals(PaymentChannel.ALIPAY, draft.channel)
        assertEquals("花呗", draft.accountHint)
        assertEquals(fixedNow - oneDay, draft.timestamp)
    }

    @Test
    fun `day before yesterday shifts timestamp back two days with tag`() {
        val draft = parseDraft("前天聚餐 260 #聚餐")

        assertEquals(26000L, draft.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("聚餐", draft.merchant)
        assertEquals(listOf("聚餐"), draft.tags)
        assertEquals(fixedNow - 2 * oneDay, draft.timestamp)
    }

    @Test
    fun `minimal sentence without channel becomes manual`() {
        val draft = parseDraft("午饭 25")

        assertEquals(2500L, draft.amountCents)
        assertEquals(TransactionType.EXPENSE, draft.type)
        assertEquals("午饭", draft.merchant)
        assertEquals(PaymentChannel.MANUAL, draft.channel)
    }

    // ------------------------------------------------------------------ 变体

    @Test
    fun `already reimbursed marker is recognised`() {
        val draft = parseDraft("打车 45 支付宝 已报销")

        assertEquals(4500L, draft.amountCents)
        assertEquals("打车", draft.merchant)
        assertEquals(ReimbursementStatus.REIMBURSED, draft.reimbursementStatus)
        assertEquals(PaymentChannel.ALIPAY, draft.channel)
    }

    @Test
    fun `full width digits and yuan suffix are normalised`() {
        val draft = parseDraft("午餐２５元微信")

        assertEquals(2500L, draft.amountCents)
        assertEquals("午餐", draft.merchant)
        assertEquals(PaymentChannel.WECHAT, draft.channel)
    }

    @Test
    fun `wan unit multiplies by ten thousand`() {
        val draft = parseDraft("买电脑 1.5万 微信")

        assertEquals(1_500_000L, draft.amountCents)
        assertEquals("买电脑", draft.merchant)
        assertEquals(PaymentChannel.WECHAT, draft.channel)
    }

    @Test
    fun `multiple tags are collected without duplicates`() {
        val draft = parseDraft("咖啡 30 #工作 #提神 #工作")

        assertEquals(3000L, draft.amountCents)
        assertEquals("咖啡", draft.merchant)
        assertEquals(listOf("工作", "提神"), draft.tags)
    }

    @Test
    fun `raw text is preserved for auditing`() {
        val draft = parseDraft("午饭 25")

        assertEquals("午饭 25", draft.rawText)
        assertEquals("", draft.note)
    }

    @Test
    fun `empty merchant falls back to placeholder`() {
        // 整句只剩金额与渠道词，没有可当商户名的内容。
        val draft = parseDraft("微信 18")

        assertEquals(1800L, draft.amountCents)
        assertEquals("速记账单", draft.merchant)
        assertEquals(PaymentChannel.WECHAT, draft.channel)
    }

    // ------------------------------------------------------------------ 显式日期

    @Test
    fun `explicit month day sets the timestamp and keeps the merchant clean`() {
        val draft = parser.parse("12月3日 瑞幸咖啡 19.9 微信", winterNow)
        assertNotNull("应解析出草稿", draft)
        val parsed = requireNotNull(draft)

        assertEquals(1990L, parsed.amountCents)
        assertEquals(TransactionType.EXPENSE, parsed.type)
        assertEquals("瑞幸咖啡", parsed.merchant)
        assertEquals(PaymentChannel.WECHAT, parsed.channel)
        // 只写了日期，时:分沿用基准时间的 15:50
        assertEquals(millisOf(2026, 12, 3, 15, 50), parsed.timestamp)
    }

    @Test
    fun `explicit full date does not leak its year into the amount`() {
        val draft = parser.parse("2026-11-28 买书 68", winterNow)
        assertNotNull("应解析出草稿", draft)
        val parsed = requireNotNull(draft)

        // 不剔除日期片段的话，这里会解析成 2026.00 元
        assertEquals(6800L, parsed.amountCents)
        assertEquals("买书", parsed.merchant)
        assertEquals(millisOf(2026, 11, 28, 15, 50), parsed.timestamp)
    }

    @Test
    fun `explicit dash date with time sets the timestamp`() {
        val draft = parser.parse("12-03 18:20 咖啡 25", winterNow)
        assertNotNull("应解析出草稿", draft)
        val parsed = requireNotNull(draft)

        assertEquals(2500L, parsed.amountCents)
        assertEquals("咖啡", parsed.merchant)
        assertEquals(millisOf(2026, 12, 3, 18, 20), parsed.timestamp)
    }

    @Test
    fun `relative day words keep the plain day shift without a date token`() {
        val draft = parser.parse("昨天 星巴克 38", winterNow)
        assertNotNull("应解析出草稿", draft)
        val parsed = requireNotNull(draft)

        assertEquals(3800L, parsed.amountCents)
        assertEquals("星巴克", parsed.merchant)
        // 老行为：整句按天回退，不重新算时:分
        assertEquals(winterNow - oneDay, parsed.timestamp)
    }

    // ------------------------------------------------------------------ 反例

    @Test
    fun `sentence without digits returns null`() {
        assertNull(parser.parse("今天没花钱", fixedNow))
    }

    @Test
    fun `blank input returns null`() {
        assertNull(parser.parse("   ", fixedNow))
    }

    // ------------------------------------------------------------------ helpers

    private fun parseDraft(input: String): NaturalLanguageBillParser.QuickDraft {
        val draft = parser.parse(input, fixedNow)
        assertNotNull("应解析出草稿：$input", draft)
        return requireNotNull(draft)
    }
}
