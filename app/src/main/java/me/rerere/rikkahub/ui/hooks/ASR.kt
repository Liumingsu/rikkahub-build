package me.rerere.rikkahub.ui.hooks

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.rerere.asr.ASRController
import me.rerere.asr.ASRProviderSetting
import me.rerere.asr.ASRState
import me.rerere.asr.providers.DashScopeASRController
import me.rerere.asr.providers.DeepSeekASRController
import me.rerere.asr.providers.MiMoASRController
import me.rerere.asr.providers.OpenAIRealtimeASRController
import me.rerere.asr.providers.StepASRController
import me.rerere.asr.providers.VolcengineASRController
import me.rerere.rikkahub.data.asr.ASRVoiceTuningStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import okhttp3.OkHttpClient
import org.koin.compose.koinInject

@Composable
fun rememberCustomAsrState(): CustomAsrState {
    val context = LocalContext.current
    val settingsStore = koinInject<SettingsStore>()
    val httpClient = koinInject<OkHttpClient>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val tuningVersion by ASRVoiceTuningStore.version.collectAsStateWithLifecycle()

    val asrState = remember {
        CustomAsrStateImpl(context.applicationContext, httpClient)
    }

    DisposableEffect(settings.selectedASRProviderId, settings.asrProviders, tuningVersion) {
        asrState.updateProvider(settings.getSelectedASRProvider())
        onDispose { }
    }

    DisposableEffect(asrState) {
        onDispose {
            asrState.cleanup()
        }
    }

    return asrState
}

interface CustomAsrState {
    val state: StateFlow<ASRState>
    fun start(onTranscriptChange: (String) -> Unit)
    fun stop()
    fun cleanup()
}

private class CustomAsrStateImpl(
    private val context: Context,
    private val httpClient: OkHttpClient
) : CustomAsrState {
    private var controller: ASRController? = null
    private val idleState = MutableStateFlow(ASRState())

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setAcceptsDelayedFocusGain(false)
        .build()

    override val state: StateFlow<ASRState>
        get() = controller?.state ?: idleState

    fun updateProvider(provider: ASRProviderSetting?) {
        controller?.dispose()
        controller = provider?.let { createController(it) }
        if (controller == null) {
            idleState.value = ASRState()
        }
    }

    override fun start(onTranscriptChange: (String) -> Unit) {
        val result = audioManager.requestAudioFocus(audioFocusRequest)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            controller?.start(onTranscriptChange)
        }
    }

    override fun stop() {
        controller?.stop()
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }

    override fun cleanup() {
        controller?.dispose()
        controller = null
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }

    private fun createController(provider: ASRProviderSetting): ASRController? {
        val tuned = applyVoiceTuning(provider)
        return when (tuned) {
            is ASRProviderSetting.OpenAIRealtime -> {
                if (tuned.apiKey.isBlank()) return null
                OpenAIRealtimeASRController(context, httpClient, tuned)
            }

            is ASRProviderSetting.DashScope -> {
                if (tuned.apiKey.isBlank()) return null
                DashScopeASRController(context, httpClient, tuned)
            }

            is ASRProviderSetting.Volcengine -> {
                if (tuned.apiKey.isBlank()) return null
                VolcengineASRController(context, httpClient, tuned)
            }

            is ASRProviderSetting.MiMo -> {
                if (tuned.apiKey.isBlank()) return null
                MiMoASRController(context, httpClient, tuned)
            }

            is ASRProviderSetting.Step -> {
                if (tuned.apiKey.isBlank()) return null
                StepASRController(context, httpClient, tuned)
            }

            is ASRProviderSetting.DeepSeek -> {
                if (tuned.apiKey.isBlank()) return null
                DeepSeekASRController(context, httpClient, tuned)
            }
        }
    }

    /**
     * 把「语音增强」里保存的全局热词接到真正支持它的识别接口上：
     * - Step 有 hotwords 字段，直接合并进 provider（StepASRController 会原样发出去）。
     * - OpenAI Realtime 没有独立热词字段，只能拼进 transcription.prompt。
     * - 其余供应商没有可用参数，不做任何修改（界面已标注「未生效」）。
     */
    private fun applyVoiceTuning(provider: ASRProviderSetting): ASRProviderSetting {
        val tuning = ASRVoiceTuningStore.load(context)
        if (tuning.hotwords.isEmpty()) return provider
        return when (provider) {
            is ASRProviderSetting.Step -> provider.copy(
                hotwords = ASRVoiceTuningStore.sanitizeHotwords(provider.hotwords + tuning.hotwords)
            )

            is ASRProviderSetting.OpenAIRealtime -> provider.copy(
                prompt = mergePromptWithHotwords(
                    provider.prompt,
                    ASRVoiceTuningStore.hotwordsToPromptLine(tuning.hotwords),
                )
            )

            else -> provider
        }
    }

    private fun mergePromptWithHotwords(prompt: String, hotwordsLine: String): String {
        if (hotwordsLine.isEmpty()) return prompt
        val base = prompt.trimEnd()
        val room = (MAX_ASR_PROMPT_CHARS - base.length).coerceAtLeast(0)
        if (room == 0) return base
        val hint = hotwordsLine.take(room)
        return if (base.isEmpty()) hint else base + "\n" + hint
    }
}

private const val MAX_ASR_PROMPT_CHARS = 1024
