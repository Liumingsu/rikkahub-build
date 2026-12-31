package me.rerere.rikkahub.data.garden

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 后花园里有哪些东西。 */
@Serializable
enum class GardenKind(val label: String, val hint: String) {
    DIARY("日记", "今天发生了什么"),
    ANCHOR("锚点", "不想忘的一刻"),
    LETTER("信件", "写给以后的话"),
    WISH("心愿", "想一起做的事"),
}

@Serializable
data class GardenComment(
    val id: String = UUID.randomUUID().toString(),
    /** 谁留的言：她，或者先生 */
    val author: String = "她",
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class GardenEntry(
    val id: String = UUID.randomUUID().toString(),
    val kind: GardenKind = GardenKind.DIARY,
    val title: String = "",
    val body: String = "",
    /** 谁写的：她，或者它 */
    val author: String = "她",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val revision: Int = 1,
    /** 时间锁：到这个时间（毫秒）之后才能拆开看；0 表示不锁 */
    val unlockAt: Long = 0L,
    /** 这条下面的留言，按时间从早到晚 */
    val comments: List<GardenComment> = emptyList(),
    /**
     * 这篇日记属于哪一天（"yyyy-MM-dd"）。
     * 为空表示旧数据或手写稿：按 createdAt 的本地日期归档。
     * 整理旧日期的聊天时，createdAt 是整理时间，日记归属仍看 diaryDate。
     */
    val diaryDate: String = "",
    /** 由「整理这一天」生成的来源信息；手写稿为空。 */
    val generation: DiaryGenerationMeta? = null,
    /** 不参与回忆：为 true 时，助手自动召回（garden_read）、整日整理和月度回望都不读这篇。 */
    val recallExcluded: Boolean = false,
    /** 删除时间；0 表示还在。日记删掉后先软删，当天内可恢复。 */
    val deletedAt: Long = 0L,
) {
    /** 时间锁是否还没到（到点后可读） */
    fun isLocked(now: Long = System.currentTimeMillis()): Boolean = unlockAt > now

    /** 这篇日记归在哪一天；整理稿按目标日，手写稿按创建日。 */
    fun dayKey(): String = diaryDate.ifBlank { gardenDayKey(createdAt) }
}

/** 整理时来自哪个会话。 */
@Serializable
data class DiarySourceConversation(
    val conversationId: String = "",
    val title: String = "",
    val messageCount: Int = 0,
)

/** 一篇整理稿的来路：哪一批、哪一天、用了哪个模型、读了哪些消息。 */
@Serializable
data class DiaryGenerationMeta(
    /** 一次「开始整理」对应一个批次；重新整理会换新批次，旧稿不动。 */
    val batchId: String = "",
    /** 整理的是哪一天（"yyyy-MM-dd"）。 */
    val targetDate: String = "",
    /** 整理完成并确认保存时的时间（毫秒）。 */
    val generatedAt: Long = 0L,
    val modelId: String = "",
    val modelName: String = "",
    /** 实际送进模型的来源消息数。 */
    val messageCount: Int = 0,
    val conversationCount: Int = 0,
    val sourceConversations: List<DiarySourceConversation> = emptyList(),
    /** 实际送进模型的来源消息 id（去重、按时间排序）。 */
    val sourceMessageIds: List<String> = emptyList(),
    /** 作为参考一起送进模型的既有日记 id（不含私密、时间锁未到、不参与回忆的）。 */
    val referencedDiaryIds: List<String> = emptyList(),
    /** 分块数（= 分段摘要调用次数）。 */
    val chunkCount: Int = 0,
    /** 模型总调用次数，含最后合并成文的一次。 */
    val callCount: Int = 0,
    /** 这次是围绕哪篇旧稿重新整理；整日新写为空。 */
    val focusDiaryId: String = "",
    /**
     * true = 成文前被取消/失败，只保留了分段小结草稿（用户仍可选择保存）。
     * 此时 chunkCount/callCount 只数实际完成的调用。
     */
    val partial: Boolean = false,
)

internal val gardenJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 一天的分组用这个做 key：2026-12-01 */
fun gardenDayKey(ms: Long): String {
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
    return fmt.format(java.util.Date(ms))
}
