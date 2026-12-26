package me.rerere.rikkahub.ui.pages.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 通话级音频门控（#129）：把「能不能开麦」从各段零散逻辑集中到一个纯 Kotlin 状态机里。
 *
 * 设计约束：
 * - 不假设设备会自动回消。只有「当前输出路线已在本机人工验证」且「回声路径受控」时才进入
 *   [VoiceBargeInMode.HANDS_FREE]；其余一律半双工：接通前、播放期间、播放结束后的尾音窗口都不开麦。
 * - 回声路径受控 = 耳机路线（物理隔离），或 VOICE_COMMUNICATION 音源上的 AEC 确实 enabled 且 hasControl。
 *   仅「系统声称支持 AEC」不算。
 * - 本文件不依赖 Android，可直接 JVM 单测；真正的设备能力采样在 VoiceCallAudio.kt。
 */
enum class VoiceBargeInMode { HALF_DUPLEX, HANDS_FREE }

enum class VoiceOutputRoute { SPEAKER, EARPIECE, HEADSET, UNKNOWN }

enum class VoiceFocusState { NONE, HELD, TRANSIENT_PAUSE, PERMANENT_LOST }

enum class VoiceFocusEvent { GRANTED, TRANSIENT_LOSS, PERMANENT_LOSS, GAIN, USER_RESUME_GRANTED }

enum class VoiceCaptureSource { NONE, VOICE_COMMUNICATION, OTHER }

enum class VoiceGateHold {
    CALL_INACTIVE,
    HOST_BACKGROUND,
    FOCUS_UNAVAILABLE,
    FOCUS_PAUSED,
    PLAYBACK_ACTIVE,
    PLAYBACK_TAIL,
    ACOUSTIC_NOT_VERIFIED,
    ECHO_PATH_UNCONTROLLED,
}

/**
 * 门控快照。所有字段在 Main 线程更新（bridge 的回调也 post 到主线程），UI 可只读观察。
 */
data class VoiceGateState(
    val callActive: Boolean = false,
    val foreground: Boolean = true,
    val focusRequired: Boolean = false,
    val focus: VoiceFocusState = VoiceFocusState.NONE,
    /** 识别器确实在监听。仅作观测/诊断，不作为开麦前置条件（否则死锁）。 */
    val listening: Boolean = false,
    /** 控制器自己的播报（逐条 speak / 心跳搭话）。 */
    val replyPlaybackActive: Boolean = false,
    /** VoiceMode 传入的真实 TTS 播放器状态（覆盖「模型仍在生成、句子已经在读」的流式播放）。 */
    val playerPlaybackActive: Boolean = false,
    /** 半双工下最后一次播放结束后的尾音保护截止时刻（与 [VoiceAudioGate.now] 同一时钟）。 */
    val playbackTailUntilMs: Long = 0L,
    val route: VoiceOutputRoute = VoiceOutputRoute.UNKNOWN,
    /** 已在本机人工验证可免按键的路线；按设备指纹隔离，存 SharedPreferences。 */
    val verifiedRoutes: Set<VoiceOutputRoute> = emptySet(),
    val captureSource: VoiceCaptureSource = VoiceCaptureSource.NONE,
    val echoCancelerSupported: Boolean = false,
    val echoCancelerActive: Boolean = false,
    val noiseSuppressorSupported: Boolean = false,
    val noiseSuppressorActive: Boolean = false,
) {
    val playbackActive: Boolean get() = replyPlaybackActive || playerPlaybackActive

    val focusPaused: Boolean
        get() = focus == VoiceFocusState.TRANSIENT_PAUSE || focus == VoiceFocusState.PERMANENT_LOST

    val focusPermanentlyLost: Boolean get() = focus == VoiceFocusState.PERMANENT_LOST

    /** 仅当前路线的验证有效；切到未验证路线立即失效。 */
    val deviceVerified: Boolean
        get() = route != VoiceOutputRoute.UNKNOWN && route in verifiedRoutes

    /** 回声路径是否受控：耳机物理隔离，或 VOICE_COMMUNICATION 音源上的 AEC 实时有效。 */
    val echoPathControlled: Boolean
        get() = route == VoiceOutputRoute.HEADSET ||
            (echoCancelerActive && captureSource == VoiceCaptureSource.VOICE_COMMUNICATION)

    val bargeInMode: VoiceBargeInMode
        get() = if (deviceVerified && echoPathControlled) {
            VoiceBargeInMode.HANDS_FREE
        } else {
            VoiceBargeInMode.HALF_DUPLEX
        }

    /** 声学自检入口可用：路由已知、回声路径受控、但本机该路线还未人工确认。 */
    val handsFreeTestAvailable: Boolean
        get() = callActive && route != VoiceOutputRoute.UNKNOWN && echoPathControlled && !deviceVerified

    /**
     * 当前不能开麦的全部原因（有顺序，便于诊断定位首要原因）。
     * 半双工下即使没有在播放，也会列出声学类原因，说明「为什么不是免按键」。
     */
    fun holdReasons(nowMs: Long): List<VoiceGateHold> {
        if (!callActive) return listOf(VoiceGateHold.CALL_INACTIVE)
        val holds = ArrayList<VoiceGateHold>(4)
        if (!foreground) holds.add(VoiceGateHold.HOST_BACKGROUND)
        when {
            focusPaused -> holds.add(VoiceGateHold.FOCUS_PAUSED)
            focusRequired && focus != VoiceFocusState.HELD -> holds.add(VoiceGateHold.FOCUS_UNAVAILABLE)
        }
        if (bargeInMode == VoiceBargeInMode.HALF_DUPLEX) {
            if (playbackActive) holds.add(VoiceGateHold.PLAYBACK_ACTIVE)
            if (nowMs < playbackTailUntilMs) holds.add(VoiceGateHold.PLAYBACK_TAIL)
            if (!deviceVerified) holds.add(VoiceGateHold.ACOUSTIC_NOT_VERIFIED)
            if (!echoPathControlled) holds.add(VoiceGateHold.ECHO_PATH_UNCONTROLLED)
        }
        return holds
    }

    fun captureAllowed(nowMs: Long): Boolean {
        if (!callActive || !foreground || focusPaused) return false
        if (focusRequired && focus != VoiceFocusState.HELD) return false
        if (bargeInMode == VoiceBargeInMode.HANDS_FREE) return true
        return !playbackActive && nowMs >= playbackTailUntilMs
    }
}

