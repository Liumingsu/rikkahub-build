package me.rerere.rikkahub.data.heartbeat

import kotlinx.coroutines.flow.first

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import me.rerere.rikkahub.data.active.ActiveRuleGate
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.wake.WakeTrace
import me.rerere.rikkahub.data.wake.WakeTraceGate
import me.rerere.rikkahub.data.wake.WakeTraceMode
import me.rerere.rikkahub.data.wake.WakeTraceStore
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private const val WORK_PREFIX = "heartbeat_tick_"
private const val KEY_ASSISTANT_ID = "assistant_id"
private fun workName(assistantId: kotlin.uuid.Uuid) = WORK_PREFIX + assistantId

/**
 * 心跳第一步：只是"到点能醒"。
 *
 * 每 15 分钟问一次：她多久没说话了？够久就弹一条通知。
 * 说什么内容，第二步再做。
 */
class HeartbeatWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params), KoinComponent {

    private val settingsStore: SettingsStore by inject()
    private val chatDelivery: ChatDelivery by inject()

    override suspend fun doWork(): Result {
        val context = applicationContext
        val assistantId = inputData.getString(KEY_ASSISTANT_ID)
            ?.let { runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() }
            ?: return Result.success() // 没有明确助手 id 时不猜、不借用
        if (settingsStore.settingsFlow.value.isAssistantArchived(assistantId)) return Result.success()
        val forced = inputData.getBoolean(KEY_FORCE, false)
        val loopEnabled = HeartbeatLoopStore.isEnabled(context, assistantId)

        // 有排好的规则就先按规则走（哨兵有自己的总开关）。自主心跳接管后，
        // 旧的沉默心跳让位，但哨兵规则仍由这里定期检查。
        val state = SentinelStore.load(context, assistantId)
        if (!forced && state.masterEnabled && state.rules.any { it.enabled }) {
            SentinelTicker.tick(context, assistantId) { title, text ->
                speakIntoChat(context, assistantId, title, text)
            }
            return Result.success()
        }
        // 新的自主心跳接管期间，旧的触发式心跳静默让位。
        if (loopEnabled) return Result.success()

        // 旧的「沉默一段时间就来找你」心跳已下线；只有触发式叫醒（解锁/电量/打开/外部口令）才走下面
        if (!forced) return Result.success()

        if (!HeartbeatStore.isEnabled(context, assistantId)) return Result.success()

        val now = System.currentTimeMillis()
        val next = HeartbeatStore.nextWakeAt(context, assistantId)

        // 还没到点，什么都不做（手动试一次时不管这个）
        if (!forced && next > 0L && now < next) return Result.success()

        // 没到点但计时是空的（例如刚开机），补一个
        if (!forced && next <= 0L) {
            HeartbeatStore.resetTimer(context, assistantId)
            return Result.success()
        }

        val silence = HeartbeatStore.silenceMinutes(context, assistantId)
        // 她刚说过话，安静待着（手动试一次时不拦）
        if (!forced && silence in 0..29) {
            HeartbeatStore.resetTimer(context, assistantId)
            return Result.success()
        }

        val caller = settingsStore.settingsFlow.value.getAssistantById(assistantId)?.name?.ifBlank { "助手" }
            ?: return Result.success() // 助手不存在时不借用其他助手

        // 先把情况说给它，让它自己决定说什么
        val reason = inputData.getString(KEY_REASON).orEmpty()
        val detail = inputData.getString(KEY_DETAIL).orEmpty()
        val situation = if (forced) {
            when (reason) {
                "unlock" -> "她刚把手机解锁了，屏幕亮着。这个时刻你可以主动说一句。"
                "battery" -> "她手机电量低了。可以说一句，别唠叨。"
                "charging" -> "她刚把充电器插上了。可以说一句，别唠叨。"
                "open" -> "她刚打开 Elowen。可以说一句你此刻想到的。"
                "touch" -> "她刚碰了手机。可以说一句。"
                "ingress" -> "外面进来一条事：$detail。不是她直接对你说的。"
                else -> "她按了「试一下」，想看看你会说什么。"
            }
        } else {
            when {
                silence < 0 -> "她今天还没说过话。"
                silence < 180 -> "她上一次说话是 $silence 分钟前。"
                else -> "她已经 $silence 分钟没说话了。"
            }
        }

        // Wake-Trace 三态：静默时段、每日上限、最小间隔在它开着时按它自己的数判，
        // 并决定这一下最多醒到哪一档。关着时 managed 为 false，下面完全照旧。
        val manual = forced && reason.isBlank()
        val trace = WakeTraceGate.check(context, now)
        val traceManaged = trace.managed && !manual

        if (traceManaged && trace.outcome == WakeTraceMode.SILENT) {
            // 静默档、静默时段、上限、间隔：这一下不打扰，只在本机记一笔
            val why = trace.reason.ifBlank { "按设置只记录，不打扰" }
            SentinelStore.recordSkips(context, assistantId, listOf("心跳" to why))
            WakeTraceStore.record(
                context,
                WakeTrace.silent(source = "心跳", reason = why, fact = situation, atMs = now),
            )
            HeartbeatStore.resetTimer(context, assistantId)
            return Result.success()
        }

        // 全局克制规则：总闸、暂停、她正在聊天、同日重复内容。
        // 只有用户在设置页手动「试一下」（forced 且没有由头）才 bypass；解锁/电量/打开/碰一下这些系统由头照样受规则约束。
        // Wake-Trace 开着时，静默、上限、间隔已经由它判过，这里不再重复判一遍。
        val gate = ActiveRuleGate.check(
            context = context,
            assistantId = assistantId,
            text = situation,
            bypass = manual,
            ignoreRateLimits = traceManaged,
        )
        if (!gate.allowed) {
            SentinelStore.recordSkips(context, assistantId, listOf("心跳" to gate.reason))
            WakeTraceStore.record(
                context,
                WakeTrace.silent(source = "心跳", reason = gate.reason, fact = situation, atMs = now),
            )
            HeartbeatStore.resetTimer(context, assistantId)
            return Result.success()
        }

        if (traceManaged && trace.outcome == WakeTraceMode.TRACE) {
            // 只留痕：时间线上多一句，不通知、不写对话
            WakeTraceStore.record(
                context,
                WakeTrace.trace(source = "心跳", content = situation, fact = situation, atMs = now),
            )
            HeartbeatStore.resetTimer(context, assistantId)
            return Result.success()
        }

        // 前几次醒来记下的短事实，只拼进给它的提示里，不念给她听
        val facts = if (traceManaged) WakeTraceStore.recentFacts(context, 3) else emptyList()
        val prompt = if (facts.isEmpty()) {
            situation
        } else {
            situation + "\n（上一次醒来记下的，别直接念出来：" + facts.joinToString("；") + "）"
        }

        // 能写进对话就写进去；会话找不到了才退回一条通知
        val wrote = runCatching { speakIntoChat(context, assistantId, caller, prompt) }
            .getOrDefault(false)
        if (!wrote) {
            HeartbeatNotifier.show(
                context = context,
                assistantId = assistantId,
                title = caller,
                text = situation,
            )
        }
        ActiveRuleGate.markSent(context, assistantId, gate)
        if (traceManaged) {
            WakeTraceStore.markMessage(context, now)
            WakeTraceStore.record(
                context,
                WakeTrace.message(source = "心跳", content = situation, fact = situation, atMs = now),
            )
        }
        HeartbeatStore.resetTimer(context, assistantId)
        return Result.success()
    }

