package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.rikkahub.data.ai.tools.deferred.DEFERRED_CALL_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.deferred.DEFERRED_DISCOVER_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.deferred.DEFERRED_PAGE_SIZE
import me.rerere.rikkahub.data.ai.tools.deferred.DeferredToolEstimate
import me.rerere.rikkahub.data.ai.tools.deferred.DeferredToolPrefs
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import kotlin.uuid.Uuid

/**
 * #068 助手级「工具延迟发现与调用」开关与最近一次定义规模估算。
 *
 * 独立组件自包含 SharedPreferences（[DeferredToolPrefs]），不改 Assistant 模型字段；真实接线由
 * ChatToolFactory 调 applyDeferredToolsIfEnabled 完成。本卡片只负责读写开关和展示最近一次装配记录。
 */
@Composable
internal fun DeferredToolsSettingCard(assistantId: Uuid) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { DeferredToolPrefs(context) }
    var enabled by remember(assistantId) { mutableStateOf(prefs.isDeferredToolsEnabled(assistantId)) }
    var estimate by remember(assistantId) { mutableStateOf(prefs.lastEstimate(assistantId)) }

    CardGroup {
        item(
            headlineContent = { Text("工具延迟发现与调用") },
            supportingContent = {
                Text(
                    "按需加载：开启后初始请求只带核心工具与 discover/call 两个元入口，低频 MCP、云端、陪伴与内置大工具收进稳定索引；发现结果只作为本轮动态工具结果返回，不改 system prompt 静态前缀。",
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
        switchItem(
            checked = enabled,
            onCheckedChange = { checked ->
                prefs.setDeferredToolsEnabled(assistantId, checked)
                enabled = checked
                estimate = prefs.lastEstimate(assistantId)
            },
            supportingContent = {
                Text(
                    if (enabled) {
                        "已对本助手开启：仅当本轮存在按需工具时折叠；约定白名单轮自动跳过折叠并保留原工具列表。关闭开关即一键回退全量。"
                    } else {
                        "已关闭（默认）：保持原全量工具列表与顺序，行为与未开启前一致、无行为损失。仅按助手生效，开启后发送下一轮才会生效。"
                    },
                )
            },
            headlineContent = { Text("对本助手启用工具延迟发现") },
        )
        formItem(
            headlineContent = { Text("最近一次定义规模估算") },
            supportingContent = {
                if (!enabled) {
                    Text("开启后发送下一轮对话，这里会记录全量定义与初始请求的字符数、近似 token 与降幅。")
                } else {
                    Text("仅统计工具定义（名称 + 描述 + schema JSON）；中文/全角约 0.6 字符≈1 token、其余约 4 字符≈1 token，仅供设置页参考，不是计费精确值。")
                }
            },
        ) {
            val current = estimate
            if (!enabled) {
                Text("当前未启用，上轮估算已清除。")
            } else if (current == null) {
                Text("尚无本助手开启后的装配记录：发送下一轮对话后自动更新；若本轮没有可收纳的低频工具，则保持原工具列表不变并记录零收益。")
            } else {
                EstimateLines(current)
            }
        }
        formItem(
            headlineContent = { Text("发现、调用与审批边界") },
            supportingContent = {
                Text(
                    "$DEFERRED_DISCOVER_TOOL_NAME 可按中文用途或工具名关键词查询（任一命中，按名称稳定排序，每页 $DEFERRED_PAGE_SIZE 条、用 offset 翻页），name 精确查询返回完整描述与参数 schema。" +
                        "$DEFERRED_CALL_TOOL_NAME 以原工具定义和原参数执行，并原样保留原工具的 needsApproval 与宿主审批：需要审批时先进入审批，不绕过审批、不丢能力；工具名不存在或参数不是对象时只返回错误、不执行也不触发审批。" +
                        "两个元入口自身稳定直挂，不参与折叠；关闭开关即回退全量工具。",
                )
            },
        )
    }
}

@Composable
private fun EstimateLines(estimate: DeferredToolEstimate) {
    Column {
        Text(
            "全量：${estimate.totalCount} 个工具定义 ${estimate.fullChars} 字符 ≈ ${estimate.fullTokens} tokens",
        )
        Text(
            "初始：${estimate.directCount} 个核心直挂 + ${estimate.metaCount} 个元入口 ${estimate.initialChars} 字符 ≈ ${estimate.initialTokens} tokens",
        )
        Text(
            "节省：${estimate.savedChars} 字符 ≈ ${estimate.savedTokens} tokens（约 ${estimate.savedPercent}%）；其中 ${estimate.deferredCount} 个工具进入按需索引",
        )
    }
}
