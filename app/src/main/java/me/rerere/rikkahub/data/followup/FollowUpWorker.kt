package me.rerere.rikkahub.data.followup

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.active.ActiveRuleStore
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.schedule.AgreementGate
import me.rerere.rikkahub.data.schedule.AgreementRepeat
import me.rerere.rikkahub.data.schedule.AgreementRule
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.uuid.Uuid

/** 手动与自动任务共用一把进程内锁，避免同时给同一条待续发两次 Notice 或把次数加两遍。 */
private val followUpDeliverMutex = Mutex()

/**
 * 主动跟进的定时器与执行器。
 *
 * 自动任务每天最多尝试一次，且会先过全局主动消息闸门；手动任务只处理最早的一条待续，
 * 绕过开关、时间和全局闸门，但同样只回原会话，不跑到别的对话里。
 */
object FollowUpScheduler {
    const val AUTO_WORK_NAME = "follow_up_auto"
    const val MANUAL_WORK_NAME = "follow_up_manual"
    const val TAG = "follow_up"

    private fun nextDelayMs(context: Context, nowMillis: Long): Long? {
        val next = FollowUpPlanner.nextAutoRunAt(
            state = FollowUpStore.load(context),
            nowMillis = nowMillis,
            zone = ZoneId.systemDefault(),
            random = Random.Default,
        ) ?: return null
        return (next - nowMillis).coerceAtLeast(0L)
    }

    private fun request(manual: Boolean, delayMs: Long): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<FollowUpWorker>()
            .setInputData(workDataOf(FollowUpWorker.KEY_MANUAL to manual))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .addTag(TAG)
            .build()

    /**
     * 用户切换开关：打开就排下一次，关闭只停自动任务（已经点下的手动任务仍会把那一次做完）。
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        FollowUpStore.setEnabled(app, enabled)
        if (enabled) reschedule(app) else cancelAuto(app)
    }

    /** 清单或开关变化后重排自动任务；已到期的待续会立即醒来，由 Worker 再判闸门。 */
    fun reschedule(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val delay = nextDelayMs(app, nowMillis)
        if (delay == null) {
            cancelAuto(app)
            return
        }
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                AUTO_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request(manual = false, delayMs = delay),
            )
        }
    }

    /** 开机/进程启动时补排：已有任务就保持，不把好好的定时重置掉。 */
    fun ensureScheduled(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val delay = nextDelayMs(app, nowMillis)
        if (delay == null) {
            cancelAuto(app)
            return
        }
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                AUTO_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request(manual = false, delayMs = delay),
            )
        }
    }

    private fun cancelAuto(context: Context) {
        runCatching { WorkManager.getInstance(context.applicationContext).cancelUniqueWork(AUTO_WORK_NAME) }
    }

    /**
     * 设置里的「现在跟进一次」/ 工具测试用：不开自动也能试；没有待续时不排任务。
     */
    fun triggerNow(context: Context): Boolean {
        val app = context.applicationContext
        if (FollowUpStore.pending(app).isEmpty()) return false
        val work = OneTimeWorkRequestBuilder<FollowUpWorker>()
            .setInputData(workDataOf(FollowUpWorker.KEY_MANUAL to true))
            .addTag(TAG)
            .build()
        return runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork(
                MANUAL_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                work,
            )
            true
        }.getOrDefault(false)
    }
}

class FollowUpWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {
    private val chatDelivery: ChatDelivery by inject()

    override suspend fun doWork(): Result {
        if (HeartbeatLoopStore.isEnabled(applicationContext)) {
            return Result.success(workDataOf(KEY_DELIVERED to false))
        }
        return followUpDeliverMutex.withLock {
            val manual = inputData.getBoolean(KEY_MANUAL, false)
            try {
                val delivered = if (manual) deliverManual() else runAuto()
                Result.success(workDataOf(KEY_DELIVERED to delivered))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                if (!manual) {
                    // 意外崩溃也算这一天已经醒过，避免 WorkManager 以 Success 反复立即重排、无限循环。
                    val now = System.currentTimeMillis()
                    runCatching { FollowUpStore.markAutoAttempt(applicationContext, now) }
                }
                Result.success(workDataOf(KEY_DELIVERED to false))
            } finally {
                runCatching {
                    FollowUpScheduler.reschedule(applicationContext)
                }
            }
        }
    }

    private suspend fun deliverManual(): Boolean {
        val app = applicationContext
        val item = FollowUpPlanner.pickAnyPending(FollowUpStore.load(app).items) ?: return false
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        return when (val result = deliverNotice(item, now, zone)) {
            is DeliveryResult.Delivered -> {
                FollowUpStore.recordDelivered(app, item.id, now, zone)
                ActiveRuleStore.markSent(app, "followup:${item.id}", now)
                true
            }
            is DeliveryResult.ConversationMissing -> {
                FollowUpStore.stop(app, item.id, now, "原对话找不到了，这件事先停在这里")
                false
            }
            is DeliveryResult.Failed -> {
                FollowUpStore.recordFailed(app, item.id, now, result.reason, zone)
                false
            }
        }
    }

