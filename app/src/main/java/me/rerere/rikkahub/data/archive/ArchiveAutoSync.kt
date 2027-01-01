package me.rerere.rikkahub.data.archive

import android.content.Context
import android.util.Log
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.privacy.PrivacyStore
import java.util.UUID

/**
 * 往昔自动收录：把正在聊的对话里的可见消息追加进往昔，让往昔跟着新对话一起长。
 *
 * - 只收 user / assistant 的可见文本（[UIMessagePart.Text]），不收思考、工具记录、系统提示词、
 *   内部注入消息（合成消息、上下文检查点）以及只有通知的消息；
 * - 隐私室里标为私密的会话整段跳过，不读内容也不写进往昔；
 * - 条目 id 由「会话 id + 消息 id」确定性生成（UUID v3），同一条消息无论扫多少遍都只收录一次；
 * - 归档是纯本地写盘：不生成向量、不调用云端记忆或向量服务（embedding 留空，交给后续索引流程）；
 * - 写入失败只记日志，不抛给聊天主流程。
 */
object ArchiveAutoSync {
    private const val TAG = "ArchiveAutoSync"

    /**
     * 把一段对话当前选中的分支转成往昔条目；没有可收录的可见文本时返回空列表。
     *
     * 时间取消息的创建时间（毫秒）；助手条目的「原话 / 原话时间」记它前面最近一条用户消息的文本与时间。
     */
    fun buildEntries(conversation: Conversation): List<ArchiveEntry> {
        val sessionId = conversation.id.toString()
        val zone = TimeZone.currentSystemDefault()
        val result = ArrayList<ArchiveEntry>()
        var lastUserText = ""
        var lastUserAt = 0L
        for (message in conversation.currentMessages) {
            if (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT) continue
            if (message.isContextCheckpoint || message.isSynthetic) continue
            val text = message.parts
                .filterIsInstance<UIMessagePart.Text>()
                .joinToString("\n") { it.text }
                .trim()
            if (text.isEmpty()) continue
            val at = runCatching {
                message.createdAt.toInstant(zone).toEpochMilliseconds()
            }.getOrDefault(System.currentTimeMillis())
            val id = UUID.nameUUIDFromBytes(
                "rikka-archive-live:$sessionId:${message.id}".toByteArray(Charsets.UTF_8)
            ).toString()
            val (valence, arousal) = EmotionTagger.tag(text)
            val tone = EmotionTagger.tone(text, valence, arousal)
            if (message.role == MessageRole.USER) {
                result += ArchiveEntry(
                    id = id,
                    sessionId = sessionId,
                    at = at,
                    kind = "user",
                    text = text,
                    evidenceQuote = text,
                    evidenceSessionId = sessionId,
                    evidenceAt = at,
                    valence = valence,
                    arousal = arousal,
                    userQuote = text,
                    originalAt = at,
                    tone = tone,
                )
                lastUserText = text
                lastUserAt = at
            } else {
                result += ArchiveEntry(
                    id = id,
                    sessionId = sessionId,
                    at = at,
                    kind = "assistant",
                    text = text,
                    evidenceQuote = text,
                    evidenceSessionId = sessionId,
                    evidenceAt = at,
                    valence = valence,
                    arousal = arousal,
                    userQuote = lastUserText,
                    originalAt = if (lastUserAt > 0L) lastUserAt else at,
                    tone = tone,
                )
            }
        }
        return result
    }

    /**
     * 把 [conversation] 当前选中的可见消息收进往昔（幂等）。
     *
     * 应当在生成正常结束并落库后调用；重试、重进页面、重复调用都不会重复追加，
     * 编辑/重新生成产生的新消息（新消息 id）会各记一条，旧条目保持不动。
     *
     * @return 本次实际新增的条数；私密会话、无内容或失败时返回 0
     */
    fun sync(context: Context, conversation: Conversation): Int {
        val appContext = context.applicationContext
        return try {
            val privacy = PrivacyStore.load(appContext)
            if (PrivacyStore.isPrivateChat(privacy, conversation.id.toString())) return 0
            val entries = buildEntries(conversation)
            if (entries.isEmpty()) return 0
            ArchiveStore.appendAutoEntries(appContext, conversation.assistantId, entries, conversation.title)
        } catch (e: Exception) {
            Log.w(TAG, "往昔自动收录失败，不影响本轮对话", e)
            0
        }
    }
}
