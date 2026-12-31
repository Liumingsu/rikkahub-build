package me.rerere.rikkahub.ui.pages.chat

import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.asr.ASRController
import me.rerere.asr.ASRState
import me.rerere.asr.ASRStatus
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.voice.UserProsody
import me.rerere.rikkahub.data.voice.UserProsodyTap
import me.rerere.rikkahub.data.voice.VoiceMicrophoneHandoff
import me.rerere.rikkahub.service.MessageQueuePausedException

enum class VoicePhase { Off, Connecting, Listening, Transcribing, Waiting, Speaking, Error }

data class VoiceSessionState(
    val phase: VoicePhase = VoicePhase.Off,
    val transcript: String = "",
    val error: String? = null,
    val pendingReplies: Int = 0,
    /** 81：连接中断后正在有限次退避重连（phase 仍为 Connecting，界面保持存活）。 */
    val reconnecting: Boolean = false,
    val reconnectAttempt: Int = 0,
    val maxReconnectAttempts: Int = 3,
    /** 81 睡眠模式：安静一段时间后暂停采集、保持安静，唤醒后继续。 */
    val sleepMode: Boolean = false,
    val sleepAfterSeconds: Int = 45,
    val sleeping: Boolean = false,
    /** 82 私密模式：把音量/音高作为状态注入，并放松对周围环境的提及。 */
    val privateMode: Boolean = false,
    /** 37 通话心跳：每隔几句随机停顿或补一句短接话。 */
    val heartbeatEnabled: Boolean = true,
    /** 当前正在说的接话（字幕可显示）。 */
    val backchannel: String? = null,
    /** 本轮用户说话的音量峰值（0..1），用于声学语气摘要。 */
    val voiceLevel: Float = 0f,
    /** 当前实时输入音量（0..1）。 */
    val inputLevel: Float = 0f,
    /** #129 通话级音频门控：免按键（需本机本路线人工验证）或半双工。 */
    val bargeInMode: VoiceBargeInMode = VoiceBargeInMode.HALF_DUPLEX,
    /** #129 当前输出路线：外放/听筒/耳机/未知。 */
    val audioRoute: VoiceOutputRoute = VoiceOutputRoute.UNKNOWN,
    val echoCancellationSupported: Boolean = false,
    val echoCancellationActive: Boolean = false,
    val noiseSuppressionSupported: Boolean = false,
    val captureSource: VoiceCaptureSource = VoiceCaptureSource.NONE,
    /** 音频焦点被来电/其他应用抢占，收音与朗读均已暂停。 */
    val audioFocusPaused: Boolean = false,
    /** 焦点永久丢失：系统不会自动归还，需要用户点「恢复收音」。 */
    val audioFocusPermanent: Boolean = false,
    /** 当前输出路线已在本机人工验证可免按键。 */
    val handsFreeVerified: Boolean = false,
    /** 当前路线回声路径受控但尚未验证：可展示「免按键自检」入口。 */
    val handsFreeTestAvailable: Boolean = false,
    /** 打断计数（点「打断」或半双工外的自动插话）；UI 观察到变化后调 voiceSpeaker.interrupt()。 */
    val interruptNonce: Long = 0L,
) {
    val isActive: Boolean get() = phase != VoicePhase.Off && phase != VoicePhase.Error

    /** 音量分档：0 轻声 / 1 正常 / 2 响亮；只按档位变化更新提示词，避免频繁让前缀缓存失效。 */
    val voiceLevelBucket: Int
        get() = when {
            voiceLevel <= 0.34f -> 0
            voiceLevel <= 0.67f -> 1
            else -> 2
        }
}

/**
 * 通话界面要用到的新回调；默认空实现，老的调用方不改也能编译。
 * 同包（me.rerere.rikkahub.ui.pages.chat），ChatPage 接线时直接构造即可（无需 import）。
 */
data class VoiceCallUiControls(
    val conversationId: String = "",
    val onTogglePrivate: () -> Unit = {},
    val onToggleSleep: () -> Unit = {},
    val onSleepAfterChange: (Int) -> Unit = {},
    val onWake: () -> Unit = {},
    val onReconnectNow: () -> Unit = {},
    val onToggleHeartbeat: () -> Unit = {},
    val onStartNewConversation: (() -> Unit)? = null,
    /** 半双工「点一下打断」：停止当前朗读并丢弃尚未播出的旧回复。 */
    val onInterruptSpeech: (() -> Unit)? = null,
    /** 音频焦点永久丢失/暂停后，用户点「恢复收音」。 */
    val onResumeAudio: (() -> Unit)? = null,
    /** 用户在本机本路线实测免按键可用后的确认；未验证前保持半双工。 */
    val onConfirmHandsFree: (() -> Unit)? = null,
    /** 撤销本机本路线的免按键验证（换外放/蓝牙后回声变大时用）。 */
    val onRevokeHandsFree: (() -> Unit)? = null,
)

/**
 * Capture and generation run independently，但麦克风由通话级门控 [VoiceAudioGate] 统一裁决：
 * 接通前/后台/焦点被抢占/播放期间（半双工含尾音）不把扬声器尾音送进 ASR。
 * 只有设备声称支持 AEC 且实时生效（或耳机）并在本机人工验证通过后才开放免按键插话。
 */
