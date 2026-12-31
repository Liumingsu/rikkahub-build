package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantToolDisplayPolicy
import me.rerere.rikkahub.data.model.COMMON_FOLDABLE_TOOL_NAMES
import me.rerere.rikkahub.data.model.ToolFoldMode
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon

/**
 * 助手级「思考与行动」显示策略设置。
 *
 * 只写回 [Assistant.toolDisplayPolicy]，由聊天消息渲染读取；不改工具定义、工具调用、
 * 审批权限、缓存前缀或请求体，也不会重写历史消息。
 */
@Composable
internal fun AssistantToolDisplayPolicyCard(
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit,
) {
    val policy = assistant.toolDisplayPolicy
    val selectedNames = policy.foldableToolNames
    val selectableNames = remember(selectedNames) {
        (COMMON_FOLDABLE_TOOL_NAMES + selectedNames)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
    var customToolName by remember(assistant.id) { mutableStateOf("") }

    fun updatePolicy(next: AssistantToolDisplayPolicy) {
        onUpdate(assistant.copy(toolDisplayPolicy = next))
    }

    CardGroup {
        item(
            headlineContent = { Text("思考与行动显示") },
            supportingContent = {
                Text("思考过程固定为单行摘要，点击开居中弹窗；此处只控制行动/工具步骤在气泡内的展开或折叠，不改工具定义、执行顺序、审批权限或缓存前缀，也不重写历史消息。")
            },
            leadingContent = {
                CardGroupIcon(
                    HugeIcons.Idea01,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            },
        )
        formItem(
            headlineContent = { Text("折叠策略") },
            supportingContent = { Text(toolFoldModeDescription(policy.mode)) },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(ToolFoldMode.DEFAULT, ToolFoldMode.ALWAYS_EXPANDED, ToolFoldMode.CUSTOM).forEach { mode ->
                    FilterChip(
                        selected = policy.mode == mode,
                        onClick = { updatePolicy(policy.copy(mode = mode)) },
                        label = { Text(toolFoldModeLabel(mode)) },
                    )
                }
            }
        }
        if (policy.mode == ToolFoldMode.CUSTOM) {
            formItem(
                headlineContent = { Text("折叠这些工具") },
                supportingContent = {
                    Text("勾选的工具不在气泡内展开；未勾选的工具在气泡内展开。思考过程始终为单行摘要，点击开居中弹窗；待审批、待回答和失败的工具始终内联可见。")
                },
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    selectableNames.forEach { toolName ->
                        val selected = toolName in selectedNames
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selected) selectedNames - toolName else selectedNames + toolName
                                updatePolicy(policy.copy(foldableToolNames = next))
                            },
                            label = { Text(toolName) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customToolName,
                        onValueChange = { customToolName = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("其他工具名（如 MCP 工具）") },
                        singleLine = true,
                    )
                    TextButton(
                        onClick = {
                            val name = customToolName.trim()
                            if (name.isNotEmpty()) {
                                updatePolicy(policy.copy(foldableToolNames = (selectedNames + name).distinct()))
                                customToolName = ""
                            }
                        },
                        enabled = customToolName.trim().isNotEmpty(),
                    ) {
                        Text("添加")
                    }
                }
            }
        }
    }
}

private fun toolFoldModeLabel(mode: ToolFoldMode): String = when (mode) {
    ToolFoldMode.DEFAULT -> "默认收起"
    ToolFoldMode.ALWAYS_EXPANDED -> "总是展开"
    ToolFoldMode.CUSTOM -> "按工具折叠"
}

private fun toolFoldModeDescription(mode: ToolFoldMode): String = when (mode) {
    ToolFoldMode.DEFAULT -> "默认收起：气泡内只显示单行摘要，点摘要行在屏幕中央弹窗查看完整过程；待审批、待回答和失败步骤仍内联可见。"
    ToolFoldMode.ALWAYS_EXPANDED -> "总是展开：行动/工具步骤在气泡内展开；思考过程仍为单行摘要，点击开居中弹窗。"
    ToolFoldMode.CUSTOM -> "按工具折叠：勾选的工具不在气泡内展开，未勾选的工具在气泡内展开；思考过程始终为单行摘要，点击开居中弹窗。"
}
