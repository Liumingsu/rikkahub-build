package me.rerere.rikkahub.data.ai.reasoning

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/** 一键整理历史思考时可选择的范围。 */
enum class ReasoningOptimizationScope(val label: String) {
    RECENT("最近 6 条"),
    CONVERSATION("整个对话"),
    SELECTED("选中的消息"),
}

@Serializable
data class ReasoningOptimizationBackup(
    val reasoning: String,
    val translation: String? = null,
)

data class ReasoningOptimizationTarget(
    val messageId: Uuid,
    val messageIndex: Int,
    val reasoningPartIndexes: List<Int>,
)

data class ReasoningOptimizationPlan(
    val targets: List<ReasoningOptimizationTarget>,
    val eligibleMessageCount: Int,
    val skippedCount: Int,
)

data class ReasoningOptimizationState(
    val running: Boolean = false,
    val progress: String? = null,
    val banner: String? = null,
    val error: String? = null,
    val canUndo: Boolean = false,
    val totalTargets: Int = 0,
)

const val REASONING_OPTIMIZATION_ORIGINAL_KEY = "reasoning_optimization_original"
const val REASONING_OPTIMIZATION_EDITED_KEY = "reasoning_optimization_edited"

private const val MAX_POLISH_MESSAGES_PER_BATCH = 6
private const val MAX_POLISH_PARTS_PER_BATCH = 10

private val SIGNED_REASONING_METADATA_KEYS = listOf(
    "signature",
    "claude_redacted_data",
    "reasoning_id",
    "encrypted_content",
    "thoughtSignature",
    "interactions_signature",
    "openrouter_reasoning_details",
)

private val json = Json { ignoreUnknownKeys = true }

private fun UIMessagePart.Reasoning.hasSignedMetadata(): Boolean {
    val metadata = metadata ?: return false
    return SIGNED_REASONING_METADATA_KEYS.any { key ->
        val value = metadata[key]
        value != null && value != JsonNull
    }
}

private fun UIMessagePart.Reasoning.hasOptimizationBackup(): Boolean =
    metadata?.get(REASONING_OPTIMIZATION_ORIGINAL_KEY) != null

private fun UIMessagePart.Reasoning.isOptimizationEdited(): Boolean =
    metadata?.get(REASONING_OPTIMIZATION_EDITED_KEY)?.let { it != JsonNull } == true

private fun UIMessage.hasToolParts(): Boolean = parts.any {
    it is UIMessagePart.Tool ||
        it is UIMessagePart.ServerTool ||
        it is UIMessagePart.ToolCall
}

private fun UIMessage.isOptimizableAssistantMessage(): Boolean {
    if (role != MessageRole.ASSISTANT) return false
    if (isContextCheckpoint || isSynthetic) return false
    if (parts.any { it is UIMessagePart.Notice }) return false
    if (hasToolParts()) return false
    val reasoningParts = parts.filterIsInstance<UIMessagePart.Reasoning>()
    if (reasoningParts.isEmpty()) return false
    if (reasoningParts.any { it.hasSignedMetadata() || it.isOptimizationEdited() }) return false
    return reasoningParts.any { it.reasoning.isNotBlank() }
}

/**
 * 计算这次可以整理的助手消息：只整理当前用户消息之前的已完成回复，
 * 跳过工具轮、哨兵/通知轮、签名思考、已经整理过的消息。
 */
fun buildReasoningOptimizationPlan(
    conversationMessageNodes: List<UIMessage>,
    scope: ReasoningOptimizationScope = ReasoningOptimizationScope.RECENT,
    selectedMessageIds: Set<Uuid> = emptySet(),
): ReasoningOptimizationPlan {
    val lastRealUserIndex = conversationMessageNodes.indexOfLast {
        it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint
    }
    if (lastRealUserIndex <= 0) {
        return ReasoningOptimizationPlan(emptyList(), 0, 0)
    }
    val eligible = conversationMessageNodes.mapIndexedNotNull { index, message ->
        if (index >= lastRealUserIndex) return@mapIndexedNotNull null
        if (!message.isOptimizableAssistantMessage()) return@mapIndexedNotNull null
        if (scope == ReasoningOptimizationScope.SELECTED && message.id !in selectedMessageIds) {
            return@mapIndexedNotNull null
        }
        val partIndexes = message.parts.mapIndexedNotNull { partIndex, part ->
            if (part is UIMessagePart.Reasoning && part.reasoning.isNotBlank()) partIndex else null
        }
        if (partIndexes.isEmpty()) null else ReasoningOptimizationTarget(message.id, index, partIndexes)
    }
    val chosen = if (scope == ReasoningOptimizationScope.RECENT && eligible.size > 6) {
        eligible.takeLast(6)
    } else {
        eligible
    }
    val skipped = conversationMessageNodes.take(lastRealUserIndex).count { message ->
        message.role == MessageRole.ASSISTANT && !message.isOptimizableAssistantMessage()
    }
    return ReasoningOptimizationPlan(chosen, eligible.size, skipped)
}

