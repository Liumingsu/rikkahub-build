package me.rerere.rikkahub.data.screen

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.R
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** 截屏服务给界面回传的一次性结果。用 requestId 防串台。 */
sealed interface ScreenCaptureEvent {
    val requestId: String

    data class Success(
        override val requestId: String,
        val relativePath: String,
    ) : ScreenCaptureEvent

    data class Failure(
        override val requestId: String,
        val message: String,
    ) : ScreenCaptureEvent
}

/**
 * 进程内结果总线。截屏界面先 clear() 再发起，服务完成后 publish 一次。
 * 同一个应用进程里，前台服务与页面共享这个对象。
 */
object ScreenCaptureBus {
    private val _event = MutableStateFlow<ScreenCaptureEvent?>(null)
    val event: StateFlow<ScreenCaptureEvent?> = _event.asStateFlow()

    fun publish(event: ScreenCaptureEvent) {
        _event.value = event
    }

    fun clear() {
        _event.value = null
    }
}

/**
 * 「一起看屏幕」的截屏前台服务。
 *
 * 只截一帧，不持续录屏：
 * 1. 页面拿到 MediaProjection 授权结果后启动本服务；
 * 2. 服务先进入 mediaProjection 类型的前台，等 [CAPTURE_DELAY_MS] 让用户切到目标画面；
 * 3. ImageReader 取到第一帧，压成 JPEG 存到 filesDir/screen/captures/；
 * 4. 通过 [ScreenCaptureBus] 把相对路径回传给页面，然后释放投影并结束。
 *
 * 这个服务需要在 AndroidManifest.xml 里声明（见 docs/报告.md 的接线项）。
 */
