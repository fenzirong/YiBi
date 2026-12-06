package com.autoledger.app.parser

import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.TransactionType

/**
 * 一句话速记解析器：把「刚才瑞幸咖啡 19.9 微信」这类口语直接变成一条草稿账单。
 *
 * 纯 Kotlin，无 `android.*` 依赖，JUnit 直接跑在 JVM 上。
 *
 * 解析顺序是刻意的：**先定语义、再抽金额、最后洗商户名**。
 *  - 金额抽错了，商户名也会错（数字会残留），所以金额先抽，并记住命中的原文
 *    （`38元` 这种带单位的整段），清洗商户名时按整段删除，避免留下孤零零的 `元`。
 *  - 渠道/标签/报销/日期词全部先识别成结构化字段，再从文本里剔除，剩下什么就是商户名。
 *
 * 支持的语料：
 *  - `刚才瑞幸咖啡 19.9 微信`            -> 1990 / 瑞幸咖啡 / 微信
 *  - `打车回家 32.5 支付宝 #出差 待报销`  -> 3250 / 打车回家 / 支付宝 / tag=出差 / PENDING
 *  - `收到工资 15000 银行卡`              -> 1500000 / 收入 / 工资 / 银行卡
 *  - `昨天星巴克38元花呗`                 -> 3800 / 星巴克 / 支付宝 / accountHint=花呗 / -1 天
 *  - `前天聚餐 260 #聚餐`                 -> 26000 / 聚餐 / tag=聚餐 / -2 天
 *  - `午饭 25`                            -> 2500 / 午饭 / 手动记账
 *  - `12月3日 瑞幸咖啡 19.9 微信`         -> 1990 / 瑞幸咖啡 / 微信 / 2026-12-03
 *  - `2026-11-28 买书 68`                 -> 6800 / 买书 / 2026-11-28
 *
 * 显式日期（`12月3日`、`2026-11-28`、`12-03 18:20`）交给 [OrderDateParser] 解析，并把命中的
 * 日期片段从文本里剔除：不剔除的话 `2026-11-28 买书 68` 的 `2026` 会被当成金额 2026.00 元。
 * 相对日期（`今天/昨天/前天`）仍走原来的「按天回退」逻辑，行为与旧版本完全一致。
 *
 * 无状态、线程安全。
 */
class NaturalLanguageBillParser {

    /**
     * 速记草稿。字段与 [com.autoledger.app.model.Transaction] 对齐，落库只差分类与账户 ID。
     */
    data class QuickDraft(
        val amountCents: Long,
        val type: TransactionType,
        val merchant: String,
        val channel: PaymentChannel,
        val accountHint: String? = null,
        val tags: List<String> = emptyList(),
        val reimbursementStatus: ReimbursementStatus = ReimbursementStatus.NONE,
        val timestamp: Long,
        val note: String = "",
        val rawText: String = ""
    )

    /**
     * 解析一句口语化账单。
     *
     * @param input 用户输入原文，允许全角数字、多余空格、`#标签`
     * @param nowMillis 基准时间，`昨天`/`前天` 相对它回退
     * @return 解析结果；找不到金额时返回 `null`
     */
    fun parse(input: String, nowMillis: Long = System.currentTimeMillis()): QuickDraft? {
        val raw = input.trim()
        if (raw.isEmpty()) return null

        val text = normalizeWidth(raw)
        val tags = findTags(text)

        // 先摘显式日期：日期里的数字（2026、12、28）会被后面的裸数字金额规则误命中。
        val dateHit = findExplicitDate(text, nowMillis)
        val body = if (dateHit == null) text else removeRange(text, dateHit.start, dateHit.end)

        val reimbursement = detectReimbursement(body)
        val dayShift = detectDayShift(body)
        val type = detectType(body)
        val channel = detectChannel(body)
        val accountHint = detectAccountHint(body)

        val amountHit = findAmount(removeTags(body, tags)) ?: return null
        if (amountHit.cents <= 0L) return null

        val merchant = extractMerchant(body, amountHit.literal, tags)

        return QuickDraft(
            amountCents = amountHit.cents,
            type = type,
            merchant = merchant,
            channel = channel,
            accountHint = accountHint,
            tags = tags,
            reimbursementStatus = reimbursement,
            timestamp = dateHit?.millis ?: (nowMillis - dayShift * MILLIS_PER_DAY),
            note = "",
            rawText = raw
        )
    }

    // ------------------------------------------------------------------ 预处理

