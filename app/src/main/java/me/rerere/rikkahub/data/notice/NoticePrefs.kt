package me.rerere.rikkahub.data.notice

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 通知记录 / get_notifications 的本机开关与状态（独立 SharedPreferences 文件 `notice_state`，
 * 与旧版 `notice/recent.json` 正文分开；不碰用户原有设置）。
 *
 * 默认值（全部保守）：
 * - `collection_enabled=false`：默认不采集、不写盘、不外发；
 * - `paused=false`；
 * - `retention_hours=24`（仅 1/6/24/72/168 合法，其余回落 24）；
 * - `blocked_packages=[]`（按包名，小写比较）；
 * - `session_bypass_enabled=false`：默认每次读取都走 Tool.needsApproval 审批；
 * - `session_bypass_minutes=15`（1..60，非法回落 15）；
 * - `session_grants={}`：仅本机、仅进程间持久化的会话授权表（conversationId → 到期毫秒）；
 * - `cleared_at=0`：上次「全部清掉并暂停」的时间。
 *
 * 安全联动：关闭采集 / 暂停 / 关闭免问 / 修改免问时长 / 清空 都会立刻抹掉所有会话免问授权。
 */
object NoticePrefs {
    private const val PREFS = "notice_state"
    private const val KEY_COLLECTION_ENABLED = "collection_enabled"
    private const val KEY_PAUSED = "paused"
    private const val KEY_RETENTION_HOURS = "retention_hours"
    private const val KEY_BLOCKED_PACKAGES = "blocked_packages"
    private const val KEY_SESSION_BYPASS_ENABLED = "session_bypass_enabled"
    private const val KEY_SESSION_BYPASS_MINUTES = "session_bypass_minutes"
    private const val KEY_SESSION_GRANTS = "session_grants"
    private const val KEY_CLEARED_AT = "cleared_at"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- 采集总开关 / 暂停 ----------

