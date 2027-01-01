package me.rerere.rikkahub.data.notify

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.conversationIntent
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import org.koin.core.context.GlobalContext

/** 通知点击回会话时带的 action：与 RouteActivity 其他入口（翻译 / 收音机 / 宠物 / 分享）区分开，也不会和聊天通知的 PendingIntent 撞车。 */
const val ACTION_NOTIFY_USER_OPEN = "me.rerere.rikkahub.ACTION_NOTIFY_USER_OPEN"

enum class NotifyUserPermission {
    GRANTED,
    RUNTIME_DENIED,
    SYSTEM_DISABLED,
}

data class NotifyUserDeliverResult(
    val ok: Boolean,
    val code: String,
    val message: String,
    val notificationId: Int? = null,
)

/** 聊天内轻提示总线：RouteActivity 根层收集后交给 Toaster；应用不在前台时没有订阅者，值直接丢弃。 */
object NotifyUserHints {
    private val _hints = MutableSharedFlow<NotifyUserHint>(extraBufferCapacity = 16)
    val hints: SharedFlow<NotifyUserHint> = _hints.asSharedFlow()
    fun emit(hint: NotifyUserHint) {
        _hints.tryEmit(hint)
    }
}

/**
 * 主动通知的真正执行层（Android 侧）：
 * - 总开关（默认关）→ 通知权限 → 静默时段 / 勿扰 → 限流去重 → 前台判断 → 发系统通知或聊天内轻提示；
 * - 延迟提醒用 WorkManager 唯一任务（同一会话覆盖旧排程）；
 * - 每次成功、抑制、拒绝都写 [NotifyUserPrefs] 审计；
 * - 普通优先级用 IMPORTANCE_DEFAULT 渠道 + PRIORITY_DEFAULT；提醒用独立 HIGH 渠道，但代码里从不设置全屏 Intent。
 */
object NotifyUserNotifier {
    private const val TAG = "notify_user"

