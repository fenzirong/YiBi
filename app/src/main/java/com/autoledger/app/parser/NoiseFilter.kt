package com.autoledger.app.parser

import com.autoledger.app.model.RawPaymentEvent

/**
 * 通知 / 短信噪声过滤器。
 *
 * 手机通知栏与短信箱里真正与「钱」有关的消息只占少数，其余都是营销、验证码、物流、催缴等
 * 噪声。若直接交给 [BillParserEngine] 会让金额抽取命中广告里的「满 50 元立减 20 元」之类，
 * 因此在进入解析链之前先做一次语义判定。
 *
 * 判定思路（顺序即优先级）：
 *
 *  1. 空内容 -> 直接忽略
 *  2. 硬噪声（验证码 / 物流 / 余额不足 / 账户安全 / 未完成交易）-> 无条件忽略
 *  3. 硬广关键词（领券 / 满减 / 秒杀 / 抽奖 / 红包雨 …）-> 无条件忽略
 *  4. 强支付信号（支付成功 / 已支付 / 到账 / 提现 / 零钱通 / 余额宝 …）-> 放行，之后不再套用软广规则
 *  5. 软广关键词（优惠 / 折扣 / 推荐 …）-> 忽略
 *
 * 第 3 步放在第 4 步之前是刻意的：`【微信支付】周末消费满50元立减10元，快来领券` 同时包含
 * 强信号「消费」与硬广「领券」，这类消息 100% 是广告，必须先判广告。
 *
 * 第 4 步命中后直接放行、**不再**看软广词，这是另一处刻意设计：真实的提现 / 零钱通 / 余额宝回执
 * 经常带「查看详情」「推荐」「服务」这类中性尾巴，若把软广判定套上去，就会把
 * 「零钱提现500.00元已到账招商银行(8848)，查看详情」这种真实账单误杀。
 * 软广词只用于兜底「一句话都没有资金变动痕迹」的纯推广消息。
 *
 * 本对象无状态、线程安全，可被通知监听、短信接收器、无障碍服务并发调用。
 */
object NoiseFilter {

    // ------------------------------------------------------------------ 原因文案

    const val REASON_EMPTY: String = "空消息，忽略"
    const val REASON_VERIFICATION: String = "验证码/校验码消息，非交易"
    const val REASON_LOGISTICS: String = "物流快递通知，非交易"
    const val REASON_INSUFFICIENT: String = "余额不足/账单催缴提醒，非交易"
    const val REASON_SECURITY: String = "账户安全/系统通知，非交易"
    const val REASON_UNFINISHED: String = "交易尚未完成（待收款/待付款/待领取），非交易"
    const val REASON_AD: String = "营销推广消息，非交易"
    const val REASON_RED_PACKET_AD: String = "红包/优惠广告，非交易"
    const val REASON_FINANCE_AD: String = "金融产品推广消息，非交易"

    // ------------------------------------------------------------------ 关键词表

