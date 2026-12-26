package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.UIMessageQuote
import me.rerere.ai.ui.UIMessageQuoteEntry
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import kotlin.uuid.Uuid

/** 单条引用的正文快照上限；超出时截断并标记，保住长文可读性又不让引用无限膨胀。 */
private const val QUOTE_SNAPSHOT_LIMIT = 6000

/** 一次多选引用最多携带的条目数，按会话顺序截取。 */
const val QUOTE_MAX_ENTRIES = 20

/** 引用卡跳转结果：只有确实命中「原会话 → 原节点 → 原消息」才跳转，否则留在原地显示快照与降级提示。 */
sealed interface QuoteJumpTarget {
    data class Available(val node: MessageNode) : QuoteJumpTarget
    data class Unavailable(val reason: String) : QuoteJumpTarget
}

/** ChatVM 解析后的跳转结果；跨会话跳转由 ChatPage 负责导航。 */
sealed interface QuoteJumpResult {
    data class Jump(val conversationId: Uuid, val nodeId: Uuid) : QuoteJumpResult
    data class Unavailable(val reason: String) : QuoteJumpResult
}

/** 从消息里提取可读正文；纯图片/文档消息给占位，避免空引用。 */
fun UIMessage.quoteReadableText(): String {
    val text = parts.filterIsInstance<UIMessagePart.Text>()
        .map { it.text.trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n\n")
    if (text.isNotBlank()) return text
    val placeholders = parts.mapNotNull { part ->
        when (part) {
            is UIMessagePart.Image -> "[图片]"
            is UIMessagePart.Video -> "[视频]"
            is UIMessagePart.Audio -> "[音频]"
            is UIMessagePart.Document -> "[文档]"
            else -> null
        }
    }.distinct()
    return placeholders.joinToString(" ").ifBlank { "（非文本消息）" }
}

fun UIMessage.quoteSenderName(isUser: Boolean, userName: String, assistantName: String): String =
    if (isUser) userName.ifBlank { "用户" } else assistantName.ifBlank { "助手" }

/**
 * 从已选节点生成引用快照。调用方负责确认 nodes 非空并按会话顺序传入。
 * 快照只依赖会话/节点/消息自身，不依赖后续重新生成或分支切换。
 */
fun buildQuoteFromNodes(
    conversation: Conversation,
    nodes: List<MessageNode>,
    userName: String,
    assistantName: String,
    quoteByNode: ((MessageNode) -> UIMessage?)? = null,
): UIMessageQuote? {
    if (nodes.isEmpty()) return null
    val entries = nodes.take(QUOTE_MAX_ENTRIES).map { node ->
        val message = quoteByNode?.invoke(node) ?: node.currentMessage
        val raw = message.quoteReadableText()
        val snapshot = if (raw.length > QUOTE_SNAPSHOT_LIMIT) raw.take(QUOTE_SNAPSHOT_LIMIT) else raw
        UIMessageQuoteEntry(
            conversationId = conversation.id.toString(),
            conversationTitle = conversation.title.ifBlank { "未命名会话" },
            nodeId = node.id.toString(),
            messageId = message.id.toString(),
            role = message.role.name,
            senderName = message.quoteSenderName(
                isUser = message.role.name == "USER",
                userName = userName,
                assistantName = assistantName,
            ),
            snapshot = snapshot,
            truncated = raw.length > QUOTE_SNAPSHOT_LIMIT,
        )
    }
    return entries.takeIf { it.isNotEmpty() }?.let(::UIMessageQuote)
}

internal fun String.toKotlinUuidOrNull(): Uuid? =
    runCatching { Uuid.parse(this) }.getOrNull()

/**
 * 校验引用是否还能精确落到原节点原消息；切分支（消息不在该节点 alternatives 中）也算降级。
 */
fun resolveQuoteTarget(
    entry: UIMessageQuoteEntry,
    findConversation: (Uuid) -> Conversation?,
): QuoteJumpTarget {
    val conversationId = entry.conversationId.toKotlinUuidOrNull()
        ?: return QuoteJumpTarget.Unavailable("引用来源会话无效，仅显示快照")
    val conversation = findConversation(conversationId)
        ?: return QuoteJumpTarget.Unavailable("原会话已删除或归档，仅显示引用快照")
    val nodeId = entry.nodeId.toKotlinUuidOrNull()
        ?: return QuoteJumpTarget.Unavailable("引用节点无效，仅显示快照")
    val node = conversation.messageNodes.firstOrNull { it.id == nodeId }
        ?: return QuoteJumpTarget.Unavailable("原节点已删除，仅显示引用快照")
    val currentMessage = node.messages.getOrNull(node.selectIndex)
    if (entry.messageId.isNotBlank() && currentMessage?.id?.toString() != entry.messageId) {
        val stillInAlternatives = node.messages.any { it.id.toString() == entry.messageId }
        return QuoteJumpTarget.Unavailable(
            if (stillInAlternatives) "原消息已切换回答分支，仅显示引用快照"
            else "原消息已编辑或删除，仅显示引用快照"
        )
    }
    return QuoteJumpTarget.Available(node)
}
