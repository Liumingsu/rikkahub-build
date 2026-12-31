package me.rerere.rikkahub.data.ai.transformers

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.time.toJavaInstant

/**
 * Continuity 式消息时间戳：每条真实的诉诉消息开头由系统自动带上本地时间。
 * 先生/assistant 的回复和第一人称压缩记忆本身不带固定时间戳——重要日期由记忆用自然文字写出。
 * 只改请求副本，不改正本；真实时间来自消息自身的 createdAt。
 * 平台注入的 synthetic 用户层、通知等不是对话消息，不盖时间戳。
 */
object MessageTimestampTransformer : InputMessageTransformer {
    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> = messages.map { stampUserMessage(it) }

    /**
     * 给一条真实 user 消息加发送时间前缀。assistant 回复与压缩记忆不加；
     * 系统内部消息（续接提示、通知、往昔交接等 synthetic 消息）默认不是当前这段对话的发言，不盖时间戳；
     * 旧往昔交接由调用方显式传 [includeSynthetic] = true 后给其中的 user 消息补上原时间。
     */
    fun stampUserMessage(message: UIMessage, includeSynthetic: Boolean = false): UIMessage {
        if (message.role != MessageRole.USER ||
            (!includeSynthetic && message.isSynthetic) ||
            message.isNoticeOnly
        ) {
            return message
        }
        val zone = ZoneId.systemDefault()
        val zoned = message.createdAt.toInstant(TimeZone.currentSystemDefault()).toJavaInstant().atZone(zone)
        val weekday = zoned.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.SIMPLIFIED_CHINESE)
        val stamp = "$weekday ${zoned.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US))} " +
            zoned.format(DateTimeFormatter.ofPattern("z", Locale.US))
        val prefix = "[$stamp]\n"
        return message.copy(
            parts = listOf(UIMessagePart.Text(prefix)) + message.parts,
        )
    }
}