    /** 全角数字/标点归一化：`１９.９` -> `19.9`，`＃出差` -> `#出差`。 */
    private fun normalizeWidth(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val mapped = when (ch) {
                in '０'..'９' -> ('0'.code + (ch - '０')).toChar()
                '．' -> '.'
                '，' -> ','
                '：' -> ':'
                '＃' -> '#'
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    private fun findTags(text: String): List<String> =
        TAG_PATTERN.findAll(text)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    private fun removeTags(text: String, tags: List<String>): String {
        var s = text
        for (tag in tags) s = s.replace("#$tag", " ")
        return s
    }

    // ------------------------------------------------------------------ 显式日期

    /** 显式日期命中：时间戳 + 在归一化文本里的下标范围（用来剔除日期片段）。 */
    private data class DateHit(val millis: Long, val start: Int, val end: Int)

    /**
     * 找文本里的显式日期。
     *
     * 只处理「真正写了日期」的写法；`今天/昨天/前天` 继续走 [detectDayShift] 的按天回退，
     * 保证老行为 100% 不变。
     */
    private fun findExplicitDate(text: String, nowMillis: Long): DateHit? {
        for (pattern in DATE_TOKEN_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val millis = OrderDateParser.extractTimestamp(match.value, nowMillis) ?: continue
            return DateHit(millis, match.range.first, match.range.last + 1)
        }
        return null
    }

    /** 用空格替换文本中的一段，避免前后两段粘连成新词。 */
    private fun removeRange(text: String, start: Int, end: Int): String {
        if (start < 0 || end > text.length || start >= end) return text
        return text.substring(0, start) + " " + text.substring(end)
    }

    // ------------------------------------------------------------------ 语义字段

    private fun detectReimbursement(text: String): ReimbursementStatus = when {
        text.contains("已报销") || text.contains("报销完成") ->
            ReimbursementStatus.REIMBURSED

        text.contains("待报销") || text.contains("未报销") || text.contains("要报销") ||
            text.contains("需报销") || text.contains("没报销") ->
            ReimbursementStatus.PENDING

        else -> ReimbursementStatus.NONE
    }

    private fun detectDayShift(text: String): Long = when {
        text.contains("大前天") -> 3L
        text.contains("前天") -> 2L
        text.contains("昨天") || text.contains("昨晚") -> 1L
        else -> 0L
    }

    private fun detectType(text: String): TransactionType {
        if (INCOME_VERBS.any { text.contains(it) }) return TransactionType.INCOME
        if (TRANSFER_VERBS.any { text.contains(it) }) return TransactionType.TRANSFER
        return TransactionType.EXPENSE
    }

    private fun detectChannel(text: String): PaymentChannel = when {
        text.contains("花呗") || text.contains("余额宝") || text.contains("白条") ->
            PaymentChannel.ALIPAY

        text.contains("微信") || text.contains("WeChat") || text.contains("wechat") ->
            PaymentChannel.WECHAT

        text.contains("支付宝") || text.contains("Alipay") || text.contains("alipay") ->
            PaymentChannel.ALIPAY

        text.contains("云闪付") || text.contains("银联") -> PaymentChannel.UNIONPAY

        text.contains("银行卡") || text.contains("储蓄卡") || text.contains("借记卡") ||
            text.contains("信用卡") || text.contains("工资卡") ||
            BANK_HINTS.any { text.contains(it) } -> PaymentChannel.BANK_CARD

        else -> PaymentChannel.MANUAL
    }

    private fun detectAccountHint(text: String): String? =
        ACCOUNT_HINTS.firstOrNull { text.contains(it) }

    // ------------------------------------------------------------------ 金额

    private data class AmountHit(val cents: Long, val literal: String)

    /**
     * 依次尝试：`¥19.9` -> `1.5万` -> `38元/块/圆` -> 裸数字。
     *
     * 记录 [AmountHit.literal]（含单位/符号的原始片段），后面洗商户名时整段删除，
     * 否则 `星巴克38元` 会留下一个孤零零的 `元`。
     */
    private fun findAmount(text: String): AmountHit? {
        SYMBOL_AMOUNT.find(text)?.let { match ->
            val cents = AmountParser.toCents(match.groupValues[1])
            if (cents != null) return AmountHit(cents, match.value)
        }
        WAN_AMOUNT.find(text)?.let { match ->
            val yuanCents = AmountParser.toCents(match.groupValues[1])
            if (yuanCents != null) return AmountHit(yuanCents * 10_000L, match.value)
        }
        YUAN_AMOUNT.find(text)?.let { match ->
            val cents = AmountParser.toCents(match.groupValues[1])
            if (cents != null) return AmountHit(cents, match.value)
        }
        BARE_AMOUNT.find(text)?.let { match ->
            val cents = AmountParser.toCents(match.groupValues[1])
            if (cents != null) return AmountHit(cents, match.value)
        }
        return null
    }

    // ------------------------------------------------------------------ 商户

    private fun extractMerchant(text: String, amountLiteral: String?, tags: List<String>): String {
        var s = text
        for (tag in tags) s = s.replace("#$tag", " ")
        if (!amountLiteral.isNullOrEmpty()) s = s.replace(amountLiteral, " ")
        for (token in STRIP_TOKENS) s = s.replace(token, " ")
        s = WHITESPACE.replace(s, " ").trim()
        s = s.trim(*MERCHANT_TRIM_CHARS)
        if (s.isBlank() || FILLER_WORDS.contains(s)) return DEFAULT_MERCHANT
        return s
    }

    companion object {

        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        private const val DEFAULT_MERCHANT = "速记账单"

        private val WHITESPACE = Regex("\\s+")
        private val TAG_PATTERN = Regex("#([^\\s#,，。.;；:：!！?？、]+)")

        // -------------------------------------------------------------- 显式日期片段

        /**
         * 显式日期片段：完整日期（可带时间） > 月日（可带时间） > 短横线或斜杠月日（可带时间）。
         *
         * 顺序即优先级：`2026-11-28` 必须先被完整日期吃掉，不能被短横线月日切成 `11-28`。
         * 短横线形式额外要求日期后面是空白/标点，否则 `7-11便利店` 会被误判成日期。
         */
        private val DATE_TOKEN_PATTERNS: List<Regex> = listOf(
            Regex(
                "(?<![0-9])([0-9]{4})\\s*[-/.年]\\s*([0-9]{1,2})\\s*[-/.月]\\s*([0-9]{1,2})\\s*日?" +
                    "(?:\\s*[0-9]{1,2}\\s*[:：时]\\s*[0-9]{1,2}" +
                    "(?:\\s*[:：分]\\s*[0-9]{1,2})?)?"
            ),
            Regex(
                "(?<![0-9年])([0-9]{1,2})\\s*月\\s*([0-9]{1,2})\\s*日?" +
                    "(?:\\s*[0-9]{1,2}\\s*[:：时]\\s*[0-9]{1,2}" +
                    "(?:\\s*[:：分]\\s*[0-9]{1,2})?)?"
            ),
            Regex(
                "(?<![0-9\\-/.年])([0-9]{1,2})\\s*[-/]\\s*([0-9]{1,2})" +
                    "(?=$|[\\s,，。；;:：时点分])" +
                    "(?:\\s*,?\\s*[0-9]{1,2}\\s*[:：时]\\s*[0-9]{1,2}" +
                    "(?:\\s*[:：分]\\s*[0-9]{1,2})?)?"
            )
        )

        // -------------------------------------------------------------- 金额模式

        private val SYMBOL_AMOUNT = Regex("[¥￥]\\s*([0-9]+(?:\\.[0-9]{1,2})?)")
        private val WAN_AMOUNT = Regex("([0-9]+(?:\\.[0-9]{1,2})?)\\s*万")
        private val YUAN_AMOUNT = Regex("([0-9]+(?:\\.[0-9]{1,2})?)\\s*(?:元|块钱|块|圆)")
        private val BARE_AMOUNT =
            Regex("(?<![0-9.])([0-9]{1,7}(?:\\.[0-9]{1,2})?)(?![0-9.])")

        // -------------------------------------------------------------- 语义关键词

        private val INCOME_VERBS = listOf(
            "收到", "收入", "入账", "到账", "进账", "退款", "退回", "返现", "报销到账"
        )

        private val TRANSFER_VERBS = listOf("转账", "转给", "转入", "转出", "还款")

        private val BANK_HINTS = listOf(
            "招行", "工行", "建行", "中行", "交行", "农行", "邮储", "浦发", "中信",
            "民生", "兴业", "光大", "平安银行", "广发", "华夏", "银行"
        )

        private val ACCOUNT_HINTS = listOf(
            "花呗", "白条", "余额宝", "零钱通", "零钱", "信用卡", "储蓄卡", "借记卡", "工资卡"
        )

        /**
         * 从文本里剔除的噪声词。
         *
         * 按长度降序排序后再替换，保证 `支付宝` 先于 `支付`、`微信支付` 先于 `微信`、
         * `待报销` 先于 `报销`，否则长词会被短词切碎。
         */
        private val STRIP_TOKENS: List<String> = listOf(
            // 报销
            "待报销", "已报销", "未报销", "需要报销", "需报销", "要报销", "没报销", "报销",
            // 时间
            "大前天", "前天", "昨天", "昨晚", "今天", "今晚", "当天", "刚才", "刚刚",
            "上午", "中午", "下午", "晚上", "早上", "凌晨",
            // 渠道 / 支付工具
            "微信支付", "微信红包", "微信零钱", "支付宝钱包", "支付宝", "微信", "花呗", "余额宝",
            "零钱通", "零钱", "云闪付", "银联", "银行卡", "储蓄卡", "信用卡", "借记卡",
            "工资卡", "现金", "钱包", "白条", "WeChat", "wechat", "Alipay", "alipay",
            // 收入 / 转账动词
            "收到", "收入", "入账", "到账", "进账", "退款", "退回", "返现",
            "转账给", "转账", "转给", "转入", "转出", "还款",
            // 支出动词与计量词
            "花了", "付了", "用了", "买了", "消费了", "消费", "支付", "付款", "刷了",
            "一共", "总共", "共计", "合计", "大概", "大约",
            "人民币", "块钱", "元", "块", "圆", "¥", "￥", "RMB", "rmb", "CNY", "cny",
            // 连接与填充
            "这笔", "这个", "那个"
        ).sortedByDescending { it.length }

        /** 洗完只剩这些字的，视为没有商户名。 */
        private val FILLER_WORDS = setOf("了", "的", "元", "块", "钱", "-", "\u2014")

        private val MERCHANT_TRIM_CHARS = charArrayOf(
            '，', ',', '。', '.', '；', ';', '：', ':', '、', '-', '~', '#', '!', '?',
            '"', '\'', '【', '】', '「', '」', '(', ')', '（', '）'
        )
    }
}
