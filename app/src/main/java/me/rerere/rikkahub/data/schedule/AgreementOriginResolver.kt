package me.rerere.rikkahub.data.schedule

import android.content.Context
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid

/**
 * 解析「当前会话 ↔ 当前助手」作为约定的 origin。
 *
 * 约定必须继承原会话与原助手：创建时把 conversationId 和 conversation.assistantId 一起记进条目，
 * 之后即使她切换到别的会话/助手，触发时也回到这个会话，由会话自己的配置决定助手。
 * 找不到当前会话时返回 null —— 页面应提示先打开一个会话；工具应报错让助手先确认。
 */
object AgreementOriginResolver {
    private const val PREFS_NAME = "rikkahub.preferences"
    const val KEY_LAST_CONVERSATION_ID = "lastConversationId"

    fun lastConversationRawId(context: Context): String? =
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_CONVERSATION_ID, null)
        }.getOrNull()?.takeIf { it.isNotBlank() }

    suspend fun resolve(
        context: Context,
        conversationId: Uuid? = null,
        assistantId: Uuid? = null,
    ): AgreementOrigin? {
        val repo: ConversationRepository = GlobalContext.get().get()
        val targetId = conversationId
            ?: lastConversationRawId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: return null
        val conversation = runCatching { repo.getConversationById(targetId) }.getOrNull()
            ?: runCatching { assistantId?.let { repo.getRecentConversations(it, limit = 1).firstOrNull() } }.getOrNull()
            ?: return null
        val owner = assistantId ?: conversation.assistantId
        // 绝不允许把别的助手的会话绑到当前助手的约定上。
        if (conversation.assistantId != owner) return null
        return AgreementOrigin(
            conversationId = conversation.id.toString(),
            assistantId = owner.toString(),
        )
    }
}
