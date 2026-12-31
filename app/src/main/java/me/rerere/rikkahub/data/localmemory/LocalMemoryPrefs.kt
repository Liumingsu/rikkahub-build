package me.rerere.rikkahub.data.localmemory

import android.content.Context
import android.content.SharedPreferences

/**
 * 本机记忆的用户开关（独立 SharedPreferences 文件 `local_memory_prefs`，与云端记忆设置无关）。
 *
 * 默认值（文档要求「默认关闭」）：
 * - [recallEnabled] = false：自动召回/注入默认关闭；关闭后不参与聊天上下文。
 * - [writeEnabledAssistants] = 空：模型写工具（store/update/delete/restore）默认对所有助手关闭，
 *   必须由用户在管理页为「当前助手」逐个打开；写入永远不可跨助手（工具不接受其他助手 id）。
 * - [semanticEnabled] = true：语义召回默认开启（模型/离线不可用时自动回退关键词，不阻塞聊天）。
 *
 * 读工具（read/history/search/list）不需要写入开关；但工具只由用户在助手「工具」里主动启用
 * 后才会暴露给模型，且始终只作用于当前助手。
 */
object LocalMemoryPrefs {
    private const val FILE = "local_memory_prefs"
    private const val KEY_RECALL_ENABLED = "recall_enabled"
    private const val KEY_SEMANTIC_ENABLED = "semantic_enabled"
    private const val KEY_WRITE_ENABLED_ASSISTANTS = "write_enabled_assistants"

    data class State(
        val recallEnabled: Boolean = false,
        val semanticEnabled: Boolean = true,
        val writeEnabledAssistants: Set<String> = emptySet(),
    ) {
        fun canWrite(assistantId: String?): Boolean {
            val id = assistantId?.trim().orEmpty()
            return id.isNotEmpty() && id in writeEnabledAssistants
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(context: Context): State {
        val p = prefs(context)
        val writers = runCatching { p.getStringSet(KEY_WRITE_ENABLED_ASSISTANTS, emptySet()) }
            .getOrNull()
            ?.mapNotNull { it?.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        return State(
            recallEnabled = p.getBoolean(KEY_RECALL_ENABLED, false),
            semanticEnabled = p.getBoolean(KEY_SEMANTIC_ENABLED, true),
            writeEnabledAssistants = writers,
        )
    }

    fun setRecallEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_RECALL_ENABLED, enabled).apply()
    }

    fun setSemanticEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SEMANTIC_ENABLED, enabled).apply()
    }

    fun setWriteEnabled(context: Context, assistantId: String, enabled: Boolean) {
        val id = assistantId.trim()
        if (id.isEmpty()) return
        val current = load(context).writeEnabledAssistants.toMutableSet()
        if (enabled) current.add(id) else current.remove(id)
        prefs(context).edit().putStringSet(KEY_WRITE_ENABLED_ASSISTANTS, HashSet(current)).apply()
    }
}
