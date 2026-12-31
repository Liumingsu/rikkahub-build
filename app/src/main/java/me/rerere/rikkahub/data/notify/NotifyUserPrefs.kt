package me.rerere.rikkahub.data.notify

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 主动通知的本地状态（独立 SharedPreferences 文件，不碰共享 Settings，不云同步）：
 * - 总开关：默认关闭；
 * - 配额状态：上次发送时间、每助手当日计数、最近指纹；
 * - 审计日志：每次发送 / 定时 / 取消 / 拒绝 / 抑制都留一条，设置页可看、可清空；
 * - 待发提醒：供设置页展示与取消；真正执行由 WorkManager 驱动。
 */
@Serializable
data class NotifyUserAuditEntry(
    val at: Long,
    val title: String,
    val bodyPreview: String,
    val priority: String,
    val outcome: String,
    val assistantId: String = "",
    val conversationId: String = "",
    val detail: String = "",
    /** 成功发送 / 定时 / 取消时对应的通知 id（发送为 Scheduled 时是计划 id；未发送为 null）。 */
    val notificationId: Int? = null,
)

@Serializable
data class PendingNotifyUser(
    val jobId: String,
    val assistantId: String,
    val conversationId: String,
    val title: String,
    val body: String,
    val priority: String,
    val fingerprint: String,
    val scheduledAtMillis: Long,
    val fireAtMillis: Long,
)

object NotifyUserPrefs {
    private const val PREFS_NAME = "notify_user_state"
    private const val KEY_MASTER = "master_enabled"
    private const val KEY_QUOTA = "quota_json"
    private const val KEY_AUDIT = "audit_json"
    private const val KEY_PENDING = "pending_json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 总开关默认关闭：即使工具被接线，用户没在设置页打开也不会发任何东西。 */
    fun masterEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_MASTER, false)

    fun setMasterEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MASTER, enabled).apply()
    }

    @Synchronized
    fun quota(context: Context): NotifyUserQuota {
        val raw = prefs(context).getString(KEY_QUOTA, null) ?: return NotifyUserQuota()
        return runCatching { json.decodeFromString<NotifyUserQuota>(raw) }.getOrDefault(NotifyUserQuota())
    }

    @Synchronized
    fun saveQuota(context: Context, quota: NotifyUserQuota) {
        prefs(context).edit().putString(KEY_QUOTA, json.encodeToString(quota)).apply()
    }

    /** 最新在前，最多保留 [NotifyUserLimits.MAX_AUDIT_ENTRIES] 条。 */
    @Synchronized
    fun audit(context: Context): List<NotifyUserAuditEntry> {
        val raw = prefs(context).getString(KEY_AUDIT, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<NotifyUserAuditEntry>>(raw) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun appendAudit(context: Context, entry: NotifyUserAuditEntry) {
        val next = (listOf(entry) + audit(context)).take(NotifyUserLimits.MAX_AUDIT_ENTRIES)
        prefs(context).edit().putString(KEY_AUDIT, json.encodeToString(next)).apply()
    }

    fun clearAudit(context: Context) {
        prefs(context).edit().remove(KEY_AUDIT).apply()
    }

    @Synchronized
    fun pending(context: Context): List<PendingNotifyUser> {
        val raw = prefs(context).getString(KEY_PENDING, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<PendingNotifyUser>>(raw) }.getOrDefault(emptyList())
    }

    /** 同一助手 + 同一会话只保留一条待发：新的排程覆盖旧的。 */
    @Synchronized
    fun putPending(context: Context, item: PendingNotifyUser) {
        val slot = NotifyUserSlots.slotKey(item.assistantId, item.conversationId)
        val next = pending(context)
            .filterNot { NotifyUserSlots.slotKey(it.assistantId, it.conversationId) == slot } + item
        prefs(context).edit().putString(KEY_PENDING, json.encodeToString(next)).apply()
    }

    @Synchronized
    fun removePending(context: Context, jobId: String) {
        val next = pending(context).filterNot { it.jobId == jobId }
        prefs(context).edit().putString(KEY_PENDING, json.encodeToString(next)).apply()
    }

    fun preview(raw: String, maxChars: Int = 40): String {
        val oneLine = raw.replace(Regex("\\s+"), " ").trim()
        if (oneLine.length <= maxChars) return oneLine
        return oneLine.take(maxChars) + "…"
    }
}
