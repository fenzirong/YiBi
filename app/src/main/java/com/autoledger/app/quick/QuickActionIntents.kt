package com.autoledger.app.quick

/**
 * 零权限速记的入口契约。
 *
 * 快捷设置磁贴（[QuickRecordTileService]）、桌面快捷方式、通知按钮都往 `MainActivity` 塞同一个
 * extra；界面只认这一个常量，避免每个入口各写一份字符串写错。
 */
object QuickActionIntents {

    /** `true` 时 `MainActivity` 直接弹出「一句话速记」面板，不再需要用户先点 FAB。 */
    const val EXTRA_OPEN_QUICK_RECORD: String = "com.autoledger.app.EXTRA_OPEN_QUICK_RECORD"
}
