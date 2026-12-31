package me.rerere.rikkahub.data.voice

import android.content.Context
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.tts.model.AudioChunk
import me.rerere.tts.model.TTSRequest
import me.rerere.tts.provider.TTSManager
import me.rerere.tts.provider.TTSProviderSetting

/** 79 语音归档重播：一条归档 = 通话里说出口的一句话 + 可重播的音频文件。 */
@Serializable
data class VoiceArchiveEntry(
    val id: String = "",
    val fileName: String = "",
    val text: String = "",
    val createdAtMs: Long = 0L,
)

/**
 * 语音通话归档：把通话里 AI 说出口的每一句 TTS 按会话保存到 filesDir/voice_archive/<会话>/，
 * 索引写 index.json（先写 .tmp 再 rename；坏档轮换保留 .bad.1/.bad.2 两份后回落空列表），
 * 供通话界面 / 语音页重播。
 */
object VoiceArchiveStore {
    private const val DIR_NAME = "voice_archive"
    private const val INDEX_NAME = "index.json"
    private const val PREFS_NAME = "voice_archive_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val MAX_ENTRIES_PER_CONVERSATION = 500

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val writeLock = Any()
    private val sequence = AtomicLong(0L)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    fun dirOf(context: Context, conversationId: String): File {
        val safe = conversationId.trim().ifEmpty { "unknown" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(rootDir(context), safe).apply { mkdirs() }
    }

    fun list(context: Context, conversationId: String): List<VoiceArchiveEntry> =
        readIndex(dirOf(context, conversationId)).filter { entry ->
            entry.fileName.isNotBlank() && fileOf(context, conversationId, entry).length() > 0L
        }

    fun latest(context: Context, conversationId: String): VoiceArchiveEntry? =
        list(context, conversationId).maxByOrNull { it.createdAtMs }

    fun fileOf(context: Context, conversationId: String, entry: VoiceArchiveEntry): File =
        File(dirOf(context, conversationId), entry.fileName)

    fun remove(context: Context, conversationId: String, entryId: String) {
        synchronized(writeLock) {
            val dir = dirOf(context, conversationId)
            val entries = readIndex(dir)
            val target = entries.firstOrNull { it.id == entryId } ?: return
            runCatching { File(dir, target.fileName).delete() }
            writeIndex(dir, entries.filter { it.id != entryId })
        }
    }

    /** 清掉某个会话的归档（文件 + 索引），供「新会话」或语音页清理使用；不可恢复。 */
    fun clearConversation(context: Context, conversationId: String) {
        synchronized(writeLock) {
            val dir = dirOf(context, conversationId)
            runCatching { dir.listFiles()?.forEach { it.delete() } }
        }
    }

    /**
     * 把一句 TTS 文本重新合成并归档到会话目录，返回新条目。
     * 归档被关闭 / 文本为空 / 无 provider / 合成失败时返回 null，不抛异常。
     */
    suspend fun synthesizeToArchive(
        context: Context,
        conversationId: String,
        ttsManager: TTSManager,
        provider: TTSProviderSetting,
        text: String,
    ): VoiceArchiveEntry? {
        val clean = text.trim()
        if (clean.isEmpty() || !isEnabled(context)) return null
        val dir = dirOf(context, conversationId)
        val now = System.currentTimeMillis()
        val token = "$now-${sequence.incrementAndGet()}"
        val tmp = File(dir, "voice_$token.part")
        var ext = "mp3"
        val synthesized = runCatching {
            tmp.outputStream().use { out ->
                ttsManager.generateSpeech(provider, TTSRequest(text = clean)).collect { chunk: AudioChunk ->
                    val chunkExt = chunk.format.name.lowercase()
                    if (chunkExt.isNotBlank()) ext = chunkExt
                    out.write(chunk.data)
                }
            }
        }.isSuccess && tmp.length() > 0L
        if (!synthesized) {
            runCatching { tmp.delete() }
            return null
        }
        val fileName = "voice_$token.$ext"
        if (!replaceFile(tmp, File(dir, fileName))) {
            runCatching { tmp.delete() }
            return null
        }
        val entry = VoiceArchiveEntry(
            id = UUID.randomUUID().toString(),
            fileName = fileName,
            text = clean,
            createdAtMs = now,
        )
        synchronized(writeLock) {
            writeIndex(dir, (readIndex(dir) + entry).takeLast(MAX_ENTRIES_PER_CONVERSATION))
        }
        return entry
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun replaceFile(tmp: File, target: File): Boolean {
        if (tmp.renameTo(target)) return true
        return runCatching {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
            true
        }.getOrDefault(false)
    }

    /**
     * 读索引；坏档先另存两份（index.json.bad.2 是更旧的），再删原档，返回空列表。
     * 下一次写入会生成干净的新索引（回落默认值，避免冷启动空状态覆盖旧存档：先留坏档）。
     */
    private fun readIndex(dir: File): List<VoiceArchiveEntry> {
        val file = File(dir, INDEX_NAME)
        if (!file.isFile) return emptyList()
        val text = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        val parsed = runCatching { json.decodeFromString<List<VoiceArchiveEntry>>(text) }.getOrNull()
        if (parsed == null) {
            preserveBadIndex(file)
            return emptyList()
        }
        return parsed
    }

    private fun preserveBadIndex(file: File) {
        runCatching {
            val parent = file.parentFile ?: return@runCatching
            val first = File(parent, "$INDEX_NAME.bad.1")
            val second = File(parent, "$INDEX_NAME.bad.2")
            if (second.exists()) second.delete()
            if (first.exists()) first.renameTo(second)
            file.copyTo(first, overwrite = true)
            file.delete()
        }
    }

    private fun writeIndex(dir: File, entries: List<VoiceArchiveEntry>) = synchronized(writeLock) {
        val tmp = File(dir, "$INDEX_NAME.tmp")
        val target = File(dir, INDEX_NAME)
        runCatching {
            tmp.writeText(json.encodeToString(entries))
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { runCatching { tmp.delete() } }
        Unit
    }
}
