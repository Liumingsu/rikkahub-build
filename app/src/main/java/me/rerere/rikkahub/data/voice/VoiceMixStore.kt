package me.rerere.rikkahub.data.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.tts.provider.TTSProviderSetting

/** 语音台的一套参数：语速、音调、空间感（回响）、距离感，以及可选的音色覆盖。 */
data class VoiceMix(
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    /** 0 到 1，空间感（回响强度） */
    val reverb: Float = 0f,
    val presetName: String = "原声",
    /** 0 到 1，距离感：越远声音越轻、略低、尾音越空 */
    val distance: Float = 0f,
    /** 音色：空 = 跟随语音服务里选的声线；填了就覆盖服务里的音色字段 */
    val voice: String = "",
)

/** 真正交给播放器的数值：语音台参数叠上当前语气的倍率。 */
data class VoiceTuning(
    val speed: Float,
    val pitch: Float,
    val reverb: Float,
    val volume: Float,
)

object VoiceMixStore {
    private const val PREFS = "voice_mix_prefs"

    private val _mix = MutableStateFlow(VoiceMix())
    private var loaded = false

    /** 谁在真正说话的就跟着这个走，改完立刻生效。 */
    fun observe(context: Context): StateFlow<VoiceMix> {
        if (!loaded) {
            _mix.value = load(context)
            loaded = true
        }
        return _mix.asStateFlow()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): VoiceMix {
        val p = prefs(context)
        return VoiceMix(
            speed = p.getFloat("speed", 1.0f).coerceIn(0.5f, 2.0f),
            pitch = p.getFloat("pitch", 1.0f).coerceIn(0.5f, 2.0f),
            reverb = p.getFloat("reverb", 0f).coerceIn(0f, 1f),
            presetName = p.getString("preset_name", "原声") ?: "原声",
            distance = p.getFloat("distance", 0f).coerceIn(0f, 1f),
            voice = p.getString("voice", "") ?: "",
        )
    }

    fun save(context: Context, mix: VoiceMix) {
        val safe = mix.copy(
            speed = mix.speed.coerceIn(0.5f, 2.0f),
            pitch = mix.pitch.coerceIn(0.5f, 2.0f),
            reverb = mix.reverb.coerceIn(0f, 1f),
            distance = mix.distance.coerceIn(0f, 1f),
            voice = mix.voice.trim(),
        )
        _mix.value = safe
        loaded = true
        prefs(context).edit()
            .putFloat("speed", safe.speed)
            .putFloat("pitch", safe.pitch)
            .putFloat("reverb", safe.reverb)
            .putString("preset_name", safe.presetName)
            .putFloat("distance", safe.distance)
            .putString("voice", safe.voice)
            .apply()
    }

    /**
     * 把语音台参数 + 语气倍率算成播放器要的数值。
     * 距离感不单独开关：越远，声音越轻（volume）、略慢略低（speed/pitch）、尾音越空（reverb）。
     */
    fun tuning(mix: VoiceMix, tone: VoiceTonePreset? = null): VoiceTuning {
        val t = tone ?: VoiceTonePresets.default
        val far = mix.distance.coerceIn(0f, 1f)
        return VoiceTuning(
            speed = (mix.speed * t.speed * (1f - 0.06f * far)).coerceIn(0.5f, 2f),
            pitch = (mix.pitch * t.pitch * (1f - 0.10f * far)).coerceIn(0.5f, 2f),
            reverb = (mix.reverb + far * 0.40f).coerceIn(0f, 1f),
            volume = (1f - far * 0.40f).coerceIn(0.3f, 1f),
        )
    }

    /**
     * 合成前改服务参数：音色覆盖 + Step 的语气说明。
     * 不改服务自己的 speed/pitch——语速/音调统一在播放端施加，免得叠两次。
     */
    fun applyToProvider(
        provider: TTSProviderSetting,
        mix: VoiceMix,
        tone: VoiceTonePreset? = null,
    ): TTSProviderSetting {
        val voice = mix.voice.trim()
        var result: TTSProviderSetting = if (voice.isEmpty()) {
            provider
        } else {
            when (val p = provider) {
                is TTSProviderSetting.OpenAI -> p.copy(voice = voice)
                is TTSProviderSetting.Gemini -> p.copy(voiceName = voice)
                is TTSProviderSetting.MiniMax -> p.copy(voiceId = voice)
                is TTSProviderSetting.Qwen -> p.copy(voice = voice)
                is TTSProviderSetting.Groq -> p.copy(voice = voice)
                is TTSProviderSetting.XAI -> p.copy(voiceId = voice)
                is TTSProviderSetting.MiMo -> p.copy(voice = voice)
                is TTSProviderSetting.ElevenLabs -> p.copy(voiceId = voice)
                is TTSProviderSetting.Step -> p.copy(voice = voice)
                is TTSProviderSetting.FishAudio -> p.copy(referenceId = voice)
                is TTSProviderSetting.Volcengine -> p.copy(speaker = voice)
                is TTSProviderSetting.DeepSeek -> p.copy(voiceId = voice)
                // 系统语音的音色由系统决定，这里只控制语速/音调（播放端做）
                is TTSProviderSetting.SystemTTS -> p
                else -> p
            }
        }
        val prompt = tone?.prompt?.trim().orEmpty()
        val step = result as? TTSProviderSetting.Step
        if (prompt.isNotEmpty() && step != null && step.model.startsWith("stepaudio")) {
            // 只有 stepaudio-2.5-tts 认 instruction（≤200 字符）；其它 Step 模型不下发
            val old = step.instruction.trim()
            val merged = when {
                old.isEmpty() -> prompt
                old.contains(prompt) -> old
                else -> "$old；$prompt"
            }.take(200)
            result = step.copy(instruction = merged)
        }
        return result
    }

    /**
     * 文本层面的语气：只有 MiMo 认开头的 (风格) 标签。
     * 调用方自己写了括号/方括号开头的标签时不覆盖。
     */
    fun applyToneToText(provider: TTSProviderSetting, text: String, tone: VoiceTonePreset?): String {
        if (provider !is TTSProviderSetting.MiMo) return text
        val style = tone?.mimoStyle?.trim().orEmpty()
        if (style.isEmpty()) return text
        val trimmed = text.trimStart()
        val hasTag = trimmed.startsWith("(") || trimmed.startsWith("（") || trimmed.startsWith("[")
        return if (hasTag) text else "($style)$trimmed"
    }

    /** 预设：名字是给人的感觉，参数是实际效果。 */
    val presets: List<Pair<VoiceMix, String>> = listOf(
        VoiceMix(speed = 1.0f, pitch = 1.0f, reverb = 0f, presetName = "原声") to "不加修饰",
        VoiceMix(speed = 0.94f, pitch = 0.96f, reverb = 0.18f, presetName = "枕边小屋") to "慢一点，低一点，像在耳边",
        VoiceMix(speed = 0.98f, pitch = 1.02f, reverb = 0.12f, presetName = "旧时电台") to "有点沙，有点远",
        VoiceMix(speed = 1.06f, pitch = 1.0f, reverb = 0.05f, presetName = "街上说话") to "快一点，像边走边说",
        VoiceMix(speed = 0.9f, pitch = 0.9f, reverb = 0.35f, presetName = "空房间") to "很空，很慢",
    )
}
