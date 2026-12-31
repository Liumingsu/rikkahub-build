package me.rerere.rikkahub.data.library

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 收纳袋里的一枚句子：从正文长按选中后收进来，带书名、章、页锚点与一句备注。
 * 借鉴 read-along 的 reading-collections（摘录/收藏袋）的收纳思路，字段按本地阅读进度重新设计。
 * 存在 filesDir/readui/state.json（不改 Room 表结构）；坏档先另存两份 .bad 再回默认值。
 */
@Serializable
data class ReadingBagItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val bookId: String = "",
    val bookTitle: String = "",
    val chapter: Int = 0,
    val offset: Int = 0,
    val page: String = "",
    val quote: String = "",
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
internal data class ReadingBagState(
    val items: List<ReadingBagItem> = emptyList(),
)

object ReadingBagStore {
    private const val DIR = "readui"
    private const val FILE_NAME = "state.json"
    private const val MAX_BAD_FILES = 2
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 最近一次读取是否碰到坏档（读坏时已把坏档改名留存，最多两份）。 */
    @Volatile
    var lastLoadFailed: Boolean = false
        private set

    private fun dir(context: Context): File =
        File(context.filesDir, DIR).apply { mkdirs() }

    private fun file(context: Context): File = File(dir(context), FILE_NAME)

    @Synchronized
    fun all(context: Context): List<ReadingBagItem> {
        lastLoadFailed = false
        val f = file(context)
        if (!f.exists()) return emptyList()
        val raw = runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
        if (raw == null) {
            backupBad(f)
            lastLoadFailed = true
            return emptyList()
        }
        val parsed = runCatching {
            json.decodeFromString(ReadingBagState.serializer(), raw)
        }.getOrNull()
        if (parsed == null) {
            backupBad(f)
            lastLoadFailed = true
            return emptyList()
        }
        return parsed.items.sortedByDescending { it.createdAt }
    }

    /** 收一条进袋子；成功返回最新全量列表（按收进来的时间新→旧）。 */
    @Synchronized
    fun add(context: Context, item: ReadingBagItem): Result<List<ReadingBagItem>> = runCatching {
        val updated = all(context).filterNot { it.id == item.id } + item
        write(context, updated)
        updated.sortedByDescending { it.createdAt }
    }

    /** 从袋子拿出来；成功返回最新全量列表。 */
    @Synchronized
    fun remove(context: Context, id: String): Result<List<ReadingBagItem>> = runCatching {
        val updated = all(context).filterNot { it.id == id }
        write(context, updated)
        updated.sortedByDescending { it.createdAt }
    }

    private fun write(context: Context, items: List<ReadingBagItem>) {
        val f = file(context)
        val tmp = File(f.parentFile, "${f.name}.tmp")
        tmp.writeText(
            json.encodeToString(ReadingBagState.serializer(), ReadingBagState(items)),
            Charsets.UTF_8,
        )
        if (!tmp.renameTo(f)) {
            // 某些文件系统 rename 不覆盖已有文件：先删旧再改名
            if (f.exists() && !f.delete()) {
                tmp.delete()
                error("收纳袋存档删不掉")
            }
            if (!tmp.renameTo(f)) {
                tmp.delete()
                error("收纳袋存档改名失败")
            }
        }
    }

    private fun backupBad(bad: File) {
        val target = File(bad.parentFile, "${bad.name}.bad.${System.currentTimeMillis()}")
        val moved = runCatching { bad.renameTo(target) }.getOrDefault(false)
        if (!moved) {
            runCatching { bad.copyTo(target, overwrite = true) }
            runCatching { bad.delete() }
        }
        // 只留最近两份坏档，避免越攒越多
        val keep = bad.parentFile?.listFiles { f ->
            f.isFile && f.name.startsWith("${bad.name}.bad.")
        }?.sortedByDescending { it.name }.orEmpty()
        keep.drop(MAX_BAD_FILES).forEach { runCatching { it.delete() } }
    }
}
