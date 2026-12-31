package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.music.ListenTogetherRenderer

/**
 * 此刻在听注入器。
 *
 * 把当前播放的歌曲、进度和状态作为一条合成用户消息，插在最后一条真实用户消息之前，
 * 不写进系统提示词，播放状态变化不会打掉整段提示词缓存；每次组请求现算、不落库。
 * 已经带有 <now_playing> 合成块时跳过；没在放歌/总开关关闭时不注入。
 */
object NowPlayingTransformer : InputMessageTransformer {
    private const val TAG = "<now_playing>"

    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        if (messages.isEmpty()) return messages
        if (messages.any { it.isSynthetic && it.toText().contains(TAG) }) return messages
        val block = runCatching { ListenTogetherRenderer.render(ctx.context) }.getOrNull() ?: return messages
        val lastUserIndex = messages.indexOfLast { it.role == MessageRole.USER && !it.isSynthetic }
        if (lastUserIndex < 0) return messages
        val injected = UIMessage.user(block).copy(isSynthetic = true)
        return messages.toMutableList().apply { add(lastUserIndex, injected) }
    }
}
