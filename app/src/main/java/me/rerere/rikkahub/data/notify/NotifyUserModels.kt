package me.rerere.rikkahub.data.notify

import kotlinx.serialization.Serializable
import java.security.MessageDigest

/**
 * 「主动通知」的纯数据模型、参数校验与宿主硬限制。
 *
 * 这个文件刻意不依赖 Android API，JVM 单测可以直接覆盖校验、指纹与 ID/槽位规则；
 * 真正的权限、渠道、通知发送与 WorkManager 调度在 [NotifyUserNotifier] / [NotifyUserWorker]。
 */

@Serializable
data class NotifyUserRequest(
    val title: String,
    val body: String,
    val priority: NotifyUserPriority = NotifyUserPriority.NORMAL,
    val delaySeconds: Int = 0,
)

@Serializable
enum class NotifyUserPriority(val wireName: String) {
    NORMAL("normal"),
    REMINDER("reminder");

    /** 普通消息走默认重要级别渠道；提醒单独渠道，但两者都不使用全屏 Intent。 */
    val channelId: String
        get() = when (this) {
            NORMAL -> NotifyUserLimits.CHANNEL_NORMAL
            REMINDER -> NotifyUserLimits.CHANNEL_REMINDER
        }

    companion object {
        /** 缺省/空串按 normal；无法识别返回 null，由调用方给出明确参数错误。 */
        fun fromWire(raw: String?): NotifyUserPriority? {
            val value = raw?.trim()?.lowercase().orEmpty()
            return when (value) {
                "", "normal", "普通", "普通通知" -> NORMAL
                "reminder", "提醒", "提醒通知" -> REMINDER
                else -> null
            }
        }
    }
}

/** 宿主硬限制：不信任模型给的任何长度、频率或延迟。 */
object NotifyUserLimits {
    const val MAX_TITLE_CHARS = 48
    const val MAX_BODY_CHARS = 500
    const val MAX_DELAY_SECONDS = 86_400
    const val MIN_INTERVAL_SECONDS = 20
    const val MAX_PER_ASSISTANT_PER_DAY = 10
    const val DEDUPE_WINDOW_SECONDS = 180
    const val QUIET_START_MINUTE = 23 * 60
    const val QUIET_END_MINUTE = 7 * 60

    const val CHANNEL_NORMAL = "notify_user_normal"
    const val CHANNEL_REMINDER = "notify_user_reminder"

    /** 独立 tag + 独立 id 段，避免和聊天、待办、未来指令、哨兵等已有通知互相覆盖。 */
    const val NOTIFICATION_TAG = "notify_user"
    const val NOTIFICATION_ID_BASE = 8100
    const val NOTIFICATION_ID_SPAN = 800

    const val MAX_AUDIT_ENTRIES = 60
}

/** 工具层固定返回码（也写进审计记录的 outcome）。 */
object NotifyUserCodes {
    const val OK = "ok"
    const val SENT = "sent"
    const val IN_APP = "in_app"
    const val SCHEDULED = "scheduled"
    const val CANCELLED = "cancelled"
    const val INVALID = "invalid"
    const val REJECTED = "rejected"
    const val MASTER_DISABLED = "master_disabled"
    const val PERMISSION_REQUIRED = "permission_required"
    const val NOTIFICATIONS_DISABLED = "notifications_disabled"
    const val RATE_LIMITED = "rate_limited"
    const val DAILY_LIMIT = "daily_limit"
    const val DUPLICATE = "duplicate"
    const val QUIET_HOURS = "quiet_hours"
    const val DND = "dnd"
    const val FAILED = "failed"
}

data class NotifyUserValidation(
    val ok: Boolean,
    val error: String? = null,
    val request: NotifyUserRequest? = null,
)