/**
 * 门控状态机。所有方法须在主线程调用（控制器、VoiceCallAudioBridge 的回调都回到主线程）。
 */
class VoiceAudioGate(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val _state = MutableStateFlow(VoiceGateState())
    val state: StateFlow<VoiceGateState> = _state.asStateFlow()

    fun now(): Long = nowMs()

    /** 通话开始。清空上一次的通话内状态，保留本机已验证路线。 */
    fun beginCall(focusRequired: Boolean) {
        _state.update { old ->
            VoiceGateState(
                callActive = true,
                foreground = true,
                focusRequired = focusRequired,
                verifiedRoutes = old.verifiedRoutes,
            )
        }
    }

    /** 通话结束：无论之前停在哪一步，立即回到「不可开麦」。 */
    fun endCall() {
        _state.update { old -> VoiceGateState(verifiedRoutes = old.verifiedRoutes) }
    }

    fun setForeground(foreground: Boolean) {
        _state.update { if (it.foreground == foreground) it else it.copy(foreground = foreground) }
    }

    fun setListening(listening: Boolean) {
        _state.update { if (!it.callActive || it.listening == listening) it else it.copy(listening = listening) }
    }

    /** 回复播报（控制器 speak / 心跳）占用/释放播放。 */
    fun setReplyPlayback(active: Boolean) = updatePlayback { it.copy(replyPlaybackActive = active) }

    /** 真实 TTS 播放器占用/释放播放（VoiceMode 的 playbackActive 流）。 */
    fun setPlayerPlayback(active: Boolean) = updatePlayback { it.copy(playerPlaybackActive = active) }

    private fun updatePlayback(transform: (VoiceGateState) -> VoiceGateState) {
        _state.update { before ->
            if (!before.callActive) return@update before
            val after = transform(before)
            if (after == before) return@update before
            val wasActive = before.playbackActive
            val nowActive = after.playbackActive
            when {
                wasActive && !nowActive -> after.copy(playbackTailUntilMs = nowMs() + PLAYBACK_TAIL_MS)
                !wasActive && nowActive -> after.copy(playbackTailUntilMs = 0L)
                else -> after
            }
        }
    }

    /**
     * 焦点状态迁移（纯逻辑，见 [VoiceFocusEvent]）：
     * - GRANTED：初次申请成功 → HELD（Permanent lost 后迟到的 GRANTED 不复活）。
     * - USER_RESUME_GRANTED：用户在永久丢失/暂停后手动恢复且系统再次批准 → HELD。
     * - TRANSIENT_LOSS：可恢复暂停（不覆盖永久丢失）。
     * - PERMANENT_LOSS：永久丢失，必须用户显式恢复。
     * - GAIN：只把 TRANSIENT_PAUSE 恢复成 HELD；永久丢失/从未持有都不受影响。
     */
    fun onFocusEvent(event: VoiceFocusEvent) {
        _state.update { s ->
            if (!s.callActive) return@update s
            val next = when (event) {
                VoiceFocusEvent.GRANTED -> when (s.focus) {
                    VoiceFocusState.NONE, VoiceFocusState.TRANSIENT_PAUSE -> VoiceFocusState.HELD
                    else -> s.focus
                }
                VoiceFocusEvent.USER_RESUME_GRANTED -> VoiceFocusState.HELD
                VoiceFocusEvent.TRANSIENT_LOSS -> if (s.focus == VoiceFocusState.PERMANENT_LOST) s.focus else VoiceFocusState.TRANSIENT_PAUSE
                VoiceFocusEvent.PERMANENT_LOSS -> VoiceFocusState.PERMANENT_LOST
                VoiceFocusEvent.GAIN -> if (s.focus == VoiceFocusState.TRANSIENT_PAUSE) VoiceFocusState.HELD else s.focus
            }
            if (next == s.focus) s else s.copy(focus = next)
        }
    }

    fun setRoute(route: VoiceOutputRoute) {
        _state.update { if (!it.callActive || it.route == route) it else it.copy(route = route) }
    }

    fun setVerifiedRoutes(routes: Set<VoiceOutputRoute>) {
        _state.update { if (it.verifiedRoutes == routes) it else it.copy(verifiedRoutes = routes) }
    }

    /** 录音回调与效果状态一次性原子更新，避免中间态被误判为免按键。 */
    fun setAcoustic(
        captureSource: VoiceCaptureSource,
        echoCancelerSupported: Boolean,
        echoCancelerActive: Boolean,
        noiseSuppressorSupported: Boolean,
        noiseSuppressorActive: Boolean,
    ) {
        _state.update { s ->
            if (!s.callActive) return@update s
            s.copy(
                captureSource = captureSource,
                echoCancelerSupported = echoCancelerSupported,
                echoCancelerActive = echoCancelerActive,
                noiseSuppressorSupported = noiseSuppressorSupported,
                noiseSuppressorActive = noiseSuppressorActive,
            )
        }
    }

    companion object {
        /** 半双工：播放结束后继续关麦的尾音窗口，覆盖 TTS 缓冲、扬声器余响与 ASR 起始抖动。 */
        const val PLAYBACK_TAIL_MS: Long = 450L
    }
}

