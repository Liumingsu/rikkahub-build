package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.active.PresenceEngine

/**
 * 此刻状态块注入器。
 *
 * 把「现在的时间段、她多久没说话、用户手填的状态、主动消息规则状态」这些本地判定结果
 * 作为一条合成用户消息，插在最后一条真实用户消息之前（和 TimeReminderTransformer 同一手法）：
 * 不写进系统提示词，时间变化不会打掉整段提示词缓存。
 *
 * 每次组请求都会重新生成这条合成消息、不落库；状态块里的时间按 10 分钟取整，
 * 同一轮里的多步工具调用内容保持不变，缓存前缀才不会被打散。
 * 开启聊天里已经有 <now_state> 合成块时直接跳过，避免同一批消息被注入两次。
 */
object PresenceTransformer : InputMessageTransformer {
    private const val TAG = "<now_state>"

    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        if (messages.isEmpty()) return messages
        if (messages.any { it.isSynthetic && it.toText().contains(TAG) }) return messages
        val block = PresenceEngine.render(ctx.context, ctx.assistant.id) ?: return messages
        val lastUserIndex = messages.indexOfLast { it.role == MessageRole.USER && !it.isSynthetic }
        if (lastUserIndex < 0) return messages
        val injected = UIMessage.user(block).copy(isSynthetic = true)
        return messages.toMutableList().apply { add(lastUserIndex, injected) }
    }
}
