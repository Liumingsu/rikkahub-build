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
import me.rerere.rikkahub.data.wake.WakeVoicePlayer

/**
 * 唤醒时浮在屏幕上的小卡片。
 *
 * 系统只在锁屏时才肯直接打开全屏提醒，解锁状态只给横幅；
 * 所以这里自己盖一层悬浮窗，问你要不要进来。
 */
object WakeWordOverlay {
    private const val DEFAULT_TITLE = "在。"
    private var current: View? = null
    private var currentTitle: TextView? = null
    private var windowManager: WindowManager? = null
    private val handler = Handler(Looper.getMainLooper())
    private var autoDismiss: Runnable? = null

    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * @param onEnter 点「进来说话」后的动作；不传时打开主界面
     * @param subtitle 命中预合成回应时要把语音内容显示出来的字幕；null 表示普通「在。」提醒
     */
    fun show(
        context: Context,
        phrase: String,
        onEnter: (() -> Unit)? = null,
        subtitle: String? = null,
    ) {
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
            text = subtitle?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE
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
            currentTitle = title
            // 12 秒没人理就自己收起来
            val task = Runnable {
                if (current === card) dismiss()
            }
            autoDismiss = task
            handler.postDelayed(task, 12_000)
        }
    }

    /**
     * 更新字幕：传入回应短句表示「正在播这一句」，传 null 退回普通提醒文案。
     * 悬浮窗没显示（没给悬浮窗权限）时什么都不做，语音照常播放。
     */
    fun updateSubtitle(text: String?) {
        currentTitle?.text = text?.takeIf { it.isNotBlank() } ?: DEFAULT_TITLE
    }

    /**
     * 回应语音开始播放后，把自动收起时间往后挪到「语音时长 + 8 秒」，
     * 避免慢速 TTS 的长句还没播完就被 12 秒自动收起连带掐断。
     */
    fun postponeAutoDismiss(delayMs: Long) {
        val task = autoDismiss ?: return
        if (current == null) return
        handler.removeCallbacks(task)
        handler.postDelayed(task, delayMs.coerceIn(3_000L, 60_000L))
    }

    fun dismiss() {
        autoDismiss?.let { handler.removeCallbacks(it) }
        autoDismiss = null
        currentTitle = null
        // 卡片收起（点了关掉/进来说话、到点自动收、被新一次命中顶掉）时，回应语音也一起停。
        // 播放器自己有空时长兜底，这里不会误伤其他音频。
        WakeVoicePlayer.stop(notifyFailure = false)
        val view = current ?: return
        current = null
        runCatching { windowManager?.removeView(view) }
    }
}
