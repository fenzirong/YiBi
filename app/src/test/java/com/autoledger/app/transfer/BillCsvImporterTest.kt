package com.autoledger.app.transfer

import com.autoledger.app.classifier.CategoryClassifier
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.DeduplicationEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * [BillCsvImporter] 的行为测试。
 *
 * 覆盖四类真实坑：
 *  1. 两家官方账单前面都有一堆导出说明行，必须先跳过才能找到表头
 *  2. 官方账单是「元」文本（`¥18.00`），自家导出是纯数字（`18.00`），两种都要变成分
 *  3. 已退款 / 关闭的行不能入账，但收入侧的退款要留
 *  4. 同一份文件导两次、或通知监听已经记过同一笔，都不能重复落库
 */
class BillCsvImporterTest {

    // ------------------------------------------------------------------ 微信

    @Test
    fun `wechat bill skips preamble and parses every direction`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        val result = importer.importCsvText(WECHAT_CSV)

        assertEquals("微信账单", result.sourceFormat)
        assertEquals(5, result.totalRows)
        assertEquals(4, result.importedCount)
        // 京东那笔「已全额退款」，钱其实退回来了
        assertEquals(1, result.failedRows)
        assertEquals(0, result.skippedDuplicates)

        val inserted = repository.insertedTransactions
        assertEquals(4, inserted.size)
        assertTrue(inserted.all { it.source == CaptureSource.CSV_IMPORT })
        assertTrue(inserted.all { it.ledgerId == 1L })
        assertTrue(inserted.all { it.isConfirmed })
        assertTrue(inserted.all { it.fingerprint.isNotBlank() })
    }

    @Test
    fun `wechat parses amount channel and card tail correctly`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        importer.importCsvText(WECHAT_CSV)
        val inserted = repository.insertedTransactions

        val coffee = inserted[0]
        assertEquals(1800L, coffee.amountCents)
        assertEquals(TransactionType.EXPENSE, coffee.type)
        assertEquals(PaymentChannel.WECHAT, coffee.channel)
        assertEquals("零钱", coffee.accountName)
        assertEquals(timestampOf("2024-05-20 08:15:32"), coffee.timestamp)

        val ride = inserted[1]
        assertEquals(3580L, ride.amountCents)
        // 「招商银行储蓄卡(8848)」既给出通道，也给出尾号
        assertEquals(PaymentChannel.BANK_CARD, ride.channel)
        assertEquals("8848", ride.cardLast4)

        val transfer = inserted[2]
        assertEquals(TransactionType.TRANSFER, transfer.type)
        assertEquals(20000L, transfer.amountCents)
        // 商品列是 "/" 占位符，不能拼进商户名
        assertEquals("张三", transfer.merchant)

        val redPacket = inserted[3]
        assertEquals(TransactionType.INCOME, redPacket.type)
        assertEquals(6600L, redPacket.amountCents)
    }

    @Test
    fun `wechat rows are auto classified by the built in dictionary`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        importer.importCsvText(WECHAT_CSV)
        val inserted = repository.insertedTransactions

        // 「瑞幸咖啡」→ 餐饮美食，「滴滴出行」→ 交通出行
        assertEquals(1L, inserted[0].categoryId)
        assertEquals("餐饮美食", inserted[0].categoryName)
        assertEquals(2L, inserted[1].categoryId)
        assertEquals("交通出行", inserted[1].categoryName)
        // 转账落到内部转账，收入落到其他收入
        assertEquals("内部转账", inserted[2].categoryName)
        assertEquals("其他收入", inserted[3].categoryName)
    }

    // ------------------------------------------------------------------ 支付宝

    @Test
    fun `alipay bill is detected and parsed`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        val result = importer.importCsvText(ALIPAY_CSV)

        assertEquals("支付宝账单", result.sourceFormat)
        assertEquals(3, result.importedCount)
        assertEquals(0, result.failedRows)

        val inserted = repository.insertedTransactions
        assertEquals(3, inserted.size)

        val coffee = inserted[0]
        assertEquals(1800L, coffee.amountCents)
        // 「余额宝」是支付宝侧的钱包
        assertEquals(PaymentChannel.ALIPAY, coffee.channel)
        assertEquals("余额宝", coffee.accountName)
        assertEquals("餐饮美食", coffee.categoryName)

        val ride = inserted[1]
        assertEquals(3580L, ride.amountCents)
        assertEquals(PaymentChannel.ALIPAY, ride.channel)

        // 「不计收支」= 内部转账
        val transfer = inserted[2]
        assertEquals(TransactionType.TRANSFER, transfer.type)
        assertEquals(50000L, transfer.amountCents)
    }

    // ------------------------------------------------------------------ 去重

    @Test
    fun `existing notification record suppresses the same csv row`() = runBlocking {
        val alreadyRecorded = Transaction(
            amountCents = 1800L,
            type = TransactionType.EXPENSE,
            categoryId = 1L,
            merchant = "瑞幸咖啡",
            channel = PaymentChannel.WECHAT,
            source = CaptureSource.NOTIFICATION,
            accountName = "零钱",
            timestamp = timestampOf("2024-05-20 08:15:32"),
            ledgerId = 1L
        )
        val repository = FakeLedgerRepository(
            categories = testCategories(),
            transactions = listOf(alreadyRecorded)
        )
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        val result = importer.importCsvText(WECHAT_CSV)

        // 只剩 3 笔需要新写入，瑞幸那笔被「同时间 + 同金额 + 商户包含」挡住
        assertEquals(3, result.importedCount)
        assertEquals(1, result.skippedDuplicates)
        assertEquals(3, repository.insertedTransactions.size)
    }

    @Test
    fun `importing the same file twice inserts nothing the second time`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        val first = importer.importCsvText(WECHAT_CSV)
        val second = importer.importCsvText(WECHAT_CSV)

        assertEquals(4, first.importedCount)
        assertEquals(0, second.importedCount)
        assertEquals(4, second.skippedDuplicates)
        assertEquals(4, repository.insertedTransactions.size)
    }

    // ------------------------------------------------------------------ 自家导出 / 通用格式

    @Test
    fun `yibi export round trips through the importer`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        val result = importer.importCsvText(FLOW_LEDGER_CSV)

        assertEquals("一笔 CSV", result.sourceFormat)
        assertEquals(2, result.importedCount)

        val inserted = repository.insertedTransactions
        val first = inserted[0]
        assertEquals(1800L, first.amountCents)
        assertEquals(TransactionType.EXPENSE, first.type)
        assertEquals(PaymentChannel.WECHAT, first.channel)
        assertEquals("餐饮美食", first.categoryName)
        assertEquals(timestampOf("2024-05-20 08:15:32"), first.timestamp)

        val second = inserted[1]
        assertEquals(125000L, second.amountCents)
        assertEquals(TransactionType.INCOME, second.type)
    }

    // ------------------------------------------------------------------ CSV 解析器

    @Test
    fun `csv parser keeps quoted commas and doubled quotes`() {
        val records = parseCsvRecords("a,\"b,c\",\"d\"\"e\"\r\n1,2,3")

        assertEquals(2, records.size)
        assertEquals(listOf("a", "b,c", "d\"e"), records[0])
        assertEquals(listOf("1", "2", "3"), records[1])
    }

    @Test
    fun `quoted comma inside a wechat product name survives import`() = runBlocking {
        val repository = FakeLedgerRepository(categories = testCategories())
        val importer = BillCsvImporter(repository, CategoryClassifier(), DeduplicationEngine())

        importer.importCsvText(QUOTED_WECHAT_CSV)

        val inserted = repository.insertedTransactions
        assertEquals(1, inserted.size)
        assertEquals(2500L, inserted[0].amountCents)
        assertNotNull(inserted[0].merchant)
        assertTrue(inserted[0].merchant.contains("咖啡,大杯"))
    }

    // ------------------------------------------------------------------ 夹具

    private fun testCategories(): List<Category> = listOf(
        Category(
            id = 1L,
            name = "餐饮美食",
            iconName = "restaurant",
            colorHex = 0xFFEF6C00,
            type = TransactionType.EXPENSE
        ),
        Category(
            id = 2L,
            name = "交通出行",
            iconName = "directions_bus",
            colorHex = 0xFF1E88E5,
            type = TransactionType.EXPENSE
        ),
        Category(
            id = 3L,
            name = "购物消费",
            iconName = "shopping_bag",
            colorHex = 0xFF8E24AA,
            type = TransactionType.EXPENSE
        ),
        Category(
            id = 4L,
            name = "其他支出",
            iconName = "more_horiz",
            colorHex = 0xFF607D8B,
            type = TransactionType.EXPENSE
        ),
        Category(
            id = 5L,
            name = "其他收入",
            iconName = "attach_money",
            colorHex = 0xFF43A047,
            type = TransactionType.INCOME
        ),
        Category(
            id = 6L,
            name = "内部转账",
            iconName = "swap_horiz",
            colorHex = 0xFF546E7A,
            type = TransactionType.TRANSFER
        )
    )

    private fun timestampOf(text: String): Long = LocalDateTime.parse(text, FORMATTER)
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private companion object {

        val FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")

        /** 微信「账单明细」导出：前 6 行都是元信息，末尾还有一条分隔线。 */
        val WECHAT_CSV: String = """
            微信支付账单明细,,,,,,,,
            微信昵称：[测试用户],,,,,,,,
            起始时间：[2024-05-01 00:00:00] 终止时间：[2024-05-31 23:59:59],,,,,,,,
            导出类型：[全部],,,,,,,,
            导出时间：[2024-06-01 10:00:00],,,,,,,,
            ,,,,,,,
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注
            2024-05-20 08:15:32,商户消费,瑞幸咖啡,生椰拿铁,支出,¥18.00,零钱,支付成功,1001,2001,
            2024-05-21 12:03:11,商户消费,滴滴出行,快车行程,支出,¥35.80,招商银行储蓄卡(8848),支付成功,1002,2002,
            2024-05-22 09:00:00,转账,张三,/,支出,¥200.00,零钱,已存入零钱,1003,2003,
            2024-05-23 19:30:00,商户消费,京东,蓝牙耳机,支出,¥299.00,零钱,已全额退款,1004,2004,
            2024-05-24 10:00:00,微信红包,李四,/,收入,¥66.00,零钱,已存入零钱,1005,2005,
            ----------------------微信支付账单明细列表--------------------
        """.trimIndent()

        /** 支付宝「交易记录明细」导出：金额列没有货币符号，另外有「不计收支」这种方向。 */
        val ALIPAY_CSV: String = """
            支付宝交易记录明细查询
            账号:[test@example.com]
            起始日期:[2024-05-01 00:00:00]    终止日期:[2024-05-31 23:59:59]
            ---------------------------------交易记录明细列表------------------------------------
            交易时间,交易分类,交易对方,对方账号,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号,商家订单号,备注
            2024-05-20 08:15:32,餐饮美食,瑞幸咖啡,luckin@example.com,生椰拿铁,支出,18.00,余额宝,交易成功,3001,4001,
            2024-05-21 19:11:05,交通出行,滴滴出行,didi@example.com,快车,支出,35.80,花呗,交易成功,3002,4002,
            2024-05-25 20:00:00,转账,王五,wangwu@example.com,转账到余额,不计收支,500.00,余额,交易成功,3003,4003,
        """.trimIndent()

        /** 本 App 自己的导出格式（日期与时间分列，金额是纯数字）。 */
        val FLOW_LEDGER_CSV: String = """
            日期,时间,类型,金额(元),分类,商户/对方,支付渠道,捕获来源,账户,卡号后四位,备注,是否已确认
            2024-05-20,08:15:32,支出,18.00,餐饮美食,瑞幸咖啡,微信,账单导入,零钱,,早餐,是
            2024-05-25,09:00:00,收入,1250.00,其他收入,某公司,手动记账,手动录入,储蓄卡,,补发,是
        """.trimIndent()

        /** 商品名里带英文逗号，微信导出时会加引号。 */
        val QUOTED_WECHAT_CSV: String = """
            交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态
            2024-06-01 09:00:00,商户消费,瑞幸咖啡,"咖啡,大杯",支出,¥25.00,零钱,支付成功
        """.trimIndent()
    }
}
