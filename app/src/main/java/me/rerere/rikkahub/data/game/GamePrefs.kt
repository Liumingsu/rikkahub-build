package me.rerere.rikkahub.data.game

import android.content.Context

/**
 * 几个小功能共用的偏好读写。
 *
 * 原来想复用 ui.hooks 里那两个，但它们在别的包下总是解析不到，
 * 干脆自己写一份，免得再踩。
 */
object GamePrefs {
    private const val FILE = "rikkahub.preferences"

    fun get(context: Context, key: String, fallback: String? = null): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(key, fallback)

    fun put(context: Context, key: String, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(key, value).apply()
    }

    /** 上次聊天的会话 id，用来把消息塞回对话。 */
    fun lastConversationId(context: Context): String? = get(context, "lastConversationId")
}