/** 把目标列表切成和模型单次输出大小相适应的批次。 */
fun ReasoningOptimizationPlan.batches(): List<List<ReasoningOptimizationTarget>> {
    val result = mutableListOf<List<ReasoningOptimizationTarget>>()
    var current = mutableListOf<ReasoningOptimizationTarget>()
    var currentParts = 0
    for (target in targets) {
        val parts = target.reasoningPartIndexes.size
        if (current.isNotEmpty() &&
            (current.size >= MAX_POLISH_MESSAGES_PER_BATCH || currentParts + parts > MAX_POLISH_PARTS_PER_BATCH)
        ) {
            result += current
            current = mutableListOf()
            currentParts = 0
        }
        current += target
        currentParts += parts
    }
    if (current.isNotEmpty()) result += current
    return result
}

fun UIMessage.hasReasoningOptimizationBackup(): Boolean = parts.any {
    it is UIMessagePart.Reasoning && it.hasOptimizationBackup()
}

internal fun UIMessage.withOptimizedReasoning(partIndex: Int, newReasoning: String): UIMessage {
    val part = parts.getOrNull(partIndex) as? UIMessagePart.Reasoning ?: return this
    val backup = json.encodeToString(
        ReasoningOptimizationBackup(
            reasoning = part.reasoning,
            translation = part.translation,
        )
    )
    val metadata = buildJsonObject {
        (part.metadata ?: buildJsonObject {}).forEach { (key, value) ->
            if (key != REASONING_OPTIMIZATION_ORIGINAL_KEY && key != REASONING_OPTIMIZATION_EDITED_KEY) {
                put(key, value)
            }
        }
        put(REASONING_OPTIMIZATION_ORIGINAL_KEY, JsonPrimitive(backup))
        put(REASONING_OPTIMIZATION_EDITED_KEY, JsonPrimitive(true))
    }
    val updated = part.copy(
        reasoning = newReasoning.trim(),
        translation = null,
        metadata = metadata,
    )
    return copy(
        parts = parts.toMutableList().also { parts ->
            parts[partIndex] = updated
        }
    )
}

/** 还原一条被一键整理过的消息；没有备份时原样返回 null。 */
internal fun UIMessage.restoreOptimizedReasoning(): UIMessage? {
    var changed = false
    val restoredParts = parts.map { part ->
        if (part !is UIMessagePart.Reasoning) return@map part
        val backupJson = part.metadata?.get(REASONING_OPTIMIZATION_ORIGINAL_KEY) as? JsonPrimitive
            ?: return@map part
        val backup = runCatching {
            json.decodeFromString<ReasoningOptimizationBackup>(backupJson.content)
        }.getOrNull() ?: return@map part
        changed = true
        val metadata = part.metadata?.let { old ->
            JsonObject(
                old.filterKeys {
                    it != REASONING_OPTIMIZATION_ORIGINAL_KEY && it != REASONING_OPTIMIZATION_EDITED_KEY
                }
            )
        }?.takeIf { it.isNotEmpty() }
        part.copy(
            reasoning = backup.reasoning,
            translation = backup.translation,
            metadata = metadata,
        )
    }
    return if (changed) copy(parts = restoredParts) else null
}

/** 只要还有一条可整理的回复就返回 true，用于整轮禁用按钮。 */
fun hasReasoningOptimizationTargets(
    conversationMessageNodes: List<UIMessage>,
    scope: ReasoningOptimizationScope = ReasoningOptimizationScope.RECENT,
): Boolean = buildReasoningOptimizationPlan(conversationMessageNodes, scope).targets.isNotEmpty()
