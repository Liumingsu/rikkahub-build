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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import me.rerere.ai.provider.Model
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import me.rerere.rikkahub.ui.context.LocalSettings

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
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Icon(
            imageVector = HugeIcons.ArrowDown01,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
    onDismiss: () -> Unit,
) {
    val hasTool = steps.any { it is ThinkingStep.ToolStep || it is ThinkingStep.ServerToolStep }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (hasTool) "思考与行动" else "思考过程",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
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
                )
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
) {
    when (step) {
        is ThinkingStep.ReasoningStep -> {
            key(step.reasoning.createdAt) {
                ChatMessageReasoningStep(
                    reasoning = step.reasoning,
                    model = model,
                    assistant = assistant,
                    forceExpanded = forceExpanded,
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
