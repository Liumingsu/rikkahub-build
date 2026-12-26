package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

/** 助手级「思考与行动」显示策略；只影响聊天界面展示，不改变工具定义、执行顺序与审批权限。 */
@Serializable
enum class ToolFoldMode {
    /** 兼容旧行为：默认折叠为摘要条，点击可在气泡内原位展开，完整弹层仍保留。 */
    DEFAULT,
    /** 默认原位展开全部步骤，仍可手动收起。 */
    ALWAYS_EXPANDED,
    /** 自定义：[AssistantToolDisplayPolicy.foldableToolNames] 中的工具默认收进折叠区，其余工具始终原位展开。 */
    CUSTOM,
}

@Serializable
data class AssistantToolDisplayPolicy(
    val mode: ToolFoldMode = ToolFoldMode.DEFAULT,
    /** CUSTOM 模式下允许折叠的工具名（与工具定义里的运行时名称一致，例如 ask_user、search_web）。 */
    val foldableToolNames: List<String> = emptyList(),
)

/** 供助手详情页勾选展示的常用工具名（实际运行时名称），自定义输入仍可补充 MCP/其他工具。 */
val COMMON_FOLDABLE_TOOL_NAMES: List<String> = listOf(
    "search_web",
    "scrape_web",
    "recent_chats",
    "conversation_search",
    "memory_search",
    "memory_write",
    "workspace_shell",
    "workspace_read_file",
    "workspace_write_file",
    "workspace_edit_file",
    "use_skill",
    "chart_display",
    "generate_image",
    "phone_use",
    "remote_phone",
    "archive_search",
    "eval_javascript",
    "get_screen_time",
    "calendar_query",
    "book_annotate",
    "letter",
    "role_phone",
    "clipboard_tool",
)
