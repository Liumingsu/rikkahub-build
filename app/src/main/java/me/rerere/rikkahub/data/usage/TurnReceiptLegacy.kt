package me.rerere.rikkahub.data.usage

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import kotlin.uuid.Uuid

/**
 * 旧消息只读推导 + 运行时最终消息推导共用的构造器。
 *
 * 旧消息（在 027 上线前生成）没有 TurnReceiptEntry：
 * - 不改写、不迁移 UIMessage，也不往消息里塞新字段；
 * - 只用消息里已有的 usage（多步累计）、stepCount、工具调用/截图/Notice、createdAt/finishedAt 派生；
 * - 没有 usage 且没有工具/Notice 的旧消息不产生回执（无可展示信息，避免把整个旧历史都变成"未知费用"）；
 * - 旧消息无流式标记（streamed = null）、无调用级明细（calls 为空）、无缓存写入/推理字段（null）；
 * - 没有 finishedAt（未完成/流式中）的消息不产生回执，避免把正在生成的旧消息当回合；
 * - 旧消息的 modelId 是模型配置 UUID：先按当前 provider 模型配置反查，再退回 modelSnapshot；
 *   两者都没有时模型留空（显示"未知模型"，费用仍未知），不做任何猜价。
 *
 * 旧消息没有首 token 计时，只按 createdAt→finishedAt 的总耗时推导；是否"长耗时"由展示层
 * （TurnReceiptPresenter.isLongTurn）统一判定。注意：旧消息若没有任何 usage/工具/截图/Notice 证据，
 * 即使耗时长也不会派生回执（不把整段旧历史变成"未知费用"）。
 */
object TurnReceiptLegacy {
    /** 长回合门槛：首 token 前等待 ≥ 15 秒（或首 token 时间未知但总耗时 ≥ 15 秒）。 */
    const val DEFAULT_LONG_TURN_ELAPSED_MS: Long = 15_000L

    fun isLongTurn(elapsedMs: Long?, thresholdMs: Long = DEFAULT_LONG_TURN_ELAPSED_MS): Boolean =
        elapsedMs != null && elapsedMs >= thresholdMs

    /**
     * 从一条已完成的助手消息派生回合记录；不满足条件返回 null。
     *
     * @param conversationId 会话 id 字符串（Uuid.toString()）。
     * @param fallbackModel 可选覆盖模型（旧消息反查不到配置时由调用方传入）。
     * @param modelsByConfigId [TurnModelRefs.indexModels] 的结果，用于旧消息按 modelId 配置 UUID 反查。
     */
    fun fromAssistantMessage(
        message: UIMessage,
        conversationId: String,
        fallbackModel: TurnModelRef? = null,
        modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
    ): TurnReceiptEntry? {
        if (message.role != MessageRole.ASSISTANT) return null
        val finished = message.finishedAt ?: return null
        val startMs = message.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        val finishMs = finished.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        val elapsed = (finishMs - startMs).takeIf { it >= 0 }

        val stats = TurnMessageStatsCollector.collect(message)
        val snapshot = TurnReceiptUsageAdapter.fromTokenUsage(message.usage)
        val hasEvidence = snapshot != null || stats.toolCount > 0 || stats.imageInputCount > 0 || stats.noticeCount > 0
        if (!hasEvidence) return null

        val model = fallbackModel ?: TurnModelRefs.fromMessage(message, modelsByConfigId)
        return TurnReceiptEntry(
            id = legacyId(conversationId, message.id.toString()),
            conversationId = conversationId,
            assistantMessageId = message.id.toString(),
            startedAtMs = startMs,
            finishedAtMs = finishMs,
            elapsedMs = elapsed,
            generationTimeMs = message.generationTimeMs?.takeIf { it >= 0 },
            toolDurationMs = stats.toolDurationMs,
            stepCount = message.stepCount,
            model = model,
            modelCallCount = message.stepCount,
            calls = emptyList(),
            aggregatedUsage = snapshot,
            promptTokens = snapshot?.promptTokens,
            completionTokens = snapshot?.completionTokens,
            cachedTokens = snapshot?.cachedTokens,
            totalTokens = snapshot?.totalTokens,
            reasoningTokens = snapshot?.reasoningTokens,
            cacheWriteTokens = snapshot?.cacheWriteTokens,
            toolCount = stats.toolCount,
            toolTimedCount = stats.toolTimedCount,
            imageInputCount = stats.imageInputCount,
            imageInputEstimatedTokens = stats.imageInputEstimatedTokens,
            noticeCount = stats.noticeCount,
            streamed = null,
            interrupted = false,
            provisional = false,
            status = TurnReceiptStatus.COMPLETED,
            receiptKind = TurnReceiptKind.LEGACY_DERIVED,
            source = TurnReceiptSource.LEGACY_DERIVED,
        )
    }

    /** 批量派生：保持消息顺序，跳过不满足条件的消息。 */
    fun fromMessages(
        messages: List<UIMessage>,
        conversationId: String,
        modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
    ): List<TurnReceiptEntry> = messages.mapNotNull { message ->
        fromAssistantMessage(message, conversationId, modelsByConfigId = modelsByConfigId)
    }

    /** 旧消息派生记录使用的确定性 id，重复派生/覆盖同一消息时保持幂等。 */
    fun legacyId(conversationId: String, messageId: String): String = "legacy:$conversationId:$messageId"
}
