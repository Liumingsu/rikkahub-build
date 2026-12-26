package me.rerere.rikkahub.data.wake

import android.content.Context
import android.media.AudioManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceMix
import me.rerere.rikkahub.data.voice.VoiceMixStore
import me.rerere.rikkahub.data.voice.VoiceTonePresets
import me.rerere.rikkahub.data.voice.VoiceToneStore
import me.rerere.tts.provider.TTSProviderSetting
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 「唤醒时先说一句」的本机回应库。
 *
 * - 音频只放在应用私有且不参与系统自动备份的目录 `noBackupFilesDir/wake_voice`；
 *   元数据放在独立 SharedPreferences（`wake_response_prefs`，不写数据库、不改备份规则），
 *   不暴露给模型工具。备用/临时音频在 `noBackupFilesDir/wake_voice_tmp`。
 * - 每条回应绑定生成时的助手 + 音色 + 语调（[WakeVoiceProfile.signature]）。
 *   助手被删除/切换、TTS 供应商/音色/混音/语调被改动、条目过期或音频文件丢失时，
 *   旧条目在下次读取/唤醒/同步时失效并被实际删除。
 * - 开关关闭时立即清空缓存（元数据 + 音频文件）。
 */
object WakeResponseStore {
    private const val PREFS = "wake_response_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LIBRARY = "library_v1"

    /** 私有缓存目录：只保存已提交、当前有效的音频文件。 */
    const val CACHE_DIR = "wake_voice"
    /** 生成过程中的临时目录，失败或取消时由生成器清理，遗留文件按时间清理。 */
    const val TEMP_DIR = "wake_voice_tmp"

    /** 回应库最多保留的条数。 */
    const val MAX_RESPONSES = 5
    /** 模型至少要写出多少句可用回应，低于此数视为生成失败。 */
    const val MIN_RESPONSES = 3
    /** 回应缓存有效期：7 天。 */
    const val TTL_MS: Long = 7L * 24 * 60 * 60 * 1000
    /** 临时目录里超过 30 分钟的文件视为上次生成中断的遗留。 */
    private const val STALE_TEMP_MS: Long = 30L * 60 * 1000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()

    @Serializable
    data class WakeResponse(
        val id: String,
        val text: String,
        val fileName: String,
        val format: String,
        val assistantId: String,
        val assistantName: String,
        val voiceLabel: String,
        val voiceSignature: String,
        val toneId: String,
        val durationMs: Long,
        val sizeBytes: Long,
        val createdAt: Long,
        val expiresAt: Long,
    )

    /** 生成时的助手与音色快照；用于校验缓存是否仍然对应当前设置。 */
    data class WakeVoiceProfile(
        val assistantId: String,
        val assistantName: String,
        val voiceLabel: String,
        val signature: String,
        val toneId: String,
    )

    /** 一次唤醒命中的可播放回应。 */
    data class WakePlayback(
        val entry: WakeResponse,
        val file: File,
    )

