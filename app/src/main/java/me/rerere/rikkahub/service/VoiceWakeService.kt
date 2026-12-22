package me.rerere.rikkahub.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.WAKE_WORD_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.data.wake.WakeWordStore

/**
 * 语音唤醒：常驻听一句话，听到唤醒词就弹一条提醒。
 *
 * 用的是手机自带的语音识别，不额外带模型。
 */
class VoiceWakeService : android.app.Service() {

    private var recognizer: SpeechRecognizer? = null
    private var phrase: String = "Elowen"
    private var running = false

    override fun onCreate() {
        super.onCreate()
        // 没给麦克风权限就什么都不做，别假装在听
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Log.w(TAG, "没有麦克风权限，唤醒服务不启动")
            stopSelf()
            return
        }
        phrase = WakeWordStore.phrase(this)
        startForegroundCompat()
        startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_PAUSE -> {
                // 暂停 = 把麦克风还回去，通话要用
                running = false
                runCatching { recognizer?.stopListening() }
                runCatching { recognizer?.destroy() }
                recognizer = null
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, WAKE_WORD_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("听着呢")
            .setContentText("叫「$phrase」我就醒")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pending)
            .build()
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.w(TAG, "这台手机的语音识别不可用")
            stopSelf()
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(listener)
            }
        }
        running = true
        runCatching { recognizer?.startListening(buildIntent()) }
            .onFailure { Log.w(TAG, "启动识别失败", it) }
    }

    private fun buildIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) {
            // 静音超时、没听清这类错误很常见，重开就行
            if (running) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (running) startListening()
                }, 800)
            }
        }

        override fun onResults(results: Bundle?) {
            handle(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }

        override fun onPartialResults(partialResults: Bundle?) {
            handle(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handle(candidates: List<String>?) {
        val hit = candidates?.any { it.contains(phrase) } == true
        if (hit) {
            // 能盖悬浮窗就盖悬浮窗（解锁状态也能看见），否则退回通知
            if (WakeWordOverlay.canDraw(this)) {
                WakeWordOverlay.show(this, phrase)
            } else {
                WakeWordNotifier.show(this, phrase)
            }
            rebuildNotification()
        }
        // 命中与否都继续听
        if (running) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (running) startListening()
            }, if (hit) 1500 else 300)
        }
    }

    private fun rebuildNotification() {
        runCatching {
            startForegroundCompat()
        }
    }

    override fun onDestroy() {
        running = false
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        private const val TAG = "VoiceWake"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "me.rerere.rikkahub.action.STOP_WAKE"
        const val ACTION_PAUSE = "me.rerere.rikkahub.action.PAUSE_WAKE"

        fun start(context: Context) {
            val intent = Intent(context, VoiceWakeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceWakeService::class.java))
        }

        /** 通话开始时调用：先把麦克风让出来。 */
        fun pause(context: Context) {
            val intent = Intent(context, VoiceWakeService::class.java).apply {
                action = ACTION_PAUSE
            }
            runCatching { context.startService(intent) }
        }

        /** 通话结束后调用：如果开关还开着，就继续听。 */
        fun resume(context: Context) {
            if (!WakeWordStore.isEnabled(context)) return
            start(context)
        }
    }
}
