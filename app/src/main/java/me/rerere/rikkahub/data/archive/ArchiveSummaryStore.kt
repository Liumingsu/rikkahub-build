package me.rerere.rikkahub.data.archive

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.util.concurrent.ConcurrentHashMap
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 先生亲手留下的摘要。
 *
 * [SOURCE_ARCHIVE] 是先生在「往昔」里逐轮整理一段旧对话后留下的累计摘要；
 * [SOURCE_CONTEXT] 是每次上下文压缩后留下的那一轮摘要。两种摘要都只追加、不覆盖。
 */
@Serializable
data class ArchiveSummary(
    val id: String = "",
    /** 对应的往昔会话 / 当前对话；往昔条目与对话共用会话 id。 */
    val sessionId: String = "",
    val sessionTitle: String = "",
    /** archive：往昔整理；context：上下文压缩。 */
    val source: String = SOURCE_ARCHIVE,
    /** 同一段会话里的第几轮摘要。 */
    val round: Int = 1,
    val summary: String = "",
    /** 往昔整理时，这一轮摘要覆盖了哪些原文条目；上下文压缩留空。 */
    val coveredEntryIds: List<String> = emptyList(),
    /** 这一轮整理/压缩覆盖的消息或条目数量。 */
    val coveredCount: Int = 0,
    /** 覆盖内容的最早 / 最晚时间（毫秒），没有可统计的时间时为 0。 */
    val fromAt: Long = 0L,
    val toAt: Long = 0L,
    val createdAt: Long = 0L,
    val modelName: String = "",
) {
    val sourceLabel: String
        get() = if (source == SOURCE_CONTEXT) "上下文压缩" else "往昔整理"

    companion object {
        const val SOURCE_ARCHIVE = "archive"
        const val SOURCE_CONTEXT = "context"
    }
}

@Serializable
data class ArchiveSummaryState(
    val summaries: List<ArchiveSummary> = emptyList(),
)

/**
 * 摘要册：存在 filesDir/archive/summaries.json。
 *
 * 和往昔原文分开存，清空往昔条目不会动这里；每次整理成功就追加一条，失败不写半条。
 */
object ArchiveSummaryStore {
    private const val FILE = "archive/summaries.json"
    private const val TAG = "ArchiveSummaryStore"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private val cache = ConcurrentHashMap<Uuid, ArchiveSummaryState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): ArchiveSummaryState {
        cache[assistantId]?.let { return it }
        val target = file(context, assistantId)
        if (!target.exists()) {
            return ArchiveSummaryState().also { cache[assistantId] = it }
        }
        val parsed = runCatching {
            json.decodeFromString<ArchiveSummaryState>(target.readText())
        }.getOrElse { error ->
            Log.w(TAG, "摘要册读取失败，另存损坏文件后按空册继续", error)
            runCatching {
                val backup = File(target.parentFile, "${target.name}.corrupt-${System.currentTimeMillis()}")
                target.copyTo(backup, overwrite = false)
            }
            ArchiveSummaryState()
        }
        cache[assistantId] = parsed
        return parsed
    }

    /**
     * 追加一轮摘要。空摘要、空 id 与已存在的 id 会被跳过。
     * 返回这次真正新增的摘要。
     */
    @Synchronized
    fun append(context: Context,
        assistantId: Uuid, records: List<ArchiveSummary>): List<ArchiveSummary> {
        if (records.isEmpty()) return emptyList()
        val state = load(context, assistantId)
        val existingIds = state.summaries.mapTo(HashSet()) { it.id }
        val fresh = records.filter { it.id.isNotBlank() && it.summary.isNotBlank() && existingIds.add(it.id) }
        if (fresh.isEmpty()) return emptyList()
        val next = state.copy(summaries = state.summaries + fresh)
        writeTextAtomic(file(context, assistantId), json.encodeToString(ArchiveSummaryState.serializer(), next))
        cache[assistantId] = next
        return fresh
    }

    private fun writeTextAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "摘要册原子替换失败，退回直接写入")
                target.writeText(text)
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }
}
