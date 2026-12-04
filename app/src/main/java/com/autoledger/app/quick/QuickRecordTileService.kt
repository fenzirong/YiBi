package com.autoledger.app.quick

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.autoledger.app.MainActivity

/**
 * 快捷设置磁贴「一笔速记」—— 零权限入口。
 *
 * 下拉通知栏点一下磁贴就直接打开 [MainActivity] 并拉起速记面板，全程不需要通知读取、
 * 无障碍、短信这类敏感权限：磁贴本身只是一个「快捷方式」，真正的记账仍然是用户当面确认的。
 *
 * 状态刻意固定为 [Tile.STATE_INACTIVE]：它不是开关，没有「开/关」语义，做成 ACTIVATE 反而会让
 * 系统在点击后自行翻转状态。
 */
class QuickRecordTileService : TileService() {

    /** 磁贴只做展示：每次开始监听都重写一遍状态与标签，避免系统缓存导致显示过期。 */
    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.state = Tile.STATE_INACTIVE
        tile.label = TILE_LABEL
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()

        val intent = Intent(this, MainActivity::class.java).apply {
            // NEW_TASK: 从 SystemUI 进程启动 Activity 必须带。
            // CLEAR_TOP: 已经在速记界面时不要叠出第二个实例，而是回到同一个任务栈顶部。
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(QuickActionIntents.EXTRA_OPEN_QUICK_RECORD, true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14 (API 34) 起对 Binder 调用方身份校验更严：必须用 PendingIntent 启动，
            // 直接传 Intent 会失败。
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private companion object {

        /** 与 `strings.xml` 的 `quick_tile_label` 保持一致。 */
        const val TILE_LABEL: String = "一笔速记"

        /** 固定 requestCode：语义上只有一个待启动的 Activity，重复点击复用同一份 PendingIntent。 */
        const val REQUEST_CODE: Int = 1001
    }
}
