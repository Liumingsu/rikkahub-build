package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Translate
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantToolDisplayPolicy
import me.rerere.rikkahub.data.model.ToolFoldMode
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.time.Clock
import kotlin.time.Instant
import java.util.Locale

/**
 * 「思考与行动」过程块的显示入口：一行摘要条，点击整行打开屏幕中央的思考过程弹窗。
 * 气泡内不再原位展开/收起折叠链，也不再提供「弹层」子按钮。
 *
 * 安全约束（#176）：
 * - 摘要行始终显示待审批/待回答/运行中/失败数等状态；
 * - 等待审批或回答的工具（[UIMessagePart.Tool.isPending]）与失败步骤不能只藏在弹窗里：
 *   仍通过 [ChatMessageThinkingChain] 内联展示，审批/回答控件与失败详情直接可见、可操作；
 * - 思考过程始终只显示单行摘要，点击摘要行在屏幕中央弹窗查看；
 *   助手显式选择的 ALWAYS_EXPANDED / CUSTOM 策略只影响行动/工具步骤在气泡内是否内联
 *   （CUSTOM 未勾选工具始终内联，不会被藏起）；
 * - 这里只决定展示，不改工具定义、执行顺序、审批状态或请求内容。
 */
@Composable
internal fun ChatMessageThinkingBlock(
    steps: List<ThinkingStep>,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    onTranslateReasoning: ((Locale) -> Unit)? = null,
) {
    val policy = assistant?.toolDisplayPolicy ?: AssistantToolDisplayPolicy()
    val mode = policy.mode
    val pendingTool = remember(steps) {
        steps.firstNotNullOfOrNull { step ->
            (step as? ThinkingStep.ToolStep)?.tool?.takeIf { it.isPending }
        }
    }
    val pending = pendingTool != null
    val failureCount = remember(steps) { steps.count { it.isFailedThinkingStep() } }
    // 只有生成中的消息才需要让计时器跳动；历史消息保持静止。
    val running = loading
    val now by produceState(Clock.System.now(), running) {
        while (running) {
            value = Clock.System.now()
            delay(500L)
        }
    }
    val durationMillis = remember(steps, now, loading) {
        steps.fold(0L) { total, step -> total + step.durationMillis(now, loading) }
    }
    // 气泡内只保留仍需直接可见/可操作的内容：DEFAULT 只保留安全关键步骤；
    // CUSTOM 保留未勾选工具；ALWAYS_EXPANDED 展开行动/工具步骤。思考过程本身始终只走居中弹窗。
    val inlineSteps = remember(steps, policy) {
        when (mode) {
            ToolFoldMode.DEFAULT -> steps.filter { it.isSafetyCriticalThinkingStep() }
            ToolFoldMode.CUSTOM -> steps.filterNot { it.isFoldableInCustom(policy.foldableToolNames) }
            ToolFoldMode.ALWAYS_EXPANDED -> steps.filter {
                it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep
            }
        }
    }
    val hasTool = steps.any { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }
    val stepCount = steps.count { it !is ThinkingStep.NoticeStep }
    val label = buildString {
        append(if (hasTool) "思考与行动" else "思考过程")
        if (stepCount > 0) append(" · ${stepCount} 步")
    }
    val durationText = durationMillis.takeIf { it > 0 }?.let { thinkingDurationText(it) }
    val normalColor = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant)
    val accentColor = chatOverlayTextColor(MaterialTheme.colorScheme.primary)
    val errorColor = MaterialTheme.colorScheme.error
    var showSheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable { showSheet = true }
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (running && !pending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = accentColor,
                )
            } else {
                Icon(
                    imageVector = HugeIcons.Idea01,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = accentColor,
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = normalColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (pending) {
                Text(
                    text = if (pendingTool?.toolName == ASK_USER_TOOL_NAME) "待回答" else "待审批",
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                    maxLines = 1,
                )
            } else if (running) {
                Text(
                    text = "运行中",
                    style = MaterialTheme.typography.labelSmall,
                    color = accentColor,
                    maxLines = 1,
                )
            }
            if (durationText != null) {
                Text(
                    text = "耗时 $durationText",
                    style = MaterialTheme.typography.labelSmall,
                    color = normalColor,
                    maxLines = 1,
                )
            }
            if (failureCount > 0) {
                Text(
                    text = "失败 $failureCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = errorColor,
                    maxLines = 1,
                )
            }
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = "展开思考过程",
                modifier = Modifier.size(14.dp),
                tint = normalColor,
            )
        }
        if (inlineSteps.isNotEmpty()) {
            ChatMessageThinkingChain(
                steps = inlineSteps,
                model = model,
                assistant = assistant,
                loading = loading,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                collapsedVisibleCount = inlineSteps.size,
                collapsedAdaptiveWidth = inlineSteps.all { it is ThinkingStep.ReasoningStep },
            )
        }
    }
    if (showSheet) {
        ChatMessageThinkingSheet(
            steps = steps,
            model = model,
            assistant = assistant,
            loading = loading,
            onToolApproval = onToolApproval,
            onToolAnswer = onToolAnswer,
            onTranslateReasoning = onTranslateReasoning,
            onDismiss = { showSheet = false },
        )
    }
}

