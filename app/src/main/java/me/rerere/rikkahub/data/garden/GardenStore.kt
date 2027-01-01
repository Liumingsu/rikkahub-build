package me.rerere.rikkahub.data.garden

import android.content.Context
import android.util.Log
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.io.File

/**
 * 后花园的存储：一个 JSON 文件，读写都在这里。
 *
 * 纯本地，不联网。日记删除后先软删（deletedAt），当天内可恢复；
 * 其它种类和过期的软删项在写入时清理。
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

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "garden/$FILE_NAME")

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

    /** 含当天软删的日记在内的完整存档；对外展示请用 [all]。 */
    @Synchronized
    private fun allIncludingDeleted(context: Context,
        assistantId: Uuid): List<GardenEntry> {
        val f = file(context, assistantId)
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

    /** 还在的条目（不含已删除、待恢复的）。 */
    @Synchronized
    fun all(context: Context,
        assistantId: Uuid): List<GardenEntry> =
        allIncludingDeleted(context, assistantId).filter { it.deletedAt == 0L }

    /**
     * 写入前清掉过期的软删项：只保留未删除、删除时间晚于今天、或删除日就是今天的。
     * 删除当天之外，旧日记彻底不再写回磁盘。
     */
    @Synchronized
    private fun write(
        context: Context,
        assistantId: Uuid,
        entries: List<GardenEntry>,
        now: Long = System.currentTimeMillis(),
    ) {
        val today = gardenDayKey(now)
        val kept = entries.filter {
            it.deletedAt == 0L || it.deletedAt > now || gardenDayKey(it.deletedAt) == today
        }
        writeTextAtomic(file(context, assistantId), gardenJson.encodeToString(kept))
    }

    fun ofKind(context: Context,
        assistantId: Uuid, kind: GardenKind): List<GardenEntry> =
        all(context, assistantId).filter { it.kind == kind }.sortedByDescending { it.createdAt }

    fun find(context: Context,
        assistantId: Uuid, id: String): GardenEntry? =
        all(context, assistantId).firstOrNull { it.id == id }

    /** 新增一条（手写或工具写入），返回它。整理稿请用 [addDiary] 以带上目标日与来源。 */
    fun add(
        context: Context,
        assistantId: Uuid,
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
        write(context, assistantId, allIncludingDeleted(context, assistantId) + entry)
        return entry
    }

    /**
     * 新增一篇整理稿：始终是新的 DIARY 条目，不覆盖任何旧稿。
     * 归档日看 [targetDate]（yyyy-MM-dd），创建/整理时间是 createdAt。
     * 正文为空返回 null，不生成空日记。
     */
    fun addDiary(
        context: Context,
        assistantId: Uuid,
        targetDate: String,
        title: String,
        body: String,
        author: String = "她",
        generation: DiaryGenerationMeta? = null,
        recallExcluded: Boolean = false,
        unlockAt: Long = 0L,
    ): GardenEntry? {
        if (body.isBlank()) return null
        val now = System.currentTimeMillis()
        val entry = GardenEntry(
            kind = GardenKind.DIARY,
            title = title.trim().ifBlank { body.trim().take(20) },
            body = body.trim().take(MAX_BODY_CHARS),
            author = author,
            createdAt = now,
            updatedAt = now,
            unlockAt = unlockAt,
            diaryDate = targetDate.trim(),
            generation = generation,
            recallExcluded = recallExcluded,
        )
        write(context, assistantId, allIncludingDeleted(context, assistantId) + entry, now)
        // 写后读回：写入失败时不假装保存成功（界面会明确提示，草稿仍在）。
        return if (all(context, assistantId).any { it.id == entry.id }) entry else null
    }

    fun update(context: Context,
        assistantId: Uuid, entry: GardenEntry) {
        val now = System.currentTimeMillis()
        write(
            context,
            assistantId,
            allIncludingDeleted(context, assistantId).map {
                if (it.id == entry.id && it.deletedAt == 0L) {
                    entry.copy(
                        body = entry.body.take(MAX_BODY_CHARS),
                        // 留言只能从 addComment 改，避免编辑正文时用旧快照把新留言覆盖掉
                        comments = it.comments,
                        // 软删由 remove/restore 管，编辑正文不能把待恢复的条目救活或改掉删除时间
                        deletedAt = it.deletedAt,
                        updatedAt = now,
                        revision = it.revision + 1,
                    )
                } else {
                    it
                }
            },
            now,
        )
    }

    /** 在一条已经可以打开的条目下新增留言。锁定中、找不到、已删除或内容为空都返回 null。 */
    fun addComment(
        context: Context,
        assistantId: Uuid,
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
            assistantId,
            allIncludingDeleted(context, assistantId).map {
                if (it.id == entryId && it.deletedAt == 0L && !it.isLocked(now)) {
                    added = comment
                    it.copy(
                        comments = it.comments + comment,
                        updatedAt = now,
                    )
                } else {
                    it
                }
            },
            now,
        )
        return added
    }

    /**
     * 删除一条。日记（DIARY）软删，当天内可在「管理这一天」恢复；
     * 其它种类保持旧行为：直接从存档移除。
     */
    fun remove(context: Context,
        assistantId: Uuid, id: String, now: Long = System.currentTimeMillis()) {
        val entries = allIncludingDeleted(context, assistantId)
        val target = entries.firstOrNull { it.id == id && it.deletedAt == 0L } ?: return
        if (target.kind == GardenKind.DIARY) {
            write(
                context,
                entries.map { if (it.id == id) it.copy(deletedAt = now) else it },
                now,
            )
        } else {
            write(context, assistantId, entries.filterNot { it.id == id }, now)
        }
    }

    /**
     * 当天被移走的日记。selectedDayKey 为当前查看的那一天（yyyy-MM-dd）：
     * 看今天时列出今天删掉的全部日记（含补写的旧日期日记）；看过去某天时只列属于那天的。
     * 只包含删除日就是今天的条目，过了今天不再可恢复。
     */
    fun restorableTrash(
        context: Context,
        assistantId: Uuid,
        selectedDayKey: String,
        now: Long = System.currentTimeMillis(),
    ): List<GardenEntry> {
        val today = gardenDayKey(now)
        return allIncludingDeleted(context, assistantId)
            .filter { entry ->
                entry.kind == GardenKind.DIARY &&
                    entry.deletedAt > 0L &&
                    gardenDayKey(entry.deletedAt) == today &&
                    (entry.dayKey() == selectedDayKey || selectedDayKey == today)
            }
            .sortedByDescending { it.deletedAt }
    }

    /** 恢复一篇当天删掉的日记；找不到、不是日记、已过期或已恢复都返回 false。 */
    fun restore(context: Context,
        assistantId: Uuid, id: String, now: Long = System.currentTimeMillis()): Boolean {
        val entries = allIncludingDeleted(context, assistantId)
        val target = entries.firstOrNull {
            it.id == id && it.kind == GardenKind.DIARY && it.deletedAt > 0L
        } ?: return false
        if (gardenDayKey(target.deletedAt) != gardenDayKey(now)) return false
        write(
            context,
            assistantId,
            entries.map { if (it.id == id) it.copy(deletedAt = 0L) else it },
            now,
        )
        return true
    }

    /**
     * 设置「不参与回忆」。只改这一个标记，不动正文和留言；条目不存在（或已删除）返回 false。
     * 自动召回、整理这一天的参考日记和月度回望都会过滤该标记。
     */
    fun setRecallExcluded(context: Context,
        assistantId: Uuid, id: String, excluded: Boolean): Boolean {
        val entries = allIncludingDeleted(context, assistantId)
        val target = entries.firstOrNull { it.id == id && it.deletedAt == 0L } ?: return false
        if (target.recallExcluded == excluded) return true
        write(
            context,
            assistantId,
            entries.map { if (it.id == id) it.copy(recallExcluded = excluded) else it },
        )
        return true
    }

    /** 按天分组，最新的在前。整理稿归在目标日（dayKey），手写稿归在创建日。 */
    fun groupedByDay(entries: List<GardenEntry>): List<Pair<String, List<GardenEntry>>> =
        entries
            .sortedByDescending { it.createdAt }
            .groupBy { it.dayKey() }
            .toList()
}
