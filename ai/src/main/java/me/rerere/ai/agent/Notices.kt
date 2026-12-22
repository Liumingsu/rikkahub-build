package me.rerere.ai.agent

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 把消息里的 [UIMessagePart.Notice] 在所在位置拆成 user 消息，组装请求时在最后调用。
 *
 * 助手消息里的 Notice 是这一轮中途取走的，只会出现在开头或一批工具执行完之后，拆开后和模型看到的轮次一致：
 * `[Tool, Notice, Text]` 变成 助手(tool_use) → user(tool_result) → user(notice) → 助手(text)。
 * 开始新的一轮时取走的 Notice 单独存成 user 消息（见 [UIMessage.isNoticeOnly]）。
 *
 * 由调用方在组装请求时调用，不放进 agent 循环：压缩这类不经过 [runAgent] 的请求也要用，否则请求前缀不一致。
 */
fun List<UIMessage>.expandNotices(): List<UIMessage> {
    // 附图（哨兵查岗截屏）只给「最后一条用户侧消息」里的 Notice：
    // 该轮生成期间（含工具循环的每一步）图片都在请求里；她之后发了新的用户消息、
    // 或者下一轮从普通用户消息开始，旧查岗的截图就不再重复发给模型，也不进系统提示/记忆/导出。
    // 「用户侧」既包括存成 user 节点的 Notice（空闲时单独开一轮），也包括生成中途被取走、
    // 追加进助手消息尾部的 Notice（AgentLoop.appendPendingParts），后者同样要带上这一轮的截图。
    // 注：历史里若连续出现两条 user 消息，只有最后一条里的 Notice 会带图。
    val lastUserIndex = indexOfLast { message ->
        message.role == MessageRole.USER || message.parts.any { it is UIMessagePart.Notice }
    }
    return flatMapIndexed { index, message ->
        if (message.parts.none { it is UIMessagePart.Notice }) {
            return@flatMapIndexed listOf(message)
        }
        buildList {
            val buffer = mutableListOf<UIMessagePart>()
            fun flush() {
                if (buffer.isNotEmpty()) add(message.copy(parts = buffer.toList()))
                buffer.clear()
            }
            message.parts.forEach { part ->
                if (part is UIMessagePart.Notice) {
                    flush()
                    // 带图的 Notice（哨兵查岗截屏）拆成「图 + 文字」的同一条 user 消息；
                    // 图片只进本轮请求，不进界面消息列表（界面仍显示 Notice 条）。
                    val imageParts = if (index == lastUserIndex) {
                        part.images.map { UIMessagePart.Image(url = it) }
                    } else {
                        emptyList()
                    }
                    add(
                        UIMessage.user(part.text).copy(
                            parts = imageParts + UIMessagePart.Text(part.text),
                            createdAt = message.createdAt,
                            isSynthetic = true,
                        )
                    )
                } else {
                    buffer.add(part)
                }
            }
            flush()
        }
    }
}
