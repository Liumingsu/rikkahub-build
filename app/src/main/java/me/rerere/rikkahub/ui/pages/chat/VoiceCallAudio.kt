package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.security.MessageDigest
import java.util.concurrent.Executor

/**
 * 实时通话的 Android 音频桥（#129）。职责边界：
 *
 * 1. **通话级音频焦点**：整通电话只申请一次 `AUDIOFOCUS_GAIN`（`USAGE_VOICE_COMMUNICATION`），
 *    而不是旧实现每开一次 ASR 就申请/释放一次（那样会打断用户音乐、也不会感知外部焦点抢占）。
 *    - `LOSS_TRANSIENT` / `LOSS_TRANSIENT_CAN_DUCK` → 门控 `TRANSIENT_PAUSE`，暂停收音与朗读；收到 `GAIN` 自动恢复。
 *    - `LOSS` → `PERMANENT_LOST`；迟到的 `GAIN` 不自动复活，必须用户点击「恢复收音」走 [resumeAudio]。
 *    - 来电、系统弹窗、其他通话/导航抢焦点都会表现为上述回调；本类不读取通讯录/电话号码/通话状态。
 * 2. **声学能力实测**：通过 `registerAudioRecordingCallback` 找到本 App 的录音会话；只有
 *    `VOICE_COMMUNICATION` 音源的会话才会 attach `AcousticEchoCanceler`/`NoiseSuppressor`，
 *    并以 `enabled && hasControl()` 判定「真的生效」。`isAvailable()` 只代表系统声称支持。
 * 3. **输出路线**：API 31+ 读 `communicationDevice` 并监听通信设备/音频模式变化；低版本用输出设备 + SCO/扬声器状态
 *    并每 500ms 轮询，配合 `AudioDeviceCallback`。路线只作门控/诊断用，本类不改音频模式、不切扬声器
 *    （那需要 MODIFY_AUDIO_SETTINGS，且交给系统/现有录音配置更稳）。
 * 4. **逐机型验证**：`enabled && hasControl()` 仍不能证明该机型的 AEC 真能压住外放尾音，
 *    因此免按键必须由用户在当前路线、当前设备上实测后显式确认；验证按「设备指纹 + 路线」存
 *    `SharedPreferences("voice_loop_acoustic")`，换机/刷机/换路线即失效。未验证一律半双工。
 *
 * 线程：公开方法须在主线程调用（控制器在 Main 上 start/stop；UI 回调也在 Main）。
 * 所有系统回调都 post 回主线程再改门控，避免竞态。
 */
