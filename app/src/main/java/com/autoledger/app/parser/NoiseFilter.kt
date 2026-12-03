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
 *  4. 强支付信号（支付成功 / 已支付 / 到账 / 消费 / 收入 …）-> 放行，之后不再套用软广规则
 *  5. 软广关键词（优惠 / 折扣 / 推荐 …）-> 忽略
 *
 * 第 3 步放在第 4 步之前是刻意的：`【微信支付】周末消费满50元立减10元，快来领券` 同时包含
 * 强信号「消费」与硬广「领券」，这类消息 100% 是广告，必须先判广告。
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
     * 后续软广规则不再覆盖（真实回执里常带「优惠」等字眼）。
     */
    private val STRONG_PAYMENT_MARKERS = listOf(
        "支付成功", "付款成功", "交易成功", "支付完成", "已支付", "已付款", "已付",
        "收款成功", "已收款", "收到", "已收到", "到账", "入账", "已存入", "存入",
        "消费", "支出", "扣款成功", "已扣款", "自动扣款", "免密支付",
        "退款", "已退款", "转账成功", "转入", "转出", "汇入", "收入", "工资"
    )

    /** 软广关键词：仅在缺少强支付信号时判广告。 */
    private val SOFT_AD_KEYWORDS = listOf(
        "优惠", "折扣", "促销", "特价", "限时", "推荐", "点击查看", "了解详情",
        "开通会员", "升级会员", "专属权益", "福利", "抽奖活动", "参与活动",
        "下载App", "立即参与", "速来", "快来"
    )

    /** 金融产品推广。 */
    private val FINANCE_AD_KEYWORDS = listOf(
        "日息", "年化收益", "借款额度", "贷款额度", "提额", "分期免息", "低至",
        "保险推荐", "理财推荐", "开通白条", "开通花呗", "极速放款", "秒批"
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

        // 3. 有真实资金变动 -> 放行
        if (containsAny(text, STRONG_PAYMENT_MARKERS)) return null

        // 4. 无强信号时再用软广词兜底
        if (containsAny(text, SOFT_AD_KEYWORDS)) return REASON_AD
        if (containsAny(text, FINANCE_AD_KEYWORDS)) return REASON_FINANCE_AD

        // 5. 纯「红包/返现」话术且没有任何到账措辞 -> 广告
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
