package me.rerere.rikkahub.service

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import me.rerere.rikkahub.RouteActivity

/**
 * 唤醒时浮在屏幕上的小卡片。
 *
 * 系统只在锁屏时才肯直接打开全屏提醒，解锁状态只给横幅；
 * 所以这里自己盖一层悬浮窗，问你要不要进来。
 */
object WakeWordOverlay {
    private var current: View? = null
    private var windowManager: WindowManager? = null

    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun show(context: Context, phrase: String, onEnter: (() -> Unit)? = null) {
        if (!canDraw(context)) return
        dismiss()

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#FFFDF9F6"))
            }
        }

        val title = TextView(context).apply {
            text = "在。"
            textSize = 20f
            setTextColor(Color.parseColor("#FF2B2B2B"))
        }
        val desc = TextView(context).apply {
            text = "听见你叫「$phrase」了，要进来聊吗？"
            textSize = 14f
            setTextColor(Color.parseColor("#FF6B6B6B"))
            setPadding(0, dp(6), 0, dp(14))
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val close = Button(context).apply {
            text = "关掉"
            setOnClickListener {
                dismiss()
            }
        }
        val enter = Button(context).apply {
            text = "进来说话"
            setOnClickListener {
                dismiss()
                if (onEnter != null) {
                    onEnter()
                } else {
                    context.startActivity(
                        Intent(context, RouteActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                    )
                }
            }
        }

        val closeParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        }
        val enterParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        row.addView(close, closeParams)
        row.addView(enter, enterParams)

        card.addView(title)
        card.addView(desc)
        card.addView(row)

        val params = WindowManager.LayoutParams(
            dp(280),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }

        runCatching {
            wm.addView(card, params)
            current = card
            // 12 秒没人理就自己收起来
            Handler(Looper.getMainLooper()).postDelayed({ dismiss() }, 12_000)
        }
    }

    fun dismiss() {
        val view = current ?: return
        current = null
        runCatching { windowManager?.removeView(view) }
    }
}