class VoiceCallAudioBridge(
    context: Context,
    private val gate: VoiceAudioGate,
    private val diagnostics: VoiceLoopDiagnostics,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val audioManager: AudioManager? =
        runCatching { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }
    private val store = VoiceAcousticVerificationStore(appContext)

    private var started = false
    private var attachedSessionId = 0
    private var aec: AcousticEchoCanceler? = null
    private var noise: NoiseSuppressor? = null
    private var focusRequest: AudioFocusRequest? = null
    private var removeCommunicationListener: (() -> Unit)? = null
    private var removeModeListener: (() -> Unit)? = null

    /**
     * 开始通话音频：采样设备能力、登记观察者、申请通话级焦点。
     * @return 是否拿到音频焦点；false 时调用方应报错结束通话（仍须调用 [end] 清理）。
     */
    fun begin(): Boolean {
        if (started) {
            return gate.state.value.focus == VoiceFocusState.HELD || !gate.state.value.focusRequired
        }
        val am = audioManager ?: run {
            diagnostics.record(VoiceDiagKind.ERROR, gate = gate.state.value, code = "NO_AUDIO_SERVICE")
            return false
        }
        started = true
        // 设备能力（系统声称）与当前路线先入快照，再申请焦点。
        val aecSupported = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val nsSupported = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        gate.setAcoustic(VoiceCaptureSource.NONE, aecSupported, false, nsSupported, false)
        diagnostics.record(VoiceDiagKind.ACOUSTIC_PROBE, gate = gate.state.value)
        gate.setVerifiedRoutes(store.verifiedRoutes())
        registerObservers(am)
        refreshRoute()
        mainHandler.postDelayed(routePoll, ROUTE_POLL_MS)
        val granted = requestFocus(am)
        if (granted) {
            gate.onFocusEvent(VoiceFocusEvent.GRANTED)
            diagnostics.record(VoiceDiagKind.FOCUS_GRANTED, gate = gate.state.value)
        } else {
            diagnostics.record(VoiceDiagKind.FOCUS_DENIED, gate = gate.state.value)
        }
        return granted
    }

    /** 结束通话：注销观察者、释放 AEC/NS、归还焦点。可重复调用。 */
    fun end() {
        if (!started) return
        started = false
        mainHandler.removeCallbacks(routePoll)
        val before = gate.state.value
        if (before.callActive) {
            gate.setAcoustic(
                VoiceCaptureSource.NONE,
                before.echoCancelerSupported,
                false,
                before.noiseSuppressorSupported,
                false,
            )
            logBargeInChange(before, gate.state.value)
        }
        releaseEffects()
        attachedSessionId = 0
        audioManager?.let { am ->
            unregisterObservers(am)
            focusRequest?.let { request -> runCatching { am.abandonAudioFocusRequest(request) } }
        }
        focusRequest = null
    }

    // ---------------------------------------------------------------- 音频焦点

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change -> handleFocusChange(change) }

    private fun handleFocusChange(change: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { handleFocusChange(change) }
            return
        }
        if (!started) return
        val before = gate.state.value
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                gate.onFocusEvent(VoiceFocusEvent.PERMANENT_LOSS)
                val after = gate.state.value
                if (after.focus != before.focus) {
                    diagnostics.record(VoiceDiagKind.FOCUS_PERMANENT_LOSS, gate = after)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                gate.onFocusEvent(VoiceFocusEvent.TRANSIENT_LOSS)
                val after = gate.state.value
                if (after.focus != before.focus) {
                    diagnostics.record(
                        VoiceDiagKind.FOCUS_TRANSIENT_LOSS,
                        gate = after,
                        code = if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) "CAN_DUCK" else "TRANSIENT",
                    )
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                gate.onFocusEvent(VoiceFocusEvent.GAIN)
                val after = gate.state.value
                when {
                    before.focus == VoiceFocusState.PERMANENT_LOST -> diagnostics.record(
                        VoiceDiagKind.FOCUS_LATE_GAIN_IGNORED,
                        gate = after,
                    )
                    before.focus == VoiceFocusState.TRANSIENT_PAUSE && after.focus == VoiceFocusState.HELD -> diagnostics.record(
                        VoiceDiagKind.FOCUS_RESTORED,
                        gate = after,
                    )
                }
            }
            else -> Unit
        }
    }

    private fun requestFocus(am: AudioManager): Boolean {
        focusRequest?.let { old -> runCatching { am.abandonAudioFocusRequest(old) } }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        return runCatching {
            am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
    }

    /**
     * 用户显式恢复：仅在 `PERMANENT_LOST`（或暂停中用户主动点恢复）时重新申请焦点；
     * 成功才把门控置回 HELD，失败保持暂停，不假装已恢复。
     */
    fun resumeAudio(): Boolean {
        if (!started) return false
        val am = audioManager ?: return false
        val before = gate.state.value
        if (before.focus == VoiceFocusState.HELD) return true
        if (before.focus != VoiceFocusState.PERMANENT_LOST && before.focus != VoiceFocusState.TRANSIENT_PAUSE) {
            return false
        }
        if (requestFocus(am)) {
            gate.onFocusEvent(VoiceFocusEvent.USER_RESUME_GRANTED)
            diagnostics.record(VoiceDiagKind.FOCUS_RESUME_GRANTED, gate = gate.state.value)
            return true
        }
        diagnostics.record(VoiceDiagKind.FOCUS_RESUME_DENIED, gate = gate.state.value)
        return false
    }

    // ---------------------------------------------------------------- 录音会话与 AEC/NS

    // API 29 才引入 AudioRecordingCallback / registerAudioRecordingCallback；
    // minSdk 26 的机器上不能在构造期创建该匿名对象（会 NoClassDefFoundError），
    // 所以延迟到 API 29+ 的注册路径里再创建，并在 end() 里清空引用。
    @RequiresApi(Build.VERSION_CODES.Q)
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createRecordingCallback(): AudioManager.AudioRecordingCallback =
        object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                handleRecordings(configs.orEmpty())
            }
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun handleRecordings(configs: List<AudioRecordingConfiguration>) {
        if (!started) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { handleRecordings(configs) }
            return
        }
        val voice = configs.firstOrNull {
            it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION
        }
        val source = when {
            voice != null -> VoiceCaptureSource.VOICE_COMMUNICATION
            configs.isNotEmpty() -> VoiceCaptureSource.OTHER
            else -> VoiceCaptureSource.NONE
        }
        val targetSession = if (source == VoiceCaptureSource.VOICE_COMMUNICATION) {
            voice?.clientAudioSessionId ?: 0
        } else {
            0
        }
        if (targetSession != attachedSessionId) {
            releaseEffects()
            attachedSessionId = targetSession
            if (targetSession > 0) attachEffects(targetSession)
        }
        publishAcoustic(source)
    }

    private fun attachEffects(sessionId: Int) {
        aec = runCatching {
            if (!AcousticEchoCanceler.isAvailable()) return@runCatching null
            AcousticEchoCanceler.create(sessionId)?.also { effect ->
                runCatching {
                    effect.setEnableStatusListener(enableListener)
                    effect.setControlStatusListener(controlListener)
                    effect.setEnabled(true)
                }
            }
        }.getOrNull()
        noise = runCatching {
            if (!NoiseSuppressor.isAvailable()) return@runCatching null
            NoiseSuppressor.create(sessionId)?.also { effect ->
                runCatching {
                    effect.setEnableStatusListener(enableListener)
                    effect.setControlStatusListener(controlListener)
                    effect.setEnabled(true)
                }
            }
        }.getOrNull()
    }

    private val enableListener = AudioEffect.OnEnableStatusChangeListener { _, _ ->
        mainHandler.post { if (started) publishAcoustic(gate.state.value.captureSource) }
    }

    private val controlListener = AudioEffect.OnControlStatusChangeListener { _, _ ->
        mainHandler.post { if (started) publishAcoustic(gate.state.value.captureSource) }
    }

    private fun releaseEffects() {
        val oldAec = aec
        aec = null
        oldAec?.let { effect ->
            runCatching { effect.setEnableStatusListener(null) }
            runCatching { effect.setControlStatusListener(null) }
            runCatching { effect.setEnabled(false) }
            runCatching { effect.release() }
        }
        val oldNoise = noise
        noise = null
        oldNoise?.let { effect ->
            runCatching { effect.setEnableStatusListener(null) }
            runCatching { effect.setControlStatusListener(null) }
            runCatching { effect.setEnabled(false) }
            runCatching { effect.release() }
        }
    }

    private fun isEffectActive(effect: AudioEffect?): Boolean {
        if (effect == null) return false
        return runCatching { effect.enabled && effect.hasControl() }.getOrDefault(false)
    }

    /**
     * 一次原子更新「音源 + 支持情况 + 真实生效情况」，并仅在变化时记诊断。
     * 生效判定：效果对象存在，且 `enabled && hasControl()` 都为真。
     */
    private fun publishAcoustic(source: VoiceCaptureSource) {
        val before = gate.state.value
        val aecSupported = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val nsSupported = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        val aecActive = isEffectActive(aec)
        val nsActive = isEffectActive(noise)
        gate.setAcoustic(source, aecSupported, aecActive, nsSupported, nsActive)
        val after = gate.state.value
        if (before.captureSource != after.captureSource ||
            before.echoCancelerSupported != after.echoCancelerSupported ||
            before.echoCancelerActive != after.echoCancelerActive ||
            before.noiseSuppressorSupported != after.noiseSuppressorSupported ||
            before.noiseSuppressorActive != after.noiseSuppressorActive
        ) {
            diagnostics.record(VoiceDiagKind.ACOUSTIC_PROBE, gate = after)
        }
        logBargeInChange(before, after)
    }

    // ---------------------------------------------------------------- 输出路线

    private val routePoll = object : Runnable {
        override fun run() {
            if (!started) return
            refreshRoute()
            mainHandler.postDelayed(this, ROUTE_POLL_MS)
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshRoute()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshRoute()
        }
    }

    private fun registerObservers(am: AudioManager) {
        runCatching { am.registerAudioDeviceCallback(deviceCallback, mainHandler) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val callback = recordingCallback ?: createRecordingCallback().also { recordingCallback = it }
            runCatching { am.registerAudioRecordingCallback(callback, mainExecutor) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val communicationListener = AudioManager.OnCommunicationDeviceChangedListener { refreshRoute() }
            runCatching { am.addOnCommunicationDeviceChangedListener(mainExecutor, communicationListener) }
                .onSuccess {
                    removeCommunicationListener = { am.removeOnCommunicationDeviceChangedListener(communicationListener) }
                }
            val modeListener = AudioManager.OnModeChangedListener { refreshRoute() }
            runCatching { am.addOnModeChangedListener(mainExecutor, modeListener) }
                .onSuccess { removeModeListener = { am.removeOnModeChangedListener(modeListener) } }
        }
    }

    private fun unregisterObservers(am: AudioManager) {
        runCatching { removeCommunicationListener?.invoke() }
        removeCommunicationListener = null
        runCatching { removeModeListener?.invoke() }
        removeModeListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            recordingCallback?.let { callback ->
                runCatching { am.unregisterAudioRecordingCallback(callback) }
            }
        }
        recordingCallback = null
        runCatching { am.unregisterAudioDeviceCallback(deviceCallback) }
    }

    private fun refreshRoute() {
        if (!started) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { refreshRoute() }
            return
        }
        val route = detectRoute()
        val before = gate.state.value
        if (route == before.route) return
        gate.setRoute(route)
        val after = gate.state.value
        if (after.route != route) return // 通话已结束，endCall 之后不再改门控
        diagnostics.record(VoiceDiagKind.ROUTE_CHANGE, gate = after, code = after.bargeInMode.name)
        logBargeInChange(before, after)
    }

    private fun detectRoute(): VoiceOutputRoute {
        val am = audioManager ?: return VoiceOutputRoute.UNKNOWN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            modernRoute(am)?.let { return it }
        }
        return legacyRoute(am)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun modernRoute(am: AudioManager): VoiceOutputRoute? {
        val device = runCatching { am.communicationDevice }.getOrNull() ?: return null
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> VoiceOutputRoute.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> VoiceOutputRoute.EARPIECE
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            -> VoiceOutputRoute.HEADSET
            // BLE 音箱、USB 音箱、AUX、HDMI 等可能仍是外放路径，未验证前一律按未知（半双工）。
            else -> VoiceOutputRoute.UNKNOWN
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyRoute(am: AudioManager): VoiceOutputRoute {
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        val speakerOn = runCatching { am.isSpeakerphoneOn }.getOrDefault(false)
        val wired = outputs.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        val bluetoothSco = runCatching { am.isBluetoothScoOn }.getOrDefault(false)
        val bluetoothMedia = !speakerOn && outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (wired || bluetoothSco || bluetoothMedia) return VoiceOutputRoute.HEADSET
        if (speakerOn) return VoiceOutputRoute.SPEAKER
        return if (am.mode == AudioManager.MODE_IN_COMMUNICATION || am.mode == AudioManager.MODE_IN_CALL) {
            VoiceOutputRoute.EARPIECE
        } else {
            VoiceOutputRoute.SPEAKER
        }
    }

    // ---------------------------------------------------------------- 逐机型免按键验证

    /**
     * 用户在当前路线上实测确认「免按键可用」。只在回声路径已受控（AEC 实时生效 + VOICE_COMMUNICATION，
     * 或耳机）时允许；写入后若当前路线已通过验证，门控立即切到 HANDS_FREE。
     */
    fun confirmHandsFreeOnThisDevice(): Boolean {
        if (!started) return false
        val before = gate.state.value
        if (before.route == VoiceOutputRoute.UNKNOWN || !before.echoPathControlled) return false
        store.markVerified(before.route, verified = true)
        gate.setVerifiedRoutes(store.verifiedRoutes())
        val after = gate.state.value
        diagnostics.record(VoiceDiagKind.VERIFY_GRANTED, gate = after, verifiedOverride = true)
        logBargeInChange(before, after)
        return after.bargeInMode == VoiceBargeInMode.HANDS_FREE
    }

    /** 撤销本机当前路线的免按键验证；立即降级为半双工（下同路线不再免按键）。 */
    fun revokeHandsFreeOnThisDevice(): Boolean {
        if (!started) return false
        val before = gate.state.value
        if (before.route == VoiceOutputRoute.UNKNOWN) return false
        store.markVerified(before.route, verified = false)
        gate.setVerifiedRoutes(store.verifiedRoutes())
        val after = gate.state.value
        diagnostics.record(VoiceDiagKind.VERIFY_REVOKED, gate = after, verifiedOverride = false)
        logBargeInChange(before, after)
        return after.bargeInMode == VoiceBargeInMode.HALF_DUPLEX
    }

    private fun logBargeInChange(before: VoiceGateState, after: VoiceGateState) {
        if (before.bargeInMode != after.bargeInMode) {
            diagnostics.record(VoiceDiagKind.BARGE_IN_MODE, gate = after, code = after.bargeInMode.name)
        }
    }

    private companion object {
        const val ROUTE_POLL_MS = 500L
    }
}

/**
 * 逐机型验证标记。键 = `verified_<设备指纹前 8 字节 hex>_<路线>`，指纹只存哈希、不落盘明文、不进日志。
 * 换了手机、刷机、换输出路线都需要重新验证；不跨设备同步。
 */
private class VoiceAcousticVerificationStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val deviceKey: String = runCatching {
        val identity = listOf(Build.MANUFACTURER, Build.MODEL, Build.DEVICE, Build.FINGERPRINT).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        digest.take(8).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }.getOrDefault("unknown")

    fun verifiedRoutes(): Set<VoiceOutputRoute> = VoiceOutputRoute.values()
        .filter { it != VoiceOutputRoute.UNKNOWN && prefs.getBoolean(key(it), false) }
        .toSet()

    fun markVerified(route: VoiceOutputRoute, verified: Boolean) {
        if (route == VoiceOutputRoute.UNKNOWN) return
        runCatching { prefs.edit().putBoolean(key(route), verified).apply() }
    }

    private fun key(route: VoiceOutputRoute): String = "verified_${deviceKey}_${route.name}"

    private companion object {
        const val PREFS_NAME = "voice_loop_acoustic"
    }
}
