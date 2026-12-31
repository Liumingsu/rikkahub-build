package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** 本轮实际发给模型的请求快照，只用于查看，不参与请求组装。 */
data class ChatRequestSnapshot(
    val at: Long,
    val conversationId: String,
    val modelName: String,
    val sections: List<ChatContextSection>,
    val dynamicSections: List<ChatContextSection> = emptyList(),
    val injections: List<ChatContextInjection>,
    val evaluatedInjections: Int,
    val tools: List<ChatContextTool>,
    val messages: List<ChatContextMessage>,
    val totalChars: Int,
    val estimatedTokens: Int,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val cachedTokens: Int? = null,
    val fingerprint: String = "",
    val prefixFingerprint: String = "",
)

data class ChatContextSection(
    val label: String,
    val content: String,
) {
    val chars: Int get() = content.length
}

data class ChatContextInjection(
    val name: String,
    val source: String,
    val matchedKeyword: String?,
    val reason: String,
    val position: String,
    val role: String,
    val content: String,
) {
    val chars: Int get() = content.length
}

data class ChatContextTool(
    val name: String,
    val description: String,
    val parameters: String,
) {
    val chars: Int get() = description.length + parameters.length
}

data class ChatContextMessage(
    val role: String,
    val label: String,
    val text: String,
    val isSynthetic: Boolean,
    val hasImage: Boolean,
    val hasTool: Boolean,
) {
    val chars: Int get() = text.length
}

@Suppress("DEPRECATION")
internal fun UIMessage.toChatContextMessage(): ChatContextMessage {
    val label = when (role) {
        MessageRole.SYSTEM -> "系统提示词"
        MessageRole.USER -> "用户"
        MessageRole.ASSISTANT -> "助手"
        MessageRole.TOOL -> "工具结果"
    }
    return ChatContextMessage(
        role = role.name,
        label = label,
        text = parts.joinToString("\n") { partToContextText(it) },
        isSynthetic = isSynthetic,
        hasImage = parts.any { it is UIMessagePart.Image },
        hasTool = parts.any { it is UIMessagePart.Tool || it is UIMessagePart.ToolCall },
    )
}

@Suppress("DEPRECATION")
private fun partToContextText(part: UIMessagePart): String = when (part) {
    is UIMessagePart.Text -> part.text
    is UIMessagePart.Reasoning -> "[思考]\n${part.reasoning}"
    is UIMessagePart.Image -> "[图片]"
    is UIMessagePart.Video -> "[视频]"
    is UIMessagePart.Audio -> "[音频]"
    is UIMessagePart.Document -> "[附件] ${part.fileName}"
    is UIMessagePart.Tool -> buildString {
        append("[工具调用] ${part.toolName}")
        if (part.input.isNotBlank()) append("\n${part.input}")
        if (part.output.isNotEmpty()) {
            append("\n[工具结果]")
            part.output.forEach { output ->
                append("\n")
                append(partToContextText(output))
            }
        }
    }
    is UIMessagePart.ToolCall -> "[工具调用] ${part.toolName}\n${part.arguments}"
    is UIMessagePart.ToolResult -> "[工具结果] ${part.toolName}\n${part.content}"
    is UIMessagePart.ServerTool -> buildString {
        append("[服务端工具] ${part.toolName}")
        part.input?.let { append("\n${it}") }
        part.output?.let { append("\n${it}") }
    }
    is UIMessagePart.Notice -> "[通知] ${part.title}\n${part.text}"
    else -> "[其他内容]"
}
