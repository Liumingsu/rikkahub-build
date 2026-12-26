package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import me.rerere.hugeicons.stroke.ArrowUp01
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
 * 「思考与行动」过程块的显示入口：复用旧摘要条的视觉，做成单行窄条，
 * 点击可在气泡内原位展开/收起；完整弹层仍可通过展开后的「弹层」入口打开。
 *
 * 安全约束：
 * - 等待审批/回答的工具（[UIMessagePart.Tool.isPending]）始终原位展示，不允许折叠隐藏；
 * - 失败的步骤默认自动展开，折叠后窄条也持续显示红色失败数，不会静默消失；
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
    val foldableSteps = remember(steps, policy) {
        if (mode == ToolFoldMode.CUSTOM) {
            steps.filter { it.isFoldableInCustom(policy.foldableToolNames) }
        } else {
            steps
        }
    }
    val inlineSteps = remember(steps, policy) {
        if (mode == ToolFoldMode.CUSTOM) {
            steps.filterNot { it.isFoldableInCustom(policy.foldableToolNames) }
        } else {
            emptyList()
        }
    }
    val hasFoldable = foldableSteps.isNotEmpty()
    var userExpanded by remember { mutableStateOf<Boolean?>(null) }
    // 新出现的审批/回答或失败自动展开；用户之后仍可手动收起（失败的计数会留在窄条上）。
    LaunchedEffect(pending, failureCount) {
        if (pending || failureCount > 0) userExpanded = null
    }
    val defaultExpanded = when (mode) {
        ToolFoldMode.ALWAYS_EXPANDED -> true
        else -> pending || failureCount > 0
    }
    val expanded = if (pending) true else (userExpanded ?: defaultExpanded)
    val canCollapse = !pending && hasFoldable
    val stepsForChain = when {
        expanded -> steps
        mode == ToolFoldMode.CUSTOM -> inlineSteps
        else -> emptyList()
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
        if (hasFoldable) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .then(
                        if (canCollapse) {
                            Modifier.clickable { userExpanded = !expanded }
                        } else {
                            Modifier
                        }
                    )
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
                if (expanded) {
                    Text(
                        text = "弹层",
                        style = MaterialTheme.typography.labelSmall,
                        color = accentColor,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showSheet = true }
                            .padding(horizontal = 3.dp, vertical = 2.dp),
                    )
                }
                if (canCollapse) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = if (expanded) "收起过程" else "展开过程",
                        modifier = Modifier.size(14.dp),
                        tint = normalColor,
                    )
                }
            }
        }
        if (stepsForChain.isNotEmpty()) {
            ChatMessageThinkingChain(
                steps = stepsForChain,
                model = model,
                assistant = assistant,
                loading = loading,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                collapsedVisibleCount = stepsForChain.size,
                collapsedAdaptiveWidth = stepsForChain.all { it is ThinkingStep.ReasoningStep },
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
 * 气泡上方的一行思考摘要：点开底部弹层查看全部思考与工具步骤。
 * 等待审批的工具不在这里折叠，改走 [ChatMessageThinkingChain] 内联展示。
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
    var showSheet by remember { mutableStateOf(false) }
    val hasTool = steps.any { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }
    val stepCount = steps.count { it !is ThinkingStep.NoticeStep }
    val label = buildString {
        append(if (hasTool) "思考与行动" else "思考过程")
        if (stepCount > 1) append(" · ${stepCount} 步")
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { showSheet = true }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Idea01,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = chatOverlayTextColor(MaterialTheme.colorScheme.primary),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
        )
        Icon(
            imageVector = HugeIcons.ArrowDown01,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = chatOverlayTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
        )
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

@OptIn(ExperimentalMaterial3Api::class)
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
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        // 底部弹层不叠在聊天背景上，保持原主题色
        CompositionLocalProvider(LocalChatOverlayText provides false) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (hasTool) "思考与行动" else "思考过程",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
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
                }
                ChainOfThought(
                    steps = steps,
                    collapsedVisibleCount = steps.size,
                    cardColors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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