    /** 生成器合成好、等待提交的一条回应。 */
    data class SynthesizedLine(
        val text: String,
        val tempFile: File,
        val format: String,
        val durationMs: Long,
    )

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    /**
     * 开关。关闭时立刻清空条目与音频文件（包括未提交的临时文件）。
     * 开启只写开关，不自动生成，缓存由用户主动点「生成」产生。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        synchronized(lock) {
            val p = prefs(context)
            if (enabled) {
                p.edit().putBoolean(KEY_ENABLED, true).commit()
                return
            }
            p.edit().putBoolean(KEY_ENABLED, false).remove(KEY_LIBRARY).commit()
            wipeAudioFiles(context)
        }
    }

    // noBackupFilesDir：应用私有，且系统自动备份/换机迁移都不会带走这些音频缓存。
    fun cacheDir(context: Context): File = File(appContext(context).noBackupFilesDir, CACHE_DIR)

    fun tempDir(context: Context): File = File(appContext(context).noBackupFilesDir, TEMP_DIR)

    fun fileFor(context: Context, entry: WakeResponse): File = File(cacheDir(context), entry.fileName)

    fun loadEntries(context: Context): List<WakeResponse> = synchronized(lock) {
        readEntriesLocked(context)
    }

    /**
     * 按当前设置生成音色指纹。会把混音（音色覆盖/语速/音高/混响/距离）和语调都算进去，
     * 所以用户改任何一项都会让旧缓存失效；不会把 API Key 写进指纹或元数据。
     */
    fun buildProfile(
        context: Context,
        settings: Settings,
        mix: VoiceMix = VoiceMixStore.load(context),
        toneId: String = VoiceToneStore.current(context),
    ): WakeVoiceProfile? {
        val assistant = runCatching { settings.getCurrentAssistant() }.getOrNull() ?: return null
        val baseProvider = runCatching { settings.getSelectedTTSProvider() }.getOrNull() ?: return null
        val tone = VoiceTonePresets.find(toneId)
        val effective = VoiceMixStore.applyToProvider(baseProvider, mix, tone)
        val tuning = VoiceMixStore.tuning(mix, tone)
        val raw = buildString {
            append("wake-voice-v1|")
            append(assistant.id).append('|')
            append(effective::class.qualifiedName ?: "tts").append('|')
            append(effective.fingerprintFields()).append('|')
            append("tone=").append(tone.id).append('|')
            append("speed=").append(tuning.speed).append('|')
            append("pitch=").append(tuning.pitch).append('|')
            append("reverb=").append(tuning.reverb).append('|')
            append("volume=").append(tuning.volume)
        }
        return WakeVoiceProfile(
            assistantId = assistant.id.toString(),
            assistantName = assistant.name.ifBlank { "当前助手" },
            voiceLabel = voiceLabel(effective, tone.name),
            signature = sha256(raw),
            toneId = tone.id,
        )
    }

    /** 只保留与当前助手/音色一致、未过期且音频文件完好的条目。 */
    fun validEntries(
        context: Context,
        profile: WakeVoiceProfile?,
        now: Long = System.currentTimeMillis(),
    ): List<WakeResponse> {
        if (profile == null) return emptyList()
        return synchronized(lock) {
            readEntriesLocked(context).filter { isValid(context, it, profile, now) }
        }
    }

    /** 读取并返回当前有效条目（不看开关；开关状态由调用方判断）。 */
    fun validEntries(context: Context, settings: Settings): List<WakeResponse> =
        validEntries(context, buildProfile(context, settings))

    /**
     * 供唤醒服务在一次命中时挑一条可播放的回应。只挑当前有效、未过期且文件完好的；
     * 返回 null 表示应退化到原来的纯提醒。这里不做清理，调用方另行在 IO 线程调用 [sync]。
     */
    fun pickPlayable(
        context: Context,
        settings: Settings,
        now: Long = System.currentTimeMillis(),
    ): WakePlayback? {
        if (!isEnabled(context)) return null
        val profile = buildProfile(context, settings) ?: return null
        val entry = validEntries(context, profile, now).randomOrNull() ?: return null
        return WakePlayback(entry = entry, file = fileFor(context, entry))
    }

