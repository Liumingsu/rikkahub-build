package me.rerere.rikkahub.data.archive

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.util.concurrent.ConcurrentHashMap
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.uuid.Uuid

/** 一条往昔的旧版本：改之前先留一份，随时能回到这一版。 */
@Serializable
data class ArchiveVersion(
    val id: String = "",
    val entryId: String = "",
    /** 这一版是什么时候留下的（毫秒） */
    val savedAt: Long = 0L,
    /** 为什么留：修改前 / 恢复旧版本前自动备份 */
    val reason: String = "",
    /** 这一版的完整内容（embedding 不存，太占地方） */
    val entry: ArchiveEntry = ArchiveEntry(),
)

@Serializable
data class ArchiveVersionState(
    val versions: List<ArchiveVersion> = emptyList(),
)

/**
 * 往昔的版本历史，单独存 filesDir/archive_versions/state.json。
 *
 * 只存旧版本，不是当前内容；条目的当前内容仍在 [ArchiveStore] 里。
 * 同一条最多留 [MAX_VERSIONS_PER_ENTRY] 版，全局最多 [MAX_TOTAL_VERSIONS] 版。
 * 老存档解码失败时另存 .bad 两份再回默认值，不崩溃。
 */
object ArchiveVersionStore {
    private const val FILE = "archive_versions/state.json"
    private const val TAG = "ArchiveVersionStore"
    private const val MAX_CORRUPT_BACKUPS = 2
    private const val MAX_VERSIONS_PER_ENTRY = 30
    private const val MAX_TOTAL_VERSIONS = 2000

    /** 最近一次读盘是否发生了「解码失败 → 另存 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private val cache = ConcurrentHashMap<Uuid, ArchiveVersionState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    /** 解码失败时把原文件另存为 <名字>.bad-<时间戳>，只保留最近两份。 */
    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.bad-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.bad-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏的版本存档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.bad-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧损坏版本存档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "损坏的版本存档另存失败：${file.name}", t)
            null
        }
    }

    /** 先写同目录的 .tmp，再 rename 替换；失败退回直接写并记日志。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "直接写入也失败：${file.name}", it) }
        }
    }

    fun load(context: Context,
        assistantId: Uuid): ArchiveVersionState {
        cache[assistantId]?.let { return it }
        val f = file(context, assistantId)
        val state = if (!f.exists()) {
            ArchiveVersionState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<ArchiveVersionState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "版本存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { ArchiveVersionState() }
        }
        cache[assistantId] = state
        return state
    }

    fun save(context: Context,
        assistantId: Uuid, state: ArchiveVersionState) {
        cache[assistantId] = state
        writeTextAtomic(file(context, assistantId), json.encodeToString(state))
    }

    /** 某条往昔的全部旧版本，新的在前。 */
    fun versions(context: Context,
        assistantId: Uuid, entryId: String): List<ArchiveVersion> =
        load(context, assistantId).versions
            .filter { it.entryId == entryId }
            .sortedByDescending { it.savedAt }

    /** 找到某一版；找不到返回 null。 */
    fun find(context: Context,
        assistantId: Uuid, entryId: String, versionId: String): ArchiveVersion? =
        load(context, assistantId).versions.firstOrNull { it.entryId == entryId && it.id == versionId }

    /**
     * 给一条往昔留一版旧内容。内容与最新一版相同时不重复记。
     * 返回新留下的版本；被去重/无效时返回 null。
     */
    @Synchronized
    fun record(context: Context,
        assistantId: Uuid, entry: ArchiveEntry, reason: String): ArchiveVersion? {
        if (entry.id.isBlank()) return null
        val state = load(context, assistantId)
        val latest = state.versions.lastOrNull { it.entryId == entry.id }
        if (latest != null && latest.entry.sameContentAs(entry)) return null
        val snapshot = entry.copy(embedding = emptyList())
        val version = ArchiveVersion(
            id = Uuid.random().toString(),
            entryId = entry.id,
            savedAt = System.currentTimeMillis(),
            reason = reason,
            entry = snapshot,
        )
        var kept = state.versions + version
        // 单条上限：丢最旧的
        val mine = kept.filter { it.entryId == entry.id }.sortedBy { it.savedAt }
        if (mine.size > MAX_VERSIONS_PER_ENTRY) {
            val drop = mine.take(mine.size - MAX_VERSIONS_PER_ENTRY).map { it.id }.toSet()
            kept = kept.filterNot { it.id in drop }
        }
        // 全局上限：丢最旧的
        if (kept.size > MAX_TOTAL_VERSIONS) {
            kept = kept.sortedBy { it.savedAt }.drop(kept.size - MAX_TOTAL_VERSIONS)
        }
        save(context, assistantId, state.copy(versions = kept))
        return version
    }

    /** 条目被删（比如清空测试批次）时，把它们的版本历史一起清掉，返回清掉几版。 */
    @Synchronized
    fun purge(context: Context,
        assistantId: Uuid, entryIds: Set<String>): Int {
        if (entryIds.isEmpty()) return 0
        val state = load(context, assistantId)
        val keep = state.versions.filterNot { it.entryId in entryIds }
        val removed = state.versions.size - keep.size
        if (removed == 0) return 0
        save(context, assistantId, state.copy(versions = keep))
        return removed
    }
}

/** 两版内容是否一样（不看 embedding / 置顶 / 归档这些显示状态）。 */
private fun ArchiveEntry.sameContentAs(other: ArchiveEntry): Boolean =
    id == other.id &&
        kind == other.kind &&
        text == other.text &&
        tool == other.tool &&
        evidenceQuote == other.evidenceQuote &&
        evidenceSessionId == other.evidenceSessionId &&
        evidenceAt == other.evidenceAt &&
        valence == other.valence &&
        arousal == other.arousal &&
        userQuote == other.userQuote &&
        originalAt == other.originalAt &&
        tone == other.tone
