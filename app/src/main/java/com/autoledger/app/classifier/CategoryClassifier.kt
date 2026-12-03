package com.autoledger.app.classifier

import com.autoledger.app.model.Category
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.TransactionType

/**
 * 分类结果。
 *
 * @param categoryId 命中的分类 id
 * @param categoryName 分类名（与 [Category.name] 一致）
 * @param ruleDescription 人话版的命中理由，直接展示在「试算」页面
 */
data class ClassificationResult(
    val categoryId: Long,
    val categoryName: String,
    val ruleDescription: String
)

/**
 * 内置词条：关键字 -> 分类名。
 *
 * 用「分类名」而不是 id，是为了让分类表由数据库（或用户）决定 id，本类保持纯函数、无依赖。
 */
data class BuiltInRule(
    val keyword: String,
    val categoryName: String
)

/**
 * 三级分类器。
 *
 * **第一级 · 用户自定义规则**
 *  [ClassificationRule] 按 `priority` 升序（数字越小越优先）逐条尝试，支持
 *  `CONTAINS` / `REGEX` / `EXACT` 三种匹配，并可带 `channelFilter` 限定支付通道。
 *
 * **第二级 · 内置中文商户词典**
 *  15 个标准分类、约 350 个真实商户名与关键词（美团、饿了么、瑞幸、星巴克、滴滴、12306、
 *  中石化、京东、淘宝、拼多多、山姆、盒马、国家电网、中国移动、Steam、工资、退款 …）。
 *  按「关键字长度倒序」匹配，保证 `美团外卖` 先于 `美团`、`余额宝转出` 先于 `余额宝` 命中。
 *  命中分类的 [Category.type] 必须与账单方向一致，否则继续找下一条（避免把「退款」这类
 *  收入词条套到支出上）。
 *
 * **第三级 · 兜底**
 *  `其他支出` / `其他收入` / `内部转账`；分类表里没有这些名字时，退化为「第一个同类型分类」，
 *  再退化到「第一个分类」，最后退化到 id = -1 的虚拟分类。
 *
 * 无状态、线程安全。
 */
class CategoryClassifier {

    /**
     * 给一笔已解析的账单分类。
     *
     * @param bill 解析结果，取 [ParsedBill.merchant] 与 [ParsedBill.note] 作为匹配文本
     * @param categories 当前分类表（通常来自 `LedgerRepositoryContract.getAllCategories()`）
     * @param userRules 用户自定义规则（顺序无所谓，内部会按 priority 升序排序）
     */
    fun classify(
        bill: ParsedBill,
        categories: List<Category>,
        userRules: List<ClassificationRule>
    ): ClassificationResult {
        val target = buildSearchText(bill)
        val categoryById = categories.associateBy { it.id }
        val categoryByName = categories.associateBy { it.name }

        // ---------- 第一级：用户规则 ----------
        val orderedRules = userRules
            .filter { it.enabled && it.keyword.isNotBlank() }
            .sortedBy { it.priority }

        for (rule in orderedRules) {
            if (rule.channelFilter != null && rule.channelFilter != bill.channel) continue
            if (!ruleMatches(rule, target)) continue
            val category = categoryById[rule.categoryId] ?: continue
            return ClassificationResult(
                categoryId = category.id,
                categoryName = category.name,
                ruleDescription = "用户规则#${rule.id}：${matchTypeLabel(rule.matchType)}" +
                    "「${rule.keyword}」→ ${category.name}"
            )
        }

        // ---------- 第二级：内置词典 ----------
        for (rule in SORTED_BUILT_IN_RULES) {
            if (!target.contains(rule.keyword, ignoreCase = true)) continue
            val category = categoryByName[rule.categoryName] ?: continue
            if (category.type != bill.type) continue
            return ClassificationResult(
                categoryId = category.id,
                categoryName = category.name,
                ruleDescription = "内置词典：「${rule.keyword}」→ ${category.name}"
            )
        }

        // ---------- 第三级：兜底 ----------
        return fallback(bill.type, categories)
    }

    // ------------------------------------------------------------------ 匹配

    private fun buildSearchText(bill: ParsedBill): String {
        val merchant = bill.merchant.trim()
        val note = bill.note.trim()
        return when {
            merchant.isEmpty() && note.isEmpty() -> ""
            merchant.isEmpty() -> note
            note.isEmpty() -> merchant
            else -> "$merchant $note"
        }
    }

