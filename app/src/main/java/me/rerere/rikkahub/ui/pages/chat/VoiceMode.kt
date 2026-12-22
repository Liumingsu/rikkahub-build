package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.asr.ASRController
import me.rerere.asr.ASRProviderSetting
import me.rerere.asr.providers.DashScopeASRController
import me.rerere.asr.providers.OpenAIRealtimeASRController
import me.rerere.asr.providers.VolcengineASRController
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceArchiveStore
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.voice.VoiceModeRuntime
import me.rerere.rikkahub.data.voice.VoiceTone
import me.rerere.rikkahub.ui.components.ui.permission.PermissionManager
import me.rerere.rikkahub.ui.components.ui.permission.PermissionRecordAudio
import me.rerere.rikkahub.ui.components.ui.permission.rememberPermissionState
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.tts.model.PlaybackStatus
import me.rerere.tts.provider.TTSManager
import okhttp3.OkHttpClient
import org.koin.compose.koinInject

/** Lives above adaptive drawer branches, so resizing does not recreate the voice session. */
@Composable
fun rememberVoiceModeStarter(
    vm: ChatVM,
    settings: Settings,
    onSentence: (String) -> Unit = {},
): () -> Unit {
    val context = LocalContext.current.applicationContext
    val client = koinInject<OkHttpClient>()
    val asr = LocalASRState.current
    val tts = LocalTTSState.current
    val toaster = LocalToaster.current
    val permission = rememberPermissionState(PermissionRecordAudio)
    PermissionManager(permission)
    val voice = vm.voiceSession
    val state by voice.state.collectAsStateWithLifecycle()
    val provider = settings.getSelectedASRProvider()
    val lifecycleOwner = LocalLifecycleOwner.current
    val ttsManager = koinInject<TTSManager>()
    val archiveScope = rememberCoroutineScope()
    val latestSettings by rememberUpdatedState(settings)
    val voiceMix by VoiceMixStore.observe(context).collectAsStateWithLifecycle()
    val audioManager = remember {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    // 81：通话配置（睡眠模式/静止时长/心跳）随界面持久化，下次进来沿用。
    val callPrefs = remember {
        context.getSharedPreferences("voice_call_prefs", Context.MODE_PRIVATE)
    }
    var callConfigLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(voice) {
        voice.setSleepModeEnabled(callPrefs.getBoolean("sleep_mode", false))
        voice.setSleepAfterSeconds(
            callPrefs.getInt("sleep_after_seconds", VoiceSessionController.DEFAULT_SLEEP_AFTER_SECONDS)
        )
        voice.setHeartbeatEnabled(callPrefs.getBoolean("heartbeat", true))
        callConfigLoaded = true
    }
    LaunchedEffect(
        callConfigLoaded,
        state.sleepMode,
        state.sleepAfterSeconds,
        state.heartbeatEnabled,
    ) {
        if (!callConfigLoaded) return@LaunchedEffect
        callPrefs.edit()
            .putBoolean("sleep_mode", state.sleepMode)
            .putInt("sleep_after_seconds", state.sleepAfterSeconds)
            .putBoolean("heartbeat", state.heartbeatEnabled)
            .apply()
    }

    // 36 声学语气摘要 / 82 私密模式：把当前音量、音高、语速、回响写成一句状态注入系统提示。
    // 只按「音量分档/音效/私密开关」更新，避免每帧改提示词导致前缀缓存失效。
    LaunchedEffect(state.isActive, state.privateMode, state.voiceLevelBucket, voiceMix) {
        val conversationId = vm.conversation.value.id
        if (!state.isActive) {
            VoiceModeRuntime.setTone(conversationId, null)
            VoiceModeRuntime.setProsody(conversationId, null)
            return@LaunchedEffect
        }
        val systemVolume = runCatching {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
        }.getOrDefault(0.5f)
        val fromMic = state.privateMode && state.voiceLevel > 0f
        VoiceModeRuntime.setTone(
            conversationId,
            VoiceTone(
                volume = if (fromMic) state.voiceLevel else systemVolume,
                volumeFromMic = fromMic,
                pitch = voiceMix.pitch,
                speed = voiceMix.speed,
                reverb = voiceMix.reverb,
                privateMode = state.privateMode,
            ),
        )
    }

    // 79 语音归档重播：通话中每说出口一句（ChatPage 的 VoiceCallSpeaker 通过 onSaid 写入 vm.voiceLine），
    // 就按会话重新合成一份音频存到 filesDir/voice_archive/<会话>/，供通话界面和语音页重播。
    LaunchedEffect(voice, vm, context) {
        var lastText = ""
        var lastAt = 0L
        vm.voiceLine.collect { line ->
            val text = line.trim()
            if (text.isEmpty() || !voice.state.value.isActive) return@collect
            val now = SystemClock.elapsedRealtime()
            if (text == lastText && now - lastAt < 10_000L) return@collect
            lastText = text
            lastAt = now
            if (!VoiceArchiveStore.isEnabled(context)) return@collect
            val ttsProvider = latestSettings.getSelectedTTSProvider() ?: return@collect
            val conversationId = vm.conversation.value.id.toString()
            archiveScope.launch(Dispatchers.IO) {
                runCatching {
                    VoiceArchiveStore.synthesizeToArchive(
                        context = context,
                        conversationId = conversationId,
                        ttsManager = ttsManager,
                        provider = ttsProvider,
                        text = text,
                    )
                }
            }
        }
    }

    DisposableEffect(voice, lifecycleOwner, provider, settings.getSelectedTTSProvider()) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) voice.stop()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            voice.stop()
            VoiceModeRuntime.setTone(vm.conversation.value.id, null)
            VoiceModeRuntime.setProsody(vm.conversation.value.id, null)
        }
    }

    val waitForSpeechEnd: suspend (Long) -> Unit = { budget ->
        runCatching {
            withTimeoutOrNull(budget) {
                combine(
                    tts.isSpeaking,
                    tts.playbackState,
                    tts.error,
                ) { speaking, playback, error ->
                    error != null ||
                        (!speaking && playback.status != PlaybackStatus.Buffering)
                }.first { it }
            }
        }
        Unit
    }

    val start: () -> Unit = {
        val blocked = when {
            provider == null -> context.getString(R.string.chat_page_voice_configure_asr)
            !provider.supportsServerVadVoiceMode -> context.getString(R.string.chat_page_voice_unsupported_asr)
            vm.currentChatModel.value == null -> context.getString(R.string.chat_page_voice_select_model)
            asr.state.value.isRecording -> context.getString(R.string.chat_page_voice_finish_dictation)
            vm.messageQueue.value.paused && vm.messageQueue.value.messages.isNotEmpty() ->
                context.getString(R.string.chat_page_voice_resume_queue)
            vm.conversation.value.currentMessages.any { message ->
                message.parts.any { it is UIMessagePart.Tool && it.isPending }
            } -> context.getString(R.string.chat_page_voice_pending_tools)
            else -> null
        }
        when {
            blocked != null -> toaster.show(message = blocked)
            !permission.allRequiredPermissionsGranted -> permission.requestPermissions()
            else -> voice.start(
                createAsr = { createVoiceAsr(context, client, checkNotNull(provider)) },
                speak = if (tts.isAvailable.value) {
                    { reply ->
                        // 〔说〕 行首标记的流式朗读由通话界面（ChatPage 的 VoiceCallSpeaker）负责，
                        // 这里不再把整段回复交给 TTS（否则没标记的文本也会被念出来）。
                        // 只等流式播放收尾，再让语音会话把麦克风打开，避免边说边听。
                        val budget = (30_000L + reply.length * 120L).coerceAtMost(300_000L)
                        waitForSpeechEnd(budget)
                    }
                } else {
                    null
                },
                // 37 通话心跳：说完一句后偶尔补一句短接话（用 TTS 真说出口，字幕会显示）。
                speakText = if (tts.isAvailable.value) {
                    { line ->
                        runCatching { tts.speak(line, true) }
                        waitForSpeechEnd(15_000L)
                    }
                } else {
                    null
                },
                stopSpeaking = tts::stop,
                listenWhileReplying = settings.displaySetting.voiceModeListenWhileReplying,
                // 80 韵律特征：这一句的档位摘要按会话存进运行时，下一轮请求的系统提示会带上；无数据时清空不注入。
                onProsody = { prosody ->
                    VoiceModeRuntime.setProsody(vm.conversation.value.id, prosody)
                },
            )
        }
    }

    if (state.isActive) {
        val view = LocalView.current
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
    return start
}

