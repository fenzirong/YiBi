package com.autoledger.app.capture

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.RawPaymentEvent

/** One tappable row on the "试试样例" debug screen. */
data class SampleCase(
    val label: String,
    val event: RawPaymentEvent
)

/**
 * Realistic Chinese payment payloads used by the in-app simulator.
 *
 * They are tuned against the parser chain (WeChat -> Alipay -> Bank -> Generic) so each sample lands
 * on the parser it is meant to exercise:
 *
 *  - 1 / 2 / 7  notifications from a wallet / merchant app
 *  - 3 / 4 / 5  bank SMS (95555 / 95588 / 95533) — 3 is the *same* ¥19.90 Luckin payment as 1, so the
 *               dedup engine must merge instead of inserting a second row
 *  - 6          wallet income vs expense
 *  - 8          marketing noise the noise filter must drop
 *
 * Sources stay realistic (NOTIFICATION / SMS) because every parser dispatches on them.
 */
object SampleNotifications {

    val samples: List<SampleCase> = listOf(
        // 1. 微信支付 - 瑞幸咖啡 ¥19.90
        SampleCase(
            label = "微信支付 · 瑞幸咖啡 ¥19.90",
            event = RawPaymentEvent(
                source = CaptureSource.NOTIFICATION,
                packageName = "com.tencent.mm",
                sender = null,
                title = "微信支付",
                content = "微信支付凭证：已成功付款¥19.90，收款方：瑞幸咖啡，支付方式：招商银行储蓄卡(3721)"
            )
        ),

        // 2. 支付宝花呗 - 美团外卖 ¥36.50
        SampleCase(
            label = "支付宝花呗 · 美团外卖 ¥36.50",
            event = RawPaymentEvent(
                source = CaptureSource.NOTIFICATION,
                packageName = "com.eg.android.AlipayGphone",
                sender = null,
                title = "支付宝",
                content = "花呗支付成功 ¥36.50，商户：美团外卖，付款方式：花呗"
            )
        ),

        // 3. 招商银行短信(95555) - 微信支付扣款 ¥19.90 —— 与样例 1 是同一笔，用来看跨渠道去重
        SampleCase(
            label = "招商银行短信(95555) · 微信支付扣款 ¥19.90（与样例1去重）",
            event = RawPaymentEvent(
                source = CaptureSource.SMS,
                packageName = null,
                sender = "95555",
                title = "招商银行",
                content = "【招商银行】您尾号3721的一卡通于12月02日19:40快捷支付19.90元（财付通），余额8,642.31元。"
            )
        ),

        // 4. 工商银行短信(95588) - 消费支出 ¥128.00（山姆会员店）
        SampleCase(
            label = "工商银行短信(95588) · 山姆会员店 ¥128.00",
            event = RawPaymentEvent(
                source = CaptureSource.SMS,
                packageName = null,
                sender = "95588",
                title = "工商银行",
                content = "【工商银行】您尾号8890的借记卡于12月02日18:12在沃尔玛山姆会员商店消费人民币128.00元，商户：山姆会员店，余额15,320.66元。"
            )
        ),

        // 5. 建设银行短信(95533) - 工资入账 ¥15000.00
        SampleCase(
            label = "建设银行短信(95533) · 工资入账 ¥15,000.00",
            event = RawPaymentEvent(
                source = CaptureSource.SMS,
                packageName = null,
                sender = "95533",
                title = "建设银行",
                content = "【建设银行】您账户2266于12月02日10:00入账工资款项人民币15,000.00元，摘要：代发工资，当前余额52,480.12元。"
            )
        ),

        // 6. 微信二维码收款 - 收入 ¥88.00
        SampleCase(
            label = "微信收款助手 · 二维码收款 ¥88.00",
            event = RawPaymentEvent(
                source = CaptureSource.NOTIFICATION,
                packageName = "com.tencent.mm",
                sender = null,
                title = "微信收款助手",
                content = "【微信收款助手】收款到账¥88.00，来自老客户张先生的付款，已存入零钱。"
            )
        ),

        // 7. 云闪付通知 - 地铁出行 ¥5.00
        SampleCase(
            label = "云闪付 · 地铁出行 ¥5.00",
            event = RawPaymentEvent(
                source = CaptureSource.NOTIFICATION,
                packageName = "com.unionpay",
                sender = null,
                title = "云闪付",
                content = "云闪付乘车码扣款成功¥5.00，商户：上海地铁，支付方式：云闪付钱包"
            )
        ),

        // 8. 广告噪音 - 支付宝营销红包通知，应被 NoiseFilter 拦下
        SampleCase(
            label = "广告噪音 · 支付宝营销红包（应被过滤）",
            event = RawPaymentEvent(
                source = CaptureSource.NOTIFICATION,
                packageName = "com.eg.android.AlipayGphone",
                sender = null,
                title = "支付宝",
                content = "【支付宝】限时抢88元红包！满100元减20元，点击查看活动详情，新人专享福利，速来参与～"
            )
        )
    )

    /** Convenience for the debug screen: the first sample, used as the default selection. */
    val default: SampleCase
        get() = samples.first()

    fun labelAt(index: Int): String = samples.getOrElse(index) { samples.first() }.label
}