private fun ThinkingStep.isSafetyCriticalThinkingStep(): Boolean = when (this) {
    is ThinkingStep.ToolStep -> tool.isPending || isFailedThinkingStep()
    is ThinkingStep.ServerToolStep -> isFailedThinkingStep()
    else -> false
}

private fun ThinkingStep.isFoldableInCustom(foldableToolNames: List<String>): Boolean = when (this) {
    is ThinkingStep.ReasoningStep -> true
    is ThinkingStep.NoticeStep -> true
    is ThinkingStep.ToolStep -> {
        // 待审批/待回答和失败的步骤不折叠：审批控件和错误详情必须可直接看到。
        !tool.isPending && !isFailedThinkingStep() && tool.toolName in foldableToolNames
    }
    is ThinkingStep.ServerToolStep -> tool.status != ServerToolStatus.FAILED && tool.toolName in foldableToolNames
}

private fun ThinkingStep.isFailedThinkingStep(): Boolean = when (this) {
    is ThinkingStep.ToolStep -> tool.approvalState is ToolApprovalState.Denied || tool.hasErrorOutput()
    is ThinkingStep.ServerToolStep -> tool.status == ServerToolStatus.FAILED
    else -> false
}

private fun UIMessagePart.Tool.hasErrorOutput(): Boolean {
    if (!isExecuted) return false
    val text = output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }.trim()
    if (text.isEmpty()) return false
    val json = runCatching { JsonInstant.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
    val success = (json["success"] as? JsonPrimitive)?.booleanOrNull
    if (success != null) return !success
    // AgentLoop 的工具异常结果形如 {"error":"..."}；成功且未带 success 字段的工具不会被误判。
    val error = json["error"] as? JsonPrimitive ?: return false
    return error.isString && error.content.isNotBlank()
}

private fun ThinkingStep.durationMillis(now: Instant, loading: Boolean): Long = when (this) {
    is ThinkingStep.ReasoningStep -> {
        val createdAt = reasoning.createdAt
        val finishedAt = reasoning.finishedAt
        when {
            finishedAt != null -> (finishedAt - createdAt).inWholeMilliseconds.coerceAtLeast(0L)
            loading -> (now - createdAt).inWholeMilliseconds.coerceAtLeast(0L)
            else -> 0L
        }
    }

    is ThinkingStep.ToolStep -> {
        val startedAt = tool.startedAt
        val finishedAt = tool.finishedAt
        when {
            startedAt != null && finishedAt != null ->
                (finishedAt - startedAt).inWholeMilliseconds.coerceAtLeast(0L)
            startedAt != null && loading && !tool.isPending && !tool.isExecuted ->
                (now - startedAt).inWholeMilliseconds.coerceAtLeast(0L)
            else -> 0L
        }
    }

    else -> 0L
}

private fun thinkingDurationText(millis: Long): String {
    return if (millis < 1000L) {
        "${millis}ms"
    } else {
        String.format(Locale.ROOT, "%.1fs", millis / 1000.0)
    }
}

/**
 * 旧版单行摘要入口（兼容保留，当前无调用方）：语义与 [ChatMessageThinkingBlock] 一致 ——
 * 点击摘要打开屏幕中央的思考过程弹窗；待审批/回答与失败步骤按安全约束内联展示。
 */
@Composable
internal fun ChatMessageThinkingSummary(
    steps: List<ThinkingStep>,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    onTranslateReasoning: ((Locale) -> Unit)? = null,
) {
    ChatMessageThinkingBlock(
        steps = steps,
        model = model,
        assistant = assistant,
        loading = loading,
        onToolApproval = onToolApproval,
        onToolAnswer = onToolAnswer,
        onTranslateReasoning = onTranslateReasoning,
    )
}

/**
 * 屏幕中央的思考过程弹窗：标题 + 翻译按钮 + 完整的思考/行动步骤链。
 * 由 [ElowenCenterDialog] 负责居中、限高、滚动与关闭；浮层内关闭聊天浮层文字色。
 */
