package me.rerere.rikkahub.data.applock

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 锁屏悬浮层（TYPE_APPLICATION_OVERLAY，需要“显示在其他应用上层”权限）。
 *
 * 三种呈现，互斥：
 * 1. 普通密码模式且有 PIN：应用图标 + 留言 + 数字 PIN 输入（4–6 位）+ 解锁 + 回桌面。
 * 2. 普通密码模式但还没设 PIN：图标 + 留言 + 说明；不渲染输入框和“解锁”（避免假输入框）。
 * 3. 仅 AI 可解除模式（require_pin=false）：只渲染图标、留言、边界说明与“回桌面”逃生按钮；
 *    不创建任何 PIN 输入框、解锁按钮、指纹入口或自助解锁回调，唯一解除路径是模型 unlock
 *    （以及用户在设置页设置页无法关闭它；到期自动解除不适用于该模式）。
 *
 * 视觉：固定夜间玻璃（深色背景 + 金色点缀），不跟随浅色主题；所有文字中文 inline。
 * 边界：这是无障碍前台拦截的提醒层，用户可关闭无障碍或强行停止本应用绕过，不是系统级强制。
 * 到期：普通模式且 lock_until>0 时在悬浮层内按到期时间排一次定时器；到点先让 Store 惰性判定解锁，
 * 再撤下悬浮层并回调 onExpired。不申请 AlarmManager。
 */
object AppLockOverlay {
    private const val COLOR_BG_TOP = "#0C1430"
    private const val COLOR_BG_BOTTOM = "#04070D"
    private const val COLOR_TEXT = "#E8E8E8"
    private const val COLOR_TEXT_SECONDARY = "#D9FFFFFF"
    private const val COLOR_TEXT_MUTED = "#B3FFFFFF"
    private const val COLOR_ACCENT = "#F3D697"
    private const val COLOR_ON_ACCENT = "#1B1F2A"
    private const val COLOR_DANGER = "#FFB4AB"
    private const val COLOR_CARD = "#FA080D1C"
    private const val COLOR_FIELD = "#F2101A30"
    private const val COLOR_BUBBLE = "#1AF3D697"
    private const val COLOR_BORDER = "#38C6A769"
    private const val COLOR_BORDER_SOFT = "#24FFFFFF"

    private var root: ScrollView? = null
    private var targetPkg: String? = null
    private var expiryView: View? = null
    private var expiryRunnable: Runnable? = null

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isShowing(): Boolean = root != null

    fun hide() {
        expiryView?.let { view -> expiryRunnable?.let { view.removeCallbacks(it) } }
        expiryView = null
        expiryRunnable = null
        val view = root
        if (view == null) {
            targetPkg = null
            return
        }
        runCatching {
            (view.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        }
        root = null
        targetPkg = null
    }

    /**
     * 显示锁屏悬浮层。返回是否成功加到 WindowManager。
     * 若已有旧悬浮层，先移除再按当前锁状态重建，避免残留上一个应用的界面。
     */
    @Suppress("LongMethod")
    fun show(
        context: Context,
        pkg: String,
        onUnlocked: (String) -> Unit,
        onGiveUp: () -> Unit,
        onExpired: (String) -> Unit = { onGiveUp() },
    ): Boolean {
        if (root != null) hide()
        val app = context.applicationContext
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = app.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        fun px(value: Int): Float = (value * density).toFloat()
        fun color(hex: String): Int = Color.parseColor(hex)

        val label = runCatching {
            val pm = app.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault("这个应用")
        val icon = runCatching { app.packageManager.getApplicationIcon(pkg) }
            .getOrNull()
            ?: runCatching { app.getDrawable(android.R.drawable.sym_def_app_icon) }.getOrNull()
        val requirePin = AppLockStore.requirePin(app, pkg)
        val aiOnly = !requirePin
        val hasPin = AppLockStore.hasPin(app)
        val pinMode = requirePin && hasPin
        val message = AppLockStore.effectiveMessage(app, pkg)

        val pageBackground = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color(COLOR_BG_TOP), color(COLOR_BG_BOTTOM)),
        )

        val scroll = ScrollView(app).apply {
            isFillViewport = true
            background = pageBackground
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val content = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(32), dp(24), dp(28))
            minimumHeight = app.resources.displayMetrics.heightPixels
        }

