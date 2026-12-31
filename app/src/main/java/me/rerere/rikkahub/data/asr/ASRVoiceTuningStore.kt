package me.rerere.rikkahub.data.asr

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToInt

/**
 * VAD / ASR 热词 / 环境声校准的本地设置。
 *
 * 存于 filesDir/asr_voice_tuning/state.json。只在本机使用，不上传服务器；新增字段都有默认值，
 * 旧版本写下的文件缺字段时也能正常反序列化（配合 ignoreUnknownKeys 也能读未来的文件）。
 */
@Serializable
data class ASRVoiceTuning(
    val hotwords: List<String> = emptyList(),
    val wakeVadSensitivity: Float = 0.5f,
    val wakeSilenceDurationMs: Int = 1500,
    val noiseFloorDb: Float? = null,
    val noiseCalibratedAt: Long? = null,
    val noiseSampleSeconds: Int = 0,
)

/**
 * 「语音增强」设置仓库。
 *
 * 写入先写 .tmp 再 rename；解析失败时把坏档另存为 state.json.bad-<时间戳>（只留最近两份）
 * 再回退默认值，不静默丢证据。save 成功后会递增 [version]，ASR.kt 监听它重建识别控制器，
 * 让刚改的热词在下次开始时生效。
 */
object ASRVoiceTuningStore {
    // 热词与唤醒参数的可选范围（界面和读取时都会夹到这个范围，坏档不会把参数带出界）
    const val MAX_HOTWORDS = 64
    const val MAX_HOTWORD_LENGTH = 32
    const val MIN_WAKE_SILENCE_MS = 300
    const val MAX_WAKE_SILENCE_MS = 5000
    const val MIN_NOISE_FLOOR_DB = -120f
    const val MAX_NOISE_FLOOR_DB = 0f

    private const val DIR_NAME = "asr_voice_tuning"
    private const val STATE_FILE_NAME = "state.json"
    private const val MAX_BAD_BACKUPS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _version = MutableStateFlow(0L)

    /** 设置版本：每次成功保存 +1，供 Compose 观察后重建识别控制器。 */
    val version: StateFlow<Long> = _version.asStateFlow()

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    private fun stateFile(context: Context): File = File(dir(context), STATE_FILE_NAME)

    @Synchronized
    fun load(context: Context): ASRVoiceTuning {
        val file = stateFile(context)
        if (!file.isFile) return ASRVoiceTuning()
        return try {
            val text = file.readText()
            if (text.isBlank()) return ASRVoiceTuning()
            sanitize(json.decodeFromString<ASRVoiceTuning>(text))
        } catch (e: Exception) {
            backupBadState(file)
            ASRVoiceTuning()
        }
    }

    @Synchronized
    fun save(context: Context, tuning: ASRVoiceTuning): Boolean {
        val ok = runCatching {
            atomicWrite(stateFile(context), json.encodeToString(sanitize(tuning)))
        }.isSuccess
        if (ok) _version.value = _version.value + 1
        return ok
    }

    /** 清洗：去空、去重、限长限量；阈值和静音时长夹到可用范围。 */
    fun sanitize(tuning: ASRVoiceTuning): ASRVoiceTuning = tuning.copy(
        hotwords = sanitizeHotwords(tuning.hotwords),
        wakeVadSensitivity = tuning.wakeVadSensitivity.coerceIn(0f, 1f),
        wakeSilenceDurationMs = tuning.wakeSilenceDurationMs
            .coerceIn(MIN_WAKE_SILENCE_MS, MAX_WAKE_SILENCE_MS),
        noiseFloorDb = tuning.noiseFloorDb
            ?.takeIf { it.isFinite() }
            ?.coerceIn(MIN_NOISE_FLOOR_DB, MAX_NOISE_FLOOR_DB),
        noiseCalibratedAt = tuning.noiseCalibratedAt?.takeIf { it > 0L },
        noiseSampleSeconds = tuning.noiseSampleSeconds.coerceIn(0, 10),
    )

    fun sanitizeHotwords(raw: List<String>): List<String> = raw
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { it.take(MAX_HOTWORD_LENGTH) }
        .distinct()
        .take(MAX_HOTWORDS)

    /**
     * 由底噪基线（dBFS，通常 -70 ~ -20）给出一个 VAD 阈值建议：静的时候低一点，吵的时候高一点。
     * 只作为参考，OpenAI Realtime / DashScope 的阈值范围都包含 0.25 ~ 0.85。
     */
    fun suggestedVadThreshold(noiseFloorDb: Float): Float {
        val normalized = ((noiseFloorDb + 70f) / 50f).coerceIn(0f, 1f)
        return ((0.25f + normalized * 0.6f) * 100f).roundToInt() / 100f
    }

    /**
     * 把热词拼成一段「术语提示」文本，供没有独立热词参数的识别接口使用。
     * 例如 OpenAI Realtime 只有 transcription.prompt，没有 hotwords 字段。
     */
    fun hotwordsToPromptLine(hotwords: List<String>): String {
        val clean = sanitizeHotwords(hotwords)
        if (clean.isEmpty()) return ""
        return ("术语提示：" + clean.joinToString("、")).take(400)
    }

    private fun backupBadState(file: File) {
        runCatching {
            val parent = file.parentFile
            val backup = File(parent, "$STATE_FILE_NAME.bad-${System.currentTimeMillis()}")
            file.copyTo(backup, overwrite = true)
            parent?.listFiles { child -> child.name.startsWith("$STATE_FILE_NAME.bad-") }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_BAD_BACKUPS)
                ?.forEach { old -> old.delete() }
        }
    }

    private fun atomicWrite(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw IllegalStateException("写入 ${target.name} 失败")
            }
        }
    }
}