    fun permissionState(context: Context): NotifyUserPermission {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return NotifyUserPermission.RUNTIME_DENIED
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return NotifyUserPermission.SYSTEM_DISABLED
        }
        return NotifyUserPermission.GRANTED
    }

    /**
     * 立即发送（或前台/静默/勿扰时改走聊天内轻提示）。
     * 注意：延迟提醒到点后由 [NotifyUserWorker] 调用本方法，同样走完整检查。
     */
    fun deliver(
        context: Context,
        assistantId: String,
        conversationId: String,
        request: NotifyUserRequest,
        fingerprint: String,
        source: String = "immediate",
    ): NotifyUserDeliverResult {
        if (isArchivedAssistant(assistantId)) {
            audit(context, assistantId, conversationId, request, NotifyUserCodes.CANCELLED, "助手已归档，未发送")
            return NotifyUserDeliverResult(
                ok = false,
                code = NotifyUserCodes.CANCELLED,
                message = "助手已归档，不会发送主动通知",
            )
        }
        val now = System.currentTimeMillis()
        val dayKey = localDayKey(now)
        val minuteOfDay = localMinuteOfDay(now)
        val id = NotifyUserSlots.notificationId(assistantId, conversationId)

        if (!NotifyUserPrefs.masterEnabled(context)) {
            audit(context, assistantId, conversationId, request, NotifyUserCodes.MASTER_DISABLED,
                "总开关未开启，未发送")
            return NotifyUserDeliverResult(
                ok = false,
                code = NotifyUserCodes.MASTER_DISABLED,
                message = "主动通知总开关没开（默认关闭）：请到 设置 → 应用 → 主动通知 打开总开关，并确认当前助手已启用「主动通知」工具",
            )
        }

        val permission = permissionState(context)
        if (permission != NotifyUserPermission.GRANTED) {
            val message = when (permission) {
                NotifyUserPermission.RUNTIME_DENIED ->
                    "缺少通知权限（Android 13+ 的 POST_NOTIFICATIONS）：请到 设置 → 应用 → 主动通知 点「允许通知」，或到系统应用通知设置里开启后再试"
                NotifyUserPermission.SYSTEM_DISABLED ->
                    "系统通知被关闭了：请到系统设置里允许 Elowen 发通知后再试"
                NotifyUserPermission.GRANTED -> ""
            }
            val code = if (permission == NotifyUserPermission.RUNTIME_DENIED) {
                NotifyUserCodes.PERMISSION_REQUIRED
            } else {
                NotifyUserCodes.NOTIFICATIONS_DISABLED
            }
            emitHint(request, code)
            audit(context, assistantId, conversationId, request, code, message)
            return NotifyUserDeliverResult(ok = false, code = code, message = message)
        }

        // 静默时段 / 勿扰：不弹系统通知，只尝试聊天内轻提示；不消耗配额。
        if (NotifyUserPolicy.isQuiet(minuteOfDay)) {
            val message = "现在是静默时段（${formatMinute(NotifyUserLimits.QUIET_START_MINUTE)}–${formatMinute(NotifyUserLimits.QUIET_END_MINUTE)}），没有弹系统通知；应用在前台时只会在聊天里轻提示"
            emitHint(request, NotifyUserCodes.QUIET_HOURS)
            audit(context, assistantId, conversationId, request, NotifyUserCodes.QUIET_HOURS, message)
            return NotifyUserDeliverResult(ok = false, code = NotifyUserCodes.QUIET_HOURS, message = message)
        }
        if (isDndActive(context)) {
            val message = "系统正处在勿扰模式，没有弹系统通知；应用在前台时只会在聊天里轻提示"
            emitHint(request, NotifyUserCodes.DND)
            audit(context, assistantId, conversationId, request, NotifyUserCodes.DND, message)
            return NotifyUserDeliverResult(ok = false, code = NotifyUserCodes.DND, message = message)
        }

        val verdict = NotifyUserPolicy.check(
            state = NotifyUserPrefs.quota(context),
            assistantId = assistantId,
            fingerprint = fingerprint,
            nowMillis = now,
            localDayKey = dayKey,
            localMinuteOfDay = minuteOfDay,
        )
        if (!verdict.allowed) {
            audit(context, assistantId, conversationId, request, verdict.code, verdict.message)
            return NotifyUserDeliverResult(ok = false, code = verdict.code, message = verdict.message)
        }

        // 应用在前台：按文档改为聊天内轻提示，不弹系统通知。
        if (isAppForeground()) {
            emitHint(request, NotifyUserCodes.IN_APP)
            val nextQuota = NotifyUserPolicy.recordSent(
                state = NotifyUserPrefs.quota(context),
                assistantId = assistantId,
                fingerprint = fingerprint,
                nowMillis = now,
                localDayKey = dayKey,
            )
            NotifyUserPrefs.saveQuota(context, nextQuota)
            val message = "应用在前台，已改为聊天内轻提示（没有弹系统通知）"
            audit(context, assistantId, conversationId, request, NotifyUserCodes.IN_APP, message, notificationId = id)
            return NotifyUserDeliverResult(ok = true, code = NotifyUserCodes.IN_APP, message = message, notificationId = id)
        }

        return runCatching {
            ensureChannels(context)
            val notification = buildNotification(context, conversationId, request, id, now)
            NotificationManagerCompat.from(context).notify(NotifyUserLimits.NOTIFICATION_TAG, id, notification)
            val nextQuota = NotifyUserPolicy.recordSent(
                state = NotifyUserPrefs.quota(context),
                assistantId = assistantId,
                fingerprint = fingerprint,
                nowMillis = now,
                localDayKey = dayKey,
            )
            NotifyUserPrefs.saveQuota(context, nextQuota)
            val message = "已发送系统通知（通知 id $id）${if (source == "delayed") "，延迟提醒已到点" else ""}，点击会回到对应会话"
            audit(context, assistantId, conversationId, request, NotifyUserCodes.SENT, message, notificationId = id)
            NotifyUserDeliverResult(ok = true, code = NotifyUserCodes.SENT, message = message, notificationId = id)
        }.getOrElse { error ->
            val message = "系统拒绝了这条通知（${error.javaClass.simpleName}）：可能是权限刚被撤销，请检查通知权限后再试"
            audit(context, assistantId, conversationId, request, NotifyUserCodes.FAILED, message)
            NotifyUserDeliverResult(ok = false, code = NotifyUserCodes.FAILED, message = message)
        }
    }

    /**
     * 定时提醒：先做与立即发送相同的总开关 / 权限 / 限流预检（不消耗配额），
     * 再用 WorkManager 唯一任务在 delaySeconds 后触发 [NotifyUserWorker]；到点后重新走完整策略。
     */
    fun schedule(
        context: Context,
        assistantId: String,
        conversationId: String,
        request: NotifyUserRequest,
        fingerprint: String,
    ): NotifyUserDeliverResult {
        if (isArchivedAssistant(assistantId)) {
            audit(context, assistantId, conversationId, request, NotifyUserCodes.CANCELLED, "助手已归档，未安排定时提醒")
            return NotifyUserDeliverResult(
                ok = false,
                code = NotifyUserCodes.CANCELLED,
                message = "助手已归档，不会安排主动通知",
            )
        }
        if (request.delaySeconds <= 0) {
            return deliver(context, assistantId, conversationId, request, fingerprint, source = "immediate")
        }
        val now = System.currentTimeMillis()
        val dayKey = localDayKey(now)
        val minuteOfDay = localMinuteOfDay(now)
        val id = NotifyUserSlots.notificationId(assistantId, conversationId)

        if (!NotifyUserPrefs.masterEnabled(context)) {
            audit(context, assistantId, conversationId, request, NotifyUserCodes.MASTER_DISABLED, "总开关未开启，未安排定时提醒")
            return NotifyUserDeliverResult(
                ok = false,
                code = NotifyUserCodes.MASTER_DISABLED,
                message = "主动通知总开关没开（默认关闭）：请到 设置 → 应用 → 主动通知 打开总开关，并确认当前助手已启用「主动通知」工具",
            )
        }
        val permission = permissionState(context)
        if (permission != NotifyUserPermission.GRANTED) {
            val code = if (permission == NotifyUserPermission.RUNTIME_DENIED) {
                NotifyUserCodes.PERMISSION_REQUIRED
            } else {
                NotifyUserCodes.NOTIFICATIONS_DISABLED
            }
            val message = if (permission == NotifyUserPermission.RUNTIME_DENIED) {
                "缺少通知权限（Android 13+ 的 POST_NOTIFICATIONS）：请到 设置 → 应用 → 主动通知 点「允许通知」后再安排定时提醒"
            } else {
                "系统通知被关闭了：请到系统设置里允许 Elowen 发通知后再安排定时提醒"
            }
            audit(context, assistantId, conversationId, request, code, "$message（未安排定时）")
            return NotifyUserDeliverResult(ok = false, code = code, message = message)
        }
        val verdict = NotifyUserPolicy.check(
            state = NotifyUserPrefs.quota(context),
            assistantId = assistantId,
            fingerprint = fingerprint,
            nowMillis = now,
            localDayKey = dayKey,
            localMinuteOfDay = minuteOfDay,
        )
        if (!verdict.allowed) {
            audit(context, assistantId, conversationId, request, verdict.code, "${verdict.message}（未安排定时）")
            return NotifyUserDeliverResult(ok = false, code = verdict.code, message = verdict.message)
        }

        val jobId = UUID.randomUUID().toString()
        val fireAt = now + request.delaySeconds * 1000L
        val pending = PendingNotifyUser(
            jobId = jobId,
            assistantId = assistantId,
            conversationId = conversationId,
            title = request.title,
            body = request.body,
            priority = request.priority.wireName,
            fingerprint = fingerprint,
            scheduledAtMillis = now,
            fireAtMillis = fireAt,
        )
        NotifyUserPrefs.putPending(context, pending)
        val workRequest = OneTimeWorkRequestBuilder<NotifyUserWorker>()
            .setInitialDelay(request.delaySeconds.toLong(), TimeUnit.SECONDS)
            .setInputData(workDataOf(NotifyUserWorker.KEY_JOB_ID to jobId))
            .addTag(TAG)
            .build()
        val enqueued = runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NotifyUserSlots.workName(assistantId, conversationId),
                ExistingWorkPolicy.REPLACE,
                workRequest,
            )
        }.isSuccess
        if (!enqueued) {
            NotifyUserPrefs.removePending(context, jobId)
            val message = "系统没能安排这条定时提醒，请稍后再试"
            audit(context, assistantId, conversationId, request, NotifyUserCodes.FAILED, message)
            return NotifyUserDeliverResult(ok = false, code = NotifyUserCodes.FAILED, message = message)
        }

        val message = "已安排 ${request.delaySeconds} 秒后提醒（通知 id $id）；同一会话的新提醒会覆盖这条待发提醒。到点时若应用在前台、静默时段或勿扰，只做聊天内轻提示或不弹，不会强行弹出"
        audit(context, assistantId, conversationId, request, NotifyUserCodes.SCHEDULED, message, notificationId = id)
        return NotifyUserDeliverResult(ok = true, code = NotifyUserCodes.SCHEDULED, message = message, notificationId = id)
    }

    /** 取消某个助手会话的待发提醒（若没有待发返回 false）。同会话再次排程时旧任务已被 REPLACE 覆盖。 */
    fun cancelPending(context: Context, assistantId: String, conversationId: String): Boolean {
        val slot = NotifyUserSlots.slotKey(assistantId, conversationId)
        val matches = NotifyUserPrefs.pending(context)
            .filter { NotifyUserSlots.slotKey(it.assistantId, it.conversationId) == slot }
        if (matches.isEmpty()) return false
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(
                NotifyUserSlots.workName(assistantId, conversationId)
            )
        }
        matches.forEach { item ->
            NotifyUserPrefs.removePending(context, item.jobId)
            val itemNotificationId = NotifyUserSlots.notificationId(item.assistantId, item.conversationId)
            NotifyUserPrefs.appendAudit(
                context,
                NotifyUserAuditEntry(
                    at = System.currentTimeMillis(),
                    title = NotifyUserPrefs.preview(item.title, 60),
                    bodyPreview = NotifyUserPrefs.preview(item.body, 80),
                    priority = item.priority,
                    outcome = NotifyUserCodes.CANCELLED,
                    assistantId = item.assistantId,
                    conversationId = item.conversationId,
                    detail = "已取消待发提醒（通知 id $itemNotificationId）",
                    notificationId = itemNotificationId,
                ),
            )
        }
        return true
    }

    /** 取消已经显示的系统通知（同会话覆盖后的那一条）。 */
    fun cancelNotification(context: Context, assistantId: String, conversationId: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(
                NotifyUserLimits.NOTIFICATION_TAG,
                NotifyUserSlots.notificationId(assistantId, conversationId),
            )
        }
    }

    /** 助手归档时撤掉它所有会话的待发主动通知。 */
    fun cancelAllPending(context: Context, assistantId: String): Int {
        val conversationIds = NotifyUserPrefs.pending(context)
            .filter { it.assistantId == assistantId }
            .map { it.conversationId }
            .distinct()
        conversationIds.forEach { cancelPending(context, assistantId, it) }
        return conversationIds.size
    }

    private fun isArchivedAssistant(assistantId: String): Boolean {
        val id = runCatching { kotlin.uuid.Uuid.parse(assistantId) }.getOrNull() ?: return false
        return runCatching {
            GlobalContext.get().get<SettingsStore>().settingsFlow.value.isAssistantArchived(id)
        }.getOrDefault(false)
    }

    private fun ensureChannels(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        val normal = NotificationChannelCompat
            .Builder(NotifyUserLimits.CHANNEL_NORMAL, NotificationManager.IMPORTANCE_DEFAULT)
            .setName("主动通知")
            .setDescription("它按你的明确要求发来的普通提醒；默认重要级别，不亮全屏")
            .setVibrationEnabled(false)
            .setShowBadge(true)
            .build()
        manager.createNotificationChannel(normal)
        val reminder = NotificationChannelCompat
            .Builder(NotifyUserLimits.CHANNEL_REMINDER, NotificationManager.IMPORTANCE_HIGH)
            .setName("主动通知 · 提醒")
            .setDescription("它按你的明确要求发来的重要提醒；高重要级别便于看见，但不使用全屏 Intent")
            .setVibrationEnabled(true)
            .setShowBadge(true)
            .build()
        manager.createNotificationChannel(reminder)
    }

    private fun buildNotification(
        context: Context,
        conversationId: String,
        request: NotifyUserRequest,
        notificationId: Int,
        nowMillis: Long,
    ): android.app.Notification {
        val isReminder = request.priority == NotifyUserPriority.REMINDER
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            buildOpenIntent(context, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, request.priority.channelId)
            .setSmallIcon(R.drawable.ic_stat_rikkahub)
            .setContentTitle(request.title)
            .setContentText(request.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(request.body))
            .setCategory(if (isReminder) NotificationCompat.CATEGORY_REMINDER else NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(if (isReminder) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setWhen(nowMillis)
            .setShowWhen(true)
            .setContentIntent(pendingIntent)
            // 注意：这里刻意不调用 setFullScreenIntent / setDefaults(DEFAULT_ALL)；
            // 普通消息只走 IMPORTANCE_DEFAULT 渠道，提醒也不用全屏样式。
            .build()
    }

    private fun buildOpenIntent(context: Context, conversationId: String): Intent {
        return if (conversationId.isNotBlank()) {
            conversationIntent(context, conversationId).setAction(ACTION_NOTIFY_USER_OPEN)
        } else {
            Intent(context, RouteActivity::class.java).apply {
                action = ACTION_NOTIFY_USER_OPEN
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }
    }

    private fun isAppForeground(): Boolean = runCatching {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }.getOrDefault(false)

    private fun isDndActive(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val filter = manager.currentInterruptionFilter
        filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
            filter == NotificationManager.INTERRUPTION_FILTER_ALARMS
    }.getOrDefault(false)

    private fun emitHint(request: NotifyUserRequest, reason: String) {
        NotifyUserHints.emit(NotifyUserHint(title = request.title, body = request.body, reason = reason))
    }

    private fun audit(
        context: Context,
        assistantId: String,
        conversationId: String,
        request: NotifyUserRequest,
        outcome: String,
        detail: String,
        notificationId: Int? = null,
    ) {
        NotifyUserPrefs.appendAudit(
            context,
            NotifyUserAuditEntry(
                at = System.currentTimeMillis(),
                title = NotifyUserPrefs.preview(request.title, 60),
                bodyPreview = NotifyUserPrefs.preview(request.body, 80),
                priority = request.priority.wireName,
                outcome = outcome,
                assistantId = assistantId,
                conversationId = conversationId,
                detail = detail,
                notificationId = notificationId,
            ),
        )
    }

    private fun localDayKey(nowMillis: Long): String {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMillis
        val month = (cal.get(Calendar.MONTH) + 1).toString().padStart(2, '0')
        val day = cal.get(Calendar.DAY_OF_MONTH).toString().padStart(2, '0')
        return "${cal.get(Calendar.YEAR)}-$month-$day"
    }

    private fun localMinuteOfDay(nowMillis: Long): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMillis
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    private fun formatMinute(minuteOfDay: Int): String {
        val h = ((minuteOfDay % 1440) + 1440) % 1440 / 60
        val m = ((minuteOfDay % 60) + 60) % 60
        return "${h.toString().padStart(2, '0')}:${m.toString().padStart(2, '0')}"
    }
}