object NotifyUserValidator {
    fun validate(
        titleRaw: String,
        bodyRaw: String,
        priorityRaw: String?,
        delaySeconds: Int,
    ): NotifyUserValidation {
        val title = titleRaw.trim().replace(Regex("\\s+"), " ")
        val body = bodyRaw.replace("\r\n", "\n").replace('\r', '\n').trim()
        val priority = NotifyUserPriority.fromWire(priorityRaw)

        val titleCount = title.codePointCount(0, title.length)
        val bodyCount = body.codePointCount(0, body.length)

        val error = when {
            title.isEmpty() -> "标题不能为空"
            titleCount > NotifyUserLimits.MAX_TITLE_CHARS ->
                "标题太长：最多 ${NotifyUserLimits.MAX_TITLE_CHARS} 个字符（当前 $titleCount 个）"
            body.isEmpty() -> "正文不能为空"
            bodyCount > NotifyUserLimits.MAX_BODY_CHARS ->
                "正文太长：最多 ${NotifyUserLimits.MAX_BODY_CHARS} 个字符（当前 $bodyCount 个）"
            priority == null -> "优先级只能是 normal（普通）或 reminder（提醒）"
            delaySeconds < 0 -> "延迟秒数不能是负数"
            delaySeconds > NotifyUserLimits.MAX_DELAY_SECONDS ->
                "延迟太长：最多 ${NotifyUserLimits.MAX_DELAY_SECONDS} 秒（24 小时）"
            else -> null
        }
        if (error != null) return NotifyUserValidation(ok = false, error = error)
        return NotifyUserValidation(
            ok = true,
            request = NotifyUserRequest(
                title = title,
                body = body,
                priority = priority ?: NotifyUserPriority.NORMAL,
                delaySeconds = delaySeconds,
            ),
        )
    }
}

object NotifyUserFingerprint {
    /** 同一助手 + 同优先级 + 同标题正文视为重复；正文空白折叠后比较，避免多敲一个空格绕过。 */
    fun of(assistantId: String, request: NotifyUserRequest): String {
        val normalized = buildString {
            append(assistantId.trim().ifBlank { "unknown_assistant" })
            append('|')
            append(request.priority.wireName)
            append('|')
            append(request.title)
            append('|')
            append(request.body.replace(Regex("\\s+"), " "))
        }
        return sha256Hex(normalized).take(16)
    }

    internal fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}

/**
 * 通知槽位规则（可单测）：
 * - 同一助手 + 同一会话共用一个槽位：新通知覆盖旧通知（同一 tag/id），新的待发提醒替换旧的待发提醒；
 * - 不同会话是不同的槽位，互不覆盖；
 * - 待发任务名由槽位稳定哈希得到，配合 ExistingWorkPolicy.REPLACE 实现「覆盖」。
 */
object NotifyUserSlots {
    fun slotKey(assistantId: String, conversationId: String): String {
        val assistant = assistantId.trim().ifBlank { "unknown_assistant" }
        return "$assistant|${conversationId.trim()}"
    }

    fun pendingKey(jobId: String): String = "pending:$jobId"

    fun workName(assistantId: String, conversationId: String): String =
        "notify_user_" + fnv1aHex(slotKey(assistantId, conversationId))

    fun notificationId(assistantId: String, conversationId: String): Int =
        NotifyUserLimits.NOTIFICATION_ID_BASE +
            (fnv1a(slotKey(assistantId, conversationId)) % NotifyUserLimits.NOTIFICATION_ID_SPAN)

    private fun fnv1a(input: String): Int {
        var hash = 0x811c9dc5.toInt()
        for (ch in input) {
            hash = hash xor ch.code
            hash *= 16777619
        }
        return hash and 0x7fffffff
    }

    private fun fnv1aHex(input: String): String = "%08x".format(fnv1a(input))
}

/** 聊天内轻提示：前台 / 静默时段不弹系统通知时，经此流交给 RouteActivity 的 Toaster。 */
data class NotifyUserHint(
    val title: String,
    val body: String,
    val reason: String = "",
)
