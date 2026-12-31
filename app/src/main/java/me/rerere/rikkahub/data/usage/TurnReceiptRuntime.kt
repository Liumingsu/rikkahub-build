package me.rerere.rikkahub.data.usage

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import me.rerere.ai.ui.UIMessage

/**
 * 运行中回合的暂存元数据（随会话级共享状态保存，不进 Conversation 数据库）。
 *
 * 存在意义：流式生成中/被中断/进程被杀时，只有这里记录了开始时间、模型、已完成的调用、
 * 是否流式、工具耗时；生成正常结束后由 [TurnReceiptRuntimeBuilder] 与最终 assistant 消息
 * 合成完整回执。
 */
@Serializable
data class TurnReceiptRuntimeMeta(
    val turnId: String,
    val conversationId: String,
    val startedAtMs: Long,
    val model: TurnModelRef? = null,
    /** 已开始的模型调用次数（每次 ChatRequestFactory.createAgent 开始时 +1）。 */
    val callCount: Int = 0,
    /** 已完成调用的明细（finishStep 追加）。 */
    val calls: List<TurnReceiptCall> = emptyList(),
    /** 是否观察到流式 chunk；null = 尚未确定。 */
    val streamed: Boolean? = null,
    /** 已开始但未完成的工具数（用于中断兜底时估算 toolCount 下限）。 */
    val toolCount: Int = 0,
    val toolTimedCount: Int = 0,
    val toolDurationMs: Long? = null,
)

/** 生成结束（成功/中断/失败）时喂给 builder 的输入。 */
data class TurnReceiptRuntimeInput(
    val meta: TurnReceiptRuntimeMeta,
    val message: UIMessage,
    val status: TurnReceiptStatus = TurnReceiptStatus.COMPLETED,
    val interrupted: Boolean = false,
    val provisional: Boolean = false,
    val endedAtMs: Long = System.currentTimeMillis(),
)

/**
 * 运行时回执构造：事实只取自最终 assistant 消息 + 暂存 meta，不含任何价格/金额。
 *
 * - 用量取 message.usage（多步累计）；未返回 → null（MISSING），不写 0。
 * - 第一次请求开始时间 = meta.startedAtMs；结束时间 = message.finishedAt（缺失时用 endedAtMs）。
 * - elapsedMs = 结束 - 开始（首 token 前等待+生成+工具+审批的回合总耗时；中断时也是这段）。
 * - modelCallCount = message.stepCount（>0）否则 meta.callCount（>0）否则 null。
 * - 旧一步式 msg 的 stepCount 可能为 null；此时已知 meta.callCount。
 * - calls 来自 meta.calls。
 * - 流式标记：正常完成时 meta.streamed ?: false；中断/审批挂起/失败时仅当确实见过 chunk 才为 true。
 */
object TurnReceiptRuntimeBuilder {
    fun newTurnId(): String = kotlin.uuid.Uuid.random().toString()

    fun runtimeId(conversationId: String, turnId: String): String = "turn:$conversationId:$turnId"

    fun build(input: TurnReceiptRuntimeInput): TurnReceiptEntry {
        val meta = input.meta
        val message = input.message
        val stats = TurnMessageStatsCollector.collect(message)
        val finishedAtMs = message.finishedAt
            ?.toInstant(TimeZone.currentSystemDefault())
            ?.toEpochMilliseconds()
            ?: input.endedAtMs
        val startMs = meta.startedAtMs
        val elapsed = (finishedAtMs - startMs).takeIf { it >= 0 }
        val snapshot = TurnReceiptUsageAdapter.fromTokenUsage(message.usage)
        val stepCount = message.stepCount?.takeIf { it > 0 } ?: meta.callCount.takeIf { it > 0 }
        val streamed = when {
            input.provisional || input.status == TurnReceiptStatus.AWAITING_APPROVAL -> meta.streamed
            input.interrupted || input.status == TurnReceiptStatus.INTERRUPTED || input.status == TurnReceiptStatus.FAILED ->
                if (meta.streamed == true) true else null
            else -> meta.streamed ?: false
        }
        val awaiting = input.status == TurnReceiptStatus.AWAITING_APPROVAL
        return TurnReceiptEntry(
            id = runtimeId(meta.conversationId, meta.turnId),
            conversationId = meta.conversationId,
            assistantMessageId = message.id.toString(),
            startedAtMs = startMs,
            finishedAtMs = if (awaiting) null else finishedAtMs,
            elapsedMs = elapsed,
            generationTimeMs = message.generationTimeMs?.takeIf { it >= 0 },
            toolDurationMs = stats.toolDurationMs ?: meta.toolDurationMs,
            stepCount = stepCount,
            model = meta.model,
            modelCallCount = stepCount,
            calls = meta.calls,
            aggregatedUsage = snapshot,
            promptTokens = snapshot?.promptTokens,
            completionTokens = snapshot?.completionTokens,
            cachedTokens = snapshot?.cachedTokens,
            totalTokens = snapshot?.totalTokens,
            reasoningTokens = snapshot?.reasoningTokens,
            cacheWriteTokens = snapshot?.cacheWriteTokens,
            toolCount = maxOf(stats.toolCount, meta.toolCount),
            toolTimedCount = maxOf(stats.toolTimedCount, meta.toolTimedCount),
            imageInputCount = stats.imageInputCount,
            imageInputEstimatedTokens = stats.imageInputEstimatedTokens,
            noticeCount = stats.noticeCount,
            streamed = streamed,
            interrupted = input.interrupted,
            provisional = input.provisional,
            status = input.status,
            receiptKind = TurnReceiptKind.RUNTIME,
            source = TurnReceiptSource.RUNTIME,
        )
    }

    /**
     * 中断/失败兜底：把正在生成的 assistant 消息（可能只到一半）转成一条非临时的
     * INTERRUPTED 回执。usage 若还没有拿到就为 null（未知），拿到的部分照实展示。
     * 若已有落账记录则调用方不应使用本兜底（优先保留落账）。
     */
    fun interruptedFallback(
        meta: TurnReceiptRuntimeMeta,
        message: UIMessage,
        nowMs: Long = System.currentTimeMillis(),
    ): TurnReceiptEntry = build(
        TurnReceiptRuntimeInput(
            meta = meta,
            message = message,
            status = TurnReceiptStatus.INTERRUPTED,
            interrupted = true,
            provisional = false,
            endedAtMs = nowMs,
        ),
    )
}