private fun createVoiceAsr(context: Context, client: OkHttpClient, provider: ASRProviderSetting): ASRController {
    val delegate = when (provider) {
        is ASRProviderSetting.OpenAIRealtime -> {
            check(provider.apiKey.isNotBlank()) { context.getString(R.string.chat_page_voice_configure_key) }
            OpenAIRealtimeASRController(context, client, provider)
        }
        is ASRProviderSetting.DashScope -> {
            check(provider.apiKey.isNotBlank()) { context.getString(R.string.chat_page_voice_configure_key) }
            DashScopeASRController(context, client, provider)
        }
        is ASRProviderSetting.Volcengine -> {
            check(provider.apiKey.isNotBlank()) { context.getString(R.string.chat_page_voice_configure_key) }
            VolcengineASRController(context, client, provider)
        }
        else -> error(context.getString(R.string.chat_page_voice_no_endpointing))
    }
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    // 通话中的识别只负责收麦克风：焦点用低一档的「短暂」并标成助手用途，
    // 不再以「语音通信 + 独占」压住同 App 的 TTS 播放（TTS 侧也已改为不抢焦点）。
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAcceptsDelayedFocusGain(false)
        .build()
    return object : ASRController by delegate {
        override fun start(onTranscriptChange: (String) -> Unit) {
            check(audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                "Unable to acquire audio focus for the microphone. Try again later."
            }
            delegate.start(onTranscriptChange)
        }

        override fun dispose() {
            try {
                delegate.dispose()
            } finally {
                audioManager.abandonAudioFocusRequest(focus)
            }
        }
    }
}
