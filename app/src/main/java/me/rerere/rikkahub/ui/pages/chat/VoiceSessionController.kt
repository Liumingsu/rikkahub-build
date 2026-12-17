package me.rerere.rikkahub.ui.pages.chat

import android.os.SystemClock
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
)

/** Capture and generation run independently. Only TTS owns an exclusive microphone pause. */
class VoiceSessionController(
    private val scope: CoroutineScope,
    private val getString: (Int) -> String,
    private val enqueueMessage: (String) -> Deferred<String?>,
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
    }

    private val mutableState = MutableStateFlow(VoiceSessionState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var sleepModeEnabled = false
    private var sleepAfterSecondsValue = DEFAULT_SLEEP_AFTER_SECONDS
    private var heartbeatEnabledValue = true
    private var privateModeValue = false
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reconnectRequested = false

    private sealed interface Event {
        data class Utterance(val text: String) : Event
        data class Reply(val text: String?) : Event
        data class Failed(val error: Exception, val retryable: Boolean) : Event
        data object Sleep : Event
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

    fun start(
        createAsr: () -> ASRController,
        speak: (suspend (String) -> Unit)?,
        stopSpeaking: () -> Unit,
        listenWhileReplying: Boolean = true,
        speakText: (suspend (String) -> Unit)? = null,
        onProsody: ((UserProsody?) -> Unit)? = null,
    ) {
        if (job?.isCompleted == false) return
        while (wakeSignal.tryReceive().isSuccess) {
            // 清掉上次残留的唤醒信号
        }
        reconnectRequested = false
        privateModeValue = false
        mutableState.value = configState(VoicePhase.Connecting)
        job = scope.launch {
            try {
                stopSpeaking()
                delay(200)
                var failures = 0
                while (isActive) {
                    val startedAt = SystemClock.elapsedRealtime()
                    try {
                        runSession(createAsr, speak, listenWhileReplying, speakText, onProsody)
                        break
                    } catch (e: VoiceRetryableException) {
                        if (SystemClock.elapsedRealtime() - startedAt >= HEALTHY_SESSION_MS) failures = 0
                        failures += 1
                        if (failures > MAX_RECONNECT_ATTEMPTS) throw e.failure
                        reconnectRequested = false
                        mutableState.update {
                            it.copy(
                                phase = VoicePhase.Connecting,
                                reconnecting = true,
                                reconnectAttempt = failures,
                                maxReconnectAttempts = MAX_RECONNECT_ATTEMPTS,
                                sleeping = false,
                                transcript = "",
                                inputLevel = 0f,
                                error = e.failure.message,
                            )
                        }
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
                reconnectRequested = false
                stopSpeaking()
            }
        }
    }

    private suspend fun runSession(
        createAsr: () -> ASRController,
        speak: (suspend (String) -> Unit)?,
        listenWhileReplying: Boolean,
        speakText: (suspend (String) -> Unit)?,
        onProsody: ((UserProsody?) -> Unit)?,
    ) = coroutineScope {
        val events = Channel<Event>(Channel.UNLIMITED)
        val submitted = Channel<Deferred<String?>>(Channel.UNLIMITED)
        val replies = ArrayDeque<String>()
        var asr: ASRController? = null
        var capture: Job? = null
        var heartbeatTurns = 0
        var heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)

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

        try {
            while (isActive) {
                // 81 睡眠：麦克风已释放，保持安静等唤醒。
                if (state.value.sleeping) {
                    mutableState.update { it.copy(phase = VoicePhase.Listening, reconnecting = false) }
                    wakeSignal.receive()
                    mutableState.update { it.copy(sleeping = false) }
                    continue
                }
                // Finish any sentence already in progress before giving TTS the microphone pause.
                if (speak != null && replies.isNotEmpty() && asr?.state?.value?.voiceTurn?.itemId == null) {
                    capture?.cancelAndJoin()
                    capture = null
                    asr = null
                    mutableState.update { it.copy(phase = VoicePhase.Speaking) }
                    speak(replies.removeFirst())
                    delay(300) // Let the loudspeaker's tail decay before opening the microphone.
                    // 37 通话心跳：每 2~4 句随机停顿一下，有时补一句短接话，再继续听。
                    if (heartbeatEnabledValue) {
                        heartbeatTurns += 1
                        if (heartbeatTurns >= heartbeatNext) {
                            heartbeatTurns = 0
                            heartbeatNext = Random.nextInt(HEARTBEAT_MIN_TURNS, HEARTBEAT_MAX_TURNS_EXCLUSIVE)
                            delay(Random.nextLong(HEARTBEAT_PAUSE_MIN_MS, HEARTBEAT_PAUSE_MAX_MS))
                            if (speakText != null && Random.nextFloat() < HEARTBEAT_BACKCHANNEL_PROBABILITY) {
                                val line = HEARTBEAT_LINES.random()
                                mutableState.update { it.copy(backchannel = line) }
                                runCatching { speakText(line) }
                                mutableState.update { it.copy(backchannel = null) }
                            }
                        }
                    }
                    continue
                }
                // Turn-based mode keeps the microphone closed until every reply has arrived and been spoken.
                if (capture == null && !listenWhileReplying && state.value.pendingReplies > 0) {
                    mutableState.update { it.copy(phase = VoicePhase.Waiting) }
                } else if (capture == null) {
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
                    val recorder = createAsr()
                    asr = recorder
                    capture = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            events.send(Event.Utterance(listen(recorder, onProsody)))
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
                        event.text?.takeIf { speak != null && it.isNotBlank() }?.let { replies.addLast(it) }
                    }
                    is Event.Failed -> {
                        if (event.retryable) throw VoiceRetryableException(event.error) else throw event.error
                    }
                    Event.Sleep -> {
                        capture?.join()
                        capture = null
                        asr = null
                        mutableState.update {
                            it.copy(
                                phase = VoicePhase.Listening,
                                sleeping = true,
                                transcript = "",
                                inputLevel = 0f,
                            )
                        }
                    }
                }
            }
        } finally {
            capture?.cancel()
            // Submitted messages belong to the chat queue; leaving voice mode only detaches observers.
            submitted.close()
        }
    }

    private suspend fun listen(
        asr: ASRController,
        onProsody: ((UserProsody?) -> Unit)?,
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
        }
    }

    private fun averageLevel(amplitudes: List<Float>): Float {
        if (amplitudes.isEmpty()) return 0f
        val recent = amplitudes.takeLast(32)
        return (recent.sum() / recent.size).coerceIn(0f, 1f)
    }

    fun stop() {
        job?.cancel()
        privateModeValue = false
        reconnectRequested = false
        mutableState.value = configState(VoicePhase.Off)
    }
}
