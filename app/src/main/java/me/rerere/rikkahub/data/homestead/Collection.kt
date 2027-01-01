package me.rerere.rikkahub.data.homestead

import android.content.Context
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import android.util.Log
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 藏品五态。
 *
 * 花谱里每一朵花都有一枚"藏品"身份：没见过是「未遇」，第一次开花是「初见」，
 * 照看过一次是「熟悉」，亲手摘过或收过籽是「珍视」，配出来的目标花收下种子是「传奇」。
 * 只记现在走到哪一阶，不记次数、不记分数、不记时间——升上去就不会掉。
 */
enum class CollectionStage(val level: Int, val label: String, val hint: String) {
    UNMET(0, "未遇", "还没在院子里见过它。"),
    FIRST_SIGHT(1, "初见", "第一次开花，已经留在你的花谱里。"),
    FAMILIAR(2, "熟悉", "又种了一次，或者给它浇过水。"),
    CHERISHED(3, "珍视", "亲手摘过一朵花，或者收过一次籽。"),
    LEGEND(4, "传奇", "配出来的目标花，你亲手收下了它的种子。"),
    ;

    companion object {
        val ALL: List<CollectionStage> = entries.toList()

        /** 档位对不上（存档被改坏）时按「未遇」兜底，绝不抛异常。 */
        fun ofLevel(level: Int): CollectionStage =
            ALL.firstOrNull { it.level == level.coerceIn(0, LEGEND.level) } ?: UNMET
    }
}

@Serializable
data class CollectionState(
    val version: Int = 1,
    /** 花 id → 已达成的最高档位（CollectionStage.level） */
    val stages: Map<String, Int> = emptyMap(),
)

/**
 * 藏品存档：单独一个 JSON 文件，不放进家园存档、不动 Room。
 *
 * 只保存"每朵花当前是第几阶"这一件事；没有解锁记录的花不落盘，
 * 打开图鉴时拿家园的 unlocked 当"初见"基线，再和这里取较大值。
 */
object CollectionStore {

    private const val DIR = "collection"
    private const val FILE = "state.json"
    private const val TAG = "CollectionStore"
    private const val MAX_BAD_BACKUPS = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIR/$FILE").apply { parentFile?.mkdirs() }

    /** 解码失败时把坏档另存为 <名字>.bad-<时间戳>，只留最近 [MAX_BAD_BACKUPS] 份。 */
    private fun quarantineBadFile(file: File) {
        val parent = file.parentFile ?: return
        try {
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
                Log.w(TAG, "藏品坏档另存失败：${file.name}")
                return
            }
            val prefix = "${file.name}.bad-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_BAD_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧藏品坏档删除失败：${old.name}")
                }
        } catch (t: Throwable) {
            Log.w(TAG, "藏品坏档另存失败：${file.name}", t)
        }
    }

    /** 先写同目录 .tmp，再 rename 替换；失败退回直接写入并记日志。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "藏品原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "藏品原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "藏品直接写入也失败：${file.name}", it) }
        }
    }

    /** 读盘取「已记录的阶位」，坏档回退到空表；不抛异常。 */
    @Synchronized
    private fun loadRaw(context: Context, assistantId: Uuid): Map<String, Int> {
        val f = file(context, assistantId)
        if (!f.exists()) return emptyMap()
        return runCatching { json.decodeFromString<CollectionState>(f.readText()) }
            .onFailure { error ->
                Log.w(TAG, "藏品存档解码失败，坏档另存后改用空表", error)
                quarantineBadFile(f)
            }
            .getOrElse { CollectionState() }
            .stages
            .filterValues { it > 0 }
    }

    @Synchronized
    private fun saveRaw(context: Context, assistantId: Uuid, stages: Map<String, Int>) {
        writeTextAtomic(file(context, assistantId), json.encodeToString(CollectionState(stages = stages)))
    }

    /**
     * 求和：以家园的 unlocked 为基线（已解锁至少是「初见」），再与存档取较大值。
     * 家园没解锁的花一律显示「未遇」，不认旧存档里可能残留的阶位。
     */
    @Synchronized
    fun effectiveStages(context: Context, assistantId: Uuid, unlocked: Collection<String>): Map<String, CollectionStage> {
        val seen = unlocked.filter { it.isNotBlank() }.toSet()
        if (seen.isEmpty()) return emptyMap()
        val stored = loadRaw(context, assistantId)
        return seen.associateWith { id ->
            CollectionStage.ofLevel(maxOf(CollectionStage.FIRST_SIGHT.level, stored[id] ?: 0))
        }
    }

    /** 单朵花的五态；unlocked 为 false 时固定「未遇」。 */
    @Synchronized
    fun stageOf(context: Context, assistantId: Uuid, id: String, unlocked: Boolean): CollectionStage {
        if (!unlocked || id.isBlank()) return CollectionStage.UNMET
        val stored = loadRaw(context, assistantId)[id] ?: 0
        return CollectionStage.ofLevel(maxOf(CollectionStage.FIRST_SIGHT.level, stored))
    }

    /** 只升不降；没有变化就不写盘。返回是否真的推进了。 */
    @Synchronized
    fun advance(context: Context, assistantId: Uuid, id: String, stage: CollectionStage): Boolean {
        if (id.isBlank() || stage.level <= 0) return false
        val current = loadRaw(context, assistantId)
        val old = current[id] ?: 0
        if (stage.level <= old) return false
        saveRaw(context, assistantId, current + (id to stage.level))
        return true
    }

    /** 同一次动作把一批花推进到同一阶；只升不降，无变化不写盘。 */
    @Synchronized
    fun advanceAll(context: Context, assistantId: Uuid, ids: Collection<String>, stage: CollectionStage): Boolean {
        if (stage.level <= 0) return false
        val wanted = ids.filter { it.isNotBlank() }.distinct()
        if (wanted.isEmpty()) return false
        val current = loadRaw(context, assistantId)
        val next = current.toMutableMap()
        var changed = false
        wanted.forEach { id ->
            val old = next[id] ?: 0
            if (stage.level > old) {
                next[id] = stage.level
                changed = true
            }
        }
        if (changed) saveRaw(context, assistantId, next)
        return changed
    }
}
