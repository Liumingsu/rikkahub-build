package me.rerere.ai.ui

import kotlinx.serialization.Serializable

/**
 * 用户引用的一条消息快照（来自「引用」/多选「引用」）。
 *
 * 快照随 UIMessage 持久化，来源会话或原消息之后被删除、归档、切换回答分支时，
 * 仍能保底展示当时引用的正文，不会跳去错误内容。所有字段都带默认值，
 * 旧消息 JSON 里没有 quote 字段时按 null 读取，无需数据库迁移。
 */
@Serializable
data class UIMessageQuoteEntry(
    val conversationId: String = "",
    val conversationTitle: String = "",
    val nodeId: String = "",
    val messageId: String = "",
    val role: String = "",
    val senderName: String = "",
    val snapshot: String = "",
    val truncated: Boolean = false,
)

/** 一条用户消息可携带多条引用（多选引用按会话顺序合并）。 */
@Serializable
data class UIMessageQuote(
    val entries: List<UIMessageQuoteEntry> = emptyList(),
)