/**
 * 进程内麦克风归属约定：实时通话 > 语音唤醒。
 *
 * #129 的通话侧归属契约：控制器 start/stop（含重连、焦点暂停）持有/释放 token，本对象即当前进程内
 * 唯一的通话占麦事实。唤醒侧在真正开麦前必须检查 [canWakeCapture] 并记 WAKE_HANDOFF_*（接线点见 handoff）；
 * 在唤醒侧接线前，它不会改变唤醒行为，只记录归属，因此不能据此声称已阻止唤醒抢麦。
 */
class VoiceMicrophoneHandoff {
    private var callToken: Long? = null

    @Synchronized
    fun acquireCall(token: Long): Boolean {
        val current = callToken
        if (current != null && current != token) return false
        callToken = token
        return true
    }

    @Synchronized
    fun releaseCall(token: Long) {
        if (callToken == token) callToken = null
    }

    @Synchronized
    fun callOwnsMic(): Boolean = callToken != null

    /** 唤醒识别器开麦前必须为 true；通话（含重连、焦点暂停）期间恒为 false。 */
    @Synchronized
    fun canWakeCapture(): Boolean = callToken == null

    @Synchronized
    fun currentCallToken(): Long? = callToken

    companion object {
        val shared: VoiceMicrophoneHandoff = VoiceMicrophoneHandoff()
    }
}
