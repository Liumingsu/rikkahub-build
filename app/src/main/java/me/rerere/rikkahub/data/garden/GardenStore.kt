package me.rerere.rikkahub.data.garden

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 后花园的存储：一个 JSON 文件，读写都在这里。
 *
 * 纯本地，不联网。
 */
object GardenStore {
    private const val FILE_NAME = "entries.json"
    private const val MAX_BODY_CHARS = 20_000
    private const val MAX_COMMENT_CHARS = 2_000
    private const val TAG = "GardenStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    /** 最近一次从磁盘读存档时是否发生「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "garden/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    // ---------------- 存档自保：损坏另存 + 原子写 ----------------

    /** 解码失败时把原文件另存为 <名字>.corrupt-<时间戳>，只保留最近 [MAX_CORRUPT_BACKUPS] 份。 */
    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.corrupt-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.corrupt-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏存档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧损坏存档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "损坏存档另存失败：${file.name}", t)
            null
        }
    }

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败就退回直接写，并记一条日志。 */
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

    @Synchronized
    fun all(context: Context): List<GardenEntry> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        corruptFallback = false
        return runCatching {
            gardenJson.decodeFromString<List<GardenEntry>>(f.readText())
        }.onFailure { error ->
            Log.w(TAG, "后花园存档解码失败，原文件另存后改用默认值", error)
            quarantineCorruptFile(f)
            corruptFallback = true
        }.getOrElse { emptyList() }
    }

    @Synchronized
    private fun write(context: Context, entries: List<GardenEntry>) {
        writeTextAtomic(file(context), gardenJson.encodeToString(entries))
    }

    fun ofKind(context: Context, kind: GardenKind): List<GardenEntry> =
        all(context).filter { it.kind == kind }.sortedByDescending { it.createdAt }

    fun find(context: Context, id: String): GardenEntry? =
        all(context).firstOrNull { it.id == id }

    /** 新增一条，返回它。 */
    fun add(
        context: Context,
        kind: GardenKind,
        title: String,
        body: String,
        author: String = "她",
        unlockAt: Long = 0L,
    ): GardenEntry? {
        if (body.isBlank()) return null
        val entry = GardenEntry(
            kind = kind,
            title = title.trim().ifBlank { body.trim().take(20) },
            body = body.trim().take(MAX_BODY_CHARS),
            author = author,
            unlockAt = unlockAt,
        )
        write(context, all(context) + entry)
        return entry
    }

    fun update(context: Context, entry: GardenEntry) {
        val now = System.currentTimeMillis()
        write(
            context,
            all(context).map {
                if (it.id == entry.id) {
                    entry.copy(
                        body = entry.body.take(MAX_BODY_CHARS),
                        // 留言只能从 addComment 改，避免编辑正文时用旧快照把新留言覆盖掉
                        comments = it.comments,
                        updatedAt = now,
                        revision = it.revision + 1,
                    )
                } else {
                    it
                }
            },
        )
    }

    /** 在一条已经可以打开的条目下新增留言。锁定中、找不到或内容为空都返回 null。 */
    fun addComment(
        context: Context,
        entryId: String,
        author: String,
        text: String,
    ): GardenComment? {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return null
        val now = System.currentTimeMillis()
        val comment = GardenComment(
            author = author.trim().ifBlank { "她" },
            text = trimmed.take(MAX_COMMENT_CHARS),
            createdAt = now,
        )
        var added: GardenComment? = null
        write(
            context,
            all(context).map {
                if (it.id == entryId && !it.isLocked(now)) {
                    added = comment
                    it.copy(
                        comments = it.comments + comment,
                        updatedAt = now,
                    )
                } else {
                    it
                }
            },
        )
        return added
    }

    fun remove(context: Context, id: String) {
        write(context, all(context).filterNot { it.id == id })
    }

    /** 按天分组，最新的在前。 */
    fun groupedByDay(entries: List<GardenEntry>): List<Pair<String, List<GardenEntry>>> =
        entries
            .sortedByDescending { it.createdAt }
            .groupBy { gardenDayKey(it.createdAt) }
            .toList()
}
