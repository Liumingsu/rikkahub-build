package me.rerere.rikkahub.data.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage

/**
 * 某一天可以从来源对话迁入的消息。
 *
 * 同一天只会有来自同一段来源对话的消息；若选中的多段来源对话在同一天都有记录，
 * 这一天会进入 [ConversationMergePlan.sourceConflictDays]，不会默默挑一段插入。
 */
data class ConversationMergeDay(
    val date: LocalDate,
    val sourceConversationId: kotlin.uuid.Uuid,
    val messages: List<UIMessage>,
)

/**
 * 批量合并对话的纯计算计划。真正的落库由 ConversationRepository 按这个计划创建新对话，
 * 目标对话与来源对话都不会被修改。
 */
data class ConversationMergePlan(
    /** 目标完整消息 + 所有可迁入日期块，按自然日排序；不包含任何旧的上下文压缩检查点。 */
    val mergedMessages: List<UIMessage>,
    /** 目标当天没有真实对话记录、且来源只有一段对话的日期。 */
    val eligibleDays: List<ConversationMergeDay>,
    /** 目标当天已有真实对话记录、整天不迁的日期。 */
    val targetConflictDays: List<LocalDate>,
    /** 目标当天为空，但选中的多段来源对话在同一天都有记录的日期。 */
    val sourceConflictDays: List<LocalDate>,
) {
    val eligibleDates: List<LocalDate>
        get() = eligibleDays.map { it.date }

    val eligibleMessageCount: Int
        get() = eligibleDays.sumOf { it.messages.size }
}

object ConversationMergePlanner {
    private val beijingTimeZone = TimeZone.of("Asia/Shanghai")

    /** 消息时间以本机时区落成 LocalDateTime；合并判断统一换到北京时间取自然日。 */
    private fun UIMessage.beijingDate(): LocalDate =
        createdAt.toInstant(TimeZone.currentSystemDefault()).toLocalDateTime(beijingTimeZone).date

    /**
     * 哪些消息才算“当天有对话记录”：
     * - 排除上下文压缩检查点、通知消息、运行时临时消息；
     * - SYSTEM 是运行中的提示角色，不算日常对话记录。
     *
     * 图文、工具调用与工具结果都属于真实对话内容，会参与日期判断并原样保留。
     */
    fun isDialogMessage(message: UIMessage): Boolean {
        return message.role != MessageRole.SYSTEM &&
            !message.isContextCheckpoint &&
            !message.isNoticeOnly &&
            !message.isSynthetic
    }

    /**
     * 根据当前选中的消息分支做计划。
     *
     * 排序以“自然日块”为单位：目标已有记录的日期保持原有顺序；来源可迁入的整天空白
     * 日期按日期顺序补进去。这样同一天内原来的工具调用、工具结果不会被重新排队拆开。
     * 这里只读输入对象，不修改任何对话。
     */
    fun plan(
        target: Conversation,
        sources: List<Conversation>,
    ): ConversationMergePlan {
        val targetMessages = target.currentMessages.filter(::isDialogMessage)
        val targetRealDates = target.currentMessages
            .filter(::isDialogMessage)
            .mapTo(mutableSetOf()) { it.beijingDate() }

        // 同一个 id 重复传入只算一次；不能把自己当作来源。
        val sourceDays = linkedMapOf<LocalDate, MutableList<Pair<Conversation, List<UIMessage>>>>()
        sources
            .filter { it.id != target.id }
            .distinctBy { it.id }
            .forEach { source ->
                source.currentMessages
                    .filter(::isDialogMessage)
                    .groupBy { it.beijingDate() }
                    .forEach { (date, messages) ->
                        sourceDays.getOrPut(date) { mutableListOf() } += source to messages
                    }
            }

        val targetConflictDays = sourceDays.keys
            .filter { it in targetRealDates }
            .sorted()
        val sourceConflictDays = sourceDays
            .filter { (date, entries) ->
                date !in targetRealDates && entries.size > 1
            }
            .keys
            .sorted()
        val eligibleDays = sourceDays
            .filter { (date, entries) ->
                date !in targetRealDates && entries.size == 1
            }
            .map { (date, entries) ->
                val (source, messages) = entries.single()
                ConversationMergeDay(
                    date = date,
                    sourceConversationId = source.id,
                    messages = messages,
                )
            }
            .sortedBy { it.date }

        val targetByDay = targetMessages.groupBy { it.beijingDate() }
        val eligibleByDay = eligibleDays.associateBy { it.date }
        val mergedMessages = buildList {
            (targetByDay.keys + eligibleByDay.keys)
                .distinct()
                .sorted()
                .forEach { date ->
                    addAll(targetByDay[date].orEmpty())
                    eligibleByDay[date]?.messages?.let(::addAll)
                }
        }

        return ConversationMergePlan(
            mergedMessages = mergedMessages,
            eligibleDays = eligibleDays,
            targetConflictDays = targetConflictDays,
            sourceConflictDays = sourceConflictDays,
        )
    }
}