    /**
     * 清理失效条目与孤儿文件：助手变了、音色变了、过期了、文件丢了，都会实际删除。
     * 返回本次移除的条目/孤儿文件数。可在页面进入、设置变化、唤醒命中后调用。
     */
    fun sync(
        context: Context,
        settings: Settings,
        now: Long = System.currentTimeMillis(),
    ): Int = synchronized(lock) {
        if (!isEnabled(context)) {
            val had = readEntriesLocked(context).size
            prefs(context).edit().remove(KEY_LIBRARY).commit()
            wipeAudioFiles(context)
            return had
        }
        val stored = readEntriesLocked(context)
        val profile = buildProfile(context, settings)
        val valid = if (profile == null) emptyList() else stored.filter { isValid(context, it, profile, now) }
        if (valid != stored) {
            saveEntriesLocked(context, valid)
        }
        var removed = stored.size - valid.size
        val keep = valid.map { it.fileName }.toSet()
        val cache = cacheDir(context)
        cache.listFiles()?.forEach { file ->
            if (file.name !in keep) {
                runCatching { file.deleteRecursively() }
                removed++
            }
        }
        // 清理超时的生成临时文件（不碰正在生成的新临时文件）。
        val tmpDir = tempDir(context)
        tmpDir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > STALE_TEMP_MS) {
                runCatching { file.deleteRecursively() }
            }
        }
        removed
    }

    /** 删除单条回应（元数据 + 音频文件）。 */
    fun deleteEntry(context: Context, entryId: String): Boolean = synchronized(lock) {
        val stored = readEntriesLocked(context)
        val target = stored.firstOrNull { it.id == entryId } ?: return false
        val remaining = stored.filterNot { it.id == entryId }
        saveEntriesLocked(context, remaining)
        runCatching { fileFor(context, target).delete() }
        true
    }

    /** 清空回应库：元数据 + 缓存目录与临时目录里的文件。 */
    fun clear(context: Context) {
        synchronized(lock) {
            prefs(context).edit().remove(KEY_LIBRARY).commit()
            wipeAudioFiles(context)
        }
    }

    /**
     * 提交一批合成好的临时文件：移动进缓存目录、写元数据、删掉上一批旧文件。
     * 调用前生成器必须已确认开关仍开着、助手与音色没变；这里在锁内再查一次开关。
     * 返回实际生效的条目；空列表表示没有提交（调用方负责清理临时文件）。
     */
    fun commit(
        context: Context,
        profile: WakeVoiceProfile,
        lines: List<SynthesizedLine>,
        now: Long = System.currentTimeMillis(),
    ): List<WakeResponse> = synchronized(lock) {
        if (!isEnabled(context)) return emptyList()
        val usable = lines.filter { it.text.isNotBlank() && it.durationMs > 0 && it.tempFile.isFile && it.tempFile.length() > 0 }
        if (usable.isEmpty()) return emptyList()

        val cache = cacheDir(context).apply { mkdirs() }
        val moved = mutableListOf<Pair<SynthesizedLine, File>>()
        usable.forEach { line ->
            val ext = sanitizeExtension(line.format)
            val entryId = UUID.randomUUID().toString()
            val dest = File(cache, "wake_$entryId.$ext")
            val ok = runCatching {
                if (line.tempFile.renameTo(dest)) {
                    true
                } else {
                    line.tempFile.copyTo(dest, overwrite = true)
                    dest.exists() && dest.length() > 0
                }
            }.getOrDefault(false)
            if (ok && dest.isFile && dest.length() > 0) {
                moved += line to dest
            } else {
                runCatching { dest.delete() }
            }
        }
        if (moved.isEmpty()) return emptyList()

        val expiresAt = now + TTL_MS
        val entries = moved.map { (line, dest) ->
            WakeResponse(
                id = dest.name.removePrefix("wake_").substringBeforeLast('.'),
                text = line.text,
                fileName = dest.name,
                format = dest.extension,
                assistantId = profile.assistantId,
                assistantName = profile.assistantName,
                voiceLabel = profile.voiceLabel,
                voiceSignature = profile.signature,
                toneId = profile.toneId,
                durationMs = line.durationMs,
                sizeBytes = dest.length(),
                createdAt = now,
                expiresAt = expiresAt,
            )
        }
        val saved = saveEntriesLocked(context, entries)
        if (!saved) {
            // 元数据写失败：删掉刚移进来的新文件，旧条目保持可用。
            entries.forEach { runCatching { File(cache, it.fileName).delete() } }
            return emptyList()
        }
        // 清理上一批旧条目文件以及缓存目录里任何不再被引用的孤儿文件。
        val keep = entries.map { it.fileName }.toSet()
        cache.listFiles()?.forEach { file ->
            if (file.name !in keep) {
                runCatching { file.deleteRecursively() }
            }
        }
        entries
    }

    /** 把一段合成结果写入临时目录；返回文件，失败返回 null。 */
    fun writeTempFile(context: Context, bytes: ByteArray, format: String): File? {
        if (bytes.isEmpty()) return null
        val dir = tempDir(context).apply { mkdirs() }
        val ext = sanitizeExtension(format)
        val file = File(dir, "tmp_${UUID.randomUUID()}.$ext")
        return runCatching {
            file.writeBytes(bytes)
            if (file.isFile && file.length() > 0) file else {
                file.delete()
                null
            }
        }.getOrNull()
    }

    /**
     * 当前是否适合播放回应。返回非 null 的原因时调用方应退化到原提醒：
     * - 通话中/通信模式：不抢通话音频
     * - 系统静音（响铃模式为静音）或媒体音量为 0：用户听不到，不硬播
     */
    fun playbackBlockReason(context: Context): String? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION) {
            return "call"
        }
        if (am.ringerMode == AudioManager.RINGER_MODE_SILENT) return "silent"
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0) return "muted"
        return null
    }

    private fun isValid(
        context: Context,
        entry: WakeResponse,
        profile: WakeVoiceProfile,
        now: Long,
    ): Boolean {
        if (entry.assistantId != profile.assistantId) return false
        if (entry.voiceSignature != profile.signature) return false
        if (entry.expiresAt <= now) return false
        if (entry.text.isBlank() || entry.durationMs <= 0) return false
        if (entry.fileName.isBlank() || File(entry.fileName).name != entry.fileName) return false
        val file = File(cacheDir(context), entry.fileName)
        return file.isFile && file.length() > 0
    }

    private fun readEntriesLocked(context: Context): List<WakeResponse> {
        val raw = prefs(context).getString(KEY_LIBRARY, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<WakeResponse>>(raw) }.getOrElse { emptyList() }
    }

    private fun saveEntriesLocked(context: Context, entries: List<WakeResponse>): Boolean {
        val editor = prefs(context).edit()
        if (entries.isEmpty()) {
            editor.remove(KEY_LIBRARY)
        } else {
            val encoded = runCatching { json.encodeToString(entries) }.getOrNull() ?: return false
            editor.putString(KEY_LIBRARY, encoded)
        }
        return editor.commit()
    }

    private fun wipeAudioFiles(context: Context) {
        cacheDir(context).listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        tempDir(context).listFiles()?.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun appContext(context: Context): Context = context.applicationContext

    private fun prefs(context: Context) =
        appContext(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sanitizeExtension(format: String): String {
        val ext = format.lowercase().trim().removePrefix(".")
        return if (ext.matches(Regex("[a-z0-9]{1,8}"))) ext else "bin"
    }

    private fun voiceLabel(provider: TTSProviderSetting, toneName: String): String {
        val voice = when (provider) {
            is TTSProviderSetting.OpenAI -> provider.voice
            is TTSProviderSetting.Gemini -> provider.voiceName
            is TTSProviderSetting.MiniMax -> provider.voiceId
            is TTSProviderSetting.Qwen -> provider.voice
            is TTSProviderSetting.Groq -> provider.voice
            is TTSProviderSetting.XAI -> provider.voiceId
            is TTSProviderSetting.MiMo -> provider.voice
            is TTSProviderSetting.ElevenLabs -> provider.voiceId
            is TTSProviderSetting.Step -> provider.voice
            is TTSProviderSetting.FishAudio -> provider.referenceId.ifBlank { "默认音色" }
            is TTSProviderSetting.Volcengine -> provider.speaker
            is TTSProviderSetting.DeepSeek -> provider.voiceId
            is TTSProviderSetting.SystemTTS -> "手机系统语音"
        }.ifBlank { "默认音色" }
        val name = provider.name.ifBlank { "当前语音服务" }
        return if (toneName.isBlank()) "$name · $voice" else "$name · $voice · $toneName"
    }

    /**
     * 用于音色指纹的稳定字段（不含 API Key / 地址）。音色、模型、影响发声的参数都算在内。
     */
    private fun TTSProviderSetting.fingerprintFields(): String = when (this) {
        is TTSProviderSetting.OpenAI -> "openai|$id|$model|$voice"
        is TTSProviderSetting.Gemini -> "gemini|$id|$model|$voiceName"
        is TTSProviderSetting.SystemTTS -> "system|$id|$speechRate|$pitch"
        is TTSProviderSetting.MiniMax -> "minimax|$id|$model|$voiceId|$speed"
        is TTSProviderSetting.Qwen -> "qwen|$id|$model|$voice|$format|$sampleRate"
        is TTSProviderSetting.Groq -> "groq|$id|$model|$voice"
        is TTSProviderSetting.XAI -> "xai|$id|$voiceId|$language"
        is TTSProviderSetting.MiMo -> "mimo|$id|$model|$voice"
        is TTSProviderSetting.ElevenLabs -> "elevenlabs|$id|$model|$voiceId|$stability|$similarityBoost"
        is TTSProviderSetting.Step -> "step|$id|$model|$voice|$responseFormat|$speed|$volume|$sampleRate|$instruction"
        is TTSProviderSetting.FishAudio -> "fish|$id|$model|$referenceId|$temperature|$speed|$format|$topP|$chunkLength|$normalize|$latency"
        is TTSProviderSetting.Volcengine -> "volcengine|$id|$resourceId|$speaker|$speechRate"
        is TTSProviderSetting.DeepSeek -> "deepseek|$id|$voiceId"
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
}
