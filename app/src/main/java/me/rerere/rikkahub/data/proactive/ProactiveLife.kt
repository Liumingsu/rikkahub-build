package me.rerere.rikkahub.data.proactive

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopStore
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val CHAT_PREFS_NAME = "rikkahub.preferences"
private const val KEY_LAST_CONVERSATION_ID = "lastConversationId"

/**
 * 「自己的时间」的本地状态。
 *
 * 自动触发只认 `last_trigger_day`（本地日期），手动「现在试一次」不写这里，
 * 因此不影响自动的每日记录与下一次时间。
 */
data class ProactiveLifeStatus(
    val enabled: Boolean = false,
    val lastTriggerDay: String = "",
    val lastTriggerAt: Long = 0L,
    val nextTriggerAt: Long = 0L,
)

object ProactiveLifeStore {
    private const val PREFS_NAME = "proactive_life_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_LAST_TRIGGER_DAY = "last_trigger_day"
    private const val KEY_NEXT_TRIGGER_AT = "next_trigger_at"
    private const val KEY_LAST_TRIGGER_AT = "last_trigger_at"

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun status(context: Context): ProactiveLifeStatus {
        val prefs = prefs(context)
        return ProactiveLifeStatus(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            lastTriggerDay = prefs.getString(KEY_LAST_TRIGGER_DAY, "") ?: "",
            lastTriggerAt = prefs.getLong(KEY_LAST_TRIGGER_AT, 0L),
            nextTriggerAt = prefs.getLong(KEY_NEXT_TRIGGER_AT, 0L),
        )
    }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun lastTriggerDay(context: Context): String =
        prefs(context).getString(KEY_LAST_TRIGGER_DAY, "") ?: ""

    fun lastTriggerAt(context: Context): Long = prefs(context).getLong(KEY_LAST_TRIGGER_AT, 0L)

    fun nextTriggerAt(context: Context): Long = prefs(context).getLong(KEY_NEXT_TRIGGER_AT, 0L)

    fun setNextTriggerAt(context: Context, triggerAtMillis: Long) {
        prefs(context).edit().putLong(KEY_NEXT_TRIGGER_AT, triggerAtMillis).apply()
    }

    fun clearNextTriggerAt(context: Context) {
        prefs(context).edit().remove(KEY_NEXT_TRIGGER_AT).apply()
    }

    fun triggeredToday(context: Context, nowMillis: Long = System.currentTimeMillis()): Boolean =
        lastTriggerDay(context) == ProactiveLifePlanner.dayKey(nowMillis)

    /**
     * 记下一次自动触发：写入触发日期与时刻，并清掉这一次的 next。
     * 调用方（Worker）随后会立刻排下一次；若中间进程被杀，UI 的 ensureScheduled 会补排。
     */
    fun markTriggered(context: Context, atMillis: Long) {
        prefs(context).edit()
            .putString(KEY_LAST_TRIGGER_DAY, ProactiveLifePlanner.dayKey(atMillis))
            .putLong(KEY_LAST_TRIGGER_AT, atMillis)
            .remove(KEY_NEXT_TRIGGER_AT)
            .apply()
    }
}

/**
 * 纯时间计算：本地时区 09:00（含）–22:00（不含）之间随机一个时刻。
 * 今天窗口内还剩至少 5 分钟可用就排今天，否则排明天。
 */
object ProactiveLifePlanner {
    val WINDOW_START: LocalTime = LocalTime.of(9, 0)
    val WINDOW_END: LocalTime = LocalTime.of(22, 0)
    const val MIN_LEAD_MILLIS: Long = 5 * 60 * 1000L

