package com.autoledger.app.quick

import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `yibi://` 深链解析用例。
 *
 * 这些用例不需要 Robolectric：被测代码刻意只用 `java.net.URI` + `java.net.URLDecoder`，
 * 所以整条深链链路（含中文参数解码）都在纯 JVM 上跑。
 */
class DeepLinkParserTest {

    private val parser = DeepLinkParser()

    /** 固定基准时间，避免 `text` 里的相对日期依赖当前时间。 */
    private val fixedNow = 1_700_000_000_000L

    // ------------------------------------------------------------------ 结构化

    @Test
    fun `structured record link builds draft with tags and reimbursement`() {
        val payload = parsePayload(
            "yibi://record?amount=19.9&merchant=瑞幸咖啡&channel=wechat" +
                "&tags=工作餐&reimburse=pending&auto=true"
        )

        assertEquals(1990L, payload.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, payload.draft.type)
        assertEquals("瑞幸咖啡", payload.draft.merchant)
        assertEquals(PaymentChannel.WECHAT, payload.draft.channel)
        assertEquals(listOf("工作餐"), payload.draft.tags)
        assertEquals(ReimbursementStatus.PENDING, payload.draft.reimbursementStatus)
        assertEquals(fixedNow, payload.draft.timestamp)
        assertTrue(payload.autoSave)
        assertNull(payload.categoryNameHint)
    }

    @Test
    fun `structured link honours explicit type and category`() {
        val payload = parsePayload(
            "yibi://record?amount=15000&merchant=工资&type=income&channel=bank" +
                "&category=工资收入&note=十月&auto=1"
        )

        assertEquals(1_500_000L, payload.draft.amountCents)
        assertEquals(TransactionType.INCOME, payload.draft.type)
        assertEquals(PaymentChannel.BANK_CARD, payload.draft.channel)
        assertEquals("工资", payload.draft.merchant)
        assertEquals("十月", payload.draft.note)
        assertEquals("工资收入", payload.categoryNameHint)
        assertTrue(payload.autoSave)
    }

    @Test
    fun `title is accepted when merchant is missing`() {
        val payload = parsePayload("yibi://add?amount=8.8&title=便利店&channel=unionpay")

        assertEquals(880L, payload.draft.amountCents)
        assertEquals("便利店", payload.draft.merchant)
        assertEquals(PaymentChannel.UNIONPAY, payload.draft.channel)
        assertFalse(payload.autoSave)
    }

    @Test
    fun `amount with thousands separator and currency symbol is parsed`() {
        val payload = parsePayload("yibi://record?amount=¥1,280.00&merchant=京东&channel=alipay")

        assertEquals(128000L, payload.draft.amountCents)
        assertEquals(PaymentChannel.ALIPAY, payload.draft.channel)
        assertEquals("京东", payload.draft.merchant)
    }

    @Test
    fun `multiple tags are split on comma`() {
        val payload = parsePayload("yibi://record?amount=20&merchant=咖啡&tags=工作餐,提神")

        assertEquals(listOf("工作餐", "提神"), payload.draft.tags)
    }

    @Test
    fun `reimbursed marker maps to reimbursed status`() {
        val payload = parsePayload("yibi://record?amount=20&merchant=咖啡&reimburse=reimbursed")

        assertEquals(ReimbursementStatus.REIMBURSED, payload.draft.reimbursementStatus)
    }

    // ------------------------------------------------------------------ text 模式

    @Test
    fun `add link with text delegates to natural language parser`() {
        val payload = parsePayload("yibi://add?text=打车32.5支付宝")

        assertEquals(3250L, payload.draft.amountCents)
        assertEquals(TransactionType.EXPENSE, payload.draft.type)
        assertEquals("打车", payload.draft.merchant)
        assertEquals(PaymentChannel.ALIPAY, payload.draft.channel)
        assertFalse(payload.autoSave)
        assertNull(payload.categoryNameHint)
    }

    @Test
    fun `text mode still exposes category and auto overrides`() {
        val payload = parsePayload("yibi://record?text=午饭25&category=餐饮&auto=true")

        assertEquals(2500L, payload.draft.amountCents)
        assertEquals("午饭", payload.draft.merchant)
        assertEquals("餐饮", payload.categoryNameHint)
        assertTrue(payload.autoSave)
    }

    // ------------------------------------------------------------------ 编码

    @Test
    fun `url encoded chinese params are decoded`() {
        val payload = parsePayload(
            "yibi://record?amount=88.8" +
                "&merchant=%E7%BE%8E%E5%9B%A2" +
                "&category=%E9%A4%90%E9%A5%AE" +
                "&channel=%E5%BE%AE%E4%BF%A1" +
                "&note=%E5%B7%A5%E4%BD%9C%E9%A4%90" +
                "&reimburse=%E5%BE%85%E6%8A%A5%E9%94%80"
        )

        assertEquals(8880L, payload.draft.amountCents)
        assertEquals("美团", payload.draft.merchant)
        assertEquals("餐饮", payload.categoryNameHint)
        assertEquals(PaymentChannel.WECHAT, payload.draft.channel)
        assertEquals("工作餐", payload.draft.note)
        assertEquals(ReimbursementStatus.PENDING, payload.draft.reimbursementStatus)
    }

    @Test
    fun `url encoded text param decodes before parsing`() {
        val payload = parsePayload(
            "yibi://add?text=%E5%8D%88%E9%A5%AD%2025%20%E5%BE%AE%E4%BF%A1"
        )

        assertEquals(2500L, payload.draft.amountCents)
        assertEquals("午饭", payload.draft.merchant)
        assertEquals(PaymentChannel.WECHAT, payload.draft.channel)
    }

    // ------------------------------------------------------------------ 反例

    @Test
    fun `non yibi scheme returns null`() {
        assertNull(parser.parseUriString("https://record?amount=19.9", fixedNow))
    }

    @Test
    fun `unknown host returns null`() {
        assertNull(parser.parseUriString("yibi://settings?amount=19.9", fixedNow))
    }

    @Test
    fun `missing amount returns null`() {
        assertNull(parser.parseUriString("yibi://record?merchant=瑞幸咖啡", fixedNow))
    }

    @Test
    fun `non numeric amount returns null`() {
        assertNull(parser.parseUriString("yibi://record?amount=abc&merchant=瑞幸咖啡", fixedNow))
    }

    @Test
    fun `blank uri returns null`() {
        assertNull(parser.parseUriString("   ", fixedNow))
    }

    // ------------------------------------------------------------------ helpers

    private fun parsePayload(uri: String): DeepLinkParser.DeepLinkPayload {
        val payload = parser.parseUriString(uri, fixedNow)
        assertNotNull("应解析出草稿：$uri", payload)
        return requireNotNull(payload)
    }
}
