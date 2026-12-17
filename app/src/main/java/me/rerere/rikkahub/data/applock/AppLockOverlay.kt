package me.rerere.rikkahub.data.applock

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 用悬浮窗来挡人。
 *
 * 安卓从 10 起不让后台直接起 Activity，所以解锁页会被"压着"，
 * 用户要切回来才看得见。悬浮窗（需要"显示在其他应用上层"权限）能真的盖住。
 */
object AppLockOverlay {
    private var root: View? = null
    private var targetPkg: String? = null

    fun canShow(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isShowing(): Boolean = root != null

    fun hide() {
        val view = root ?: return
        val ctx = view.context
        runCatching {
            (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(view)
        }
        root = null
        targetPkg = null
    }

    fun show(context: Context, pkg: String, onUnlocked: (String) -> Unit, onGiveUp: () -> Unit) {
        if (root != null) return
        val app = context.applicationContext
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val label = runCatching {
            val info = app.packageManager.getApplicationInfo(pkg, 0)
            app.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault("这个应用")

        val density = app.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val container = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F6F4EE"))
            }
        }

        val title = TextView(app).apply {
            text = "$label 是锁着的"
            textSize = 20f
            setTextColor(Color.parseColor("#2A2A28"))
            gravity = Gravity.CENTER
        }
        val hintView = TextView(app).apply {
            text = AppLockStore.message(app, pkg) ?: "输入密码才能打开。"
            textSize = 14f
            setTextColor(Color.parseColor("#777777"))
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(20))
        }
        val input = EditText(app).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "密码"
            gravity = Gravity.CENTER
        }
        val error = TextView(app).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#B4552D"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        val unlock = Button(app).apply {
            text = "解锁"
        }
        val giveUp = Button(app).apply {
            text = "回桌面"
        }

        container.addView(title, LinearLayout.LayoutParams(-1, -2))
        container.addView(hintView, LinearLayout.LayoutParams(-1, -2))
        container.addView(input, LinearLayout.LayoutParams(-1, -2))
        container.addView(error, LinearLayout.LayoutParams(-1, -2))
        container.addView(unlock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        container.addView(giveUp, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        unlock.setOnClickListener {
            val pin = input.text.toString()
            if (AppLockStore.verifyPin(app, pin)) {
                hide()
                onUnlocked(pkg)
            } else {
                error.text = "密码不对"
                input.setText("")
            }
        }
        giveUp.setOnClickListener {
            hide()
            onGiveUp()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            android.graphics.PixelFormat.OPAQUE,
        )
        root = container
        targetPkg = pkg
        runCatching { wm.addView(container, params) }
            .onFailure {
                root = null
                targetPkg = null
            }
    }
}
