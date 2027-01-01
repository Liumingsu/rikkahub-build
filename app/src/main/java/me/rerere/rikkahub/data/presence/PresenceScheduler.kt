package me.rerere.rikkahub.data.presence

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.ZoneId
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.utils.base64Encode

private const val EXTRA_KIND = "presence_kind"
private const val EXTRA_AT = "presence_at"
private const val EXTRA_ASSISTANT_ID = "presence_assistant_id"
private const val ALARM_ACTION = "me.rerere.rikkahub.PRESENCE_ALARM"
private const val REQUEST_ALARM = 4300
private const val REQUEST_CHAT = 4301
private const val REQUEST_MEETING = 4302
private const val NOTIFY_PRESENCE = 4301
private const val NOTIFY_MEETING = 4302
private const val MAX_MINUTES = 7 * 24 * 60

/** 一次要弹的提醒。isMeeting 为 true 时点通知会带开场白开新对话。 */
data class PresenceEvent(
    val kind: String,
    val title: String,
    val text: String,
    val atMs: Long,
    val prompt: String? = null,
    val isMeeting: Boolean = false,
)

/**
 * 挂系统闹钟（不是 WorkManager）：到点要准，和 TodoAlarm 一个思路。
 * 所有规则共用一只闹钟，每次只挂最近的那一条；响完立刻算下一条。
 */
object PresenceScheduler {
    /** 见面通知点的那个 action；RouteActivity 需要按它开新对话并带上开场白（见交付报告接线）。 */
    const val ACTION_MEETING = "me.rerere.rikkahub.ACTION_PRESENCE_MEETING"
    const val EXTRA_MEETING_PROMPT = "presence_meeting_prompt"
    const val EXTRA_ASSISTANT_ID = "me.rerere.rikkahub.PRESENCE_ASSISTANT_ID"

    private fun alarmManager(context: Context): AlarmManager? =
        context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    /** 每助手独立 requestCode / 通知 id，避免取消或重排 A 影响 B。 */
    private fun slot(assistantId: Uuid): Int = kotlin.math.abs(assistantId.hashCode() % 10_000) * 10