class VoiceSessionController(
    private val scope: CoroutineScope,
    private val getString: (Int) -> String,
    private val enqueueMessage: (String) -> Deferred<String?>,
    private val handoff: VoiceMicrophoneHandoff = VoiceMicrophoneHandoff.shared,
) {
    companion object {
        const val DEFAULT_SLEEP_AFTER_SECONDS = 45
        const val MIN_SLEEP_AFTER_SECONDS = 10
        const val MAX_SLEEP_AFTER_SECONDS = 300
        const val MAX_RECONNECT_ATTEMPTS = 3
        private const val HEALTHY_SESSION_MS = 60_000L
        /** 约 -48dB（AudioAmplitude 把 -60dB..0dB 映射到 0..1）；高于它算有人声，低于它算安静。 */
        private const val SILENCE_THRESHOLD = 0.2f
        /** 80 韵律特征：等本地整句分析的最长时间；超时按「没测到」处理，不注入。 */
        private const val PROSODY_WAIT_MS = 800L
        /** 37 心跳：重连退避基数、间隔范围（句）、停顿范围（毫秒）。 */
        private const val RECONNECT_BASE_DELAY_MS = 1_000L
        private const val HEARTBEAT_MIN_TURNS = 2
        private const val HEARTBEAT_MAX_TURNS_EXCLUSIVE = 5
        private const val HEARTBEAT_PAUSE_MIN_MS = 450L
        private const val HEARTBEAT_PAUSE_MAX_MS = 1_500L
        private const val HEARTBEAT_BACKCHANNEL_PROBABILITY = 0.6f
        private val HEARTBEAT_LINES = listOf("嗯。", "嗯，我在听。", "好，我知道了。", "然后呢？")
        private val NEXT_CALL_TOKEN = AtomicLong(0L)
    }

    private val mutableState = MutableStateFlow(VoiceSessionState())
    val state = mutableState.asStateFlow()
    /** #129 通话级音频门控（只读观察；写入只经控制器/音频桥）。 */
    val audioGate = VoiceAudioGate()
    /** #129 脱敏诊断环形缓冲（不含原始音频、转写、提示词或密钥）。 */
    val diagnostics = VoiceLoopDiagnostics()
    private var job: Job? = null
    private var sleepModeEnabled = false
    private var sleepAfterSecondsValue = DEFAULT_SLEEP_AFTER_SECONDS
    private var heartbeatEnabledValue = true
    private var privateModeValue = false
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reconnectRequested = false
    private var callToken = 0L
    @Volatile private var audioBridgeRef: VoiceCallAudioBridge? = null
    @Volatile private var stopSpeakingRef: (() -> Unit)? = null
    @Volatile private var eventsRef: Channel<Event>? = null
    @Volatile private var userInterruptRequested = false
    @Volatile private var bargeInRequested = false
    @Volatile private var suppressRepliesUntilUtterance = false

    private sealed interface Event {
        data class Utterance(val text: String) : Event
        data class Reply(val text: String?) : Event
        data class Failed(val error: Exception, val retryable: Boolean) : Event
        data object Sleep : Event
        /** 非数据事件：只是唤醒主循环重新评估门控（焦点/打断/恢复）。 */
        data object GateChanged : Event
    }

    /** 静音超过设定时长：释放麦克风、保持安静，等唤醒后重开。 */
    private class VoiceSleep : Exception()

    /** 可重试的会话中断（采集/识别链路断开），外层按有限次退避重连。 */
    private class VoiceRetryableException(val failure: Exception) : Exception(failure.message, failure)

    private fun configState(phase: VoicePhase = VoicePhase.Off) = VoiceSessionState(
        phase = phase,
        sleepMode = sleepModeEnabled,
        sleepAfterSeconds = sleepAfterSecondsValue,
        privateMode = privateModeValue,
        heartbeatEnabled = heartbeatEnabledValue,
        maxReconnectAttempts = MAX_RECONNECT_ATTEMPTS,
    )

    fun setSleepModeEnabled(enabled: Boolean) {
        sleepModeEnabled = enabled
        val wasSleeping = mutableState.value.sleeping
        mutableState.update {
            it.copy(sleepMode = enabled, sleeping = if (enabled) it.sleeping else false)
        }
        if (!enabled && wasSleeping) wakeSignal.trySend(Unit)
    }

    fun toggleSleepMode() = setSleepModeEnabled(!sleepModeEnabled)

    fun setSleepAfterSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(MIN_SLEEP_AFTER_SECONDS, MAX_SLEEP_AFTER_SECONDS)
        sleepAfterSecondsValue = clamped
        mutableState.update { it.copy(sleepAfterSeconds = clamped) }
    }

    fun setHeartbeatEnabled(enabled: Boolean) {
        heartbeatEnabledValue = enabled
        mutableState.update { it.copy(heartbeatEnabled = enabled) }
    }

    fun toggleHeartbeat() = setHeartbeatEnabled(!heartbeatEnabledValue)

    fun setPrivateMode(enabled: Boolean) {
        privateModeValue = enabled
        mutableState.update { it.copy(privateMode = enabled) }
    }

    fun togglePrivateMode() = setPrivateMode(!privateModeValue)

    /** 唤醒睡眠中的通话（下一轮采集重新打开麦克风）。 */
    fun wake() {
        if (!mutableState.value.sleeping) return
        mutableState.update { it.copy(sleeping = false) }
        wakeSignal.trySend(Unit)
    }

    /** 重连等待中跳过剩余退避时间（仅在 reconnecting 时有效）。 */
    fun reconnectNow() {
        if (mutableState.value.reconnecting) reconnectRequested = true
    }

    /**
     * 宿主页面前后台：ON_START=true，ON_STOP=false。接通前/后台时门控拒绝开麦（在途采集会被
     * 主循环关闭），后台期间焦点仍保留以便回到前台恢复；语音会话本身仍由 [stop] 收尾。
     */
    fun setHostForeground(foreground: Boolean) {
        val before = audioGate.state.value
        if (!before.callActive) return
        audioGate.setForeground(foreground)
        val after = audioGate.state.value
        if (before.foreground == after.foreground) return
        publishGate(after)
        diagnostics.record(
            if (after.foreground) VoiceDiagKind.FOREGROUND_ON else VoiceDiagKind.FOREGROUND_OFF,
            phase = mutableState.value.phase,
            gate = after,
        )
        eventsRef?.trySend(Event.GateChanged)
    }

    /**
     * 半双工「点一下打断」：停掉正在读的 TTS、丢弃尚未读出的旧回复，麦克风保持开启；
     * 用户接下来这一句说完仍会照常得到新回复（不会因旧回复队列被误抑制）。
     */
    fun interruptSpeech() {
        if (!mutableState.value.isActive) return
        userInterruptRequested = true
        runCatching { stopSpeakingRef?.invoke() }
        val nonce = mutableState.value.interruptNonce + 1
        mutableState.update { it.copy(interruptNonce = nonce) }
        diagnostics.record(
            VoiceDiagKind.INTERRUPT_TAP,
            phase = mutableState.value.phase,
            gate = audioGate.state.value,
            holds = audioGate.state.value.holdReasons(audioGate.now()),
        )
        eventsRef?.trySend(Event.GateChanged)
    }

    /**
     * 用户显式恢复音频焦点：有音频桥时由桥重新申请（仅在永久丢失/暂停时有效），
     * 无桥（纯门控测试或未接入音频桥的宿主）时按用户确认恢复。
     */
    fun resumeAudio() {
        if (!mutableState.value.isActive) return
        val bridge = audioBridgeRef
        if (bridge != null) {
            runCatching { bridge.resumeAudio() }
            return
        }
        val before = audioGate.state.value
        if (before.focus == VoiceFocusState.HELD) return
        audioGate.onFocusEvent(VoiceFocusEvent.USER_RESUME_GRANTED)
        val after = audioGate.state.value
        publishGate(after)
        diagnostics.record(
            if (after.focus == VoiceFocusState.HELD) VoiceDiagKind.FOCUS_RESUME_GRANTED else VoiceDiagKind.FOCUS_RESUME_DENIED,
            phase = mutableState.value.phase,
            gate = after,
        )
    }

    /**
     * 用户在本机本路线实测免按键可用后确认。仅当回声路径受控（AEC 实时生效 +
     * VOICE_COMMUNICATION 音源，或耳机）且本机路线已知时成功；成功后立即切到免按键插话。
     */
    fun confirmHandsFreeOnThisDevice(): Boolean {
        if (!audioGate.state.value.callActive) return false
        val bridge = audioBridgeRef ?: return false
        val handsFree = runCatching { bridge.confirmHandsFreeOnThisDevice() }.getOrDefault(false)
        publishGate()
        return handsFree
    }

    /** 撤销本机本路线的免按键验证，立即降级为半双工（同一路线不再自动插话）。 */
    fun revokeHandsFreeOnThisDevice(): Boolean {
        if (!audioGate.state.value.callActive) return false
        val bridge = audioBridgeRef ?: return false
        val revoked = runCatching { bridge.revokeHandsFreeOnThisDevice() }.getOrDefault(false)
        publishGate()
        return revoked
    }

    /** 把门控快照同步进 UI 状态（只读镜像，不改门控本身）。 */
    private fun publishGate(gate: VoiceGateState = audioGate.state.value) {
        mutableState.update { s ->
            s.copy(
                bargeInMode = gate.bargeInMode,
                audioRoute = gate.route,
                echoCancellationSupported = gate.echoCancelerSupported,
                echoCancellationActive = gate.echoCancelerActive,
                noiseSuppressionSupported = gate.noiseSuppressorSupported,
                captureSource = gate.captureSource,
                audioFocusPaused = gate.focusPaused,
                audioFocusPermanent = gate.focusPermanentlyLost,
                handsFreeVerified = gate.deviceVerified,
                handsFreeTestAvailable = gate.handsFreeTestAvailable,
            )
        }
    }

    private fun recordPlaybackChange(before: VoiceGateState, after: VoiceGateState, source: String) {
        val phase = mutableState.value.phase
        if (!before.playbackActive && after.playbackActive) {
            diagnostics.record(VoiceDiagKind.PLAYBACK_START, phase = phase, gate = after, code = source)
        } else if (before.playbackActive && !after.playbackActive) {
            diagnostics.record(VoiceDiagKind.PLAYBACK_END, phase = phase, gate = after, code = source)
            val remainingMs = after.playbackTailUntilMs - audioGate.now()
            // 只有半双工才真正依赖尾音窗口；免按键模式不靠等待尾音。
            if (remainingMs > 0 && after.bargeInMode == VoiceBargeInMode.HALF_DUPLEX) {
                diagnostics.record(
                    VoiceDiagKind.PLAYBACK_TAIL_START,
                    phase = phase,
                    gate = after,
                    code = after.bargeInMode.name,
                    durationMs = remainingMs,
                )
            }
        }
    }

    /** 免按键模式下 ASR 在朗读期间检测到用户开口（voiceTurn 开始）：立即停声并记为一次自动插话。 */
    private fun onBargeInDetected() {
        val gate = audioGate.state.value
        if (gate.bargeInMode != VoiceBargeInMode.HANDS_FREE || !gate.playbackActive) return
        // 免按键插话：立即停声并抑制旧回复；用户这一句完成（Utterance）后解除抑制。
        bargeInRequested = true
        suppressRepliesUntilUtterance = true
        runCatching { stopSpeakingRef?.invoke() }
        val nonce = mutableState.value.interruptNonce + 1
        mutableState.update { it.copy(interruptNonce = nonce) }
        diagnostics.record(
            VoiceDiagKind.BARGE_IN_DETECTED,
            phase = mutableState.value.phase,
            gate = gate,
        )
        eventsRef?.trySend(Event.GateChanged)
    }

    fun start(
        createAsr: () -> ASRController,
        speak: (suspend (String) -> Unit)?,
        stopSpeaking: () -> Unit,
        listenWhileReplying: Boolean = true,
        speakText: (suspend (String) -> Unit)? = null,
        onProsody: ((UserProsody?) -> Unit)? = null,
        /** #129 真实 TTS 播放状态流（VoiceMode 的 playbackActive）；用于播放门控与尾音窗口。 */
        playbackActive: Flow<Boolean>? = null,
        /** #129 通话级音频桥：申请/归还音频焦点、检测音源与 AEC/NS、输出路线与逐机型验证。 */
        audioBridge: VoiceCallAudioBridge? = null,
    ) {
        if (job?.isCompleted == false) return
        while (wakeSignal.tryReceive().isSuccess) {
            // 清掉上次残留的唤醒信号
        }
        val token = NEXT_CALL_TOKEN.incrementAndGet()
        // 进程内麦克风归属：实时通话优先；唤醒侧在真正开麦前应检查 handoff.canWakeCapture()。
        if (!handoff.acquireCall(token)) {
            mutableState.value = configState(VoicePhase.Error).copy(
                error = "Another voice call is already using the microphone.",
            )
            diagnostics.record(VoiceDiagKind.WAKE_HANDOFF_ACQUIRE, phase = VoicePhase.Error, code = "DENIED")
            return
        }
        callToken = token
        reconnectRequested = false
        privateModeValue = false
        userInterruptRequested = false
        bargeInRequested = false
        suppressRepliesUntilUtterance = false
        audioBridgeRef = audioBridge
        stopSpeakingRef = stopSpeaking
        // 通话级门控先于任何录音器创建；有音频桥时焦点由桥在 begin() 中申请，其余情况不要求焦点。
        audioGate.beginCall(focusRequired = audioBridge != null)
        mutableState.value = configState(VoicePhase.Connecting)
        publishGate()
        diagnostics.record(VoiceDiagKind.CALL_BEGIN, phase = VoicePhase.Connecting, gate = audioGate.state.value)
        diagnostics.record(
            VoiceDiagKind.WAKE_HANDOFF_ACQUIRE,
            phase = VoicePhase.Connecting,
            gate = audioGate.state.value,
            code = "OK",
        )
        job = scope.launch {
            try {
                stopSpeaking()
                delay(200)
                val bridge = audioBridge
                if (bridge != null) {
                    val granted = try {
                        bridge.begin()
                    } catch (e: Exception) {
                        diagnostics.record(
                            VoiceDiagKind.ERROR,
                            phase = VoicePhase.Connecting,
                            gate = audioGate.state.value,
                            code = "BRIDGE_BEGIN_FAILED",
                        )
                        throw e
                    }
                    if (!granted) {
                        diagnostics.record(
                            VoiceDiagKind.ERROR,
                            phase = VoicePhase.Connecting,
                            gate = audioGate.state.value,
                            code = "FOCUS_DENIED",
                        )
                        throw IllegalStateException("Unable to acquire audio focus for the call. Try again later.")
                    }
                    publishGate()
                }
                var failures = 0
                while (isActive) {
                    val startedAt = SystemClock.elapsedRealtime()
                    try {
                        runSession(createAsr, speak, listenWhileReplying, speakText, onProsody, playbackActive)
                        break
                    } catch (e: VoiceRetryableException) {
                        if (SystemClock.elapsedRealtime() - startedAt >= HEALTHY_SESSION_MS) failures = 0
                        failures += 1
                        if (failures > MAX_RECONNECT_ATTEMPTS) {
                            diagnostics.record(
                                VoiceDiagKind.RECONNECT_EXHAUSTED,
                                phase = VoicePhase.Connecting,
                                gate = audioGate.state.value,
                                count = failures,
                            )
                            throw e.failure
                        }
                        reconnectRequested = false
                        mutableState.update {
                            it.copy(
                                phase = VoicePhase.Connecting,
                                reconnecting = true,
                                reconnectAttempt = failures,
                                maxReconnectAttempts = MAX_RECONNECT_ATTEMPTS,
                                sleeping = false,
                                transcript = "",
                                // 重连后旧的 submitted 收集器已结束，未回的回复不会再有事件回调；
                                // 清零避免 turn-based 下 pendingReplies 永不归零而一直停在 Waiting。
                                pendingReplies = 0,
                                inputLevel = 0f,
                                error = e.failure.message,
                            )
                        }
                        diagnostics.record(
                            VoiceDiagKind.RECONNECT_SCHEDULED,
                            phase = VoicePhase.Connecting,
                            gate = audioGate.state.value,
                            count = failures,
                        )
                        stopSpeaking()
                        // 退避 1s → 2s → 4s；用户点「立即重连」可提前结束等待。
                        val waitMs = RECONNECT_BASE_DELAY_MS shl (failures - 1)
                        var waited = 0L
                        while (waited < waitMs && !reconnectRequested) {
                            delay(100)
                            waited += 100
                        }
                        reconnectRequested = false
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException && !isActive) throw e
                diagnostics.record(
                    VoiceDiagKind.ERROR,
                    phase = mutableState.value.phase,
                    gate = audioGate.state.value,
                    code = when (e) {
                        is TimeoutCancellationException -> "ASR_TIMEOUT"
                        is MessageQueuePausedException -> "QUEUE_PAUSED"
                        else -> "CALL_FAILED"
                    },
                )
                mutableState.update {
                    it.copy(
                        phase = VoicePhase.Error,
                        reconnecting = false,
                        sleeping = false,
                        error = when (e) {
                            is TimeoutCancellationException -> "Speech recognition timed out. Restart voice mode."
                            is MessageQueuePausedException -> getString(R.string.chat_page_voice_queue_paused)
                            else -> e.message ?: getString(R.string.chat_page_voice_failed)
                        },
                    )
                }
            } finally {
                runCatching { stopSpeaking() }
                if (callToken == token) {
                    // 本次通话仍是当前会话：由这里统一收尾（桥、门控、麦克风归属）。
                    reconnectRequested = false
                    userInterruptRequested = false
                    bargeInRequested = false
                    suppressRepliesUntilUtterance = false
                    audioGate.setListening(false)
                    runCatching { audioBridge?.end() }
                    callToken = 0L
                    handoff.releaseCall(token)
                    audioBridgeRef = null
                    stopSpeakingRef = null
                    eventsRef = null
                    audioGate.endCall()
                    publishGate()
                    diagnostics.record(VoiceDiagKind.WAKE_HANDOFF_RELEASE, gate = audioGate.state.value)
                    diagnostics.record(VoiceDiagKind.CALL_END, gate = audioGate.state.value, code = "CALL_END")
                } else {
                    // stop() 或新会话已接管门控：只释放本协程自己的音频桥和朗读，不触碰新会话状态。
                    runCatching { audioBridge?.end() }
                }
            }
        }
    }

    private suspend fun runSession(
        createAsr: () -> ASRController,
        speak: (suspend (String) -> Unit)?,
        listenWhileReplying: Boolean,
        speakText: (suspend (String) -> Unit)?,
        onProsody: ((UserProsody?) -> Unit)?,
        playbackActive: Flow<Boolean>?,
    ) = coroutineScope {
        val events = Channel<Event>(Channel.UNLIMITED)
        val submitted = Channel<Deferred<String?>>(Channel.UNLIMITED)
        val replies = ArrayDeque<String>()
        var asr: ASRController? = null
        var capture: Job? = null
        var heartbeatTurns = 0
        var heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)
        var lastFocusPaused = audioGate.state.value.focusPaused
        eventsRef = events

        // 关麦统一入口：门控先置「未在听」，取消采集协程并等它释放 ASR；登记脱敏原因。
        suspend fun closeCapture(reason: String) {
            val running = capture
            val recorder = asr
            capture = null
            asr = null
            if (running != null || recorder != null) {
                audioGate.setListening(false)
                if (running != null) {
                    running.cancelAndJoin()
                } else if (recorder != null) {
                    runCatching { recorder.dispose() }
                }
                diagnostics.record(
                    VoiceDiagKind.CAPTURE_CLOSED,
                    phase = state.value.phase,
                    gate = audioGate.state.value,
                    code = reason,
                )
            } else {
                audioGate.setListening(false)
            }
        }

        // Await replies in submission order, without blocking capture. Queue removal returns null.
        launch {
            try {
                for (reply in submitted) events.send(Event.Reply(reply.await()))
            } catch (e: Exception) {
                if (e is CancellationException && !isActive) throw e
                // 取消/排队暂停/模型错误不是链路问题：不自动重连，交给界面显示错误。
                events.send(Event.Failed(e, retryable = false))
            }
        }
        // 门控状态镜像；焦点被来电/其他应用抢占时立刻停声并唤醒主循环关麦。
        launch {
            audioGate.state.collect { gs ->
                publishGate(gs)
                if (gs.focusPaused && !lastFocusPaused) {
                    runCatching { stopSpeakingRef?.invoke() }
                    diagnostics.record(
                        VoiceDiagKind.INTERRUPTION,
                        phase = state.value.phase,
                        gate = gs,
                        code = if (gs.focusPermanentlyLost) "FOCUS_PERMANENT_LOSS" else "FOCUS_TRANSIENT_LOSS",
                    )
                }
                lastFocusPaused = gs.focusPaused
                events.send(Event.GateChanged)
            }
        }
        // 真实 TTS 播放器状态（含界面其他朗读）：播放期间/尾音窗口不给开麦（半双工）。
        if (playbackActive != null) {
            launch {
                playbackActive.collect { active ->
                    val before = audioGate.state.value
                    audioGate.setPlayerPlayback(active)
                    val after = audioGate.state.value
                    if (before.playbackActive != after.playbackActive) {
                        recordPlaybackChange(before, after, "PLAYER")
                        events.send(Event.GateChanged)
                    }
                }
            }
        }

        try {
            while (isActive) {
                // 81 睡眠：麦克风已释放，保持安静等唤醒。
                if (state.value.sleeping) {
                    mutableState.update { it.copy(phase = VoicePhase.Listening, reconnecting = false) }
                    wakeSignal.receive()
                    mutableState.update { it.copy(sleeping = false) }
                    continue
                }
                // 点按「打断」或免按键检测到用户开口：丢弃尚未读出的旧句子。
                if (userInterruptRequested || bargeInRequested) {
                    val tap = userInterruptRequested
                    val voiceBargeIn = bargeInRequested
                    userInterruptRequested = false
                    bargeInRequested = false
                    // 点按打断：若此刻还没开麦（AI 在朗读/思考），旧回复到下一句用户发言前一律不播；
                    // 若正在听用户说这一句（capture 在跑），它完成后仍要正常朗读新回复。
                    // 免按键插话的抑制已在 onBargeInDetected 置位，由 Utterance 完成时解除。
                    if (tap) suppressRepliesUntilUtterance = capture == null
                    replies.clear()
                    heartbeatTurns = 0
                    heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)
                    diagnostics.record(
                        VoiceDiagKind.INTERRUPTION,
                        phase = state.value.phase,
                        gate = audioGate.state.value,
                        code = when {
                            tap && voiceBargeIn -> "USER_INTERRUPT+VOICE_BARGE_IN"
                            tap -> "USER_INTERRUPT"
                            else -> "VOICE_BARGE_IN"
                        },
                    )
                }
                val now = audioGate.now()
                val gate = audioGate.state.value
                // 通话级音频门控：焦点丢失（来电/其他应用占用）、外放播放中、尾音未散、未获焦点——都不给开麦。
                if (gate.focusPaused) {
                    closeCapture("FOCUS")
                    replies.clear()
                    heartbeatTurns = 0
                    mutableState.update {
                        it.copy(
                            phase = VoicePhase.Connecting,
                            reconnecting = false,
                            audioFocusPaused = gate.focusPaused,
                            audioFocusPermanent = gate.focusPermanentlyLost,
                            transcript = if (gate.focusPermanentlyLost) "" else it.transcript,
                            inputLevel = 0f,
                            voiceLevel = 0f,
                        )
                    }
                    publishGate(gate)
                    events.receive()
                    continue
                }
                if (gate.bargeInMode == VoiceBargeInMode.HALF_DUPLEX && gate.playbackActive) {
                    closeCapture("PLAYBACK")
                    mutableState.update {
                        it.copy(phase = VoicePhase.Speaking, audioFocusPaused = false, audioFocusPermanent = false)
                    }
                    publishGate(gate)
                    events.receive()
                    continue
                }
                val tailRemaining = gate.playbackTailUntilMs - now
                if (gate.bargeInMode == VoiceBargeInMode.HALF_DUPLEX && tailRemaining > 0L) {
                    if (capture != null) closeCapture("TAIL")
                    mutableState.update {
                        it.copy(phase = VoicePhase.Speaking, audioFocusPaused = false, audioFocusPermanent = false)
                    }
                    publishGate(gate)
                    delay(tailRemaining)
                    continue
                }
                if (!gate.captureAllowed(now)) {
                    closeCapture("GATED")
                    diagnostics.record(
                        VoiceDiagKind.CAPTURE_BLOCKED,
                        phase = state.value.phase,
                        gate = gate,
                        holds = gate.holdReasons(now),
                    )
                    mutableState.update {
                        it.copy(
                            phase = VoicePhase.Connecting,
                            audioFocusPaused = false,
                            audioFocusPermanent = false,
                        )
                    }
                    publishGate(gate)
                    events.receive()
                    continue
                }
                mutableState.update { it.copy(audioFocusPaused = false, audioFocusPermanent = false) }
                // Finish any sentence already in progress before giving TTS the microphone pause.
                if (speak != null && replies.isNotEmpty() && asr?.state?.value?.voiceTurn?.itemId == null) {
                    closeCapture("SPEAK")
                    mutableState.update { it.copy(phase = VoicePhase.Speaking) }
                    val replyText = replies.removeFirst()
                    val before = audioGate.state.value
                    audioGate.setReplyPlayback(true)
                    val after = audioGate.state.value
                    recordPlaybackChange(before, after, "REPLY")
                    var speakFailure: Throwable? = null
                    try {
                        speak(replyText)
                    } catch (t: Throwable) {
                        speakFailure = t
                    } finally {
                        val wasPlaying = audioGate.state.value
                        audioGate.setReplyPlayback(false)
                        recordPlaybackChange(wasPlaying, audioGate.state.value, "REPLY")
                    }
                    speakFailure?.let { throw it }
                    // 37 通话心跳：每 2~4 句随机停顿一下，有时补一句短接话，再继续听。
                    // 心跳与接话同样经播放器/TTS：半双工下播完由尾音门控等 450ms 后才开麦。
                    if (heartbeatEnabledValue && !userInterruptRequested && !audioGate.state.value.focusPaused &&
                        !audioGate.state.value.playbackActive
                    ) {
                        heartbeatTurns += 1
                        if (heartbeatTurns >= heartbeatNext) {
                            heartbeatTurns = 0
                            heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)
                            delay(Random.nextLong(HEARTBEAT_PAUSE_MIN_MS, HEARTBEAT_PAUSE_MAX_MS))
                            if (speakText != null && !userInterruptRequested &&
                                !audioGate.state.value.focusPaused &&
                                !audioGate.state.value.playbackActive &&
                                Random.nextFloat() < HEARTBEAT_BACKCHANNEL_PROBABILITY
                            ) {
                                val line = HEARTBEAT_LINES.random()
                                mutableState.update { it.copy(backchannel = line) }
                                val hbBefore = audioGate.state.value
                                audioGate.setReplyPlayback(true)
                                recordPlaybackChange(hbBefore, audioGate.state.value, "HEARTBEAT")
                                try {
                                    runCatching { speakText(line) }
                                } finally {
                                    val hbWasPlaying = audioGate.state.value
                                    audioGate.setReplyPlayback(false)
                                    recordPlaybackChange(hbWasPlaying, audioGate.state.value, "HEARTBEAT")
                                    mutableState.update { it.copy(backchannel = null) }
                                }
                            }
                        }
                    }
                    continue
                }
                // Turn-based mode keeps the microphone closed until every reply has arrived and been spoken.
                if (capture == null && !listenWhileReplying && state.value.pendingReplies > 0) {
                    mutableState.update { it.copy(phase = VoicePhase.Waiting) }
                } else if (capture == null) {
                    val recovering = state.value.reconnecting
                    val attempt = state.value.reconnectAttempt
                    mutableState.update {
                        it.copy(
                            phase = VoicePhase.Connecting,
                            transcript = "",
                            reconnecting = false,
                            reconnectAttempt = 0,
                            error = null,
                            sleeping = false,
                            voiceLevel = 0f,
                            inputLevel = 0f,
                        )
                    }
                    diagnostics.record(
                        VoiceDiagKind.CAPTURE_OPEN,
                        phase = state.value.phase,
                        gate = audioGate.state.value,
                        code = if (recovering) "RECONNECT" else "OPEN",
                        count = if (recovering) attempt else 0,
                    )
                    val recorder = createAsr()
                    asr = recorder
                    capture = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            events.send(Event.Utterance(listen(recorder, onProsody, recovering, attempt)))
                        } catch (e: VoiceSleep) {
                            events.send(Event.Sleep)
                        } catch (e: Exception) {
                            if (e is CancellationException && !isActive) throw e
                            events.send(Event.Failed(e, retryable = true))
                        }
                    }
                }
                when (val event = events.receive()) {
                    is Event.Utterance -> {
                        capture?.join()
                        capture = null
                        asr = null
                        audioGate.setListening(false)
                        suppressRepliesUntilUtterance = false
                        heartbeatTurns = 0
                        heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)
                        diagnostics.record(
                            VoiceDiagKind.CAPTURE_CLOSED,
                            phase = state.value.phase,
                            gate = audioGate.state.value,
                            code = "UTTERANCE",
                        )
                        if (event.text.isNotBlank()) {
                            val reply = enqueueMessage(event.text)
                            mutableState.update {
                                it.copy(transcript = event.text, pendingReplies =
                                    it.pendingReplies + 1)
                            }
                            submitted.send(reply)
                        }
                    }
                    is Event.Reply -> {
                        mutableState.update { it.copy(pendingReplies = (it.pendingReplies - 1).coerceAtLeast(0)) }
                        event.text?.takeIf {
                            speak != null && it.isNotBlank() && !suppressRepliesUntilUtterance
                        }?.let { replies.addLast(it) }
                    }
                    is Event.Failed -> {
                        val hadCapture = capture != null || asr != null
                        // 识别服务明确报错（offline/鉴权/额度等）不自动重连：保留原文错误给界面；
                        // 只有「没有 errorMessage 的断链」才走有限次退避重连。
                        val asrError = asr?.state?.value?.errorMessage
                        capture = null
                        asr = null
                        audioGate.setListening(false)
                        if (hadCapture) {
                            diagnostics.record(
                                VoiceDiagKind.CAPTURE_CLOSED,
                                phase = state.value.phase,
                                gate = audioGate.state.value,
                                code = "FAILED",
                            )
                        }
                        if (event.retryable && asrError == null) {
                            throw VoiceRetryableException(event.error)
                        } else {
                            throw event.error
                        }
                    }
                    Event.Sleep -> {
                        capture?.join()
                        capture = null
                        asr = null
                        audioGate.setListening(false)
                        diagnostics.record(
                            VoiceDiagKind.CAPTURE_CLOSED,
                            phase = state.value.phase,
                            gate = audioGate.state.value,
                            code = "SLEEP",
                        )
                        mutableState.update {
                            it.copy(
                                phase = VoicePhase.Listening,
                                sleeping = true,
                                transcript = "",
                                inputLevel = 0f,
                            )
                        }
                    }
                    // 播放器/门控变化只用于唤醒主循环重新判定；无额外状态要改。
                    Event.GateChanged -> Unit
                }
            }
        } finally {
            capture?.cancel()
            if (eventsRef === events) eventsRef = null
            // Submitted messages belong to the chat queue; leaving voice mode only detaches observers.
            submitted.close()
        }
    }

    private suspend fun listen(
        asr: ASRController,
        onProsody: ((UserProsody?) -> Unit)?,
        recovering: Boolean = false,
        recoverAttempt: Int = 0,
    ): String {
        var tap: UserProsodyTap? = null
        var prosodyJob: Deferred<UserProsody?>? = null
        try {
            asr.start {}
            withTimeout(15_000) {
                asr.state.first {
                    check(it.errorMessage == null) { it.errorMessage.orEmpty() }
                    it.status != ASRStatus.Connecting
                }.also {
                    check(
                        it.status == ASRStatus.Listening || it.voiceTurn.isComplete
                    ) { "Unable to start speech recognition" }
                }
            }
            if (recovering) {
                diagnostics.record(
                    VoiceDiagKind.RECONNECT_RECOVERED,
                    phase = VoicePhase.Listening,
                    gate = audioGate.state.value,
                    count = recoverAttempt,
                )
            }
            // 80 韵律特征：识别那一路拿不到原始 PCM，这里在开始收音后另开一路旁路采集做整句分析；
            // 采集失败或无声学数据时分析结果为 null，回调把它清空，系统提示里不出现韵律段。
            if (onProsody != null) {
                tap = UserProsodyTap()
                tap.start(scope)
            }
            var ended: ASRState? = null
            withTimeout(120_000) {
                coroutineScope {
                    val states = Channel<ASRState>(Channel.CONFLATED)
                    val pump = launch { asr.state.collect { states.send(it) } }
                    try {
                        var lastLoudAt = SystemClock.elapsedRealtime()
                        var captureAnnounced = false
                        var bargeInSignalled = false
                        mutableState.update {
                            it.copy(phase = VoicePhase.Listening, inputLevel = 0f, voiceLevel = 0f)
                        }
                        while (ended == null) {
                            val sleepAfterMs = if (sleepModeEnabled) sleepAfterSecondsValue * 1_000L else null
                            val next = if (sleepAfterMs == null) {
                                states.receive()
                            } else {
                                val remaining = (lastLoudAt + sleepAfterMs - SystemClock.elapsedRealtime())
                                    .coerceAtLeast(0L)
                                withTimeoutOrNull(remaining) { states.receive() }
                            }
                            if (next == null) {
                                if (sleepModeEnabled) throw VoiceSleep()
                                lastLoudAt = SystemClock.elapsedRealtime()
                                continue
                            }
                            check(next.errorMessage == null) { next.errorMessage.orEmpty() }
                            check(
                                next.status == ASRStatus.Listening || next.voiceTurn.isComplete
                            ) { "Speech recognition disconnected" }
                            val level = averageLevel(next.amplitudes)
                            val now = SystemClock.elapsedRealtime()
                            if (next.transcript.isNotBlank() || next.amplitudes.any { it > SILENCE_THRESHOLD }) {
                                lastLoudAt = now
                            }
                            // 真正进入识别监听才在门控里置 listening；重连成功后在这里恢复。
                            if (!captureAnnounced) {
                                captureAnnounced = true
                                audioGate.setListening(true)
                                diagnostics.record(
                                    VoiceDiagKind.CAPTURE_OPENED,
                                    phase = VoicePhase.Listening,
                                    gate = audioGate.state.value,
                                )
                            }
                            // 免按键插话：只有「已在本机本路线验证免按键」且 ASR 报告用户开口（voiceTurn 开始）
                            // 且当前确有播放时才自动停声。半双工下这一路不通，用户需点「打断」。
                            if (!bargeInSignalled) {
                                val gateNow = audioGate.state.value
                                if (gateNow.bargeInMode == VoiceBargeInMode.HANDS_FREE &&
                                    gateNow.playbackActive &&
                                    next.voiceTurn.itemId != null
                                ) {
                                    bargeInSignalled = true
                                    onBargeInDetected()
                                }
                            }
                            mutableState.update { current ->
                                current.copy(
                                    phase = VoicePhase.Listening,
                                    transcript = next.transcript,
                                    inputLevel = level,
                                    voiceLevel = maxOf(current.voiceLevel, level),
                                    sleeping = false,
                                )
                            }
                            if (next.voiceTurn.speechEnded) ended = next
                        }
                    } finally {
                        pump.cancel()
                    }
                }
            }
            asr.pauseCapture()
            val endedState = checkNotNull(ended)
            mutableState.update { it.copy(phase = VoicePhase.Transcribing, transcript = endedState.transcript) }
            // 整句分析放到后台和「等最终转写」并行，最多多等 PROSODY_WAIT_MS，超时就当没测到。
            prosodyJob = tap?.let { activeTap ->
                scope.async(Dispatchers.Default) { activeTap.finishAndAnalyze() }
            }
            val finalText = withTimeout(15_000) {
                asr.state.first {
                    check(it.errorMessage == null) { it.errorMessage.orEmpty() }
                    check(it.voiceTurn.isComplete || it.status == ASRStatus.Listening) {
                        "Speech recognition disconnected before the final transcript was received"
                    }
                    it.voiceTurn.isComplete
                }.voiceTurn.finalText.orEmpty()
            }
            val prosody = prosodyJob?.let { job ->
                withTimeoutOrNull(PROSODY_WAIT_MS) {
                    try {
                        job.await()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }?.takeIf { finalText.isNotBlank() }
            onProsody?.invoke(prosody)
            return finalText
        } finally {
            withContext(NonCancellable) {
                prosodyJob?.cancel()
                runCatching { tap?.close() }
            }
            asr.dispose()
            audioGate.setListening(false)
        }
    }

    private fun averageLevel(amplitudes: List<Float>): Float {
        if (amplitudes.isEmpty()) return 0f
        val recent = amplitudes.takeLast(32)
        return (recent.sum() / recent.size).coerceIn(0f, 1f)
    }

    fun stop() {
        val token = callToken
        val bridge = audioBridgeRef
        val wasActive = token != 0L || mutableState.value.isActive
        job?.cancel()
        job = null
        // 先解除麦克风归属与门控，再让旧协程的 finally 看到 callToken 已变，不重复清理新会话。
        callToken = 0L
        if (token != 0L) handoff.releaseCall(token)
        audioGate.endCall()
        runCatching { bridge?.end() }
        audioBridgeRef = null
        stopSpeakingRef = null
        eventsRef = null
        userInterruptRequested = false
        bargeInRequested = false
        suppressRepliesUntilUtterance = false
        privateModeValue = false
        reconnectRequested = false
        publishGate()
        if (wasActive) {
            diagnostics.record(VoiceDiagKind.WAKE_HANDOFF_RELEASE, gate = audioGate.state.value)
            diagnostics.record(VoiceDiagKind.CALL_END, gate = audioGate.state.value, code = "STOP")
        }
        mutableState.value = configState(VoicePhase.Off)
    }
}
