package me.rerere.rikkahub.data.ai.tools.deferred

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/**
 * #068 工具装配层的唯一接线点（由 ChatToolFactory 调用）。
 *
 * 行为契约：
 * - 未开启（默认）：原样返回入参列表，顺序/引用/定义不变。
 * - 开启但毫无按需工具：原样返回（不注入空索引元工具，零行为损失）。
 * - 开启且存在按需工具：`核心直挂工具（原顺序） + elowen_tool_discover + elowen_tool_call`。
 *   元入口的 schema/描述常量与目录顺序稳定，确保 system prompt 静态前缀不变；发现结果只在执行
 *   discover 时作为本轮工具结果消息返回，不回写 system prompt 或工具列表。
 * - 约定白名单轮（agreementActive=true）：保持协议原样，跳过折叠，避免代理名破坏白名单/协议语义。
 * - 既有工具占用保留元入口名：跳过折叠并告警，避免覆盖真实工具导致能力丢失。
 */
internal fun applyDeferredToolsIfEnabled(
    context: Context,
    assistantId: Uuid,
    tools: List<Tool>,
    agreementActive: Boolean,
): List<Tool> {
    val prefs = DeferredToolPrefs(context)
    if (!prefs.isDeferredToolsEnabled(assistantId)) return tools

    if (agreementActive) {
        Log.i(DEFERRED_ESTIMATE_TAG, "enabled but agreement allowlist turn: keep original tools (${tools.size})")
        return tools
    }

    val partition = partitionDeferredTools(tools)
    if (partition.deferredTools.isEmpty()) {
        prefs.saveLastEstimate(
            assistantId,
            estimateDeferredTools(
                fullTools = tools,
                directTools = partition.directTools,
                deferredTools = partition.deferredTools,
                metaTools = emptyList(),
            ),
        )
        Log.i(DEFERRED_ESTIMATE_TAG, "enabled: no deferred tools, keep original list (${tools.size})")
        return tools
    }

    val reservedCollision = partition.directTools.any {
        it.name == DEFERRED_DISCOVER_TOOL_NAME || it.name == DEFERRED_CALL_TOOL_NAME
    }
    if (reservedCollision) {
        Log.w(DEFERRED_ESTIMATE_TAG, "enabled but existing tool uses reserved meta name; skip folding")
        return tools
    }

    val metaTools = buildDeferredMetaTools(partition.directTools, partition.deferredTools)
        .map(::withDeferredCallMetrics)
    val estimate = estimateDeferredTools(
        fullTools = tools,
        directTools = partition.directTools,
        deferredTools = partition.deferredTools,
        metaTools = metaTools,
    )
    prefs.saveLastEstimate(assistantId, estimate)
    Log.i(
        DEFERRED_ESTIMATE_TAG,
        "enabled: total=${estimate.totalCount} direct=${estimate.directCount} deferred=${estimate.deferredCount} " +
            "fullChars=${estimate.fullChars} initialChars=${estimate.initialChars} " +
            "savedChars=${estimate.savedChars} savedTokens~${estimate.savedTokens} (${estimate.savedPercent}%)",
    )
    return partition.directTools + metaTools
}

/**
 * 只记录发现/调用的结构化结果，不改变返回内容、参数或审批。
 * 与每轮规模估算使用同一 tag（DeferredTools），便于从日志统计 discover 成功/失败与 call 命中/拒绝比例。
 */
private fun withDeferredCallMetrics(tool: Tool): Tool {
    val originalExecute = tool.execute
    val isDiscover = tool.name == DEFERRED_DISCOVER_TOOL_NAME
    return tool.copy(execute = { input ->
        val target = if (isDiscover) {
            null
        } else {
            runCatching {
                (input as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
        }
        try {
            val output = originalExecute(input)
            val json = parseResultJson(output)
            if (isDiscover) {
                Log.i(
                    DEFERRED_ESTIMATE_TAG,
                    "discover ok=${json?.readBoolResult("ok")} code=${json?.readStringResult("code")} " +
                        "mode=${json?.readStringResult("mode")} total=${json?.readIntResult("total")} " +
                        "offset=${json?.readIntResult("offset")} has_more=${json?.readBoolResult("has_more")}",
                )
            } else {
                val ok = json?.readBoolResult("ok")
                val code = json?.readStringResult("code")
                Log.i(
                    DEFERRED_ESTIMATE_TAG,
                    "call ok=$ok code=$code target=${target ?: "<missing>"} " +
                        "status=${if (ok == true) "executed" else "rejected"}",
                )
            }
            output
        } catch (t: Throwable) {
            Log.w(
                DEFERRED_ESTIMATE_TAG,
                if (isDiscover) "discover threw: ${t.message}"
                else "call target=${target ?: "<missing>"} threw: ${t.message}",
            )
            throw t
        }
    })
}

private fun parseResultJson(output: List<UIMessagePart>): JsonObject? = try {
    val text = output.filterIsInstance<UIMessagePart.Text>().firstOrNull()?.text ?: return null
    Json.parseToJsonElement(text).jsonObject
} catch (_: Exception) {
    null
}

private fun JsonObject.readBoolResult(key: String): Boolean? =
    runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()

private fun JsonObject.readIntResult(key: String): Int? =
    runCatching { this[key]?.jsonPrimitive?.intOrNull }.getOrNull()

private fun JsonObject.readStringResult(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()