    /** 验证码、动态密码：任何情况下都不是一笔账。 */
    private val VERIFICATION_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "动态密码", "短信密码", "安全校验", "身份校验码",
        "一次性密码", "短信验证", "口令卡"
    )

    /**
     * 物流关键词刻意只收「几乎不可能出现在账单里」的强特征词，
     * 避免把「支付顺丰速运 25 元」误判成快递通知。
     */
    private val LOGISTICS_KEYWORDS = listOf(
        "取件码", "收件码", "运单号", "快递单号", "派送", "派件中", "已签收", "待取件",
        "快递柜", "菜鸟驿站", "丰巢", "揽收", "物流更新", "已发货", "预计送达",
        "您的包裹", "包裹已", "快递已到", "配送中"
    )

    /** 余额不足与催缴类提醒：提醒本身不是一笔支出。 */
    private val INSUFFICIENT_KEYWORDS = listOf(
        "余额不足", "可用余额不足", "账户余额不足", "额度不足", "余额已不足",
        "欠费", "欠费停机", "停机提醒", "请及时缴费", "请尽快还款", "还款提醒",
        "即将逾期", "已逾期", "最低还款", "账单已出", "账单提醒", "请及时还款"
    )

    /** 账户安全 / 系统升级类通知。 */
    private val SECURITY_KEYWORDS = listOf(
        "异地登录", "登录提醒", "登录地点", "密码修改", "密码重置", "修改密码",
        "账户异常", "账户存在风险", "风险提示", "身份验证", "实名认证",
        "服务升级", "系统维护", "系统升级", "版本更新", "新版本", "功能上线",
        "退出登录", "绑定手机", "解绑", "开启指纹", "安全设置", "防诈骗提醒"
    )

    /** 交易还没完成：红包待拆、转账待收、订单待付款。 */
    private val UNFINISHED_KEYWORDS = listOf(
        "待收款", "请及时确认收款", "请确认收款", "待领取", "未领取", "待付款",
        "等待付款", "待支付", "请尽快付款", "订单待付款"
    )

    /** 硬广关键词：出现即判广告，即使同时含有「消费」「支付」。 */
    private val HARD_AD_KEYWORDS = listOf(
        "领券", "优惠券", "代金券", "满减", "立减金", "秒杀", "抢购", "免单",
        "0元购", "零元购", "红包雨", "抢红包", "拆红包", "抽奖", "中奖",
        "会员日", "首单立减", "新人礼", "新人专享", "免费领", "限时抢", "限时特惠",
        "积分兑换", "推荐有礼", "邀请好友", "购物节", "大促", "满赠"
    )

    /** 广告里的金额话术，例如「最高88元」「满100减20」「立减10元」。 */
    private val AD_AMOUNT_PATTERN = Regex(
        "最高\\s*[0-9]+\\s*元|满\\s*[0-9]+\\s*元?\\s*减\\s*[0-9]+|立减\\s*[0-9]+\\s*元"
    )

    /**
     * 强支付信号。命中即可认为「这条消息至少描述了一次真实的资金变动」，
     * 后续软广规则不再覆盖（真实回执里常带「优惠」「查看详情」等字眼）。
     *
     * 除常规收付措辞外，这里专门补齐了**提现与自有账户搬运**这一族：
     * 微信零钱提现、支付宝余额提现，以及零钱通 / 余额宝 / 余利宝的转入转出。
     * 这类文案通常不含「支付」「消费」，若不显式登记，会被软广规则误杀。
     */
    private val STRONG_PAYMENT_MARKERS = listOf(
        // 常规支付 / 收付
        "支付成功", "付款成功", "交易成功", "支付完成", "已支付", "已付款", "已付",
        "收款成功", "已收款", "收到", "已收到", "到账", "入账", "已存入", "存入",
        "消费", "支出", "扣款成功", "已扣款", "自动扣款", "免密支付",
        "退款", "已退款", "转账成功", "转入", "转出", "汇入", "收入", "工资",
        // 提现（银行卡落地 / 到账回执）
        "提现", "提现成功", "提现到账", "零钱提现", "余额提现",
        // 理财钱包（零钱通 / 余额宝 / 余利宝）搬运
        "零钱通", "余额宝", "余利宝",
        // 充值 / 自有账户间转入转出
        "充值成功", "转入成功", "转出成功", "零钱充值", "余额充值"
    )

    /**
     * 软广关键词：仅在缺少强支付信号时判广告。
     *
     * 刻意不收「查看详情」「服务」这类中性交互词——真实回执也常带它们，
     * 因此它们被移到 [NEUTRAL_PROMO_WORDS]，只有整条消息毫无金额痕迹时才参与判广。
     */
    private val SOFT_AD_KEYWORDS = listOf(
        "优惠", "折扣", "促销", "特价", "限时", "推荐", "点击查看", "了解详情",
        "开通会员", "升级会员", "专属权益", "福利", "抽奖活动", "参与活动",
        "下载App", "立即参与", "速来", "快来"
    )

    /**
     * 中性词：广告和真实回执都会用。
     *
     * 单独出现**不构成**广告证据；只有「无强支付信号 + 无具体金额」时才配合判广。
     */
    private val NEUTRAL_PROMO_WORDS = listOf(
        "查看详情", "点击查看详情", "了解详情", "了解更多", "立即查看", "服务"
    )

    /** 金融产品推广。 */
    private val FINANCE_AD_KEYWORDS = listOf(
        "日息", "年化收益", "借款额度", "贷款额度", "提额", "分期免息", "低至",
        "保险推荐", "理财推荐", "开通白条", "开通花呗", "极速放款", "秒批"
    )

    /** 「带货币标记的具体金额」的迹象：真实回执几乎必然命中。 */
    private val CONCRETE_AMOUNT = Regex(
        "[¥￥€£\\u0024]\\s*[0-9]|[0-9]\\s*(?:元|圆|块)"
    )

    // ------------------------------------------------------------------ 入口

    /**
     * 判定一条原始事件是否为噪声。
     *
     * @return `null` 表示这是一个可能的支付候选；否则返回中文的过滤原因。
     */
    fun checkNoise(event: RawPaymentEvent): String? {
        val text = normalize(event)
        if (text.isEmpty()) return REASON_EMPTY

        // 1. 硬噪声：与「钱是否动了」无关
        if (containsAny(text, VERIFICATION_KEYWORDS)) return REASON_VERIFICATION
        if (containsAny(text, LOGISTICS_KEYWORDS)) return REASON_LOGISTICS
        if (containsAny(text, INSUFFICIENT_KEYWORDS)) return REASON_INSUFFICIENT
        if (containsAny(text, SECURITY_KEYWORDS)) return REASON_SECURITY
        if (containsAny(text, UNFINISHED_KEYWORDS)) return REASON_UNFINISHED

        // 2. 硬广：必须先于强支付信号判定
        if (containsAny(text, HARD_AD_KEYWORDS)) return REASON_AD
        if (AD_AMOUNT_PATTERN.containsMatchIn(text)) return REASON_AD

        // 3. 有真实资金变动 -> 放行。
        //    命中后直接返回，软广词 / 中性词一律不再参与判定，
        //    保证「提现500.00元已到账…，查看详情」这类真实回执不被误杀。
        if (containsAny(text, STRONG_PAYMENT_MARKERS)) return null

        // 4. 无强信号时再用软广词兜底
        if (containsAny(text, SOFT_AD_KEYWORDS)) return REASON_AD
        if (containsAny(text, FINANCE_AD_KEYWORDS)) return REASON_FINANCE_AD

        // 5. 无强信号但带具体金额：可能是漏标关键词的真实回执，交给解析链判断
        if (CONCRETE_AMOUNT.containsMatchIn(text)) return null

        // 6. 只剩中性推广词（查看详情 / 服务 / 了解更多…）且没有任何金额 -> 广告
        if (containsAny(text, NEUTRAL_PROMO_WORDS)) return REASON_AD

        // 7. 纯「红包/返现」话术且没有任何到账措辞 -> 广告
        if (text.contains("红包") || text.contains("返现")) return REASON_RED_PACKET_AD

        return null
    }

    // ------------------------------------------------------------------ 工具

    /** 标题 + 正文合并，压缩空白，用于关键词匹配。 */
    private fun normalize(event: RawPaymentEvent): String {
        val merged = buildString {
            append(event.title)
            append(' ')
            append(event.content)
        }
        return merged.replace(Regex("\\s+"), " ").trim()
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean =
        keywords.any { keyword -> keyword.isNotEmpty() && text.contains(keyword) }
}