    private suspend fun runAuto(): Boolean {
        val app = applicationContext
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val state = FollowUpStore.load(app)
        if (!state.enabled) return false
        if (state.lastAutoDay == FollowUpPlanner.dayKey(now, zone)) return false
        val item = FollowUpPlanner.pickDue(state.items, now) ?: return false

        val active = ActiveRuleStore.load(app)
        val decision = AgreementGate.check(
            globalEnabled = active.settings.enabled,
            globalQuietStart = active.settings.quietStart,
            globalQuietEnd = active.settings.quietEnd,
            globalPausedUntilMs = active.settings.pausedUntilMs,
            dailyLimit = active.settings.dailyLimit,
            sentToday = ActiveRuleStore.sentToday(active, now),
            rule = AgreementRule(
                repeat = AgreementRepeat.DAILY,
                startDate = "",
                timeOfDayMinutes = 0,
            ),
            nowMs = now,
            zone = zone,
        )
        if (!decision.allowed) {
            // 被总闸、静默、暂停或每日上限挡下时不算一次尝试，顺延到下一个自动窗口。
            val next = FollowUpPlanner.nextAutoWindowAfter(now, zone)
            FollowUpStore.defer(app, item.id, next, decision.reason)
            return false
        }
        if (active.settings.skipNextOnce) {
            // 全局的「跳过下一次主动消息」先由主动跟进兑现，并立刻恢复，不然会被下一次心跳误用。
            ActiveRuleStore.update(app) { it.copy(settings = it.settings.copy(skipNextOnce = false)) }
            val next = FollowUpPlanner.nextAutoWindowAfter(now, zone)
            FollowUpStore.defer(app, item.id, next, "你选择了跳过下一次主动消息")
            return false
        }
        val chattingWindow = active.settings.chattingWindowMinutes
        val lastUser = HeartbeatStore.lastUserMessageAt(app)
        if (chattingWindow > 0 && lastUser > 0L && now - lastUser < chattingWindow * 60_000L) {
            // AgreementGate 是给明确的「约定」用的，不管正在聊天；主动跟进属于更轻的主动消息，沿用全局降噪。
            val next = FollowUpPlanner.nextAutoWindowAfter(now, zone)
            FollowUpStore.defer(app, item.id, next, "她正在聊天（${chattingWindow} 分钟内说过话）")
            return false
        }

        val result = deliverNotice(item, now, zone)
        when (result) {
            is DeliveryResult.Delivered -> {
                FollowUpStore.recordDelivered(app, item.id, now, zone)
                ActiveRuleStore.markSent(app, "followup:${item.id}", now)
            }
            is DeliveryResult.ConversationMissing -> {
                FollowUpStore.stop(app, item.id, now, "原对话找不到了，这件事先停在这里")
            }
            is DeliveryResult.Failed -> {
                FollowUpStore.recordFailed(app, item.id, now, result.reason, zone)
            }
        }
        // 真正尝试过（投递成功、原会话没了或投递失败）才算今天这一次；闸门拒绝在上面已顺延。
        FollowUpStore.markAutoAttempt(app, now, zone)
        return result is DeliveryResult.Delivered
    }

    private suspend fun deliverNotice(item: FollowUpItem, now: Long, zone: ZoneId): DeliveryResult {
        val conversationId = runCatching { Uuid.parse(item.conversationId) }.getOrNull()
            ?: return DeliveryResult.ConversationMissing
        val exists = try {
            chatDelivery.getConversation(conversationId) != null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return DeliveryResult.Failed("读取原对话失败：${t.message.orEmpty().take(80)}")
        }
        if (!exists) return DeliveryResult.ConversationMissing

        val notice = UIMessagePart.Notice(
            title = NOTICE_TITLE,
            text = buildNoticeText(item, now, zone),
        )
        return try {
            chatDelivery.postNotice(
                conversationId = conversationId,
                key = "follow_up:${item.id}:${item.attempts + 1}",
                notice = notice,
            )
            DeliveryResult.Delivered
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            DeliveryResult.Failed("投递失败：${t.message.orEmpty().take(80)}")
        }
    }

    private fun buildNoticeText(item: FollowUpItem, now: Long, zone: ZoneId): String = buildString {
        appendLine("这不是她新发来的消息，是你和她之前约好的一次主动跟进。现在是 ${FollowUpPlanner.formatDateTime(now, zone)}。")
        if (item.quote.isNotBlank()) {
            appendLine("当时她说：「${item.quote}」")
        }
        appendLine("你想回来问的是：${item.question}")
        appendLine("这是第 ${item.attempts + 1} 次回来问，最多 ${FollowUpPlanner.MAX_ATTEMPTS} 次。")
        appendLine("先看这段对话里她后来有没有说过相关的话；手边有工具就查一查，没有或查不到就老实说没查到，不要编。")
        appendLine("回来轻轻问一句就好。如果这件事她已经说过不用再提、或者已经解决了，就把这条待续结束掉；这次提醒本身不算她回答，别只因为被提醒就结束。")
    }.trimEnd()

    private sealed interface DeliveryResult {
        data object Delivered : DeliveryResult
        data object ConversationMissing : DeliveryResult
        data class Failed(val reason: String) : DeliveryResult
    }

    companion object {
        const val KEY_MANUAL = "manual"
        const val KEY_DELIVERED = "delivered"
        const val NOTICE_TITLE = "之前约好的跟进"
    }
}
