package com.autoledger.app.transfer

import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.LedgerRepositoryContract
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant

/**
 * 全量备份 / 恢复：一个 JSON 文件装下整个账本。
 *
 * 为什么用 Android 自带的 `org.json` 而不是 Gson / kotlinx.serialization：
 * 备份是低频操作，不值得为它引入新依赖、新混淆规则和新版本冲突；`org.json` 从 API 1 就在，
 * 而且能容忍字段缺失（`optXxx` 系列），正好符合「旧备份也要能恢复」的需求。
 *
 * 恢复策略是**幂等合并**而不是整表覆盖 —— 用户可能只是想从旧手机把数据搬到新手机，
 * 而新手机上已经有几天的新账：
 *
 *  - 账本 / 账户 / 自定义分类 / 规则 / 预算 / 周期模板：按 id 优先、其次按名字判重，已有的跳过
 *  - 账单：指纹或「时间 + 金额 + 商户」命中即跳过（见 [DuplicateIndex]）
 *  - 所有外键（`ledgerId` / `accountId` / `categoryId`）经过 id 映射表重写，
 *    导入后不会指向不存在的行
 */
class JsonBackupManager(private val repository: LedgerRepositoryContract) {

    // ------------------------------------------------------------------ 导出

    /** 导出整库 JSON 文本（缩进 2 空格，方便用户自己 diff 或手工改）。 */
    suspend fun exportBackupJson(): String {
        val ledgers = repository.getAllLedgers()
        val accounts = repository.getAllAccounts()
        val categories = repository.getAllCategories()
        val rules = repository.getAllRules()
        val budgets = repository.getAllCategoryBudgets()
        val templates = repository.getAllRecurringTemplates()
        val transactions = repository.getAllTransactions()

        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("exportedAt", Instant.ofEpochMilli(System.currentTimeMillis()).toString())
        root.put("app", APP_NAME)

        val ledgerArray = JSONArray()
        ledgers.forEach { ledgerArray.put(it.toJson()) }
        root.put("ledgers", ledgerArray)

        val accountArray = JSONArray()
        accounts.forEach { accountArray.put(it.toJson()) }
        root.put("accounts", accountArray)

        val categoryArray = JSONArray()
        categories.forEach { categoryArray.put(it.toJson()) }
        root.put("categories", categoryArray)

        val ruleArray = JSONArray()
        rules.forEach { ruleArray.put(it.toJson()) }
        root.put("rules", ruleArray)

        val budgetArray = JSONArray()
        budgets.forEach { budgetArray.put(it.toJson()) }
        root.put("categoryBudgets", budgetArray)

        val templateArray = JSONArray()
        templates.forEach { templateArray.put(it.toJson()) }
        root.put("recurringTemplates", templateArray)

        val transactionArray = JSONArray()
        transactions.forEach { transactionArray.put(it.toJson()) }
        root.put("transactions", transactionArray)

        return root.toString(JSON_INDENT_SPACES)
    }

    // ------------------------------------------------------------------ 恢复

    /**
     * 从备份文本恢复数据。
     *
     * 不会因为某一段脏数据就整体放弃：字段缺失走默认值，未知枚举落回安全值，
     * 只有 JSON 本身坏掉或版本高于当前实现时才整体拒绝。
     *
     * @return 中文的人话总结，可直接展示在弹窗里
     */
    suspend fun restoreBackupJson(jsonText: String): String {
        val root = try {
            JSONObject(jsonText.removePrefix("\uFEFF").trim())
        } catch (e: JSONException) {
            return "恢复失败：备份内容不是合法的 JSON（${e.message}）"
        }

        val version = root.optInt("schemaVersion", 0)
        if (version <= 0) {
            return "恢复失败：备份缺少 schemaVersion 字段，可能不是 $APP_NAME 导出的文件"
        }
        if (version > SCHEMA_VERSION) {
            return "恢复失败：备份版本 $version 高于当前支持的最高版本 $SCHEMA_VERSION，请先升级 App"
        }

        return try {
            val counters = RestoreCounters()
            val ledgerMap = restoreLedgers(root.optJSONArray("ledgers"), counters)
            val accountMap = restoreAccounts(root.optJSONArray("accounts"), counters)
            val categoryMap = restoreCategories(root.optJSONArray("categories"), counters)
            restoreRules(root.optJSONArray("rules"), categoryMap, counters)
            restoreBudgets(root.optJSONArray("categoryBudgets"), categoryMap, ledgerMap, counters)
            restoreTemplates(
                root.optJSONArray("recurringTemplates"),
                categoryMap,
                accountMap,
                ledgerMap,
                counters
            )
            restoreTransactions(
                root.optJSONArray("transactions"),
                categoryMap,
                accountMap,
                ledgerMap,
                counters
            )
            buildSummary(counters)
        } catch (e: Exception) {
            "恢复中断：${e.message ?: e.javaClass.simpleName}"
        }
    }

