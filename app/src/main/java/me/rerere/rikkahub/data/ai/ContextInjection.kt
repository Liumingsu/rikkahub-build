package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessage

/**
 * 当轮动态上下文的层类型。
 *
 * 这里不是提示词“模板”的全部：固定层是系统提示词，长期偏好写在助手配置里，
 * 只有随每一轮变化、必须放在历史末尾的片段，才在下面声明成动态层。
 */
enum class ContextLayerKind(val label: String) {
    AMBIENT_TIME("时间提示"),
    AMBIENT_STATE("此刻状态"),
    AMBIENT_PLAYING("此刻在听"),

    /** 助手自己过去写下的压缩记忆（目前是先生独有的一路总摘要）。 */
    SELF_MEMORY("我的压缩记忆"),

    /** 重逢档案整理出的总记忆：写到每次聊天里，原始往事用 reunion_search 按需查。 */
    REUNION_MEMORY("重逢总记忆"),

    /** 云端长期记忆的摘要节选，可按需用工具查原文。 */
    CLOUD_MEMORY("云端长期记忆"),
    MEMORY_GUIDE("记忆使用说明"),

    /** 完整历史里已经执行过的工具回执节选；被压缩掉或不在最近窗口后，仍让模型看得到自己做过什么。 */
    TOOL_RECEIPTS("之前的工具回执"),

    /** 本机长期记忆（旧的本机历史资料）。 */
    LOCAL_MEMORY("本机历史资料"),

    /** 非 whiff 模式下独立的统一召回块；开启 whiff 时并入 WHIFF。 */
    UNIFIED_RECALL("旧日记录（自动检索）"),

    /** 平台在开口前自动带回的旧事碎片，不是模型主动调用工具。 */
    WHIFF("自动回想的旧事（whiff）"),

    VOICE("语音模式提示"),
}

data class ContextLayer(
    val kind: ContextLayerKind,
    val content: String,
) {
    val label: String get() = kind.label
    fun toSection(): ChatContextSection = ChatContextSection(label, content)
}

/**
 * 上下文注入的纯逻辑：只负责按声明顺序组装每轮动态层和渲染“不是新消息”的合成消息。
 *
 * 固定层（system）不经过这里：助手提示词/对话指令、隐私提示、长期偏好、工具说明
 * 在 [ChatRequestFactory] 里拼成真正的 system 消息，便于被服务商缓存。
 */
object ContextInjection {
    const val USER_PREFERENCES_HINT =
        "以下是诉诉长期有效、跨会话适用的偏好（userPreferences），不是本轮新说的话；" +
            "与本轮明确要求不冲突时请一直照着做，冲突时以本轮要求为准。"

    const val HEADER =
        "【本轮附加上下文 · 不是诉诉的新消息】以下各段由系统按来源分层附上，请仍然回应上一条真实用户消息，不要直接回复本段。" +
            "标着「此刻」的是当前环境信息；我的压缩记忆、长期记忆、历史资料和自动回想都是过去的信息，不等于现在发生的事。" +
            "自动回想只是此刻浮上来的旧事碎片，可能记错时间、人物或上下文；需要核对时用 memory_search / archive_search / catch_whiff 查原始来源，不要编造。"

    fun ambientKind(text: String): ContextLayerKind? = when {
        text.contains("<time_reminder>") -> ContextLayerKind.AMBIENT_TIME
        text.contains("<now_state>") -> ContextLayerKind.AMBIENT_STATE
        text.contains("<now_playing>") -> ContextLayerKind.AMBIENT_PLAYING
        else -> null
    }

    /** 把按现有顺序排好的动态层转成快照/查看器使用的区块。 */
    fun toSections(layers: List<ContextLayer>): List<ChatContextSection> =
        layers.map { it.toSection() }

    /** 渲染成合成用户消息；没有动态层时返回 null。 */
    fun buildMessage(layers: List<ContextLayer>): UIMessage? {
        if (layers.isEmpty()) return null
        val content = buildString {
            append(HEADER)
            layers.forEach { layer ->
                append("\n\n【")
                append(layer.label)
                append("】\n")
                append(layer.content)
            }
        }
        return UIMessage.user(content).copy(isSynthetic = true)
    }
}