    private fun ruleMatches(rule: ClassificationRule, target: String): Boolean {
        val keyword = rule.keyword.trim()
        if (keyword.isEmpty() || target.isEmpty()) return false
        return when (rule.matchType) {
            RuleMatchType.CONTAINS -> target.contains(keyword, ignoreCase = true)
            RuleMatchType.EXACT -> exactMatch(target, keyword)
            RuleMatchType.REGEX -> regexMatch(target, keyword)
        }
    }

    private fun exactMatch(target: String, keyword: String): Boolean {
        if (target.equals(keyword, ignoreCase = true)) return true
        return target.split(' ', '\u3000').any { it.equals(keyword, ignoreCase = true) }
    }

    private fun regexMatch(target: String, pattern: String): Boolean = try {
        Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(target)
    } catch (e: IllegalArgumentException) {
        false
    }

    private fun matchTypeLabel(matchType: RuleMatchType): String = when (matchType) {
        RuleMatchType.CONTAINS -> "包含"
        RuleMatchType.REGEX -> "正则"
        RuleMatchType.EXACT -> "精确"
    }

    // ------------------------------------------------------------------ 兜底

    private fun fallback(type: TransactionType, categories: List<Category>): ClassificationResult {
        val preferredName = when (type) {
            TransactionType.EXPENSE -> NAME_OTHER_EXPENSE
            TransactionType.INCOME -> NAME_OTHER_INCOME
            TransactionType.TRANSFER -> NAME_TRANSFER
        }

        categories.firstOrNull { it.name == preferredName }?.let { category ->
            return ClassificationResult(
                categoryId = category.id,
                categoryName = category.name,
                ruleDescription = "类型兜底：${typeLabel(type)} → ${category.name}"
            )
        }

        categories.firstOrNull { it.type == type }?.let { category ->
            return ClassificationResult(
                categoryId = category.id,
                categoryName = category.name,
                ruleDescription = "类型兜底：${typeLabel(type)} → 首个同类型分类「${category.name}」"
            )
        }

        categories.firstOrNull()?.let { category ->
            return ClassificationResult(
                categoryId = category.id,
                categoryName = category.name,
                ruleDescription = "无匹配分类，默认使用「${category.name}」"
            )
        }

        return ClassificationResult(
            categoryId = UNCATEGORIZED_ID,
            categoryName = preferredName,
            ruleDescription = "分类表为空，使用虚拟分类「$preferredName」"
        )
    }

    private fun typeLabel(type: TransactionType): String = when (type) {
        TransactionType.EXPENSE -> "支出"
        TransactionType.INCOME -> "收入"
        TransactionType.TRANSFER -> "转账"
    }

