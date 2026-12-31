package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import kotlin.uuid.Uuid

/**
 * 助手详情里的工具分组说明。
 *
 * 旧版“延迟发现与调用”开关已经不参与请求组装：现在普通对话默认按业务域提供工具，
 * 不再需要助手级开关；这里保留组件名只是避免触碰调用方，内容已改为当前行为的只读说明。
 */
@Composable
internal fun DeferredToolsSettingCard(assistantId: Uuid) {
    CardGroup {
        item(
            headlineContent = { Text("工具分组（按需加载）") },
            supportingContent = {
                Text(
                    "普通对话默认只带两个元工具：先查看工具组清单，再拉取需要的业务域。拉取成功后，该组原本的工具会在下一步作为正常工具直接提供。" +
                        "工具名、说明、参数 schema、专属系统提示、审批、等待用户、交互与输出行为都保持原样。",
                )
            },
            leadingContent = {
                CardGroupIcon(
                    HugeIcons.McpServer,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            },
        )
        item(
            headlineContent = { Text("元工具与边界") },
            supportingContent = {
                Text(
                    "elowen_tool_groups 返回全部业务域；elowen_tool_group_detail 拉取一个组的完整工具细节。" +
                        "所有已启用的功能工具都会进入分组，未知工具归入“外部扩展与插件”。新的一轮对话自动回到只带元工具的状态；" +
                        "约定白名单轮保持原样直给。模型自身不支持工具调用时，不会向模型提供任何工具。",
                )
            },
        )
    }
}
