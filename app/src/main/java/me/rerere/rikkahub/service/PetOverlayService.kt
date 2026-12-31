package me.rerere.rikkahub.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.ACTION_OPEN_PET
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import kotlin.math.abs

private const val TAG = "PetOverlayService"

/**
 * 悬浮团子：用 [WindowManager] 在所有应用上层放一个小窗，显示
 * res/drawable-nodpi/pet_tuanzi.webp（和宠物页用的是同一张图）。
 *
 * - 拖动：移动时改窗口的 x/y；位移没超过触摸阈值才算轻点，拖动不会误触
 * - 轻点：收起悬浮窗，并打开 App 的宠物页
 * - 长按或点右上角 ×：只收起悬浮窗
 * - 服务是 specialUse 类型的前台服务，声明和 startForeground 的类型保持一致
 *   （Android 14+ 不一致会崩）；没有通知权限时系统不显示通知，但服务照常工作
 */
class PetOverlayService : Service() {

    companion object {
        const val ACTION_START = "me.rerere.rikkahub.action.PET_OVERLAY_START"
        const val ACTION_STOP = "me.rerere.rikkahub.action.PET_OVERLAY_STOP"
        const val NOTIFICATION_ID = 2006
        private const val CHANNEL_ID = "pet_overlay"

        private val _running = MutableStateFlow(false)

        /** 悬浮窗当前是否显示着，宠物页的按钮跟着它变 */
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, PetOverlayService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            appContext.stopService(Intent(appContext, PetOverlayService::class.java))
        }
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var longPressRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START, null -> {
                // 后台拿不到权限申请页，没权限就不显示，免得崩
                if (!Settings.canDrawOverlays(this)) {
                    Log.w(TAG, "no overlay permission, stop myself")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!startForegroundCompat()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                showOverlay()
                return START_NOT_STICKY
            }

            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        removeOverlay()
        _running.value = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean {
        return try {
            ensureNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            // 部分 OEM ROM 会在系统侧拒绝 FGS 类型权限，即使 Manifest 已声明也会抛 SecurityException
            Log.e(TAG, "Failed to start foreground service", e)
            false
        }
    }

    private fun ensureNotificationChannel() {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("悬浮团子")
                .setDescription("团子浮在其他应用上面时显示")
                .build()
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, RouteActivity::class.java).apply {
            action = ACTION_OPEN_PET
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = Intent(this, PetOverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle("悬浮团子")
            .setContentText("团子正浮在屏幕上，点这里回来看看它")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "收回团子", stopPendingIntent)
            .build()
    }

    private fun showOverlay() {
        if (overlayView != null) return

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val size = dp(96)

        val container = FrameLayout(this)

        val pet = ImageView(this).apply {
            setImageResource(R.drawable.pet_tuanzi)
            contentDescription = "团子"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        container.addView(
            pet,
            FrameLayout.LayoutParams(dp(84), dp(84), Gravity.CENTER),
        )

        // 右上角的小 ×，点它只收起悬浮窗
        val close = TextView(this).apply {
            text = "×"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#99000000"))
            }
            setOnClickListener { stopSelf() }
        }
        container.addView(
            close,
            FrameLayout.LayoutParams(dp(24), dp(24), Gravity.TOP or Gravity.END),
        )

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - size - dp(8)).coerceAtLeast(0)
            y = screenHeight / 3
        }

        // 拖动用 OnTouchListener 直接改窗口坐标；松手时位移没超过阈值才算轻点
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        val longPress = Runnable {
            if (!dragging) {
                longPressed = true
                stopSelf()
            }
        }
        longPressRunnable = longPress

        container.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    container.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        container.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        params.x = (startX + dx.toInt()).coerceIn(0, (screenWidth - size).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(0, (screenHeight - size).coerceAtLeast(0))
                        runCatching { wm.updateViewLayout(container, params) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    container.removeCallbacks(longPress)
                    if (!dragging && !longPressed) {
                        // 轻点：收起悬浮窗并回到 App 的宠物页
                        stopSelf()
                        openPetPage()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    container.removeCallbacks(longPress)
                    true
                }

                else -> false
            }
        }

        if (!runCatching { wm.addView(container, params) }.isSuccess) {
            Log.w(TAG, "addView failed")
            longPressRunnable = null
            stopSelf()
            return
        }
        windowManager = wm
        overlayView = container
        _running.value = true
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        longPressRunnable?.let { runnable -> view.removeCallbacks(runnable) }
        longPressRunnable = null
        runCatching { windowManager?.removeView(view) }
            .onFailure { Log.w(TAG, "removeView failed", it) }
        windowManager = null
    }

    private fun openPetPage() {
        val intent = Intent(this, RouteActivity::class.java).apply {
            action = ACTION_OPEN_PET
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "open pet page failed", it) }
    }
}
