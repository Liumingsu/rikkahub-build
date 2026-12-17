package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.MemoryFile
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

/** 一条记忆冲突：同一主题/实体出现了两种说法。 */
@Serializable
data class MemoryConflict(
    val id: String = "",
    val memoryId: String = "",
    /** 同一条冲突的稳定键，用来去重（两条说法换了先后顺序也认得出是同一条） */
    val key: String = "",
    /** 较早的那条说法 */
    val olderPath: String = "",
    val olderStatement: String = "",
    /** 较新的那条说法 */
    val newerPath: String = "",
    val newerStatement: String = "",
    /** 为什么判成冲突：否定说法不一致 / 喜好相反 / 时间或替换说法不一致 */
    val reason: String = "",
    val createdAt: Long = 0L,
    /** open=待确认；newer=以新的为准；older=以旧的为准；both=两条都留 */
    val status: String = STATUS_OPEN,
    val resolvedAt: Long = 0L,
) {
    val isOpen: Boolean get() = status == STATUS_OPEN

    companion object {
        const val STATUS_OPEN = "open"
        const val STATUS_NEWER = "newer"
        const val STATUS_OLDER = "older"
        const val STATUS_BOTH = "both"

        val RESOLUTIONS = setOf(STATUS_NEWER, STATUS_OLDER, STATUS_BOTH)
    }
}

@Serializable
private data class MemoryConflictState(
    val items: List<MemoryConflict> = emptyList(),
)

/**
 * 记忆冲突的本地存储：`filesDir/memory/conflicts.json`。
 *
 * 同步读写，调用方应在 IO 线程；读不到 Context 或文件损坏时先另存损坏副本再回落为空表，不抛异常。
 */
object MemoryConflictStore {
    private const val TAG = "MemoryConflictStore"
    private const val DIR_NAME = "memory"
    private const val FILE_NAME = "conflicts.json"
    private const val MAX_OPEN_PER_MEMORY = 50
    private const val MAX_TOTAL = 200

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val lock = Any()

    @Volatile
    private var cache: MemoryConflictState? = null

    private fun dir(): File? = runCatching {
        File(GlobalContext.get().get<Context>().filesDir, DIR_NAME)
    }.getOrNull()

    private fun loadLocked(): MemoryConflictState {
        cache?.let { return it }
        val file = dir()?.let { File(it, FILE_NAME) }
        val state = runCatching {
            if (file != null && file.isFile && file.length() > 0) {
                json.decodeFromString<MemoryConflictState>(file.readText())
            } else {
                MemoryConflictState()
            }
        }.onFailure {
            Log.w(TAG, "记忆冲突记录解码失败，先另存损坏副本再回落为空", it)
            if (file != null) {
                runCatching {
                    file.copyTo(File(file.parentFile, "$FILE_NAME.corrupt-${System.currentTimeMillis()}"), overwrite = false)
                }
                runCatching { file.delete() }
            }
        }.getOrElse { MemoryConflictState() }
        cache = state
        return state
    }

    private fun saveLocked(state: MemoryConflictState) {
        cache = state
        val file = dir()?.let { File(it, FILE_NAME) } ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val text = json.encodeToString(state)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "记忆冲突记录写盘失败", it) }
    }

    /** 某个记忆库的冲突：待确认在前，各自按最近创建排序。 */
    fun list(memoryId: String): List<MemoryConflict> = synchronized(lock) {
        loadLocked().items
            .filter { it.memoryId == memoryId }
            .sortedWith(compareBy<MemoryConflict>({ !it.isOpen }, { -it.createdAt }))
    }

    /**
     * 扫一遍这个记忆库的当前内容：新出现的冲突记为待确认；已经不再冲突的待确认记录丢掉；
     * 用户处理过的结果一直留着。没有冲突、也没有变化时什么都不写。
     */
    fun scan(memoryId: String, files: List<MemoryFile>): List<MemoryConflict> {
        val candidates = MemoryConflictDetector.detect(files)
        synchronized(lock) {
            val state = loadLocked()
            val others = state.items.filter { it.memoryId != memoryId }
            val mine = state.items.filter { it.memoryId == memoryId }
            val detectedKeys = candidates.mapTo(HashSet()) { it.key }
            // 已经不再冲突的“待确认”记录清掉；用户处理过的结果一直留着
            val keptMine = mine.filter { !it.isOpen || it.key in detectedKeys }
            val known = LinkedHashMap<String, MemoryConflict>()
            keptMine.forEach { known[it.key] = it }
            val now = System.currentTimeMillis()
            var added = 0
            for (candidate in candidates) {
                val existing = known[candidate.key]
                if (existing != null) {
                    // 待确认的记录跟着最新内容走（可能两条说法换了先后顺序）
                    if (existing.isOpen && (
                            existing.olderPath != candidate.olderPath ||
                                existing.olderStatement != candidate.olderStatement ||
                                existing.newerPath != candidate.newerPath ||
                                existing.newerStatement != candidate.newerStatement
                            )
                    ) {
                        known[candidate.key] = existing.copy(
                            olderPath = candidate.olderPath,
                            olderStatement = candidate.olderStatement,
                            newerPath = candidate.newerPath,
                            newerStatement = candidate.newerStatement,
                            reason = candidate.reason,
                        )
                    }
                    continue
                }
                if (added >= MAX_OPEN_PER_MEMORY) break
                known[candidate.key] = MemoryConflict(
                    id = UUID.randomUUID().toString(),
                    memoryId = memoryId,
                    key = candidate.key,
                    olderPath = candidate.olderPath,
                    olderStatement = candidate.olderStatement,
                    newerPath = candidate.newerPath,
                    newerStatement = candidate.newerStatement,
                    reason = candidate.reason,
                    createdAt = now,
                )
                added++
            }
            var merged = others + known.values.toList()
            if (merged.size > MAX_TOTAL) {
                merged = merged.sortedByDescending { it.createdAt }.take(MAX_TOTAL)
            }
            if (merged != state.items) {
                saveLocked(MemoryConflictState(merged))
            }
            return merged
                .filter { it.memoryId == memoryId }
                .sortedWith(compareBy<MemoryConflict>({ !it.isOpen }, { -it.createdAt }))
        }
    }

    /** 记下用户对一条冲突的选择：newer / older / both。返回是否找到了这条记录。 */
    fun resolve(id: String, status: String): Boolean {
        if (status !in MemoryConflict.RESOLUTIONS) return false
        synchronized(lock) {
            val state = loadLocked()
            var found = false
            var changed = false
            val updated = state.items.map { item ->
                if (item.id != id) return@map item
                found = true
                if (item.status == status) return@map item
                changed = true
                item.copy(status = status, resolvedAt = System.currentTimeMillis())
            }
            if (changed) {
                saveLocked(state.copy(items = updated))
            }
            return found
        }
    }
}
