package com.autoledger.app.capture

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType

/**
 * 悬浮确认条：自动记下一笔之后，在屏幕顶部弹出一条圆角浮动横幅。
 *
 * 设计约束：
 * - 只在 [PermissionHelper.canDrawOverlays] 为 true 时显示；没有「显示在其他应用上层」权限时静默返回，
 *   绝不因为权限缺失而打断捕获链路。
 * - [show] 可以被任意线程调用（协调器在 IO 线程里记账），内部统一切到主线程。
 * - 用 `TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE`：不抢焦点、不打断用户正在使用的应用，
 *   但按钮依然能收到点击；系统层拒绝（BadToken / 权限被撤销）同样被吞掉。
 * - 5 秒后自动消失；任何一次按钮点击都会先取消这个计时器，避免用户点完又被「鬼影」关掉。
 */
class FloatingConfirmOverlay(private val context: Context) {

    private val appContext: Context = context.applicationContext

    private val mainHandler: Handler = Handler(Looper.getMainLooper())

    private val windowManager: WindowManager? =
        appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    // 以下字段只在主线程读写，所以不需要额外同步。
    private var rootView: View? = null
    private var pendingDismiss: Runnable? = null

    /**
     * 弹出确认条。
     *
     * @param tx 刚入库（已带 id）的交易
     * @param onMarkReimbursed 「标记待报销」回调，参数是交易 id
     * @param onDelete 「撤销」回调，参数是交易 id
     */
    fun show(
        tx: Transaction,
        onMarkReimbursed: (Long) -> Unit = {},
        onDelete: (Long) -> Unit = {}
    ) {
        if (!PermissionHelper.canDrawOverlays(appContext)) return
        runOnMain { showOnMain(tx, onMarkReimbursed, onDelete) }
    }

    /** 立即收起当前横幅（没有显示时是空操作）。 */
    fun dismiss() {
        runOnMain {
            val manager = windowManager
            if (manager == null) {
                cancelPendingDismiss()
                rootView = null
            } else {
                dismissInternal(manager)
            }
        }
    }

    // ---- 主线程实现 --------------------------------------------------------

    private fun showOnMain(
        tx: Transaction,
        onMarkReimbursed: (Long) -> Unit,
        onDelete: (Long) -> Unit
    ) {
        // 权限可能在两次调用之间被撤销，进主线程后再确认一次。
        if (!PermissionHelper.canDrawOverlays(appContext)) return
        val manager = windowManager ?: return

        // 上一笔还挂在屏幕上就换成新的这一笔，避免叠加。
        dismissInternal(manager)

        val card = buildCard(tx, onMarkReimbursed, onDelete, manager)
        val container = FrameLayout(appContext).apply {
            isClickable = false
            addView(
                card,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    leftMargin = dp(12f)
                    rightMargin = dp(12f)
                }
            )
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(46f)
            // 悬浮窗没有 Activity token，标题只用于无障碍工具识别。
            title = OVERLAY_WINDOW_TITLE
        }

        // 权限被撤销 / OEM 改过窗口策略时，addView 会抛 BadToken 或 SecurityException。
        try {
            manager.addView(container, params)
        } catch (badToken: WindowManager.BadTokenException) {
            // 没有有效 token（ROM 层面禁用了 overlay）。
            return
        } catch (denied: SecurityException) {
            // SYSTEM_ALERT_WINDOW 在这期间被撤销。
            return
        } catch (alreadyAdded: IllegalStateException) {
            // 同一个 View 已经被添加到窗口管理器。
            return
        }

        rootView = container

        card.alpha = 0f
        card.animate().alpha(1f).setDuration(ANIMATION_MS).start()

