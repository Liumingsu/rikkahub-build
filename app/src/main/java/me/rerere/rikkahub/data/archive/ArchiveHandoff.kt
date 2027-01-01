package me.rerere.rikkahub.data.archive

import android.content.Context
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.privacy.PrivacyStore
import kotlin.uuid.Uuid

/**
 * 往昔新窗交接：新开一个对话时，把往昔里最近一段对话的最后几轮，
 * 原样作为「之前聊过的消息」放进这一次请求里，让新窗能顺着上次的语气和内容往下接。
 *
 * 只读往昔，不改存档、不把这几轮写进当前对话；新窗第一轮才注入，
 * 之后这一窗自己就有上下文了，不再重复带。
 */
object ArchiveHandoff {
    /** 交接的轮数（一问一答算一轮）；实际按消息条数取 [ROUNDS] * 2 条。 */
    const val ROUNDS = 10

    /** 单条消息最多带多少字，超出的截断。 */
    private const val MAX_CHARS_PER_MESSAGE = 2_000

    /** 整段交接最多带多少字，超出时从最早的消息开始舍去。 */
    private const val MAX_CHARS_TOTAL = 16_000

    /**
     * 这一窗自己的对话还新鲜（消息不超过 [ROUNDS] 轮）时才带着往昔交接的几轮；
     * 聊过十来轮之后，这一窗已经有自己的上下文，就不再带了。
     */
    fun shouldAttach(ownMessages: Int): Boolean = ownMessages in 1..(ROUNDS * 2)

    /**
     * 取往昔里时间上最新的那一段对话（在往昔里排在最后的那一段）的最后几轮，
     * 转成请求用的消息列表；往昔为空、最新一段没有可用内容时返回空列表。
     *
     * 跳过：已归档的条目、隐私室里标为私密的会话、thinking/tool 这类非对话条目。
     *
     * @param excludeSessionId 这一窗自己的会话 id。自动收录会把正在聊的对话也写进往昔，
     *   新窗不能把本窗自己的话当成「往昔」再交接回来；传了就只在别的会话里挑最新一段。
     */
    fun buildMessages(
        assistantId: Uuid,
        context: Context,
        maxRounds: Int = ROUNDS,
        excludeSessionId: String? = null,
    ): List<UIMessage> {
        if (maxRounds <= 0) return emptyList()
        val state = runCatching { ArchiveStore.load(context, assistantId) }.getOrNull() ?: return emptyList()
        val privacy = runCatching { PrivacyStore.load(context) }.getOrNull()
        val candidates = state.entries.filter { entry ->
            (entry.kind == "user" || entry.kind == "assistant") &&
                !entry.archived &&
                entry.text.isNotBlank() &&
                (privacy == null || !PrivacyStore.isPrivateChat(privacy, entry.sessionId)) &&
                (excludeSessionId == null || entry.sessionId != excludeSessionId)
        }
        if (candidates.isEmpty()) return emptyList()

        // 取时间上最新的一段会话；会话元数据缺时间时退回最后一条所在的会话
        val availableSessions = candidates.mapTo(HashSet()) { it.sessionId }
        val latestSessionId = state.sessions.asSequence()
            .filter { it.id in availableSessions }
            .maxByOrNull { it.endedAt }
            ?.id
            ?: candidates.last().sessionId
        val sessionEntries = candidates.filter { it.sessionId == latestSessionId }

        val recent = sessionEntries.takeLast(maxRounds * 2).mapNotNull { entry ->
            val text = entry.text.trim()
            if (text.isEmpty()) {
                null
            } else {
                val clipped = if (text.length > MAX_CHARS_PER_MESSAGE) {
                    text.take(MAX_CHARS_PER_MESSAGE).trimEnd() + "…"
                } else {
                    text
                }
                entry to clipped
            }
        }
        if (recent.isEmpty()) return emptyList()

        // 开头若是单独一条助手消息，剪掉，免得模型把一句没头没尾的旧回复当成本窗刚说的话
        val firstUser = recent.indexOfFirst { it.first.kind == "user" }
        if (firstUser < 0) return emptyList()
        val ordered = recent.drop(firstUser)

        // 总字数超了就从最早的开始丢，保留离现在最近的
        val kept = ArrayDeque<Pair<ArchiveEntry, String>>()
        var total = 0
        for (item in ordered.asReversed()) {
            if (kept.isNotEmpty() && total + item.second.length > MAX_CHARS_TOTAL) break
            kept.addFirst(item)
            total += item.second.length
        }

        return kept.map { (entry, text) ->
            if (entry.kind == "user") {
                UIMessage.user(text).copy(isSynthetic = true)
            } else {
                UIMessage.assistant(text).copy(isSynthetic = true)
            }
        }
    }
}