@Composable
internal fun ChatMessageThinkingSheet(
    steps: List<ThinkingStep>,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    onTranslateReasoning: ((Locale) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val hasTool = steps.any { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }
    val settings = LocalSettings.current
    val reasoningSteps = steps.filterIsInstance<ThinkingStep.ReasoningStep>()
    val translatingText = stringResource(R.string.translating)
    val isTranslating = reasoningSteps.any { it.reasoning.translation == translatingText }
    val hasTranslation = reasoningSteps.any {
        it.reasoning.translation != null && it.reasoning.translation != translatingText
    }
    val allTranslated = reasoningSteps.isNotEmpty() && reasoningSteps.all {
        it.reasoning.translation != null && it.reasoning.translation != translatingText
    }
    val reasoningLoading = reasoningSteps.any { it.reasoning.finishedAt == null }
    var showTranslation by remember { mutableStateOf(hasTranslation) }
    LaunchedEffect(allTranslated) {
        if (allTranslated) showTranslation = true
    }
    val targetLanguage = remember(settings.translateTargetLanguage) {
        Locale.forLanguageTag(settings.translateTargetLanguage)
    }
    ElowenCenterDialog(
        title = if (hasTool) "思考与行动" else "思考过程",
        onDismiss = onDismiss,
        headerActions = {
            if (reasoningSteps.isNotEmpty() && onTranslateReasoning != null) {
                IconButton(
                    onClick = {
                        when {
                            isTranslating || reasoningLoading -> Unit
                            allTranslated -> showTranslation = !showTranslation
                            else -> onTranslateReasoning(targetLanguage)
                        }
                    },
                    enabled = !isTranslating && !reasoningLoading,
                ) {
                    if (isTranslating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = HugeIcons.Translate,
                            contentDescription = when {
                                allTranslated && showTranslation -> "显示原文"
                                allTranslated -> "显示译文"
                                else -> "翻译思考过程"
                            },
                            tint = if (allTranslated && showTranslation) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        },
    ) {
        // 弹窗容器使用 surfaceContainerHigh，步骤卡降一档到 surfaceContainerLow 以保持层次。
        ChainOfThought(
            modifier = Modifier.fillMaxWidth(),
            steps = steps,
            collapsedVisibleCount = steps.size,
            cardColors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) { step ->
            ChatMessageThinkingStepContent(
                step = step,
                model = model,
                assistant = assistant,
                loading = loading,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                forceExpanded = true,
                showTranslation = showTranslation,
            )
        }
    }
}

/** 等待审批时内联展示的思考链，保证审批按钮始终可见 */
@Composable
internal fun ChatMessageThinkingChain(
    steps: List<ThinkingStep>,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    collapsedVisibleCount: Int,
    collapsedAdaptiveWidth: Boolean,
) {
    val settings = LocalSettings.current
    ChainOfThought(
        modifier = Modifier.animateContentSize(),
        steps = steps,
        collapsedVisibleCount = collapsedVisibleCount,
        collapsedAdaptiveWidth = collapsedAdaptiveWidth,
        cardColors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = settings.displaySetting.bubbleOpacity),
        ),
    ) { step ->
        ChatMessageThinkingStepContent(
            step = step,
            model = model,
            assistant = assistant,
            loading = loading,
            onToolApproval = onToolApproval,
            onToolAnswer = onToolAnswer,
        )
    }
}

@Composable
internal fun ChainOfThoughtScope.ChatMessageThinkingStepContent(
    step: ThinkingStep,
    model: Model?,
    assistant: Assistant?,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)?,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)?,
    forceExpanded: Boolean = false,
    showTranslation: Boolean = false,
) {
    when (step) {
        is ThinkingStep.ReasoningStep -> {
            key(step.reasoning.createdAt) {
                ChatMessageReasoningStep(
                    reasoning = step.reasoning,
                    model = model,
                    assistant = assistant,
                    forceExpanded = forceExpanded,
                    showTranslation = showTranslation,
                )
            }
        }

        is ThinkingStep.ToolStep -> {
            key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                ChatMessageToolStep(
                    tool = step.tool,
                    loading = loading && !step.tool.isExecuted,
                    assistant = assistant,
                    onToolApproval = onToolApproval,
                    onToolAnswer = onToolAnswer,
                )
            }
        }

        is ThinkingStep.ServerToolStep -> {
            key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                ChatMessageServerToolStep(tool = step.tool)
            }
        }

        is ThinkingStep.NoticeStep -> ChatMessageNoticeStep(notice = step.notice)
    }
}
