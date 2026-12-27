package me.rerere.rikkahub.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.WAKE_WORD_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.voice.VoiceMicrophoneHandoff
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.wake.WakePromptIntentFactory
import me.rerere.rikkahub.data.wake.WakeResponseStore
import me.rerere.rikkahub.data.wake.WakeVoicePlayer
import me.rerere.rikkahub.data.wake.WakeWordStore
import org.koin.core.context.GlobalContext

/**
 * 语音唤醒：常驻听一句话，听到唤醒词就弹一条提醒。
 *
 * 用的是手机自带的语音识别，不额外带模型。
 */
class VoiceWakeService : android.app.Service() {

    private var recognizer: SpeechRecognizer? = null
    private var phrase: String = "Elowen"
    private var running = false
    /** 同一次识别会话里已经命中过；后续 partial/onResults 不再重复触发提醒与回应。 */
    private var hitHandled = false
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val settingsStore: SettingsStore? by lazy {
        runCatching { GlobalContext.get().get<SettingsStore>() }.getOrNull()
    }
    /** UI 层提供的唤醒提示小窗 Intent 构造器；DI 未接线时为 null，本次唤醒只发普通通知。 */
    private val wakePromptIntentFactory: WakePromptIntentFactory? by lazy {
        runCatching { GlobalContext.get().get<WakePromptIntentFactory>() }
            .onFailure { Log.w(TAG, "未找到 WakePromptIntentFactory，唤醒只发普通通知，不弹小窗", it) }
            .getOrNull()
    }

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
        startLibrarySync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_PAUSE -> {
                // 暂停 = 把麦克风还回去，通话要用
                running = false
                handler.removeCallbacksAndMessages(null)
                // 播到一半被暂停/关闭时立刻停声，并把字幕退回普通提醒
                WakeVoicePlayer.stop(notifyFailure = true)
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
        hitHandled = false
        if (!VoiceMicrophoneHandoff.shared.canWakeCapture()) {
            running = true
            scheduleStartListening(800L)
            return
        }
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
                scheduleStartListening(800L)
            }
        }

        override fun onResults(results: Bundle?) {
            // 最终结果：未命中的话隔一小会儿重新开一轮识别
            handle(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), final = true)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            // 中间结果只用来提前发现唤醒词；未命中时什么都不做，让这一轮识别自然结束
            handle(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION), final = false)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handle(candidates: List<String>?, final: Boolean) {
        // 一次说话可能先后收到多条 partial 和最终的 onResults，只在第一次命中时回应；
        // 命中后那一轮已经预约了下一轮识别的延时，后续回调一律不再重复处理。
        if (hitHandled) return
        val hit = candidates?.any { it.contains(phrase) } == true
        var nextListenDelayMs = 300L
        if (!hit && !final) return
        if (hit) {
            hitHandled = true
            nextListenDelayMs = 1_500L
            // 上一次回应的声音还没放完就又被叫醒：先停掉旧的，避免两段叠在一起
            WakeVoicePlayer.stop(notifyFailure = false)

            // 用户主动生成过的预合成回应：只有开关开着、助手/音色/语调未变、未过期且文件完好才会被选中；
            // 任何一项不满足（空库、过期、静音/通话中、文件损坏）都直接退回原来的提醒。
            // settings.init == true 表示还是未加载完的占位配置，此时不能拿来比对助手/音色
            val settings = settingsStore?.settingsFlow?.value
            val playback = if (settings != null && !settings.init) {
                runCatching { WakeResponseStore.pickPlayable(this, settings) }.getOrNull()
            } else {
                null
            }
            // 能盖悬浮窗就盖悬浮窗（解锁状态也能看见），否则退回通知。
            // 选中回应时，悬浮窗先把这句回应作为字幕显示；播放失败再退回「在。」。
            if (WakeWordOverlay.canDraw(this)) {
                WakeWordOverlay.show(this, phrase, subtitle = playback?.entry?.text)
            } else {
                WakeWordNotifier.show(this, phrase, wakePromptIntentFactory)
            }
            var started = false
            if (playback != null) {
                val url = playback.file
                started = WakeVoicePlayer.play(
                    context = this,
                    playback = playback,
                    onFailed = {
                        // 播放出错/超时：字幕退回普通提醒；悬浮窗保留
                        WakeWordOverlay.updateSubtitle(null)
                        Log.w(TAG, "唤醒回应播放失败，已退回普通提醒：${url.name}")
                    },
                    onFinished = {
                        // 正常播完：字幕退回普通提醒「在。」；悬浮窗保留，用户可继续点「进来说话」
                        WakeWordOverlay.updateSubtitle(null)
                    },
                )
            }
            if (started && playback != null) {
                // 播放期间别让悬浮窗按默认 12 秒收起（否则会把还没播完的语音一起掐掉）
                WakeWordOverlay.postponeAutoDismiss(playback.entry.durationMs + 8_000L)
                // 说话期间先不重新开识别：既避免把回应录回麦克风，也避免刚开口就被打断；
                // 等语音放完（或播放器超时兜底）再继续听。
                nextListenDelayMs = (playback.entry.durationMs + 1_500L).coerceIn(2_500L, 13_000L)
            } else {
                WakeWordOverlay.updateSubtitle(null)
            }
            rebuildNotification()
        }
        // 命中与否都继续听
        if (running) {
            scheduleStartListening(nextListenDelayMs)
        }
    }

    /**
     * 延迟重开识别。若此时回应语音还在播，就等它放完（或播放器超时兜底）再多等 300ms；
     * 避免把回应自己的声音录回麦克风，也避免识别器和说话声互相打断。
     */
    private fun scheduleStartListening(delayMs: Long) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (!running) return@postDelayed
            val remaining = WakeVoicePlayer.remainingMs()
            if (remaining > 0L) {
                scheduleStartListening(remaining + 300L)
            } else {
                startListening()
            }
        }, delayMs.coerceAtLeast(0L))
    }

    /**
     * 回应库的生命周期同步：助手切换/删除、TTS 供应商或音色变化、混音设置变化、开关关闭时，
     * 旧条目立即失效并被实际删除（元数据 + 私有目录里的音频文件）。
     * 语调选择存在独立文件里、没有可观察的 Flow，所以再加一个 30 秒的低频兜底清理。
     */
    private fun startLibrarySync() {
        val store = settingsStore ?: return
        val app = applicationContext
        scope.launch {
            combine(store.settingsFlow, VoiceMixStore.observe(app)) { settings, _ -> settings }
                .collectLatest { settings ->
                    // settings.init == true 是启动时尚未读盘的占位配置，等真实设置出来再同步
                    if (settings.init) return@collectLatest
                    withContext(Dispatchers.IO) {
                        runCatching {
                            if (WakeResponseStore.isEnabled(app)) {
                                WakeResponseStore.sync(app, settings)
                            } else {
                                WakeResponseStore.clear(app)
                            }
                        }.onFailure { Log.w(TAG, "同步唤醒回应库失败", it) }
                    }
                }
        }
        scope.launch {
            while (isActive) {
                delay(LIBRARY_SYNC_INTERVAL_MS)
                val settings = store.settingsFlow.value
                if (settings.init) continue
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (WakeResponseStore.isEnabled(app)) {
                            WakeResponseStore.sync(app, settings)
                        } else {
                            WakeResponseStore.clear(app)
                        }
                    }.onFailure { Log.w(TAG, "低频同步唤醒回应库失败", it) }
                }
            }
        }
    }

    private fun rebuildNotification() {
        runCatching {
            startForegroundCompat()
        }
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        WakeVoicePlayer.stop(notifyFailure = true)
        scope.cancel()
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        private const val TAG = "VoiceWake"
        private const val NOTIFICATION_ID = 4201
        private const val LIBRARY_SYNC_INTERVAL_MS = 30_000L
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
