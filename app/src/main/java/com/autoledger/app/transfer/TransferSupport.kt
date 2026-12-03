package com.autoledger.app.transfer

import com.autoledger.app.model.Transaction

/**
 * 导入 / 恢复流程共用的比较工具。
 *
 * 微信、支付宝、YiBi 自己导出的 CSV 对「同一条账单」的描述方式并不一致：
 *  - 微信写 `瑞幸咖啡` + 商品 `生椰拿铁`
 *  - 支付宝写 `瑞幸咖啡` + 商品说明 `生椰拿铁`
 *  - 本 App 导出的是 `瑞幸咖啡·生椰拿铁`
 *  - 通知监听落库的可能是 `瑞幸咖啡`
 *
 * 因此判重不能只做字符串全等，要先归一化再判断「互相包含」。
 */

/**
 * 商户名归一化：去掉空白与全部标点，只保留字母 / 数字，并统一成小写。
 *
 * `"瑞幸咖啡·生椰拿铁"` -> `"瑞幸咖啡生椰拿铁"`；`"7-11 便利店"` -> `"711便利店"`。
 */
internal fun normalizeMerchantText(raw: String): String {
    val builder = StringBuilder(raw.length)
    for (ch in raw) {
        if (ch.isLetterOrDigit()) {
            builder.append(ch.lowercaseChar())
        }
    }
    return builder.toString()
}

/**
 * 两个商户名是否指同一家。
 *
 * 归一化后相等，或一方包含另一方，都算同一家（`瑞幸咖啡` ⊂ `瑞幸咖啡·生椰拿铁`）。
 * 空名字永远不相等，避免把所有「未知商户」合并成一条。
 */
internal fun merchantsRelated(a: String, b: String): Boolean {
    val left = normalizeMerchantText(a)
    val right = normalizeMerchantText(b)
    if (left.isEmpty() || right.isEmpty()) return false
    if (left == right) return true
    return left.contains(right) || right.contains(left)
}

/**
 * 判重索引：`指纹精确命中` 或 `时间 + 金额 + 商户` 命中即视为重复。
 *
 * 为什么两个维度都要：
 *  - 指纹（`DeduplicationEngine` 生成）能挡住「同一份账单重复导入两次」
 *  - 时间 + 金额 + 商户能挡住「先由通知监听着库、后来又被 CSV 导入」这种指纹不同的情况
 *
 * 商户比较放在 `时间 + 金额` 分桶之后，避免 O(n²) 全表比对。
 */
internal class DuplicateIndex(seed: List<Transaction> = emptyList()) {

    private val fingerprints: MutableSet<String> = HashSet()

    /** `时间#金额` -> 该组合下已存在的商户名（正常只有 1 个，同价重复消费时会有多个）。 */
    private val merchantsByStampAmount: MutableMap<String, MutableList<String>> = HashMap()

    init {
        seed.forEach { add(it.timestamp, it.amountCents, it.merchant, it.fingerprint) }
    }

    /** 是否已存在同一笔账单。 */
    fun contains(timestamp: Long, amountCents: Long, merchant: String, fingerprint: String): Boolean {
        val normalized = fingerprint.trim()
        if (normalized.isNotEmpty() && fingerprints.contains(normalized)) return true
        val known = merchantsByStampAmount[bucketKey(timestamp, amountCents)] ?: return false
        return known.any { merchantsRelated(it, merchant) }
    }

    /** 把刚导入 / 刚恢复的一条记录登记进索引，同一次导入里的重复行也能被挡住。 */
    fun add(timestamp: Long, amountCents: Long, merchant: String, fingerprint: String) {
        val normalized = fingerprint.trim()
        if (normalized.isNotEmpty()) {
            fingerprints.add(normalized)
        }
        merchantsByStampAmount.getOrPut(bucketKey(timestamp, amountCents)) { mutableListOf() }.add(merchant)
    }

    private fun bucketKey(timestamp: Long, amountCents: Long): String =
        timestamp.toString() + "#" + amountCents
}
