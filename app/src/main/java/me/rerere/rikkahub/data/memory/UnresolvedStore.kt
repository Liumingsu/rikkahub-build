package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

/** 未解决清单里的一条：还没结束的事，轻量记下来免得忘。 */
@Serializable
data class UnresolvedItem(
    val id: String = "",
    /** 一句话说清是什么事 */
    val title: String = "",
    /** 补充细节，可为空 */
    val detail: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val resolved: Boolean = false,
    val resolvedAt: Long = 0L,
)

@Serializable
private data class UnresolvedState(
    val items: List<UnresolvedItem> = emptyList(),
)

/**
 * 未解决清单的本地存储：`filesDir/memory_extras/unresolved.json`。
 * 同步读写，调用方应在 IO 线程；读不到 Context 或文件损坏时回落为空表，不抛异常。
 */
object UnresolvedStore {
    private const val TAG = "UnresolvedStore"
    private const val DIR_NAME = "memory_extras"
    private const val FILE_NAME = "unresolved.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val lock = Any()

    @Volatile
    private var cache: UnresolvedState? = null

    private fun dir(): File? = runCatching {
        File(GlobalContext.get().get<Context>().filesDir, DIR_NAME)
    }.getOrNull()

    private fun loadLocked(): UnresolvedState {
        cache?.let { return it }
        val file = dir()?.let { File(it, FILE_NAME) }
        val state = runCatching {
            if (file != null && file.isFile && file.length() > 0) {
                json.decodeFromString<UnresolvedState>(file.readText())
            } else {
                UnresolvedState()
            }
        }.onFailure {
            Log.w(TAG, "未解决清单解码失败，先另存损坏副本再回落为空", it)
            if (file != null) {
                runCatching {
                    file.copyTo(File(file.parentFile, "$FILE_NAME.corrupt-${System.currentTimeMillis()}"), overwrite = false)
                }
                runCatching { file.delete() }
            }
        }.getOrElse { UnresolvedState() }
        cache = state
        return state
    }

    private fun saveLocked(state: UnresolvedState) {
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
        }.onFailure { Log.w(TAG, "未解决清单写盘失败", it) }
    }

    /** 未解决的在前，各自按最近更新排序。 */
    fun list(): List<UnresolvedItem> = synchronized(lock) {
        loadLocked().items.sortedWith(compareBy<UnresolvedItem>({ it.resolved }, { -it.updatedAt }))
    }

    fun add(title: String, detail: String): UnresolvedItem? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null
        val now = System.currentTimeMillis()
        val item = UnresolvedItem(
            id = UUID.randomUUID().toString(),
            title = cleanTitle,
            detail = detail.trim(),
            createdAt = now,
            updatedAt = now,
        )
        synchronized(lock) {
            val state = loadLocked()
            saveLocked(state.copy(items = state.items + item))
        }
        return item
    }

    fun setResolved(id: String, resolved: Boolean) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val state = loadLocked()
            val updated = state.items.map { item ->
                if (item.id == id) {
                    item.copy(
                        resolved = resolved,
                        updatedAt = now,
                        resolvedAt = if (resolved) now else 0L,
                    )
                } else {
                    item
                }
            }
            if (updated != state.items) {
                saveLocked(state.copy(items = updated))
            }
        }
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
