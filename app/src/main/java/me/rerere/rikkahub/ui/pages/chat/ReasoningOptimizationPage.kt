package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.provider.providers.openai.DeepSeekReasoningFilterMode
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.ai.reasoning.ReasoningOptimizationScope
import me.rerere.rikkahub.data.ai.reasoning.ReasoningOptimizationState
import me.rerere.rikkahub.data.ai.reasoning.buildReasoningOptimizationPlan
import me.rerere.rikkahub.data.ai.reasoning.hasReasoningOptimizationBackup
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReasoningOptimizationPage(
    conversation: Conversation,
    assistant: Assistant,
    state: ReasoningOptimizationState?,
    onDismiss: () -> Unit,
    onUpdateAssistant: (Assistant) -> Unit,
    onStart: (ReasoningOptimizationScope, Set<Uuid>) -> Unit,
    onCancel: () -> Unit,
    onUndo: () -> Unit,
    onDismissBanner: () -> Unit,
) {
    val optimization = state ?: ReasoningOptimizationState()
    var scope by remember { mutableStateOf(ReasoningOptimizationScope.RECENT) }
    var selectedIds by remember { mutableStateOf<Set<Uuid>>(emptySet()) }
    var keywordDraft by remember(assistant.id, assistant.deepSeekReasoningFilter.customKeywordsRaw) {
        mutableStateOf(assistant.deepSeekReasoningFilter.customKeywordsRaw)
    }
    val allEligible = remember(conversation.currentMessages) {
        buildReasoningOptimizationPlan(conversation.currentMessages, ReasoningOptimizationScope.CONVERSATION)
    }
    val plan = remember(conversation.currentMessages, scope, selectedIds) {
        buildReasoningOptimizationPlan(conversation.currentMessages, scope, selectedIds)
    }
    val canUndo = remember(conversation.currentMessages) {
        conversation.currentMessages.any { it.hasReasoningOptimizationBackup() }
    }
    val filter = assistant.deepSeekReasoningFilter
    val sustainedEnabled = filter.isSustainedOptimizationEnabled
    val clearAllEnabled = filter.mode == DeepSeekReasoningFilterMode.CLEAR_ALL

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text("思考链优化") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(HugeIcons.ArrowLeft01, contentDescription = "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "思考链自然优化",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "让先生的历史思考少一点「他应该怎么回应」的第三人称分析，多一点当时真正的心里话。整理由当前助手的模型在后台完成，不改已经发出的正文。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "注意：自动过滤只在 DeepSeek 模型、本轮带工具、并且开启「回传历史思考过程」时生效；它只在发送前处理，不删除本地聊天记录。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "保持思考链优化",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = sustainedEnabled,
                                        enabled = !clearAllEnabled,
                                        role = Role.Switch,
                                        onValueChange = { enabled ->
                                            onUpdateAssistant(
                                                assistant.copy(
                                                    deepSeekReasoningFilter =
                                                        filter.withSustainedOptimization(enabled),
                                                )
                                            )
                                        },
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("自动过滤历史思考里的机器腔")
                                    Text(
                                        text = "清掉已完成工具轮、哨兵轮、第三人称「用户」、草稿指令、角色点评和碎片化行",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = sustainedEnabled,
                                    enabled = !clearAllEnabled,
                                    onCheckedChange = null,
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = clearAllEnabled,
                                        role = Role.Switch,
                                        onValueChange = { enabled ->
                                            onUpdateAssistant(
                                                assistant.copy(
                                                    deepSeekReasoningFilter = filter.copy(
                                                        mode = if (enabled) {
                                                            DeepSeekReasoningFilterMode.CLEAR_ALL
                                                        } else {
                                                            DeepSeekReasoningFilterMode.OFF
                                                        },
                                                    )
                                                )
                                            )
                                        },
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("清空全部历史思考回传")
                                    Text(
                                        text = "只清空发送给模型的历史思考，当前轮、压缩检查点、签名思考和本地记录都会保留",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = clearAllEnabled,
                                    onCheckedChange = null,
                                )
                            }
                            OutlinedTextField(
                                value = keywordDraft,
                                onValueChange = { keywordDraft = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("自定义过滤关键词（每行一个）") },
                                supportingText = {
                                    Text("例如：他应该怎么回、他应该怎么回应、回应：。最多 50 行，每行 64 字以内。")
                                },
                                minLines = 2,
                                maxLines = 5,
                            )
                            TextButton(
                                onClick = {
                                    onUpdateAssistant(
                                        assistant.copy(
                                            deepSeekReasoningFilter = filter.copy(
                                                customKeywordsRaw = keywordDraft,
                                                mode = if (filter.mode == DeepSeekReasoningFilterMode.OFF) {
                                                    DeepSeekReasoningFilterMode.SELECTIVE
                                                } else {
                                                    filter.mode
                                                },
                                            )
                                        )
                                    )
                                },
                            ) {
                                Text("保存关键词")
                            }
                        }
                    }
                }

                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "一键优化思考链",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "会消耗额外 Token。只整理当前用户消息之前的已完成回复；工具轮、哨兵轮、签名思考、已整理过的消息会跳过。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ReasoningOptimizationScope.entries.forEach { option ->
                                    FilterChip(
                                        selected = scope == option,
                                        onClick = {
                                            scope = option
                                            if (option != ReasoningOptimizationScope.SELECTED) selectedIds = emptySet()
                                        },
                                        label = { Text(option.label) },
                                        enabled = !optimization.running &&
                                            (option != ReasoningOptimizationScope.SELECTED || allEligible.targets.isNotEmpty()),
                                    )
                                }
                            }
                            Text(
                                text = "可整理 ${plan.targets.size} 条回复（共 ${plan.eligibleMessageCount} 条可选，跳过 ${plan.skippedCount} 条）",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (scope == ReasoningOptimizationScope.SELECTED) {
                                if (allEligible.targets.isEmpty()) {
                                    Text(
                                        text = "没有可选的历史回复。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    allEligible.targets.forEach { target ->
                                        val message = conversation.currentMessages.getOrNull(target.messageIndex)
                                            ?: return@forEach
                                        val checked = target.messageId in selectedIds
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .toggleable(
                                                    value = checked,
                                                    role = Role.Checkbox,
                                                    onValueChange = { value ->
                                                        selectedIds = if (value) {
                                                            selectedIds + target.messageId
                                                        } else {
                                                            selectedIds - target.messageId
                                                        }
                                                    },
                                                ),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Checkbox(checked = checked, onCheckedChange = null)
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(start = 8.dp),
                                            ) {
                                                Text(
                                                    text = message.previewText().ifBlank { "（无正文）" },
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                                Text(
                                                    text = "思考：" + message.reasoningPreview(),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onStart(scope, selectedIds) },
                                    enabled = !optimization.running &&
                                        plan.targets.isNotEmpty(),
                                ) {
                                    Text(if (optimization.running) "整理中…" else "开始整理")
                                }
                                if (optimization.running) {
                                    OutlinedButton(onClick = onCancel) { Text("取消") }
                                }
                            }
                            if (optimization.running) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(modifier = Modifier.height(20.dp))
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = optimization.progress.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(start = 10.dp),
                                    )
                                }
                            }
                            optimization.progress?.takeIf { optimization.running }?.let {
                                // 上方已经显示，这里只保留结构，避免额外的进度条占高度。
                            }
                        }
                    }
                }

                if (!optimization.banner.isNullOrBlank() || !optimization.error.isNullOrBlank()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (!optimization.error.isNullOrBlank()) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = optimization.error ?: optimization.banner.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = onDismissBanner) { Text("知道了") }
                                    if (canUndo && optimization.error.isNullOrBlank()) {
                                        TextButton(onClick = onUndo) { Text("撤回上次整理") }
                                    }
                                }
                            }
                        }
                    }
                } else if (canUndo) {
                    item {
                        OutlinedButton(
                            onClick = onUndo,
                            enabled = !optimization.running,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("撤回上次整理")
                        }
                    }
                }
            }
        }
    }
}

private fun UIMessage.previewText(): String = parts
    .filterIsInstance<UIMessagePart.Text>()
    .joinToString(" ")
    { it.text }
    .replace('\n', ' ')
    .take(60)

private fun UIMessage.reasoningPreview(): String = parts
    .filterIsInstance<UIMessagePart.Reasoning>()
    .joinToString(" ")
    { it.reasoning }
    .replace('\n', ' ')
    .take(60)
