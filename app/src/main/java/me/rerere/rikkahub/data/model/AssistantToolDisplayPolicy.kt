package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable

/** 助手级「思考与行动」显示策略；只影响聊天界面展示，不改变工具定义、执行顺序与审批权限。 */
@Serializable
enum class ToolFoldMode {
    /** 默认：思考过程为单行摘要，点击在屏幕中央弹窗查看；气泡内只内联安全关键步骤。 */
    DEFAULT,
    /** 行动/工具步骤在气泡内展开；思考过程仍为单行摘要，点击开居中弹窗。 */
    ALWAYS_EXPANDED,
    /** 自定义：[AssistantToolDisplayPolicy.foldableToolNames] 中的工具不内联，其余工具原位展开；思考过程始终走居中弹窗。 */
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