    companion object {

        const val UNCATEGORIZED_ID: Long = -1L

        const val NAME_OTHER_EXPENSE: String = "其他支出"
        const val NAME_OTHER_INCOME: String = "其他收入"
        const val NAME_TRANSFER: String = "内部转账"

        // -------------------------------------------------------------- 内置词典

        /** 内置词库：关键字 -> 分类名。 */
        val BUILT_IN_RULES: List<BuiltInRule> = buildList {
            // 餐饮美食 ----------------------------------------------------
            add(BuiltInRule("美团外卖", "餐饮美食"))
            add(BuiltInRule("饿了么", "餐饮美食"))
            add(BuiltInRule("瑞幸咖啡", "餐饮美食"))
            add(BuiltInRule("瑞幸", "餐饮美食"))
            add(BuiltInRule("星巴克", "餐饮美食"))
            add(BuiltInRule("蜜雪冰城", "餐饮美食"))
            add(BuiltInRule("霸王茶姬", "餐饮美食"))
            add(BuiltInRule("肯德基", "餐饮美食"))
            add(BuiltInRule("麦当劳", "餐饮美食"))
            add(BuiltInRule("汉堡王", "餐饮美食"))
            add(BuiltInRule("必胜客", "餐饮美食"))
            add(BuiltInRule("海底捞", "餐饮美食"))
            add(BuiltInRule("沙县小吃", "餐饮美食"))
            add(BuiltInRule("兰州拉面", "餐饮美食"))
            add(BuiltInRule("华莱士", "餐饮美食"))
            add(BuiltInRule("茶百道", "餐饮美食"))
            add(BuiltInRule("古茗", "餐饮美食"))
            add(BuiltInRule("沪上阿姨", "餐饮美食"))
            add(BuiltInRule("喜茶", "餐饮美食"))
            add(BuiltInRule("奈雪的茶", "餐饮美食"))
            add(BuiltInRule("库迪咖啡", "餐饮美食"))
            add(BuiltInRule("塔斯汀", "餐饮美食"))
            add(BuiltInRule("老乡鸡", "餐饮美食"))
            add(BuiltInRule("外婆家", "餐饮美食"))
            add(BuiltInRule("西贝", "餐饮美食"))
            add(BuiltInRule("吉野家", "餐饮美食"))
            add(BuiltInRule("真功夫", "餐饮美食"))
            add(BuiltInRule("麻辣烫", "餐饮美食"))
            add(BuiltInRule("酸菜鱼", "餐饮美食"))
            add(BuiltInRule("食堂", "餐饮美食"))
            add(BuiltInRule("快餐", "餐饮美食"))
            add(BuiltInRule("火锅", "餐饮美食"))
            add(BuiltInRule("烧烤", "餐饮美食"))
            add(BuiltInRule("咖啡", "餐饮美食"))
            add(BuiltInRule("奶茶", "餐饮美食"))
            add(BuiltInRule("早餐", "餐饮美食"))
            add(BuiltInRule("午餐", "餐饮美食"))
            add(BuiltInRule("晚餐", "餐饮美食"))
            add(BuiltInRule("夜宵", "餐饮美食"))
            add(BuiltInRule("外卖", "餐饮美食"))
            add(BuiltInRule("餐饮", "餐饮美食"))
            add(BuiltInRule("餐厅", "餐饮美食"))
            add(BuiltInRule("面馆", "餐饮美食"))
            add(BuiltInRule("面包", "餐饮美食"))
            add(BuiltInRule("蛋糕", "餐饮美食"))
            add(BuiltInRule("甜品", "餐饮美食"))

            // 交通出行 ----------------------------------------------------
            add(BuiltInRule("滴滴出行", "交通出行"))
            add(BuiltInRule("滴滴", "交通出行"))
            add(BuiltInRule("高德打车", "交通出行"))
            add(BuiltInRule("高德", "交通出行"))
            add(BuiltInRule("12306", "交通出行"))
            add(BuiltInRule("地铁", "交通出行"))
            add(BuiltInRule("公交", "交通出行"))
            add(BuiltInRule("铁路", "交通出行"))
            add(BuiltInRule("高铁", "交通出行"))
            add(BuiltInRule("火车票", "交通出行"))
            add(BuiltInRule("机票", "交通出行"))
            add(BuiltInRule("南方航空", "交通出行"))
            add(BuiltInRule("中国国航", "交通出行"))
            add(BuiltInRule("东方航空", "交通出行"))
            add(BuiltInRule("春秋航空", "交通出行"))
            add(BuiltInRule("中国石化", "交通出行"))
            add(BuiltInRule("中石化", "交通出行"))
            add(BuiltInRule("中国石油", "交通出行"))
            add(BuiltInRule("中石油", "交通出行"))
            add(BuiltInRule("加油站", "交通出行"))
            add(BuiltInRule("加油", "交通出行"))
            add(BuiltInRule("停车费", "交通出行"))
            add(BuiltInRule("停车", "交通出行"))
            add(BuiltInRule("高速通行", "交通出行"))
            add(BuiltInRule("过路费", "交通出行"))
            add(BuiltInRule("ETC", "交通出行"))
            add(BuiltInRule("出租车", "交通出行"))
            add(BuiltInRule("打车", "交通出行"))
            add(BuiltInRule("共享单车", "交通出行"))
            add(BuiltInRule("哈啰", "交通出行"))
            add(BuiltInRule("美团单车", "交通出行"))
            add(BuiltInRule("青桔", "交通出行"))
            add(BuiltInRule("曹操出行", "交通出行"))
            add(BuiltInRule("T3出行", "交通出行"))
            add(BuiltInRule("首汽约车", "交通出行"))
            add(BuiltInRule("交通卡", "交通出行"))
            add(BuiltInRule("深圳通", "交通出行"))
            add(BuiltInRule("岭南通", "交通出行"))

            // 购物消费 ----------------------------------------------------
            add(BuiltInRule("京东商城", "购物消费"))
            add(BuiltInRule("京东", "购物消费"))
            add(BuiltInRule("淘宝", "购物消费"))
            add(BuiltInRule("天猫", "购物消费"))
            add(BuiltInRule("拼多多", "购物消费"))
            add(BuiltInRule("唯品会", "购物消费"))
            add(BuiltInRule("抖音商城", "购物消费"))
            add(BuiltInRule("小红书", "购物消费"))
            add(BuiltInRule("苏宁易购", "购物消费"))
            add(BuiltInRule("得物", "购物消费"))
            add(BuiltInRule("闲鱼", "购物消费"))
            add(BuiltInRule("网易严选", "购物消费"))
            add(BuiltInRule("优衣库", "购物消费"))
            add(BuiltInRule("耐克", "购物消费"))
            add(BuiltInRule("阿迪达斯", "购物消费"))
            add(BuiltInRule("李宁", "购物消费"))
            add(BuiltInRule("安踏", "购物消费"))
            add(BuiltInRule("京东到家", "购物消费"))
            add(BuiltInRule("商场", "购物消费"))
            add(BuiltInRule("百货", "购物消费"))
            add(BuiltInRule("奥特莱斯", "购物消费"))
            add(BuiltInRule("免税店", "购物消费"))
            add(BuiltInRule("直播间", "购物消费"))
            add(BuiltInRule("网购", "购物消费"))
            add(BuiltInRule("电商", "购物消费"))
            add(BuiltInRule("服饰", "购物消费"))
            add(BuiltInRule("鞋包", "购物消费"))
            add(BuiltInRule("化妆品", "购物消费"))
            add(BuiltInRule("数码", "购物消费"))

            // 日用百货 ----------------------------------------------------
            add(BuiltInRule("便利店", "日用百货"))
            add(BuiltInRule("7-11", "日用百货"))
            add(BuiltInRule("全家", "日用百货"))
            add(BuiltInRule("罗森", "日用百货"))
            add(BuiltInRule("美宜佳", "日用百货"))
            add(BuiltInRule("沃尔玛", "日用百货"))
            add(BuiltInRule("永辉超市", "日用百货"))
            add(BuiltInRule("永辉", "日用百货"))
            add(BuiltInRule("盒马鲜生", "日用百货"))
            add(BuiltInRule("盒马", "日用百货"))
            add(BuiltInRule("山姆会员店", "日用百货"))
            add(BuiltInRule("山姆", "日用百货"))
            add(BuiltInRule("大润发", "日用百货"))
            add(BuiltInRule("华润万家", "日用百货"))
            add(BuiltInRule("物美", "日用百货"))
            add(BuiltInRule("家乐福", "日用百货"))
            add(BuiltInRule("超市", "日用百货"))
            add(BuiltInRule("菜市场", "日用百货"))
            add(BuiltInRule("生鲜", "日用百货"))
            add(BuiltInRule("多多买菜", "日用百货"))
            add(BuiltInRule("叮咚买菜", "日用百货"))
            add(BuiltInRule("美团买菜", "日用百货"))
            add(BuiltInRule("名创优品", "日用百货"))
            add(BuiltInRule("无印良品", "日用百货"))
            add(BuiltInRule("屈臣氏", "日用百货"))
            add(BuiltInRule("日用品", "日用百货"))
            add(BuiltInRule("洗衣液", "日用百货"))

            // 休闲娱乐 ----------------------------------------------------
            add(BuiltInRule("Steam", "休闲娱乐"))
            add(BuiltInRule("腾讯视频", "休闲娱乐"))
            add(BuiltInRule("爱奇艺", "休闲娱乐"))
            add(BuiltInRule("优酷", "休闲娱乐"))
            add(BuiltInRule("芒果TV", "休闲娱乐"))
            add(BuiltInRule("哔哩哔哩", "休闲娱乐"))
            add(BuiltInRule("B站", "休闲娱乐"))
            add(BuiltInRule("网易云音乐", "休闲娱乐"))
            add(BuiltInRule("网易云", "休闲娱乐"))
            add(BuiltInRule("QQ音乐", "休闲娱乐"))
            add(BuiltInRule("酷狗音乐", "休闲娱乐"))
            add(BuiltInRule("喜马拉雅", "休闲娱乐"))
            add(BuiltInRule("王者荣耀", "休闲娱乐"))
            add(BuiltInRule("和平精英", "休闲娱乐"))
            add(BuiltInRule("原神", "休闲娱乐"))
            add(BuiltInRule("米哈游", "休闲娱乐"))
            add(BuiltInRule("游戏充值", "休闲娱乐"))
            add(BuiltInRule("网吧", "休闲娱乐"))
            add(BuiltInRule("KTV", "休闲娱乐"))
            add(BuiltInRule("电影票", "休闲娱乐"))
            add(BuiltInRule("电影", "休闲娱乐"))
            add(BuiltInRule("影城", "休闲娱乐"))
            add(BuiltInRule("万达影城", "休闲娱乐"))
            add(BuiltInRule("猫眼", "休闲娱乐"))
            add(BuiltInRule("淘票票", "休闲娱乐"))
            add(BuiltInRule("剧本杀", "休闲娱乐"))
            add(BuiltInRule("密室逃脱", "休闲娱乐"))
            add(BuiltInRule("台球", "休闲娱乐"))
            add(BuiltInRule("健身房", "休闲娱乐"))
            add(BuiltInRule("健身", "休闲娱乐"))
            add(BuiltInRule("演唱会", "休闲娱乐"))
            add(BuiltInRule("门票", "休闲娱乐"))
            add(BuiltInRule("迪士尼", "休闲娱乐"))
            add(BuiltInRule("环球影城", "休闲娱乐"))
            add(BuiltInRule("视频会员", "休闲娱乐"))
            add(BuiltInRule("会员充值", "休闲娱乐"))

            // 居住缴费 ----------------------------------------------------
            add(BuiltInRule("国家电网", "居住缴费"))
            add(BuiltInRule("网上国网", "居住缴费"))
            add(BuiltInRule("电费", "居住缴费"))
            add(BuiltInRule("水费", "居住缴费"))
            add(BuiltInRule("燃气费", "居住缴费"))
            add(BuiltInRule("燃气", "居住缴费"))
            add(BuiltInRule("天然气", "居住缴费"))
            add(BuiltInRule("物业费", "居住缴费"))
            add(BuiltInRule("物业", "居住缴费"))
            add(BuiltInRule("房租", "居住缴费"))
            add(BuiltInRule("租金", "居住缴费"))
            add(BuiltInRule("房贷", "居住缴费"))
            add(BuiltInRule("公积金", "居住缴费"))
            add(BuiltInRule("供暖费", "居住缴费"))
            add(BuiltInRule("暖气", "居住缴费"))
            add(BuiltInRule("自来水", "居住缴费"))
            add(BuiltInRule("水务", "居住缴费"))
            add(BuiltInRule("垃圾处理费", "居住缴费"))
            add(BuiltInRule("中介费", "居住缴费"))
            add(BuiltInRule("家政", "居住缴费"))
            add(BuiltInRule("维修费", "居住缴费"))

            // 医疗健康 ----------------------------------------------------
            add(BuiltInRule("医院", "医疗健康"))
            add(BuiltInRule("药房", "医疗健康"))
            add(BuiltInRule("药店", "医疗健康"))
            add(BuiltInRule("大参林", "医疗健康"))
            add(BuiltInRule("益丰药房", "医疗健康"))
            add(BuiltInRule("老百姓大药房", "医疗健康"))
            add(BuiltInRule("一心堂", "医疗健康"))
            add(BuiltInRule("诊所", "医疗健康"))
            add(BuiltInRule("门诊", "医疗健康"))
            add(BuiltInRule("挂号", "医疗健康"))
            add(BuiltInRule("体检", "医疗健康"))
            add(BuiltInRule("医疗", "医疗健康"))
            add(BuiltInRule("医保", "医疗健康"))
            add(BuiltInRule("牙科", "医疗健康"))
            add(BuiltInRule("口腔", "医疗健康"))
            add(BuiltInRule("眼科", "医疗健康"))
            add(BuiltInRule("疫苗", "医疗健康"))
            add(BuiltInRule("药品", "医疗健康"))
            add(BuiltInRule("卫生院", "医疗健康"))
            add(BuiltInRule("社区医院", "医疗健康"))
            add(BuiltInRule("微医", "医疗健康"))
            add(BuiltInRule("平安好医生", "医疗健康"))

            // 通讯网费 ----------------------------------------------------
            add(BuiltInRule("中国移动", "通讯网费"))
            add(BuiltInRule("中国联通", "通讯网费"))
            add(BuiltInRule("中国电信", "通讯网费"))
            add(BuiltInRule("移动营业厅", "通讯网费"))
            add(BuiltInRule("联通营业厅", "通讯网费"))
            add(BuiltInRule("电信营业厅", "通讯网费"))
            add(BuiltInRule("话费", "通讯网费"))
            add(BuiltInRule("流量充值", "通讯网费"))
            add(BuiltInRule("宽带费", "通讯网费"))
            add(BuiltInRule("宽带", "通讯网费"))
            add(BuiltInRule("手机充值", "通讯网费"))
            add(BuiltInRule("移动", "通讯网费"))
            add(BuiltInRule("联通", "通讯网费"))
            add(BuiltInRule("电信", "通讯网费"))
            add(BuiltInRule("5G套餐", "通讯网费"))
            add(BuiltInRule("校园网", "通讯网费"))
            add(BuiltInRule("短信费", "通讯网费"))

            // 学习教育 ----------------------------------------------------
            add(BuiltInRule("学费", "学习教育"))
            add(BuiltInRule("培训费", "学习教育"))
            add(BuiltInRule("培训", "学习教育"))
            add(BuiltInRule("网课", "学习教育"))
            add(BuiltInRule("猿辅导", "学习教育"))
            add(BuiltInRule("学而思", "学习教育"))
            add(BuiltInRule("新东方", "学习教育"))
            add(BuiltInRule("得到", "学习教育"))
            add(BuiltInRule("知识星球", "学习教育"))
            add(BuiltInRule("极客时间", "学习教育"))
            add(BuiltInRule("慕课", "学习教育"))
            add(BuiltInRule("课程", "学习教育"))
            add(BuiltInRule("教材", "学习教育"))
            add(BuiltInRule("书店", "学习教育"))
            add(BuiltInRule("当当", "学习教育"))
            add(BuiltInRule("图书", "学习教育"))
            add(BuiltInRule("考试费", "学习教育"))
            add(BuiltInRule("报名费", "学习教育"))
            add(BuiltInRule("驾校", "学习教育"))
            add(BuiltInRule("幼儿园", "学习教育"))
            add(BuiltInRule("学校", "学习教育"))
            add(BuiltInRule("教育", "学习教育"))

            // 金融理财 ----------------------------------------------------
            add(BuiltInRule("基金", "金融理财"))
            add(BuiltInRule("理财", "金融理财"))
            add(BuiltInRule("股票", "金融理财"))
            add(BuiltInRule("证券", "金融理财"))
            add(BuiltInRule("保险", "金融理财"))
            add(BuiltInRule("保费", "金融理财"))
            add(BuiltInRule("中国人寿", "金融理财"))
            add(BuiltInRule("平安保险", "金融理财"))
            add(BuiltInRule("车险", "金融理财"))
            add(BuiltInRule("定投", "金融理财"))
            add(BuiltInRule("定期存款", "金融理财"))
            add(BuiltInRule("国债", "金融理财"))
            add(BuiltInRule("黄金", "金融理财"))
            add(BuiltInRule("手续费", "金融理财"))
            add(BuiltInRule("信用卡还款", "金融理财"))
            add(BuiltInRule("花呗还款", "金融理财"))
            add(BuiltInRule("借呗", "金融理财"))
            add(BuiltInRule("贷款", "金融理财"))
            add(BuiltInRule("分期还款", "金融理财"))
            add(BuiltInRule("违约金", "金融理财"))
            add(BuiltInRule("余额宝", "金融理财"))

            // 人情往来 ----------------------------------------------------
            add(BuiltInRule("红包", "人情往来"))
            add(BuiltInRule("转账", "人情往来"))
            add(BuiltInRule("礼金", "人情往来"))
            add(BuiltInRule("份子钱", "人情往来"))
            add(BuiltInRule("随礼", "人情往来"))
            add(BuiltInRule("请客", "人情往来"))
            add(BuiltInRule("聚会", "人情往来"))
            add(BuiltInRule("生日", "人情往来"))
            add(BuiltInRule("结婚", "人情往来"))
            add(BuiltInRule("压岁钱", "人情往来"))
            add(BuiltInRule("微信红包", "人情往来"))
            add(BuiltInRule("支付宝红包", "人情往来"))
            add(BuiltInRule("人情", "人情往来"))
            add(BuiltInRule("探亲", "人情往来"))
            add(BuiltInRule("送礼", "人情往来"))

            // 工资薪酬 ----------------------------------------------------
            add(BuiltInRule("工资", "工资薪酬"))
            add(BuiltInRule("薪资", "工资薪酬"))
            add(BuiltInRule("代发工资", "工资薪酬"))
            add(BuiltInRule("奖金", "工资薪酬"))
            add(BuiltInRule("绩效", "工资薪酬"))
            add(BuiltInRule("报销", "工资薪酬"))
            add(BuiltInRule("补贴", "工资薪酬"))
            add(BuiltInRule("津贴", "工资薪酬"))
            add(BuiltInRule("提成", "工资薪酬"))
            add(BuiltInRule("薪酬", "工资薪酬"))
            add(BuiltInRule("劳务费", "工资薪酬"))
            add(BuiltInRule("年终奖", "工资薪酬"))
            add(BuiltInRule("十三薪", "工资薪酬"))
            add(BuiltInRule("分红", "工资薪酬"))

            // 兼职理财 ----------------------------------------------------
            add(BuiltInRule("兼职", "兼职理财"))
            add(BuiltInRule("副业", "兼职理财"))
            add(BuiltInRule("稿费", "兼职理财"))
            add(BuiltInRule("稿酬", "兼职理财"))
            add(BuiltInRule("佣金", "兼职理财"))
            add(BuiltInRule("投资收益", "兼职理财"))
            add(BuiltInRule("基金收益", "兼职理财"))
            add(BuiltInRule("零钱通收益", "兼职理财"))
            add(BuiltInRule("余额宝收益", "兼职理财"))
            add(BuiltInRule("理财收益", "兼职理财"))
            add(BuiltInRule("利息收入", "兼职理财"))
            add(BuiltInRule("项目结算", "兼职理财"))
            add(BuiltInRule("私活", "兼职理财"))
            add(BuiltInRule("平台结算", "兼职理财"))
            add(BuiltInRule("二手出售", "兼职理财"))

            // 退款返现 ----------------------------------------------------
            add(BuiltInRule("退款成功", "退款返现"))
            add(BuiltInRule("退款", "退款返现"))
            add(BuiltInRule("退货", "退款返现"))
            add(BuiltInRule("返现", "退款返现"))
            add(BuiltInRule("退还", "退款返现"))
            add(BuiltInRule("撤销", "退款返现"))
            add(BuiltInRule("赔付", "退款返现"))
            add(BuiltInRule("理赔", "退款返现"))
            add(BuiltInRule("补偿", "退款返现"))
            add(BuiltInRule("差价", "退款返现"))
            add(BuiltInRule("原路退回", "退款返现"))
            add(BuiltInRule("极速退款", "退款返现"))

            // 内部转账 ----------------------------------------------------
            add(BuiltInRule("内部转账", "内部转账"))
            add(BuiltInRule("零钱通转出", "内部转账"))
            add(BuiltInRule("零钱通", "内部转账"))
            add(BuiltInRule("零钱提现", "内部转账"))
            add(BuiltInRule("提现", "内部转账"))
            add(BuiltInRule("余额宝转出", "内部转账"))
            add(BuiltInRule("资金划转", "内部转账"))
            add(BuiltInRule("账户互转", "内部转账"))
            add(BuiltInRule("转存", "内部转账"))
            add(BuiltInRule("储蓄卡转入", "内部转账"))
            add(BuiltInRule("还花呗", "内部转账"))
            add(BuiltInRule("转账充值", "内部转账"))
        }

        /**
         * 按关键字长度倒序排列，保证长词优先命中：
         * `美团外卖` 先于 `美团`，`余额宝转出` 先于 `余额宝`，`零钱通收益` 先于 `零钱通`。
         */
        private val SORTED_BUILT_IN_RULES: List<BuiltInRule> =
            BUILT_IN_RULES.sortedByDescending { it.keyword.length }

        /** 内置词典覆盖的分类名（15 个标准分类）。 */
        val COVERED_CATEGORY_NAMES: List<String> = BUILT_IN_RULES.map { it.categoryName }.distinct()

        /** 内置词条总数，便于测试与诊断页面展示。 */
        val BUILT_IN_RULE_COUNT: Int = BUILT_IN_RULES.size
    }
}