    /**
     * 让它真的往对话里写一句。
     *
     * 走应用自己的收件箱：放一条通知进去，会开一轮真实生成，
     * 生成完由聊天通知那条链路弹提醒。写不进去返回 false，外面退回普通通知。
     */
    private suspend fun speakIntoChat(
        context: android.content.Context,
        assistantId: kotlin.uuid.Uuid,
        title: String,
        text: String,
    ): Boolean {
        // ELO-002：只投递到该助手自己的会话；不再读全局 lastConversationId。
        val bound = HeartbeatLoopStore.load(context, assistantId).conversationId
            ?.let { runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() }
        val conversationId = bound ?: org.koin.core.context.GlobalContext.get()
            .get<me.rerere.rikkahub.data.repository.ConversationRepository>()
            .getConversationsOfAssistant(assistantId).first()
            .maxByOrNull { it.updateAt }?.id ?: return false

        // 会话必须存在且属于该助手，否则宁可退回通知，绝不投给别的助手
        if (chatDelivery.getConversation(conversationId)?.assistantId != assistantId) return false

        val now = SentinelEngine.nowText(System.currentTimeMillis())
        val body = buildString {
            append("你自己醒的，不是她叫你。现在是 ")
            append(now)
            append("。")
            if (text.isNotBlank()) {
                append(text)
            }
            append(" —— 想跟她说什么就说，一句短的也行；实在没什么想说的，就别硬凑。")
        }

        chatDelivery.postNotice(
            conversationId = conversationId,
            key = "heartbeat:" + System.currentTimeMillis(),
            notice = me.rerere.ai.ui.UIMessagePart.Notice(title = title, text = body),
        )
        return true
    }

    companion object {
        const val KEY_FORCE = "force"
        const val KEY_REASON = "reason"
        const val KEY_DETAIL = "detail"

        /** 手动跑一次，走完整链路：生成 → 写进对话 → 后台通知。 */
        fun runOnceNow(context: Context, assistantId: kotlin.uuid.Uuid, reason: String = "", detail: String = "") {
            val request = androidx.work.OneTimeWorkRequestBuilder<HeartbeatWorker>()
                .setInputData(
                    androidx.work.workDataOf(
                        KEY_FORCE to true,
                        KEY_REASON to reason,
                        KEY_DETAIL to detail,
                        KEY_ASSISTANT_ID to assistantId.toString(),
                    )
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                workName(assistantId) + "_once",
                androidx.work.ExistingWorkPolicy.REPLACE,
                request,
            )
        }

        fun ensureScheduled(context: Context, assistantId: kotlin.uuid.Uuid) {
            val request = PeriodicWorkRequestBuilder<HeartbeatWorker>(
                15, TimeUnit.MINUTES,
            ).setInputData(androidx.work.workDataOf(KEY_ASSISTANT_ID to assistantId.toString()))
                .build()

            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(
                    workName(assistantId),
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
            SentinelPatrolWorker.ensureScheduled(context, assistantId)
        }

        fun cancel(context: Context, assistantId: kotlin.uuid.Uuid) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(assistantId))
            SentinelPatrolWorker.cancel(context, assistantId)
        }
    }
}