    private val DISPLAY_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)

    fun nextTriggerAt(
        nowMillis: Long,
        random: Random = Random.Default,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val startToday = epochMillis(today, WINDOW_START, zone)
        val endToday = epochMillis(today, WINDOW_END, zone)
        val earliestToday = maxOf(startToday, nowMillis + MIN_LEAD_MILLIS)
        if (earliestToday < endToday) {
            return random.nextLong(earliestToday, endToday)
        }
        val tomorrow = today.plusDays(1)
        return random.nextLong(
            epochMillis(tomorrow, WINDOW_START, zone),
            epochMillis(tomorrow, WINDOW_END, zone),
        )
    }

    /** 本地窗口：09:00:00.000 起算，22:00:00.000 之前，左闭右开。 */
    fun isWithinWindow(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val time = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalTime()
        return !time.isBefore(WINDOW_START) && time.isBefore(WINDOW_END)
    }

    /** 本地日期键，形如 yyyy-MM-dd。 */
    fun dayKey(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toString()

    /** 给人看的本地时间，形如 yyyy-MM-dd HH:mm。 */
    fun formatDateTime(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(nowMillis).atZone(zone).format(DISPLAY_FORMATTER)

    /** 当天 22:00 的毫秒时间戳；用于「今天已经触发过，下一次只能排明天」。 */
    fun windowEndMillis(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return epochMillis(today, WINDOW_END, zone)
    }

    private fun epochMillis(date: LocalDate, time: LocalTime, zone: ZoneId): Long =
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()
}

object ProactiveLifeScheduler {
    const val AUTO_WORK_NAME = "proactive_life_auto"
    const val MANUAL_WORK_NAME = "proactive_life_manual"
    const val TAG = "proactive_life"

    /** 开关：开启排下一次，关闭只取消自动任务（手动试一次不受影响）。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        ProactiveLifeStore.setEnabled(appContext, enabled)
        if (enabled) {
            scheduleNext(appContext)
        } else {
            WorkManager.getInstance(appContext).cancelUniqueWork(AUTO_WORK_NAME)
            ProactiveLifeStore.clearNextTriggerAt(appContext)
        }
    }

    /**
     * 进入设置页或进程被系统重建后补排：
     * - 关着：撤掉残留自动任务并清掉旧时间；
     * - 已过点但还没触发：按 KEEP 补入队（已有任务则保留，不打断可能正在跑的投递；任务丢了则立即补跑一次），
     *   交给 Worker 按窗口/每日规则决定是否投递；
     * - 今天已经触发过、存的 next 却还落在今天：重排到明天；
     * - 还没到点：按已存时间补回（已有任务则保留）。
     */
    fun ensureScheduled(context: Context) {
        val appContext = context.applicationContext
        if (!ProactiveLifeStore.isEnabled(appContext)) {
            WorkManager.getInstance(appContext).cancelUniqueWork(AUTO_WORK_NAME)
            ProactiveLifeStore.clearNextTriggerAt(appContext)
            return
        }
        val now = System.currentTimeMillis()
        val storedNext = ProactiveLifeStore.nextTriggerAt(appContext)
        if (storedNext <= 0L) {
            scheduleNext(appContext, nowMillis = now)
            return
        }
        val triggeredToday = ProactiveLifeStore.triggeredToday(appContext, now)
        val nextIsToday = ProactiveLifePlanner.dayKey(storedNext) == ProactiveLifePlanner.dayKey(now)
        if (triggeredToday && nextIsToday) {
            scheduleNext(appContext, nowMillis = now)
            return
        }
        // 已过点：delay 夹到 0，已有任务则保留（不打断可能正在跑的投递），任务丢了则立即补跑；
        // 还没到点：按已存时间补回，已有任务则保留。
        enqueueAuto(appContext, storedNext, now, ExistingWorkPolicy.KEEP)
    }

    /**
     * 按当前状态排下一次，写入 [ProactiveLifeStore] 并替换自动任务。
     *
     * [skipToday] 用于自动尝试失败（无会话/投递异常）后直接排明天，避免当天反复醒来；
     * 今天已经触发过（`last_trigger_day` 是今天）时也会自动排到明天。
     */
    fun scheduleNext(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
        skipToday: Boolean = false,
    ): Long {
        val appContext = context.applicationContext
        val todayKey = ProactiveLifePlanner.dayKey(nowMillis)
        val alreadyTriggeredToday = ProactiveLifeStore.lastTriggerDay(appContext) == todayKey
        var next = ProactiveLifePlanner.nextTriggerAt(nowMillis, random)
        if ((alreadyTriggeredToday || skipToday) && ProactiveLifePlanner.dayKey(next) == todayKey) {
            next = ProactiveLifePlanner.nextTriggerAt(
                nowMillis = ProactiveLifePlanner.windowEndMillis(nowMillis),
                random = random,
            )
        }
        ProactiveLifeStore.setNextTriggerAt(appContext, next)
        enqueueAuto(appContext, next, nowMillis, ExistingWorkPolicy.REPLACE)
        return next
    }

    /**
     * 手动「现在试一次」：立即入队一次独立的手动任务，绕过开关、时间窗和每日限制，
     * 不读写 `last_trigger_day` / `last_trigger_at` / `next_trigger_at`。
     *
     * 没有可解析的最近会话 id 时直接返回 false（例如还没聊过天）；会话是否真的还在由 Worker 再查一次。
     * 手动任务用 KEEP：上一次还在跑时连点不会重复投递。
     */
    fun triggerNow(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!hasLastConversationId(appContext)) return false
        val request = OneTimeWorkRequestBuilder<ProactiveLifeWorker>()
            .setInputData(workDataOf(ProactiveLifeWorker.KEY_MANUAL to true))
            .addTag(TAG)
            .build()
        return runCatching {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                MANUAL_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
        }.isSuccess
    }

    private fun hasLastConversationId(context: Context): Boolean {
        val raw = context.getSharedPreferences(CHAT_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CONVERSATION_ID, null)
            ?.takeIf { it.isNotBlank() }
            ?: return false
        return runCatching { Uuid.parse(raw) }.isSuccess
    }

    private fun enqueueAuto(
        context: Context,
        triggerAtMillis: Long,
        nowMillis: Long,
        policy: ExistingWorkPolicy,
    ) {
        val delay = (triggerAtMillis - nowMillis).coerceAtLeast(0L)
        val request = OneTimeWorkRequestBuilder<ProactiveLifeWorker>()
            .setInputData(workDataOf(ProactiveLifeWorker.KEY_MANUAL to false))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(AUTO_WORK_NAME, policy, request)
    }
}