        // 应用图标：圆角玻璃底座 + 实际图标；解析失败时用系统默认图标，不使用 emoji。
        val iconView = ImageView(app).apply {
            setImageDrawable(icon)
            contentDescription = label
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = roundedBg(color(COLOR_CARD), px(22), color(COLOR_BORDER), dp(1))
        }
        content.addView(iconView, LinearLayout.LayoutParams(dp(84), dp(84)))

        val title = TextView(app).apply {
            text = if (aiOnly) "「$label」锁着呢" else "「$label」是锁着的"
            textSize = 20f
            setTextColor(color(COLOR_TEXT))
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        }
        content.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 模式标签：明确当前是普通密码模式还是仅先生可解除。
        val modeText = when {
            aiOnly -> "仅先生可解除"
            pinMode -> "输入密码解锁"
            else -> "还没有设置解锁密码"
        }
        val modePill = TextView(app).apply {
            text = modeText
            textSize = 12f
            setTextColor(color(COLOR_ACCENT))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundedBg(color(COLOR_BUBBLE), px(14), color(COLOR_BORDER), dp(1))
        }
        content.addView(
            modePill,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            },
        )

        // 应用留言（普通模式留空时使用默认提示语；仅 AI 模式必填，Store 还有无密码兜底）。
        val messageView = TextView(app).apply {
            text = message
            textSize = 16f
            setTextColor(color(COLOR_TEXT))
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = roundedBg(color(COLOR_BUBBLE), px(18), color(COLOR_BORDER), dp(1))
        }
        content.addView(
            messageView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16)
            },
        )

        if (aiOnly) {
            // 仅 AI 模式：只解释这条留言的含义与下一步，不提供任何解锁控件。
            val hint = TextView(app).apply {
                text = "这条锁只有先生能解除，这里没有密码键盘和自助解锁。想打开，回对话里跟先生说一声。"
                textSize = 13f
                setTextColor(color(COLOR_TEXT_SECONDARY))
                gravity = Gravity.CENTER
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(12), 0, 0)
            }
            content.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        } else if (pinMode) {
            val input = EditText(app).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                imeOptions = EditorInfo.IME_ACTION_DONE
                filters = arrayOf(
                    InputFilter.LengthFilter(AppLockStore.MAX_PIN_LENGTH),
                    InputFilter { source, start, end, _, _, _ ->
                        source.subSequence(start, end).filter { it in '0'..'9' }
                    },
                )
                hint = "输入解锁密码（4–6 位数字）"
                textSize = 18f
                setTextColor(color(COLOR_TEXT))
                setHintTextColor(color(COLOR_TEXT_MUTED))
                isSingleLine = true
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = roundedBg(color(COLOR_FIELD), px(16), color(COLOR_BORDER), dp(1))
            }
            content.addView(
                input,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(18)
                },
            )

            val error = TextView(app).apply {
                text = ""
                textSize = 13f
                setTextColor(color(COLOR_DANGER))
                gravity = Gravity.CENTER
                visibility = View.GONE
            }
            content.addView(
                error,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8)
                },
            )

            val unlock = Button(app).apply {
                text = "解锁"
                isAllCaps = false
                textSize = 16f
                setTextColor(color(COLOR_ON_ACCENT))
                background = roundedBg(color(COLOR_ACCENT), px(16))
                backgroundTintList = null
                stateListAnimator = null
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            content.addView(
                unlock,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
                    topMargin = dp(12)
                },
            )

            input.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                    unlock.performClick()
                    true
                } else {
                    false
                }
            }
            unlock.setOnClickListener {
                val pin = input.text.toString()
                if (pin.isEmpty()) {
                    showError(error, "请先输入解锁密码")
                    return@setOnClickListener
                }
                if (AppLockStore.verifyPin(app, pin)) {
                    input.setText("")
                    hide()
                    onUnlocked(pkg)
                } else {
                    input.setText("")
                    showError(error, "密码不对，再试一次")
                }
            }
            // 只让输入框接受数字（过滤非 0-9 字符）；最终仍以 Store.verifyPin 的数字校验与常量时间哈希比较为准。
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (error.visibility == View.VISIBLE) error.visibility = View.GONE
                }

                override fun afterTextChanged(s: Editable?) = Unit
            })
        } else {
            // 普通模式但还没设 PIN：不渲染假输入框/解锁按钮。
            val hint = TextView(app).apply {
                text = "现在还没有设置解锁密码，这里没法自助解锁。请回对话里跟先生说一声，或先到设置页的应用锁里设好密码。"
                textSize = 13f
                setTextColor(color(COLOR_TEXT_SECONDARY))
                gravity = Gravity.CENTER
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(12), 0, 0)
            }
            content.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        // 边界说明：所有模式常驻可见。
        val boundary = TextView(app).apply {
            text = AppLockPolicy.BOUNDARY_NOTICE
            textSize = 12f
            setTextColor(color(COLOR_TEXT_MUTED))
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(20), 0, 0)
        }
        content.addView(boundary, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 所有模式共有的逃生按钮：仅关闭悬浮层，不放行、不授权。
        val giveUp = Button(app).apply {
            text = "回桌面"
            isAllCaps = false
            textSize = 16f
            setTextColor(color(COLOR_ACCENT))
            background = roundedBg(color(COLOR_CARD), px(16), color(COLOR_BORDER_SOFT), dp(1))
            backgroundTintList = null
            stateListAnimator = null
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        content.addView(
            giveUp,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply {
                topMargin = dp(18)
            },
        )
        giveUp.setOnClickListener {
            hide()
            onGiveUp()
        }

        scroll.addView(
            content,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE,
        ).apply {
            // 弹出数字键盘时尽量压缩悬浮层高度，内容可滚动到“解锁/回桌面”。
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        root = scroll
        targetPkg = pkg
        val added = runCatching { wm.addView(scroll, params) }.isSuccess
        if (!added) {
            root = null
            targetPkg = null
            return false
        }
        // 仅普通密码模式且设了自动到期时排期；仅 AI 模式 lockUntil 恒为 0，不会进入这里。
        if (requirePin) {
            scheduleExpiryCheck(app, pkg, scroll, onExpired)
        }
        return true
    }

    private fun showError(view: TextView, text: String) {
        view.text = text
        view.visibility = View.VISIBLE
    }

    /**
     * 普通模式到期检查：到点先让 Store.isLocked 做惰性清理（解锁 + 写日志），成功后撤下悬浮层。
     * 若时钟回拨或到期被延长导致仍处于锁定，则按最新 until 重新排期。
     */
    private fun scheduleExpiryCheck(app: Context, pkg: String, view: ScrollView, onExpired: (String) -> Unit) {
        expiryView?.let { old -> expiryRunnable?.let { old.removeCallbacks(it) } }
        expiryRunnable = null
        if (root !== view) return
        if (!AppLockStore.requirePin(app, pkg)) return
        val until = AppLockStore.lockUntil(app, pkg)
        if (until <= 0L) return
        val delay = until - System.currentTimeMillis()
        if (delay <= 0L) {
            hide()
            onExpired(pkg)
            return
        }
        val runnable = object : Runnable {
            override fun run() {
                if (root !== view) return
                if (!AppLockStore.requirePin(app, pkg)) return
                val stillLocked = AppLockStore.isLocked(app, pkg)
                if (stillLocked) {
                    scheduleExpiryCheck(app, pkg, view, onExpired)
                } else {
                    hide()
                    onExpired(pkg)
                }
            }
        }
        expiryView = view
        expiryRunnable = runnable
        view.postDelayed(runnable, delay)
    }

    private fun roundedBg(
        color: Int,
        radiusPx: Float,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusPx
        if (strokeColor != null && strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
}