    fun collectionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_COLLECTION_ENABLED, false)

    fun paused(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PAUSED, false)

    /** 是否正在采集：总开关打开且未暂停。监听器与入库都只看这个。 */
    fun isCollecting(context: Context): Boolean = collectionEnabled(context) && !paused(context)

    /**
     * 是否把 get_notifications 注册给模型：只有总开关打开且未暂停时才注册。
     * 注册了也不等于能读——执行时还会再检查系统通知使用权与每次审批。
     */
    fun isToolAvailable(context: Context): Boolean = isCollecting(context)

    /** 打开时顺带清掉暂停；关闭时立刻撤销全部会话免问授权。 */
    fun setCollectionEnabled(context: Context, enabled: Boolean) {
        if (enabled) {
            prefs(context).edit()
                .putBoolean(KEY_COLLECTION_ENABLED, true)
                .putBoolean(KEY_PAUSED, false)
                .apply()
        } else {
            prefs(context).edit()
                .putBoolean(KEY_COLLECTION_ENABLED, false)
                .apply()
            revokeAllSessionGrants(context)
        }
    }

    /** 暂停只停「之后的采集与读取」；已有本地记录保留，需用户在页面上另行清空。 */
    fun setPaused(context: Context, paused: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAUSED, paused).apply()
        if (paused) revokeAllSessionGrants(context)
    }

    // ---------- 保留时长 ----------

    fun retentionHours(context: Context): Int =
        NoticeLimits.sanitizeRetentionHours(
            prefs(context).getInt(KEY_RETENTION_HOURS, NoticeLimits.DEFAULT_RETENTION_HOURS)
        )

    fun setRetentionHours(context: Context, hours: Int) {
        prefs(context).edit()
            .putInt(KEY_RETENTION_HOURS, NoticeLimits.sanitizeRetentionHours(hours))
            .apply()
    }

    // ---------- 按包名屏蔽 ----------

    fun blockedPackages(context: Context): Set<String> =
        NoticePolicy.normalizePackages(
            prefs(context).getStringSet(KEY_BLOCKED_PACKAGES, emptySet()).orEmpty()
        )

    /** 加入屏蔽列表；空白或含空白字符返回 false。只影响之后的采集，旧记录由 NoticeStore.applyPolicy 清理。 */
    fun addBlockedPackage(context: Context, packageName: String): Boolean {
        val normalized = packageName.trim().lowercase()
        if (normalized.isEmpty() || normalized.any { it.isWhitespace() }) return false
        val current = blockedPackages(context).toMutableSet()
        if (!current.add(normalized)) return false
        prefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, current).apply()
        return true
    }

    fun removeBlockedPackage(context: Context, packageName: String) {
        val normalized = packageName.trim().lowercase()
        if (normalized.isEmpty()) return
        val current = blockedPackages(context).toMutableSet()
        if (current.remove(normalized)) {
            prefs(context).edit().putStringSet(KEY_BLOCKED_PACKAGES, current).apply()
        }
    }

    // ---------- 本会话限时免问 ----------

    fun sessionBypassEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SESSION_BYPASS_ENABLED, false)

    fun setSessionBypassEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SESSION_BYPASS_ENABLED, enabled).apply()
        if (!enabled) revokeAllSessionGrants(context)
    }

    fun sessionBypassMinutes(context: Context): Int =
        NoticeLimits.sanitizeBypassMinutes(
            prefs(context).getInt(KEY_SESSION_BYPASS_MINUTES, NoticeLimits.SESSION_BYPASS_DEFAULT_MINUTES)
        )

    /** 修改时长会撤销已发出的授权，新时长只对之后的同意生效。 */
    fun setSessionBypassMinutes(context: Context, minutes: Int) {
        val sanitized = NoticeLimits.sanitizeBypassMinutes(minutes)
        val changed = sanitized != sessionBypassMinutes(context)
        prefs(context).edit().putInt(KEY_SESSION_BYPASS_MINUTES, sanitized).apply()
        if (changed) revokeAllSessionGrants(context)
    }

    private fun readGrants(context: Context): Map<String, Long> {
        val raw = prefs(context).getString(KEY_SESSION_GRANTS, null) ?: return emptyMap()
        return runCatching {
            Json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
                val expiry = value.jsonPrimitive.longOrNull ?: return@mapNotNull null
                if (key.isBlank()) null else key to expiry
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun writeGrants(context: Context, grants: Map<String, Long>) {
        val raw = buildJsonObject {
            grants.forEach { (conversationId, expiry) -> put(conversationId, expiry) }
        }.toString()
        prefs(context).edit().putString(KEY_SESSION_GRANTS, raw).apply()
    }

    /** 当前仍有效的会话授权（顺手清掉过期的）。 */
    fun activeGrants(context: Context, now: Long): Map<String, Long> {
        val stored = readGrants(context)
        val active = NoticeGrants.prune(stored, now)
        if (active != stored) writeGrants(context, active)
        return active
    }

    /** 某会话当前有效的免问到期时间；没有或过期返回 0。 */
    fun activeGrantExpiry(context: Context, conversationId: String, now: Long): Long =
        NoticeGrants.activeExpiry(activeGrants(context, now), conversationId, now)

    /**
     * 在「用户刚点过同意」之后调用：为当前会话写入/延长免问授权，返回到期时间。
     * 总开关没开、已暂停、免问没开或 conversationId 为空时返回 null，不写任何授权。
     */
    fun grantSessionBypass(context: Context, conversationId: String, now: Long): Long? {
        if (conversationId.isBlank()) return null
        if (!isCollecting(context) || !sessionBypassEnabled(context)) return null
        val current = activeGrants(context, now)
        val existing = NoticeGrants.activeExpiry(current, conversationId, now)
        if (existing > 0L) return existing
        val expiry = NoticeApprovalPolicy.grantExpiry(now, sessionBypassMinutes(context))
        writeGrants(context, current + (conversationId to expiry))
        return expiry
    }

    /** 撤销全部会话免问授权（关采集 / 暂停 / 关免问 / 改时长 / 清空时调用）。 */
    fun revokeAllSessionGrants(context: Context) {
        prefs(context).edit().remove(KEY_SESSION_GRANTS).apply()
    }

    // ---------- 清空时间 ----------

    fun clearedAt(context: Context): Long =
        prefs(context).getLong(KEY_CLEARED_AT, 0L).coerceAtLeast(0L)

    fun markCleared(context: Context, at: Long) {
        prefs(context).edit().putLong(KEY_CLEARED_AT, at.coerceAtLeast(0L)).apply()
    }
}