class ScreenCaptureService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private var requestId: String = ""
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        requestId = intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty()
        if (!enterForeground()) {
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        @Suppress("DEPRECATION")
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            complete(ScreenCaptureEvent.Failure(requestId, "没有拿到屏幕授权。"))
            return START_NOT_STICKY
        }

        // 给用户一点时间切到想被看到的画面
        mainHandler.postDelayed({ capture(resultCode, resultData) }, CAPTURE_DELAY_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (!finished.get()) {
            ScreenCaptureBus.publish(
                ScreenCaptureEvent.Failure(requestId, "录屏被中断了，请再试一次。"),
            )
        }
        cleanup()
        super.onDestroy()
    }

    private fun enterForeground(): Boolean {
        return try {
            ensureChannel()
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
            complete(ScreenCaptureEvent.Failure(requestId, "系统没允许开始截屏（前台服务启动失败）。"))
            false
        }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "一起看屏幕",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "截取一帧屏幕时短暂显示"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): android.app.Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = launchIntent?.let { intent ->
            PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle("一起看屏幕")
            .setContentText("请切到想让我看的画面，${CAPTURE_DELAY_MS / 1000} 秒后自动截一帧")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun capture(resultCode: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            manager.getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            Log.w(TAG, "getMediaProjection failed", e)
            null
        }
        if (projection == null) {
            complete(ScreenCaptureEvent.Failure(requestId, "系统拒绝了录屏授权，请再授权一次。"))
            return
        }
        mediaProjection = projection

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                complete(ScreenCaptureEvent.Failure(requestId, "录屏被系统停止了。"))
            }
        }
        projectionCallback = callback
        try {
            // Android 14+ 要求先注册 Callback，再调用 createVirtualDisplay
            projection.registerCallback(callback, mainHandler)
        } catch (e: Exception) {
            Log.w(TAG, "registerCallback failed", e)
            complete(ScreenCaptureEvent.Failure(requestId, "系统拒绝了录屏授权，请再授权一次。"))
            return
        }

        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        if (width <= 0 || height <= 0) {
            complete(ScreenCaptureEvent.Failure(requestId, "读不到屏幕尺寸。"))
            return
        }

        val reader = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        } catch (e: Exception) {
            Log.w(TAG, "ImageReader failed", e)
            complete(ScreenCaptureEvent.Failure(requestId, "创建截图通道失败。"))
            return
        }
        imageReader = reader
        reader.setOnImageAvailableListener({ source ->
            val image = runCatching { source.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            val saved = runCatching { saveFrame(image) }.getOrNull()
            image.close()
            if (saved != null) {
                complete(ScreenCaptureEvent.Success(requestId, saved))
            } else {
                complete(ScreenCaptureEvent.Failure(requestId, "这一帧没保存下来，请再试一次。"))
            }
        }, mainHandler)

        try {
            virtualDisplay = projection.createVirtualDisplay(
                "screen-together",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler,
            )
        } catch (e: Exception) {
            Log.w(TAG, "createVirtualDisplay failed", e)
            complete(ScreenCaptureEvent.Failure(requestId, "开始录屏失败，请再授权一次。"))
            return
        }

        mainHandler.postDelayed({
            complete(ScreenCaptureEvent.Failure(requestId, "等不到画面，请再试一次。"))
        }, CAPTURE_TIMEOUT_MS)
    }

    private fun saveFrame(image: Image): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val pixelStride = plane.pixelStride
        if (pixelStride <= 0) return null
        val rowPadding = (plane.rowStride - pixelStride * width).coerceAtLeast(0)
        val paddedWidth = width + rowPadding / pixelStride
        val buffer = plane.buffer
        buffer.rewind()

        val raw = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        raw.copyPixelsFromBuffer(buffer)
        val cropped = if (paddedWidth > width) {
            Bitmap.createBitmap(raw, 0, 0, width, height)
        } else {
            raw
        }
        val scaled = scaleDown(cropped, MAX_CAPTURE_SIDE)
        val bytes = ByteArrayOutputStream().use { output ->
            if (scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                output.toByteArray()
            } else {
                null
            }
        }
        if (scaled !== cropped) scaled.recycle()
        if (cropped !== raw) cropped.recycle()
        raw.recycle()
        if (bytes == null) return null

        val store = ScreenTogetherStore(this)
        return store.relativePathOf(store.saveCapture("live", bytes))
    }

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest
        val targetWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    private fun complete(event: ScreenCaptureEvent) {
        if (!finished.compareAndSet(false, true)) return
        ScreenCaptureBus.publish(event)
        cleanup()
        stopSelf()
    }

    private fun cleanup() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
        val callback = projectionCallback
        val projection = mediaProjection
        projectionCallback = null
        mediaProjection = null
        runCatching { if (callback != null) projection?.unregisterCallback(callback) }
        runCatching { projection?.stop() }
    }

    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val CHANNEL_ID = "rikkahub_screen_together"
        private const val NOTIFICATION_ID = 46046
        private const val EXTRA_RESULT_CODE = "screen_capture_result_code"
        private const val EXTRA_RESULT_DATA = "screen_capture_result_data"
        private const val EXTRA_REQUEST_ID = "screen_capture_request_id"
        private const val MAX_CAPTURE_SIDE = 1600
        private const val JPEG_QUALITY = 85

        /** 授权后等这么多毫秒再截，让用户有时间切到别的应用。 */
        const val CAPTURE_DELAY_MS = 5_000L

        /** 过了这么久还没收到一帧就放弃。 */
        const val CAPTURE_TIMEOUT_MS = 12_000L

        /**
         * 检查这个版本是否具备截屏条件：Manifest 里声明了服务，Android 14+ 还声明了前台服务权限。
         * 主窗口接线完成后才返回 true；没接通时界面会引导用相册截图。
         */
        fun isAvailable(context: Context): Boolean {
            val serviceDeclared = context.packageManager.resolveService(
                Intent(context, ScreenCaptureService::class.java),
                0,
            ) != null
            if (!serviceDeclared) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val permissionGranted = ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION,
                ) == PackageManager.PERMISSION_GRANTED
                if (!permissionGranted) return false
            }
            return true
        }

        /** 由页面在拿到 MediaProjection 授权结果后调用。 */
        fun start(context: Context, resultCode: Int, data: Intent, requestId: String): Boolean {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.isSuccess
        }
    }
}
