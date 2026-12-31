package me.rerere.rikkahub.data.usage

import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/**
 * 把 ai 模块的 [TokenUsage] 转成回执快照。
 *
 * 关键口径：TokenUsage 的数值字段默认值是 0，而提供方"没返回"与"真的是 0"在现有
 * 数据结构里无法区分（例如 cachedTokens=0 既可能是没有缓存，也可能是该提供方根本没回
 * cached 明细）。因此这里把 <= 0 的字段一律当"未知"（null），不把 0 当成已知的零；
 * 整个对象全为 0 时视为"未返回 usage"返回 null。
 * 已知的 0 只能来自手写快照/未来显式字段；计算器对"已知 0"会正常算 0。
 *
 * 现有 TokenUsage 没有单独的 cache 写入 / 推理 token 字段，这里也如实置 null。
 */
object TurnReceiptUsageAdapter {
    fun fromTokenUsage(usage: TokenUsage?): TurnTokenSnapshot? {
        if (usage == null) return null
        val prompt = usage.promptTokens.takeIf { it > 0 }
        val completion = usage.completionTokens.takeIf { it > 0 }
        val total = usage.totalTokens.takeIf { it > 0 }
        val cached = usage.cachedTokens.takeIf { it > 0 }
        if (prompt == null && completion == null && total == null && cached == null) return null
        return TurnTokenSnapshot(
            promptTokens = prompt,
            completionTokens = completion,
            totalTokens = total,
            cachedTokens = cached,
            reasoningTokens = null,
        )
    }
}

/** 把运行时请求上下文里的提供商与模型映射成回执里的模型身份；也负责旧消息的模型推断。 */
object TurnModelRefs {
    fun providerKind(provider: ProviderSetting): String = when (provider) {
        is ProviderSetting.OpenAI -> "openai"
        is ProviderSetting.Google -> "google"
        is ProviderSetting.Claude -> "claude"
        is ProviderSetting.Account -> "account"
        else -> "unknown"
    }

    fun from(provider: ProviderSetting, model: Model): TurnModelRef = TurnModelRef(
        providerId = provider.id.toString(),
        providerKind = providerKind(provider),
        providerName = provider.name,
        modelId = model.modelId,
        modelDisplayName = model.displayName,
    )

    /**
     * 旧消息没有记录 provider；优先用 message.modelId（模型配置 UUID）在现有
     * providers/models 里反查，其次用消息自带的 modelSnapshot（只含 API modelId 与显示名）。
     * 两者都没有时返回 null，由调用方决定是否用空模型占位（价格会显示未知，不猜）。
     */
    fun fromMessage(
        message: UIMessage,
        modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
    ): TurnModelRef? {
        val configId = message.modelId
        if (configId != null) {
            val hit = modelsByConfigId[configId]
            if (hit != null) return from(hit.first, hit.second)
        }
        val snapshot = message.modelSnapshot ?: return null
        return TurnModelRef(
            modelId = snapshot.modelId,
            modelDisplayName = snapshot.displayName,
        )
    }

    /** 把 Settings 里的 providers/models 摊平成 "模型配置 id -> (provider, model)"。 */
    fun indexModels(providers: List<ProviderSetting>): Map<Uuid, Pair<ProviderSetting, Model>> {
        val result = LinkedHashMap<Uuid, Pair<ProviderSetting, Model>>()
        providers.forEach { provider ->
            provider.models.forEach { model ->
                result[model.id] = provider to model
            }
        }
        return result
    }
}

/**
 * 截图输入 token 的量级估算。
 *
 * 现有 TokenUsage 的 promptTokens 已经包含图片 token，回执不把这项再加进费用；
 * 这里只在"图片输入"一行给出量级参考。按常见视觉模型每张约 1024 token 的粗估，
 * 实际因模型/分辨率/分块策略差异很大（Claude、Gemini、OpenAI 各不相同）。
 */
object TurnReceiptImageTokens {
    const val TOKENS_PER_SCREENSHOT: Int = 1_024

    fun estimate(count: Int): Int? = if (count <= 0) null else count * TOKENS_PER_SCREENSHOT
}

/** 从消息（旧消息或运行时的最终消息）里能读到的非 usage 统计。 */
data class TurnMessageStats(
    val toolCount: Int = 0,
    val toolTimedCount: Int = 0,
    val toolDurationMs: Long? = null,
    val imageInputCount: Int = 0,
    val imageInputEstimatedTokens: Int? = null,
    val noticeCount: Int = 0,
)

/**
 * 统计工具调用与截图输入。
 *
 * 截图只统计"发给模型的手机截图"：
 * - 工具名为 phone_use / remote_phone 的 Tool 输出里的 Image（当前来源见
 *   LocalTools.kt / PhoneUseTool.kt / RemotePhoneTool.kt）；
 * - UIMessagePart.Notice 里带的 images（SentinelPatrol 主动看屏时发来的截图）。
 * 用户自己发的图片附件、其他工具返回的图片、助手生成的图片都不计入。
 *
 * 工具耗时：只累加同时有 startedAt 与 finishedAt 的工具（AgentLoop 写入的 kotlin.time.Instant），
 * 任一缺失则该工具不摊耗时；[toolCount] 仍是工具总数，[toolTimedCount] 是有完整起止时间的数量。
 */
object TurnMessageStatsCollector {
    val PHONE_SCREENSHOT_TOOL_NAMES: Set<String> = setOf("phone_use", "remote_phone")

    fun collect(message: UIMessage?): TurnMessageStats {
        if (message == null) return TurnMessageStats()
        val tools = message.parts.filterIsInstance<UIMessagePart.Tool>()
        var timed = 0
        var duration = 0L
        tools.forEach { tool ->
            val start = tool.startedAt?.toEpochMilliseconds()
            val end = tool.finishedAt?.toEpochMilliseconds()
            if (start != null && end != null && end >= start) {
                timed += 1
                duration += (end - start)
            }
        }
        var imageCount = 0
        tools.forEach { tool ->
            if (tool.toolName in PHONE_SCREENSHOT_TOOL_NAMES) {
                imageCount += tool.output.count { it is UIMessagePart.Image }
            }
        }
        val notices = message.parts.filterIsInstance<UIMessagePart.Notice>()
        notices.forEach { notice ->
            imageCount += notice.images.size
        }
        return TurnMessageStats(
            toolCount = tools.size,
            toolTimedCount = timed,
            toolDurationMs = if (timed > 0) duration else null,
            imageInputCount = imageCount,
            imageInputEstimatedTokens = TurnReceiptImageTokens.estimate(imageCount),
            noticeCount = notices.size,
        )
    }
}
