package me.rerere.rikkahub.data.schedule

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation

/**
 * 约定触发的工具白名单。
 *
 * 触发时把 `{allowedTools?: [...]}` 写进 Notice.metadata 的隐藏字段 `elowen_agreement`，
 * 请求装配阶段（ChatToolFactory）从本轮对话的可见 Notice 里读回来，过滤进入请求的工具列表。
 * 不写进 Notice.text，模型看到的正文保持干净；过滤只按工具名，写操作原有的会触发审批的
 * needsApproval 原样保留，不因白名单而降低审批要求。
 *
 * 语义：
 *  - 找不到 marker → 不是约定触发 → 不限制（旧行为完全不变）。
 *  - marker 没有 allowedTools 字段（或为 null）→ 该条不限制。
 *  - allowedTools 是数组 → 只允许数组里的工具名；空数组 = 一个工具都不给。
 *  - 同一轮出现多条 marker → 取所有受限白名单的交集（任何一条受限都会收紧）。
 */
object AgreementToolPolicy {
    const val META_KEY = "elowen_agreement"
    const val META_VERSION = 1

    data class Marker(
        val agreementId: String,
        val triggerKey: String,
        val allowedTools: List<String>?,
    )

    data class Policy(private val allowed: Set<String>) {
        fun permits(toolName: String): Boolean = toolName in allowed
        val allowedTools: Set<String> get() = allowed
    }

    /** 生成放进 Notice.metadata 的顶层 JsonObject。allowedTools 为 null 时省略字段。 */
    fun noticeMetadata(agreementId: String, triggerKey: String, allowedTools: List<String>?): JsonObject =
        buildJsonObject {
            put(META_KEY, buildJsonObject {
                put("v", META_VERSION)
                put("agreementId", agreementId)
                put("triggerKey", triggerKey)
                if (allowedTools != null) {
                    putJsonArray("allowedTools") { allowedTools.forEach { add(JsonPrimitive(it)) } }
                }
            })
        }

    private fun JsonObject.str(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    fun parseMarker(metadata: JsonObject?): Marker? {
        val obj = runCatching { metadata?.get(META_KEY)?.jsonObject }.getOrNull() ?: return null
        val version = runCatching { obj["v"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() }.getOrNull() ?: return null
        if (version != META_VERSION) return null
        val agreementId = obj.str("agreementId")?.takeIf { it.isNotBlank() } ?: return null
        val triggerKey = obj.str("triggerKey")?.takeIf { it.isNotBlank() } ?: return null
        val toolsEl = obj["allowedTools"]
        val allowed: List<String>? = when {
            toolsEl == null || toolsEl is JsonNull -> null
            else -> runCatching {
                toolsEl.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull?.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
            }.getOrElse { emptyList() } // 字段存在但格式坏了：按「一个都不给」处理，宁可收紧
        }
        return Marker(agreementId, triggerKey, allowed)
    }

    private fun markersIn(message: me.rerere.ai.ui.UIMessage): List<Marker> =
        message.parts.filterIsInstance<UIMessagePart.Notice>().mapNotNull { parseMarker(it.metadata) }

    /** 用户真正敲进去的内容（文本/图片/文档/音视频）；Notice、工具结果等运行时零件不算。 */
    private fun hasPlainUserInput(message: me.rerere.ai.ui.UIMessage): Boolean =
        message.parts.any { part ->
            when (part) {
                is UIMessagePart.Text -> part.text.isNotBlank()
                is UIMessagePart.Image -> true
                is UIMessagePart.Document -> true
                is UIMessagePart.Video -> true
                is UIMessagePart.Audio -> true
                else -> false
            }
        }

    /**
     * 找出「当前这一轮」携带约定 marker 的 Notice。
     *
     * 从对话末尾往前跳过助手/工具消息（覆盖：约定轮的工具续轮、需审批工具的恢复请求、
     * 对约定回复点重新生成），直到遇到最近的用户输入：
     *  - 它本身就是只含 Notice 的入队节点（约定的常态）→ 取它的 marker，并顺带合并紧挨着的
     *    其它纯 Notice 节点（多条通知同轮入队）；遇到助手消息或普通用户输入即停。
     *  - 它是普通用户输入（可能带图片等）→ 只取这条消息自己的 marker；没有的话，再看紧挨着的
     *    上一条纯 Notice 节点（先入队通知、马上又发了一句话的同轮形态）。再往前就是上一轮，不再看。
     *
     * 普通对话前面若有过约定轮，中间隔着至少一条助手回复，因此不会被误套白名单。
     */
    fun resolve(conversation: Conversation?): Policy? {
        if (conversation == null) return null
        val nodes = conversation.messageNodes
        fun current(index: Int): me.rerere.ai.ui.UIMessage? =
            runCatching { nodes[index].currentMessage }.getOrNull()

        // 跳过末尾的助手/工具消息，找到最近的用户消息。
        var i = nodes.lastIndex
        while (i >= 0 && current(i)?.role != MessageRole.USER) i--
        if (i < 0) return null
        val nearest = current(i) ?: return null

        val collected = mutableListOf<Marker>()
        collected += markersIn(nearest)
        if (!hasPlainUserInput(nearest)) {
            // 纯 Notice 节点：继续合并紧挨着的纯 Notice 节点。
            var j = i - 1
            while (j >= 0) {
                val msg = current(j) ?: break
                if (msg.role != MessageRole.USER || hasPlainUserInput(msg)) break
                collected += markersIn(msg)
                j--
            }
        } else if (collected.isEmpty()) {
            // 普通用户输入后面没有 marker：看紧挨着的上一条纯 Notice 节点（同轮先通知后说话）。
            val prev = i - 1
            val prevMsg = if (prev >= 0) current(prev) else null
            if (prevMsg != null && prevMsg.role == MessageRole.USER && !hasPlainUserInput(prevMsg)) {
                collected += markersIn(prevMsg)
            }
        }
        if (collected.isEmpty()) return null

        var intersection: MutableSet<String>? = null
        for (marker in collected) {
            val tools = marker.allowedTools ?: continue
            intersection = if (intersection == null) {
                tools.toMutableSet()
            } else {
                (intersection intersect tools.toSet()).toMutableSet()
            }
        }
        return intersection?.let { Policy(it.toSet()) }
    }

    /** 只按名字过滤；不改 Tool 的 execute / needsApproval 等任何行为。 */
    fun filterTools(policy: Policy?, tools: List<Tool>): List<Tool> =
        if (policy == null) tools else tools.filter { policy.permits(it.name) }
}