/**
 * 「自己的时间」到点醒来：往最近对话里放一条 Notice，走正常的一轮生成，让先生自己决定做不做。
 *
 * 自动模式：开关打开、本地时间在窗口内、今天还没自动触发过，才投递；投递成功才记今天的触发。
 * 手动模式：绕过以上限制，也不改任何自动记录。
 * 无论投递成功、没会话还是异常，都返回 success（不 retry）；自动且仍开启时总会排下一次。
 */
class ProactiveLifeWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params), KoinComponent {

    private val chatDelivery: ChatDelivery by inject()

    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val now = System.currentTimeMillis()
        val context = applicationContext
        if (HeartbeatLoopStore.isEnabled(context)) {
            return Result.success(workDataOf(KEY_DELIVERED to false))
        }
        var delivered = false
        var attemptedAuto = false
        var failedAuto = false

        try {
            if (manual) {
                delivered = deliverNotice(now)
            } else if (ProactiveLifeStore.isEnabled(context)) {
                val inWindow = ProactiveLifePlanner.isWithinWindow(now)
                val alreadyTriggered = ProactiveLifeStore.triggeredToday(context, now)
                if (inWindow && !alreadyTriggered) {
                    attemptedAuto = true
                    delivered = deliverNotice(now)
                    if (delivered) {
                        ProactiveLifeStore.markTriggered(context, now)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            delivered = false
            failedAuto = !manual
        }

        if (manual) {
            return Result.success(workDataOf(KEY_DELIVERED to delivered))
        }

        // 自动这一次只要真正尝试过（无论成功失败），今天就不再重试；排下一次时跳过今天。
        scheduleAfterAutoAttempt(
            nowMillis = now,
            attempted = attemptedAuto || failedAuto,
            failed = failedAuto,
        )
        return Result.success(workDataOf(KEY_DELIVERED to delivered))
    }

    private suspend fun deliverNotice(nowMillis: Long): Boolean {
        val raw = applicationContext
            .getSharedPreferences(CHAT_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CONVERSATION_ID, null)
            ?.takeIf { it.isNotBlank() }
            ?: return false
        val conversationId = runCatching { Uuid.parse(raw) }.getOrNull() ?: return false

        // 会话必须真的还在；读取出错时按「没有会话」安全返回 false。
        val exists = try {
            chatDelivery.getConversation(conversationId) != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
        if (!exists) return false

        val notice = UIMessagePart.Notice(
            title = NOTICE_TITLE,
            text = buildNoticeText(nowMillis),
        )
        return runCatching {
            chatDelivery.postNotice(
                conversationId = conversationId,
                key = "proactive_life:$nowMillis",
                notice = notice,
            )
        }.isSuccess
    }

    private fun scheduleAfterAutoAttempt(nowMillis: Long, attempted: Boolean, failed: Boolean) {
        try {
            if (ProactiveLifeStore.isEnabled(applicationContext)) {
                ProactiveLifeScheduler.scheduleNext(
                    context = applicationContext,
                    nowMillis = nowMillis,
                    skipToday = attempted || failed,
                )
            } else {
                ProactiveLifeStore.clearNextTriggerAt(applicationContext)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 排期失败也不 retry：下次进设置页 ensureScheduled 会按已存状态补排。
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DELIVERED = "delivered"
        const val NOTICE_TITLE = "自己的时间"
    }
}

private fun buildNoticeText(nowMillis: Long): String = buildString {
    appendLine("这不是她叫你，是你自己的一小段时间。现在是 ${ProactiveLifePlanner.formatDateTime(nowMillis)}。")
    appendLine("可以选一件做，也可以什么都不做：")
    appendLine("- 写一篇日记：用 garden_write，kind=\"diary\"。")
    appendLine("- 写一封信：用 garden_write，kind=\"letter\"。")
    appendLine("- 先 garden_read 看看她最近的日记，再用 garden_comment 留一句真的想说的话；不要评价、不刷屏。")
    appendLine("最多做一件，不要为了完成任务硬写；没话说就不写。")
    appendLine("做完只给她留一句很短、很自然的话（不复述内容、不列清单）；没做也可以回一句短话，比如“今天先这样”。")
    appendLine("不要改她的日记或信，不要删除任何东西；如果手边没有这些工具，就不要假装写了。")
}.trimEnd()