    // ------------------------------------------------------------------ 各段恢复

    /** @return `备份里的 id -> 本地 id` */
    private suspend fun restoreLedgers(array: JSONArray?, counters: RestoreCounters): Map<Long, Long> {
        val mapping = HashMap<Long, Long>()
        if (array == null) return mapping
        val existing = repository.getAllLedgers()

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val originalId = json.optLong("id", 0L)
            val name = json.optString("name", "").ifBlank { "恢复的账本" }
            val match = existing.firstOrNull { it.id == originalId }
                ?: existing.firstOrNull { it.name == name }
            if (match != null) {
                mapping[originalId] = match.id
                continue
            }
            val insertedId = repository.insertLedger(
                LedgerBook(
                    id = originalId,
                    name = name,
                    description = json.optString("description", ""),
                    iconName = json.optString("iconName", "menu_book"),
                    colorHex = json.optLong("colorHex", DEFAULT_COLOR),
                    isDefault = json.optBoolean("isDefault", false)
                )
            )
            mapping[originalId] = if (insertedId > 0L) insertedId else originalId
            counters.ledgers++
        }
        return mapping
    }

    private suspend fun restoreAccounts(array: JSONArray?, counters: RestoreCounters): Map<Long, Long> {
        val mapping = HashMap<Long, Long>()
        if (array == null) return mapping
        val existing = repository.getAllAccounts()

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val originalId = json.optLong("id", 0L)
            val name = json.optString("name", "").ifBlank { "恢复的账户" }
            val match = existing.firstOrNull { it.id == originalId }
                ?: existing.firstOrNull { it.name == name }
            if (match != null) {
                mapping[originalId] = match.id
                continue
            }
            val insertedId = repository.insertAccount(
                Account(
                    id = originalId,
                    name = name,
                    type = enumOrDefault(json.optString("type", ""), AccountType.OTHER),
                    balanceCents = json.optLong("balanceCents", 0L),
                    creditLimitCents = json.optLong("creditLimitCents", 0L),
                    cardLast4 = json.optNullableString("cardLast4"),
                    colorHex = json.optLong("colorHex", DEFAULT_COLOR),
                    includeInNetWorth = json.optBoolean("includeInNetWorth", true),
                    sortOrder = json.optInt("sortOrder", 0)
                )
            )
            mapping[originalId] = if (insertedId > 0L) insertedId else originalId
            counters.accounts++
        }
        return mapping
    }

    /**
     * 分类：内置分类只做 id 映射（它们由数据库种子负责，不重复插入），
     * 用户自建分类才真正写库。
     */
    private suspend fun restoreCategories(array: JSONArray?, counters: RestoreCounters): Map<Long, Long> {
        val mapping = HashMap<Long, Long>()
        if (array == null) return mapping
        val existing = repository.getAllCategories()

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val originalId = json.optLong("id", 0L)
            val name = json.optString("name", "").ifBlank { "恢复的分类" }
            val builtIn = json.optBoolean("isBuiltIn", false)

            val match = existing.firstOrNull { it.id == originalId }
                ?: existing.firstOrNull { it.name == name }
            if (match != null) {
                mapping[originalId] = match.id
                continue
            }
            if (builtIn) {
                // 内置分类缺失由 LedgerRepository.ensureSeeded() 负责补，这里不造重复行
                continue
            }
            val insertedId = repository.insertCategory(
                Category(
                    id = originalId,
                    name = name,
                    iconName = json.optString("iconName", "category"),
                    colorHex = json.optLong("colorHex", DEFAULT_COLOR),
                    type = enumOrDefault(json.optString("type", ""), TransactionType.EXPENSE),
                    sortOrder = json.optInt("sortOrder", 0),
                    isBuiltIn = false
                )
            )
            mapping[originalId] = if (insertedId > 0L) insertedId else originalId
            counters.categories++
        }
        return mapping
    }

    private suspend fun restoreRules(
        array: JSONArray?,
        categoryMap: Map<Long, Long>,
        counters: RestoreCounters
    ) {
        if (array == null) return
        val existing = repository.getAllRules()
        val seen = existing.mapTo(mutableSetOf()) { it.dedupeKey() }

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val keyword = json.optString("keyword", "")
            if (keyword.isBlank()) continue

            val categoryId = categoryMap[json.optLong("categoryId", 0L)] ?: json.optLong("categoryId", 0L)
            val channelFilter = json.optNullableString("channelFilter")
                ?.let { enumOrDefault(it, PaymentChannel.OTHER_APP) }
            val rule = ClassificationRule(
                keyword = keyword,
                matchType = enumOrDefault(json.optString("matchType", ""), RuleMatchType.CONTAINS),
                categoryId = categoryId,
                channelFilter = channelFilter,
                priority = json.optInt("priority", 100),
                enabled = json.optBoolean("enabled", true)
            )
            if (!seen.add(rule.dedupeKey())) continue

            repository.insertRule(rule)
            counters.rules++
        }
    }

    private suspend fun restoreBudgets(
        array: JSONArray?,
        categoryMap: Map<Long, Long>,
        ledgerMap: Map<Long, Long>,
        counters: RestoreCounters
    ) {
        if (array == null) return
        val existing = repository.getAllCategoryBudgets()

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val rawCategoryId = json.optLong("categoryId", 0L)
            val categoryId = categoryMap[rawCategoryId] ?: rawCategoryId
            val rawLedgerId = json.optLong("ledgerId", DEFAULT_LEDGER_ID)
            val ledgerId = ledgerMap[rawLedgerId] ?: rawLedgerId
            val limitCents = json.optLong("monthlyLimitCents", 0L)

            val match = existing.firstOrNull { it.categoryId == categoryId && it.ledgerId == ledgerId }
            if (match != null) {
                if (match.monthlyLimitCents != limitCents) {
                    repository.upsertCategoryBudget(match.copy(monthlyLimitCents = limitCents))
                }
                continue
            }
            repository.upsertCategoryBudget(
                CategoryBudget(categoryId = categoryId, ledgerId = ledgerId, monthlyLimitCents = limitCents)
            )
            counters.budgets++
        }
    }

    private suspend fun restoreTemplates(
        array: JSONArray?,
        categoryMap: Map<Long, Long>,
        accountMap: Map<Long, Long>,
        ledgerMap: Map<Long, Long>,
        counters: RestoreCounters
    ) {
        if (array == null) return
        val existing = repository.getAllRecurringTemplates()

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val name = json.optString("name", "")
            if (name.isBlank()) continue

            val frequency = enumOrDefault(
                json.optString("frequency", ""),
                RecurrenceFrequency.MONTHLY
            )
            val match = existing.firstOrNull { it.name == name && it.frequency == frequency }
            if (match != null) continue

            val rawCategoryId = json.optLong("categoryId", 0L)
            val rawAccountId = json.optLong("accountId", 0L)
            val rawLedgerId = json.optLong("ledgerId", DEFAULT_LEDGER_ID)

            repository.insertRecurringTemplate(
                RecurringTemplate(
                    name = name,
                    amountCents = json.optLong("amountCents", 0L),
                    type = enumOrDefault(json.optString("type", ""), TransactionType.EXPENSE),
                    categoryId = categoryMap[rawCategoryId] ?: rawCategoryId,
                    accountId = accountMap[rawAccountId] ?: json.optNullableLong("accountId"),
                    ledgerId = ledgerMap[rawLedgerId] ?: rawLedgerId,
                    channel = enumOrDefault(json.optString("channel", ""), PaymentChannel.MANUAL),
                    frequency = frequency,
                    dayOfPeriod = json.optInt("dayOfPeriod", 1),
                    nextRunEpochDay = json.optLong("nextRunEpochDay", 0L),
                    note = json.optString("note", ""),
                    enabled = json.optBoolean("enabled", true)
                )
            )
            counters.recurring++
        }
    }

    private suspend fun restoreTransactions(
        array: JSONArray?,
        categoryMap: Map<Long, Long>,
        accountMap: Map<Long, Long>,
        ledgerMap: Map<Long, Long>,
        counters: RestoreCounters
    ) {
        if (array == null) return
        val duplicates = DuplicateIndex(repository.getAllTransactions())

        for (index in 0 until array.length()) {
            val json = array.optJSONObject(index) ?: continue
            val timestamp = json.optLong("timestamp", 0L)
            val amountCents = json.optLong("amountCents", 0L)
            val merchant = json.optString("merchant", "")
            val fingerprint = json.optString("fingerprint", "")

            if (duplicates.contains(timestamp, amountCents, merchant, fingerprint)) {
                counters.skippedTransactions++
                continue
            }

            val rawCategoryId = json.optLong("categoryId", 0L)
            val rawAccountId = json.optLong("accountId", 0L)
            val rawToAccountId = json.optLong("toAccountId", 0L)
            val rawLedgerId = json.optLong("ledgerId", DEFAULT_LEDGER_ID)

            repository.insertTransaction(
                Transaction(
                    amountCents = amountCents,
                    type = enumOrDefault(json.optString("type", ""), TransactionType.EXPENSE),
                    categoryId = categoryMap[rawCategoryId] ?: rawCategoryId,
                    categoryName = json.optString("categoryName", ""),
                    categoryColorHex = json.optLong("categoryColorHex", DEFAULT_CATEGORY_COLOR),
                    categoryIcon = json.optString("categoryIcon", "category"),
                    merchant = merchant,
                    channel = enumOrDefault(json.optString("channel", ""), PaymentChannel.MANUAL),
                    source = enumOrDefault(json.optString("source", ""), CaptureSource.MANUAL),
                    accountName = json.optString("accountName", ""),
                    cardLast4 = json.optNullableString("cardLast4"),
                    rawText = json.optString("rawText", ""),
                    note = json.optString("note", ""),
                    timestamp = timestamp,
                    isConfirmed = json.optBoolean("isConfirmed", true),
                    fingerprint = fingerprint,
                    ledgerId = ledgerMap[rawLedgerId] ?: rawLedgerId,
                    accountId = accountMap[rawAccountId] ?: json.optNullableLong("accountId"),
                    toAccountId = accountMap[rawToAccountId] ?: json.optNullableLong("toAccountId"),
                    tags = json.optJSONArray("tags").toStringList(),
                    reimbursementStatus = enumOrDefault(
                        json.optString("reimbursementStatus", ""),
                        ReimbursementStatus.NONE
                    )
                )
            )
            duplicates.add(timestamp, amountCents, merchant, fingerprint)
            counters.transactions++
        }
    }

    // ------------------------------------------------------------------ 汇总文案

    private fun buildSummary(counters: RestoreCounters): String {
        val parts = mutableListOf<String>()
        if (counters.ledgers > 0) parts.add("${counters.ledgers} 个账本")
        if (counters.accounts > 0) parts.add("${counters.accounts} 个账户")
        if (counters.categories > 0) parts.add("${counters.categories} 个分类")
        if (counters.rules > 0) parts.add("${counters.rules} 条规则")
        if (counters.budgets > 0) parts.add("${counters.budgets} 个预算")
        if (counters.recurring > 0) parts.add("${counters.recurring} 个周期模板")
        if (counters.transactions > 0) parts.add("${counters.transactions} 条账单")

        if (parts.isEmpty()) {
            val suffix = if (counters.skippedTransactions > 0) {
                "（跳过 ${counters.skippedTransactions} 条重复账单）"
            } else {
                ""
            }
            return "备份已检查：没有需要恢复的新数据$suffix"
        }

        val builder = StringBuilder("已恢复 ")
        builder.append(parts.joinToString("、"))
        if (counters.skippedTransactions > 0) {
            builder.append("，跳过 ${counters.skippedTransactions} 条重复账单")
        }
        return builder.toString()
    }

    // ------------------------------------------------------------------ 序列化细节

    private fun LedgerBook.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("iconName", iconName)
        put("colorHex", colorHex)
        put("isDefault", isDefault)
    }

    private fun Account.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("type", type.name)
        put("balanceCents", balanceCents)
        put("creditLimitCents", creditLimitCents)
        put("cardLast4", cardLast4 ?: JSONObject.NULL)
        put("colorHex", colorHex)
        put("includeInNetWorth", includeInNetWorth)
        put("sortOrder", sortOrder)
    }

    private fun Category.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("iconName", iconName)
        put("colorHex", colorHex)
        put("type", type.name)
        put("sortOrder", sortOrder)
        put("isBuiltIn", isBuiltIn)
    }

    private fun ClassificationRule.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("keyword", keyword)
        put("matchType", matchType.name)
        put("categoryId", categoryId)
        put("channelFilter", channelFilter?.name ?: JSONObject.NULL)
        put("priority", priority)
        put("enabled", enabled)
    }

    private fun CategoryBudget.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("categoryId", categoryId)
        put("ledgerId", ledgerId)
        put("monthlyLimitCents", monthlyLimitCents)
    }

    private fun RecurringTemplate.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("amountCents", amountCents)
        put("type", type.name)
        put("categoryId", categoryId)
        put("accountId", accountId ?: JSONObject.NULL)
        put("ledgerId", ledgerId)
        put("channel", channel.name)
        put("frequency", frequency.name)
        put("dayOfPeriod", dayOfPeriod)
        put("nextRunEpochDay", nextRunEpochDay)
        put("note", note)
        put("enabled", enabled)
    }

    private fun Transaction.toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("amountCents", amountCents)
        put("type", type.name)
        put("categoryId", categoryId)
        put("categoryName", categoryName)
        put("categoryColorHex", categoryColorHex)
        put("categoryIcon", categoryIcon)
        put("merchant", merchant)
        put("channel", channel.name)
        put("source", source.name)
        put("accountName", accountName)
        put("cardLast4", cardLast4 ?: JSONObject.NULL)
        put("rawText", rawText)
        put("note", note)
        put("timestamp", timestamp)
        put("isConfirmed", isConfirmed)
        put("fingerprint", fingerprint)
        put("ledgerId", ledgerId)
        put("accountId", accountId ?: JSONObject.NULL)
        put("toAccountId", toAccountId ?: JSONObject.NULL)

        val tagArray = JSONArray()
        tags.forEach { tagArray.put(it) }
        put("tags", tagArray)

        put("reimbursementStatus", reimbursementStatus.name)
    }

    /** 规则去重键：关键字 + 目标分类 + 通道限定。 */
    private fun ClassificationRule.dedupeKey(): String =
        keyword.trim() + "#" + categoryId + "#" + (channelFilter?.name ?: "-")

    /** 缺失 / 显式 `null` 都返回 `null`，避免把 `0` 当成合法值。 */
    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return optLong(key)
    }

    /** 「空字符串」也当没有，`cardLast4 = ""` 不该变成空尾号。 */
    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key, "")
        return value.ifBlank { null }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val result = mutableListOf<String>()
        for (index in 0 until length()) {
            val value = optString(index, "")
            if (value.isNotBlank()) result.add(value)
        }
        return result
    }

    /** 未知 / 缺失的枚举值落回安全默认值，脏备份不会让整次恢复失败。 */
    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, fallback: T): T {
        val text = name.trim()
        if (text.isEmpty()) return fallback
        return try {
            enumValueOf<T>(text)
        } catch (e: IllegalArgumentException) {
            fallback
        }
    }

    /** 恢复过程中的计数器，最后拼成一句中文总结。 */
    private class RestoreCounters {
        var ledgers: Int = 0
        var accounts: Int = 0
        var categories: Int = 0
        var rules: Int = 0
        var budgets: Int = 0
        var recurring: Int = 0
        var transactions: Int = 0
        var skippedTransactions: Int = 0
    }

    companion object {

        const val SCHEMA_VERSION: Int = 1

        const val APP_NAME: String = "YiBi"

        private const val JSON_INDENT_SPACES = 2

        private const val DEFAULT_LEDGER_ID = 1L

        private const val DEFAULT_COLOR: Long = 0xFF00897B

        private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B
    }
}