    private fun alarmPendingIntent(context: Context, assistantId: Uuid, kind: String, atMs: Long): PendingIntent {
        val intent = Intent(context, PresenceAlarmReceiver::class.java).apply {
            action = ALARM_ACTION
            putExtra(EXTRA_KIND, kind)
            putExtra(EXTRA_AT, atMs)
            putExtra(EXTRA_ASSISTANT_ID, assistantId.toString())
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_ALARM + slot(assistantId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** 有没有精确闹钟权限。没有也不报错，退到 setAndAllowWhileIdle（可能晚几分钟）。 */
    fun exactAlarmAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = alarmManager(context) ?: return false
        return runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
    }

    /** 设置改了、开机了、到点响完了，都调这个：清掉旧闹钟，重新挂最近的一条。 */
    /** 按所有已配置助手 UUID 分别挂闹钟。 */
    fun rescheduleAll(context: Context) {
        val ids = runCatching {
            GlobalContext.get().get<me.rerere.rikkahub.data.datastore.SettingsStore>()
                .settingsFlow.value.assistants.map { it.id }
        }.getOrDefault(emptyList())
        ids.forEach { id -> runCatching { reschedule(context, id) } }
    }

    @Synchronized
    fun reschedule(context: Context, assistantId: Uuid) {
        val app = context.applicationContext
        val am = alarmManager(app) ?: return
        val stale = alarmPendingIntent(app, assistantId, "", 0L)
        runCatching { am.cancel(stale) }
        if (isArchived(assistantId)) return

        val state = PresenceStore.load(app, assistantId)
        val now = System.currentTimeMillis()
        val next = nextEvent(app, assistantId, state, now) ?: return
        val at = maxOf(next.atMs, now + 1_000L)
        val pi = alarmPendingIntent(app, assistantId, next.kind, at)
        runCatching {
            if (exactAlarmAvailable(app)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        }
    }

    fun cancel(context: Context, assistantId: Uuid) {
        val app = context.applicationContext
        val am = alarmManager(app) ?: return
        val pi = alarmPendingIntent(app, assistantId, "", 0L)
        runCatching { am.cancel(pi) }
    }

    /** 闹钟到点：确认规则还开着 → 弹通知（没权限就什么也不发生）→ 记一笔 → 算下一条。 */
    @Synchronized
    fun onAlarm(context: Context, assistantId: Uuid, kind: String, atMs: Long) {
        val app = context.applicationContext
        if (isArchived(assistantId)) return
        if (kind.isBlank()) {
            reschedule(app, assistantId)
            return
        }
        val state = PresenceStore.load(app, assistantId)
        if (!isKindEnabled(state, kind)) {
            reschedule(app, assistantId)
            return
        }
        val now = System.currentTimeMillis()
        val anchor = if (kind == PresenceKind.IDLE) idleAnchor(app, assistantId, state) else state.idleNotifiedFor
        val content = contentFor(kind, state)
        val event = PresenceEvent(
            kind = kind,
            title = content.first,
            text = content.second,
            atMs = if (atMs > 0L) atMs else now,
            prompt = content.third,
            isMeeting = PresenceKind.isMoment(kind),
        )
        PresenceNotifier.show(app, assistantId, event)

        val updated = when (kind) {
            PresenceKind.DAILY -> state.copy(
                lastDailyAt = now,
                lastFiredAt = now,
                lastFiredKind = kind,
            )
            PresenceKind.INTERVAL -> state.copy(
                lastIntervalAt = now,
                lastFiredAt = now,
                lastFiredKind = kind,
            )
            PresenceKind.IDLE -> state.copy(
                idleNotifiedFor = anchor,
                lastFiredAt = now,
                lastFiredKind = kind,
            )
            else -> state.copy(lastFiredAt = now, lastFiredKind = kind)
        }
        PresenceStore.save(app, assistantId, updated)
        reschedule(app, assistantId)
    }

    /** 点「现在试一下」：不依赖规则和权限状态，能弹就弹一条测试通知。 */
    fun fireTest(context: Context, assistantId: Uuid): Boolean {
        val app = context.applicationContext
        val event = PresenceEvent(
            kind = PresenceKind.DAILY,
            title = "他来找你",
            text = "这是一条测试，点开就能回到对话。",
            atMs = System.currentTimeMillis(),
            isMeeting = false,
        )
        return PresenceNotifier.show(app, assistantId, event)
    }

    /**
     * 算下一次该响的提醒：44 的三条规则受总开关和免打扰约束；
     * 50 的约见 / 起床 / 睡前由见面模式自己管，不进免打扰（睡前本来就在夜里）。
     */
    fun nextEvent(
        context: Context,
        assistantId: Uuid,
        state: PresenceSettings,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): PresenceEvent? {
        val app = context.applicationContext
        val candidates = mutableListOf<PresenceEvent>()

        if (state.enabled) {
            if (state.dailyEnabled) {
                val minute = PresenceStore.parseClockMinutes(state.dailyAt)
                if (minute != null) {
                    var at = PresenceStore.nextDailyAtMs(now, minute, zone)
                    at = PresenceStore.adjustForQuiet(state, at, zone)
                    candidates += eventOf(PresenceKind.DAILY, state, at)
                }
            }
            if (state.intervalEnabled) {
                val anchor = when {
                    state.lastIntervalAt > 0L -> state.lastIntervalAt
                    state.intervalAnchorAt > 0L -> state.intervalAnchorAt
                    else -> now
                }
                val minutes = state.intervalMinutes.coerceIn(1, MAX_MINUTES)
                var at = anchor + minutes * 60_000L
                if (at <= now) at = now + 1_000L
                at = PresenceStore.adjustForQuiet(state, at, zone)
                candidates += eventOf(PresenceKind.INTERVAL, state, at)
            }
            if (state.idleEnabled) {
                val anchor = idleAnchor(app, assistantId, state)
                if (anchor > 0L && anchor != state.idleNotifiedFor) {
                    val minutes = state.idleMinutes.coerceIn(1, MAX_MINUTES)
                    var at = anchor + minutes * 60_000L
                    if (at <= now) at = now + 1_000L
                    at = PresenceStore.adjustForQuiet(state, at, zone)
                    candidates += eventOf(PresenceKind.IDLE, state, at)
                }
            }
        }

        if (state.meetingModeEnabled) {
            val moment = PresenceStore.nextMeeting(state, now, zone)
            if (moment != null) {
                val content = contentFor(moment.kind, state)
                candidates += PresenceEvent(
                    kind = moment.kind,
                    title = content.first,
                    text = content.second,
                    atMs = moment.atMs,
                    prompt = content.third,
                    isMeeting = true,
                )
            }
        }

        return candidates.minByOrNull { it.atMs }
    }

    private fun eventOf(kind: String, state: PresenceSettings, atMs: Long): PresenceEvent {
        val content = contentFor(kind, state)
        return PresenceEvent(
            kind = kind,
            title = content.first,
            text = content.second,
            atMs = atMs,
            prompt = content.third,
            isMeeting = false,
        )
    }

    /** 通知的标题 / 正文 / 见面开场白（普通提醒没有开场白）。 */
    private fun contentFor(kind: String, state: PresenceSettings): Triple<String, String, String?> =
        when (kind) {
            PresenceKind.DAILY -> Triple("他来找你", "来看看我吧，等你。", null)
            PresenceKind.INTERVAL -> Triple("想你了", "突然有点想你，来说句话吧。", null)
            PresenceKind.IDLE -> Triple("想你了", "好久没听你说话了，来看看我好不好。", null)
            PresenceKind.MEETING -> Triple(
                "该见面了",
                "点开，进来说说话。",
                state.meetingPrompt.ifBlank { PRESENCE_DEFAULT_MEETING_PROMPT },
            )
            PresenceKind.WAKE -> Triple(
                "早安",
                "该起床了，今天也见一面吧。",
                state.wakePrompt.ifBlank { PRESENCE_DEFAULT_WAKE_PROMPT },
            )
            PresenceKind.SLEEP -> Triple(
                "该睡了",
                "夜深了，来道个晚安吧。",
                state.sleepPrompt.ifBlank { PRESENCE_DEFAULT_SLEEP_PROMPT },
            )
            else -> Triple("他来找你", "来看看我吧，等你。", null)
        }

    private fun idleAnchor(context: Context, assistantId: Uuid, state: PresenceSettings): Long =
        maxOf(HeartbeatStore.lastUserMessageAt(context, assistantId), state.idleAnchorAt)

    private fun isKindEnabled(state: PresenceSettings, kind: String): Boolean {
        if (PresenceKind.isMoment(kind)) {
            if (!state.meetingModeEnabled) return false
            return when (kind) {
                PresenceKind.MEETING -> state.meetingEnabled
                PresenceKind.WAKE -> state.wakeEnabled
                PresenceKind.SLEEP -> state.sleepEnabled
                else -> false
            }
        }
        if (!state.enabled) return false
        return when (kind) {
            PresenceKind.DAILY -> state.dailyEnabled
            PresenceKind.INTERVAL -> state.intervalEnabled
            PresenceKind.IDLE -> state.idleEnabled
            else -> false
        }
    }

    private fun isArchived(assistantId: Uuid): Boolean = runCatching {
        GlobalContext.get().get<SettingsStore>().settingsFlow.value.isAssistantArchived(assistantId)
    }.getOrDefault(false)
}

/** 通知本身：复用「心跳」渠道（高优先级，会像消息一样横幅弹出），点开进对话。 */
internal object PresenceNotifier {
    @SuppressLint("MissingPermission")
    fun show(context: Context, assistantId: Uuid, event: PresenceEvent): Boolean {
        val app = context.applicationContext
        val manager = NotificationManagerCompat.from(app)
        // 用 areNotificationsEnabled 判断：Android 13 以下是系统总开关，13+ 也涵盖 POST_NOTIFICATIONS
        if (!manager.areNotificationsEnabled()) return false
        val contentIntent = if (event.isMeeting) {
            meetingIntent(app, assistantId, event.prompt.orEmpty())
        } else {
            chatIntent(app, assistantId)
        }
        val notification = NotificationCompat.Builder(app, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(event.title)
            .setContentText(event.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(event.text))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        return runCatching {
            manager.notify(
                (if (event.isMeeting) NOTIFY_MEETING else NOTIFY_PRESENCE) + slot(assistantId),
                notification,
            )
            true
        }.getOrDefault(false)
    }

    private fun chatIntent(context: Context, assistantId: Uuid): PendingIntent {
        // 只打开属于该助手的最近会话，绝不借用全局 lastConversationId 串到其他助手。
        val ownId = runCatching {
            runBlocking(Dispatchers.IO) {
                GlobalContext.get().get<ConversationRepository>()
                    .getRecentConversations(assistantId, limit = 1).firstOrNull()?.id
            }
        }.getOrNull()
        val intent = if (ownId != null) {
            conversationIntent(context, ownId).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(context, RouteActivity::class.java).apply {
                putExtra(EXTRA_ASSISTANT_ID, assistantId.toString())
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CHAT + slot(assistantId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * 见面通知：action 让主窗口接线后的 RouteActivity 开新对话并把开场白填进输入框；
     * 同时带上 conversationId 作为没接线时的兜底（旧逻辑会回到最近对话，不会崩）。
     */
    private fun meetingIntent(context: Context, assistantId: Uuid, prompt: String): PendingIntent {
        val intent = Intent(context, RouteActivity::class.java).apply {
            action = PresenceScheduler.ACTION_MEETING
            putExtra(PresenceScheduler.EXTRA_MEETING_PROMPT, prompt.base64Encode())
            putExtra(PresenceScheduler.EXTRA_ASSISTANT_ID, assistantId.toString())
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_MEETING + slot(assistantId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** 闹钟到点。做最小的事，其余全交给 PresenceScheduler（已 try/catch 在调用处）。 */
class PresenceAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(EXTRA_KIND).orEmpty()
        val atMs = intent.getLongExtra(EXTRA_AT, 0L)
        val rawId = intent.getStringExtra(PresenceScheduler.EXTRA_ASSISTANT_ID).orEmpty()
        val assistantId = runCatching { Uuid.parse(rawId) }.getOrNull() ?: return
        runCatching { PresenceScheduler.onAlarm(context, assistantId, kind, atMs) }
    }
}

/** 开机 / 更新 / 改时间后重新挂闹钟，系统重启会把这些闹钟清掉。 */
class PresenceBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            intent.action != Intent.ACTION_TIME_CHANGED &&
            intent.action != Intent.ACTION_TIMEZONE_CHANGED
        ) {
            return
        }
        runCatching { PresenceScheduler.rescheduleAll(context) }
    }
}