        scheduleAutoDismiss(manager)
    }

    private fun buildCard(
        tx: Transaction,
        onMarkReimbursed: (Long) -> Unit,
        onDelete: (Long) -> Unit,
        manager: WindowManager
    ): LinearLayout {
        val card = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(10f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(COLOR_BG_START, COLOR_BG_END)
            ).apply {
                cornerRadius = dpFloat(20f)
                setStroke(dp(1f), COLOR_STROKE)
            }
            elevation = dpFloat(10f)
            isClickable = true
            isFocusable = false
            contentDescription = "一笔已自动记账，可标记待报销或撤销"
        }

        // 第一行：标题 + 金额
        val header = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            label(OVERLAY_TITLE, 13f, COLOR_TITLE, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(
            label(
                NotificationHelper.formatSignedAmount(tx.amountCents, tx.type),
                19f,
                amountColor(tx.type),
                bold = true
            ),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(header, matchWidth())

        // 第二行：分类 · 商户 · 支付通道（卡号尾号）
        val detail = buildString {
            append(tx.categoryName.ifBlank { FALLBACK_CATEGORY })
            append(" · ")
            append(tx.merchant.ifBlank { FALLBACK_MERCHANT })
            append(" · ")
            append(tx.channel.displayName)
            if (!tx.cardLast4.isNullOrBlank()) {
                append("(")
                append(tx.cardLast4)
                append(")")
            }
        }
        card.addView(
            label(detail, 12f, COLOR_SUBTITLE).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(3f), 0, 0)
            },
            matchWidth()
        )

        // 第三行：快捷操作
        val actions = LinearLayout(appContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(10f), 0, 0)
        }

        val reimburse = actionButton(
            value = ACTION_REIMBURSED,
            textColorInt = COLOR_ACTION_PRIMARY,
            fillColor = COLOR_ACTION_PRIMARY_BG
        )
        val undo = actionButton(
            value = ACTION_UNDO,
            textColorInt = COLOR_ACTION_DANGER,
            fillColor = COLOR_ACTION_DANGER_BG
        )
        val close = actionButton(
            value = ACTION_CLOSE,
            textColorInt = COLOR_ACTION_NEUTRAL,
            fillColor = COLOR_ACTION_NEUTRAL_BG
        )

        // 任何一次点击都先停掉自动消失计时器，再由回调决定数据层动作。
        reimburse.setOnClickListener {
            cancelPendingDismiss()
            runCatching { onMarkReimbursed(tx.id) }
            dismissInternal(manager)
        }
        undo.setOnClickListener {
            cancelPendingDismiss()
            runCatching { onDelete(tx.id) }
            dismissInternal(manager)
        }
        close.setOnClickListener {
            cancelPendingDismiss()
            dismissInternal(manager)
        }

        actions.addView(reimburse, actionParams(hasTrailingMargin = true))
        actions.addView(undo, actionParams(hasTrailingMargin = true))
        actions.addView(close, actionParams(hasTrailingMargin = false))
        card.addView(actions, matchWidth())

        return card
    }

    private fun scheduleAutoDismiss(manager: WindowManager) {
        cancelPendingDismiss()
        val runnable = Runnable { dismissInternal(manager) }
        pendingDismiss = runnable
        mainHandler.postDelayed(runnable, AUTO_DISMISS_MS)
    }

    private fun cancelPendingDismiss() {
        val runnable = pendingDismiss ?: return
        pendingDismiss = null
        mainHandler.removeCallbacks(runnable)
    }

    private fun dismissInternal(manager: WindowManager) {
        cancelPendingDismiss()
        val view = rootView ?: return
        rootView = null
        // 视图可能已被系统回收（窗口权限被撤销 / 进程被冻结），移除失败不能抛给调用方。
        runCatching { manager.removeViewImmediate(view) }
            .recoverCatching { manager.removeView(view) }
    }

    // ---- 小工具 ------------------------------------------------------------

    // 注意：`apply { }` 里的隐式接收者会遮蔽同名参数（`text = text` 会变成自赋值），所以这里
    // 的参数名刻意与 View 的属性区分开，赋值统一走 setter。
    private fun label(
        value: String,
        sizeSp: Float,
        colorInt: Int,
        bold: Boolean = false
    ): TextView = TextView(appContext).apply {
        setText(value)
        setTextColor(colorInt)
        textSize = sizeSp
        includeFontPadding = false
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun actionButton(value: String, textColorInt: Int, fillColor: Int): TextView =
        TextView(appContext).apply {
            setText(value)
            setTextColor(textColorInt)
            textSize = 12.5f
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            background = GradientDrawable().apply {
                cornerRadius = dpFloat(14f)
                setColor(fillColor)
            }
            isClickable = true
            isFocusable = false
        }

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

    private fun actionParams(hasTrailingMargin: Boolean): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = if (hasTrailingMargin) dp(8f) else 0
        }

    private fun amountColor(type: TransactionType): Int = when (type) {
        TransactionType.EXPENSE -> COLOR_AMOUNT_EXPENSE
        TransactionType.INCOME -> COLOR_AMOUNT_INCOME
        TransactionType.TRANSFER -> COLOR_AMOUNT_TRANSFER
    }

    private fun dp(value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        appContext.resources.displayMetrics
    ).toInt()

    private fun dpFloat(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value,
        appContext.resources.displayMetrics
    )

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val OVERLAY_TITLE = "一笔 · 已自动记一笔"
        const val OVERLAY_WINDOW_TITLE = "一笔自动记账确认条"
        const val ACTION_REIMBURSED = "标记待报销"
        const val ACTION_UNDO = "撤销"
        const val ACTION_CLOSE = "关闭"
        const val FALLBACK_CATEGORY = "未分类"
        const val FALLBACK_MERCHANT = "未知商户"

        const val AUTO_DISMISS_MS = 5_000L
        const val ANIMATION_MS = 180L

        val COLOR_BG_START = 0xFF1E293B.toInt()
        val COLOR_BG_END = 0xFF0F172A.toInt()
        val COLOR_STROKE = 0x33FFFFFF
        val COLOR_TITLE = 0xFFF8FAFC.toInt()
        val COLOR_SUBTITLE = 0xFFB6C2D1.toInt()

        val COLOR_AMOUNT_EXPENSE = 0xFFF87171.toInt()
        val COLOR_AMOUNT_INCOME = 0xFF34D399.toInt()
        val COLOR_AMOUNT_TRANSFER = 0xFFCBD5E1.toInt()

        val COLOR_ACTION_PRIMARY = 0xFF08201C.toInt()
        val COLOR_ACTION_PRIMARY_BG = 0xCC4ADE80.toInt()
        val COLOR_ACTION_DANGER = 0xFF2A0F12.toInt()
        val COLOR_ACTION_DANGER_BG = 0xCCF87171.toInt()
        val COLOR_ACTION_NEUTRAL = 0xFFE2E8F0.toInt()
        val COLOR_ACTION_NEUTRAL_BG = 0x33FFFFFF
    }
}
