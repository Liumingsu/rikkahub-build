package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.MemoryFile
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

/** 回收站里的一条：被删除的整份记忆内容，用于原样找回。 */
@Serializable
data class TrashedMemory(
    val id: String = "",
    /** 属于哪个记忆库（助手 id 或全局记忆 id） */
    val memoryId: String = "",
    val path: String = "",
    val content: String = "",
    val title: String = "",
    val deletedAt: Long = 0L,
)

@Serializable
private data class TrashState(
    val items: List<TrashedMemory> = emptyList(),
)

/**
 * 记忆软删除：删除文件前把整份内容存进回收站 `filesDir/memory_extras/trash.json`，
 * 之后可以在记忆库的回收站里原样找回。
 *
 * 最多保留 [MAX_ITEMS] 条；同一记忆库同一路径的旧回收记录会被最新一条替换，避免反复删改堆出重复。
 * 同步读写，调用方应在 IO 线程；拿不到 Context（如单元测试）或写盘失败时静默降级，不阻止原删除。
 */
object MemoryTrash {
    private const val TAG = "MemoryTrash"
    const val MAX_ITEMS = 200
    private const val FILE_NAME = "trash.json"
    private const val DIR_NAME = "memory_extras"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val lock = Any()

    @Volatile
    private var cache: TrashState? = null

    private fun dir(): File? = runCatching {
        File(GlobalContext.get().get<Context>().filesDir, DIR_NAME)
    }.getOrNull()

    private fun loadLocked(): TrashState {
        cache?.let { return it }
        val file = dir()?.let { File(it, FILE_NAME) }
        val state = runCatching {
            if (file != null && file.isFile && file.length() > 0) {
                json.decodeFromString<TrashState>(file.readText())
            } else {
                TrashState()
            }
        }.onFailure {
            Log.w(TAG, "回收站解码失败，先另存损坏副本再回落为空", it)
            if (file != null) {
                runCatching {
                    file.copyTo(File(file.parentFile, "$FILE_NAME.corrupt-${System.currentTimeMillis()}"), overwrite = false)
                }
                runCatching { file.delete() }
            }
        }.getOrElse { TrashState() }
        cache = state
        return state
    }

    private fun saveLocked(state: TrashState) {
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
        }.onFailure { Log.w(TAG, "回收站写盘失败", it) }
    }

    /** 删除前归档：把整份内容放进回收站；写盘失败只记日志，不阻止原删除。 */
    fun archive(memoryId: String, file: MemoryFile) {
        val entry = TrashedMemory(
            id = UUID.randomUUID().toString(),
            memoryId = memoryId,
            path = file.path,
            content = file.content,
            title = file.title,
            deletedAt = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val state = loadLocked()
            val kept = state.items.filterNot { it.memoryId == memoryId && it.path == file.path }
            saveLocked(state.copy(items = (kept + entry).takeLast(MAX_ITEMS)))
        }
    }

    /** 某个记忆库的回收站，最新删除的在前。 */
    fun list(memoryId: String): List<TrashedMemory> = synchronized(lock) {
        loadLocked().items
            .filter { it.memoryId == memoryId }
            .sortedByDescending { it.deletedAt }
    }

    fun remove(id: String) {
        synchronized(lock) {
            val state = loadLocked()
            val kept = state.items.filterNot { it.id == id }
            if (kept.size != state.items.size) {
                saveLocked(state.copy(items = kept))
            }
        }
    }
}
