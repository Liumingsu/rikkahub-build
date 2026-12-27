package me.rerere.rikkahub.data.schedule

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.active.ActiveRuleStore
import me.rerere.rikkahub.data.ai.ChatDelivery
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/**
 * 「给未来的指令」和「约定」共用的本地 Worker：
 *  - 一次性：沿用旧行为，到点把 notice 写进当时的会话；找不到会话就发系统通知。失败不回滚、不重复。
 *  - 约定：回到创建时绑定的原会话、继承原助手；先过总开关/静默/每日上限（手动「立即执行」除外），
 *    成功/失败/跳过都写入幂等触发记录，然后安排下一次或按到期动作停用。
 */
class FutureInstructionWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params), KoinComponent {

    private val chatDelivery: ChatDelivery by inject()

    override suspend fun doWork(): Result {
        val context = applicationContext
        val id = inputData.getString(KEY_ITEM_ID) ?: return Result.success()
        val forced = inputData.getBoolean(KEY_FORCE, false)
        val recover = inputData.getBoolean(KEY_RECOVER, false)

        // 占用失败 = 这个触发点已经结算过、未到点、或已到期/次数用尽；直接成功退出，绝不重试轰炸。
        val claim = FutureInstructionStore.claim(
            context = context,
            id = id,
            forced = forced,
            recover = recover,
        ) ?: return Result.success()

        val item = claim.item
        if (!claim.isAgreement) {
            val delivery = deliverOnce(context, item)
            FutureInstructionStore.setDelivery(context, item.id, delivery)
            return Result.success()
        }
        handleAgreement(context, item, claim)
        return Result.success()
    }

    private suspend fun handleAgreement(context: Context, item: FutureInstruction, claim: InstructionClaim) {
        val rule = item.agreement ?: return
        val now = System.currentTimeMillis()

        // 定时触发才受总开关/静默/每日上限约束；用户点「立即执行」是明确的一次性人工操作，直接放行。
        if (!claim.manual) {
            val active = ActiveRuleStore.load(context)
            val decision = AgreementGate.check(
                globalEnabled = active.settings.enabled,
                globalQuietStart = active.settings.quietStart,
                globalQuietEnd = active.settings.quietEnd,
                globalPausedUntilMs = active.settings.pausedUntilMs,
                dailyLimit = active.settings.dailyLimit,
                sentToday = ActiveRuleStore.sentToday(active, now),
                rule = rule,
                nowMs = now,
            )
            if (!decision.allowed) {
                FutureInstructionStore.finishAgreementRun(
                    context = context,
                    claim = claim,
                    status = AgreementRunStatus.SKIPPED,
                    delivery = FutureInstructionDelivery.NONE,
                    reason = decision.reason,
                    now = now,
                )
                return
            }
        }

        val outcome = deliverAgreement(context, item, claim)
        // 用投递完成后的时间结算与重算下次：慢投递（例如几十秒）跨过的触发点不应再补跑一次。
        val finishedAt = System.currentTimeMillis()
        if (outcome.delivery == FutureInstructionDelivery.CHAT || outcome.delivery == FutureInstructionDelivery.NOTIFICATION) {
            FutureInstructionStore.finishAgreementRun(
                context = context,
                claim = claim,
                status = AgreementRunStatus.SUCCESS,
                delivery = outcome.delivery,
                reason = AgreementReasons.OK,
                now = finishedAt,
            )
            if (!claim.manual) FutureInstructionStore.markDailySent(context, item, finishedAt)
        } else {
            FutureInstructionStore.finishAgreementRun(
                context = context,
                claim = claim,
                status = AgreementRunStatus.FAILED,
                delivery = FutureInstructionDelivery.FAILED,
                reason = outcome.reason.ifBlank { AgreementReasons.DELIVERY_FAILED },
                now = finishedAt,
            )
        }
    }

    private data class DeliveryOutcome(
        val delivery: FutureInstructionDelivery,
        val reason: String = AgreementReasons.OK,
    )

    /** 一次性：找不到原会话就退回当时的 lastConversationId（旧行为）；再不行发系统通知。 */
    private suspend fun deliverOnce(context: Context, item: FutureInstruction): FutureInstructionDelivery {
        if (deliverOnceToChat(context, item)) return FutureInstructionDelivery.CHAT
        if (notifyBySystem(context, item)) return FutureInstructionDelivery.NOTIFICATION
        return FutureInstructionDelivery.FAILED
    }

    private suspend fun deliverOnceToChat(context: Context, item: FutureInstruction): Boolean {
        val rawId = item.conversationId
            ?: context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_CONVERSATION_ID, null)
            ?: return false
        val conversationId = runCatching { Uuid.parse(rawId) }.getOrNull() ?: return false
        val conversation = runCatching { chatDelivery.getConversation(conversationId) }.getOrNull() ?: return false
        val notice = UIMessagePart.Notice(
            title = item.title.ifBlank { "给未来的指令" },
            text = item.instruction,
        )
        return runCatching {
            chatDelivery.postNotice(conversationId, "future_instruction:${item.id}", notice)
        }.isSuccess
    }

    /**
     * 约定：只回到创建时绑定的原会话，不换成别的会话/助手。
     * 原会话已不存在时不乱投到别处，退回系统通知；通知也不可用才算 FAILED。
     */
    private suspend fun deliverAgreement(
        context: Context,
        item: FutureInstruction,
        claim: InstructionClaim,
    ): DeliveryOutcome {
        val rawId = item.conversationId
        if (!rawId.isNullOrBlank()) {
            val conversationId = runCatching { Uuid.parse(rawId) }.getOrNull()
            val conversation = conversationId?.let {
                runCatching { chatDelivery.getConversation(it) }.getOrNull()
            }
            if (conversationId != null && conversation != null) {
                // 崩溃恢复可能重入同一个 CLAIMED 触发点：若这条通知上次已经写进原会话（只是没来得及结算），
                // 直接按成功结算，不再重复投递；同一触发点只让用户收到一次。
                val alreadyDelivered = conversation.messageNodes.any { node ->
                    node.messages.any { message ->
                        message.parts.any { part ->
                            part is UIMessagePart.Notice &&
                                AgreementToolPolicy.parseMarker(part.metadata)?.triggerKey == claim.triggerKey
                        }
                    }
                }
                if (alreadyDelivered) return DeliveryOutcome(FutureInstructionDelivery.CHAT)
                val notice = UIMessagePart.Notice(
                    title = item.title.ifBlank { "约定" },
                    text = item.instruction,
                    // 隐藏白名单标记：不写进 text，模型正文保持干净；ChatToolFactory 装配工具时读回。
                    metadata = AgreementToolPolicy.noticeMetadata(
                        agreementId = item.id,
                        triggerKey = claim.triggerKey,
                        allowedTools = item.agreement?.allowedTools,
                    ),
                )
                // key 按触发点区分：不同触发点是不同的消息；同一触发点重复入队只会原地替换同一条。
                val posted = runCatching {
                    chatDelivery.postNotice(conversationId, "future_instruction:${claim.triggerKey}", notice)
                }.isSuccess
                if (posted) return DeliveryOutcome(FutureInstructionDelivery.CHAT)
            }
        }
        if (notifyBySystem(context, item)) return DeliveryOutcome(FutureInstructionDelivery.NOTIFICATION)
        return DeliveryOutcome(
            delivery = FutureInstructionDelivery.FAILED,
            reason = if (rawId.isNullOrBlank()) AgreementReasons.ORIGIN_MISSING else AgreementReasons.DELIVERY_FAILED,
        )
    }

    private fun notifyBySystem(context: Context, item: FutureInstruction): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return runCatching {
            val intent = Intent(context, RouteActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_BASE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = FutureInstructionStore.titleOf(item)
            val notification = NotificationCompat.Builder(context, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(item.instruction)
                .setStyle(NotificationCompat.BigTextStyle().bigText(item.instruction))
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            manager.notify(NOTIFICATION_ID_BASE + (item.id.hashCode() and 0x7fffffff) % 1000, notification)
        }.isSuccess
    }

    companion object {
        const val KEY_ITEM_ID = "future_instruction_item_id"
        const val KEY_FORCE = "future_instruction_force"
        const val KEY_RECOVER = "future_instruction_recover"
        private const val PREFS_NAME = "rikkahub.preferences"
        private const val KEY_LAST_CONVERSATION_ID = "lastConversationId"
        private const val NOTIFICATION_ID_BASE = 4200
        const val TAG = "future_instruction"

        private fun workName(id: String): String = "future_instruction_$id"

        /** 按条目的 nextTriggerAt（没有则 triggerAt）安排下一次；非 PENDING 一律撤掉任务。 */
        fun schedule(context: Context, item: FutureInstruction) {
            if (item.status != FutureInstructionStatus.PENDING) {
                cancel(context, item.id)
                return
            }
            val next = item.nextTriggerAt ?: item.triggerAt
            val delay = (next - System.currentTimeMillis()).coerceAtLeast(0L)
            enqueue(context, item.id, delay, force = false, recover = false)
        }

        private fun enqueue(context: Context, id: String, delayMs: Long, force: Boolean, recover: Boolean) {
            val request = OneTimeWorkRequestBuilder<FutureInstructionWorker>()
                .setInputData(workDataOf(
                    KEY_ITEM_ID to id,
                    KEY_FORCE to force,
                    KEY_RECOVER to recover,
                ))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(TAG)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context, id: String) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        }

        /**
         * 启动时重排全部条目：
         *  - 待触发一次性：按 triggerAt 排；已 FIRED 但触发记录还是 CLAIMED 的（上次进程被杀）立即恢复投递。
         *  - 待触发约定：有进行中的 CLAIMED 记录 → 立即恢复同一个触发点；否则按 nextTriggerAt 排；
         *    两者都没有 → 从当前时刻重算或按到期动作停用。
         *  - 已暂停/已取消/已结算：清掉残留任务。
         */
        fun rescheduleAll(context: Context) {
            FutureInstructionStore.all(context).forEach { item ->
                runCatching {
                    when (item.status) {
                        FutureInstructionStatus.PENDING -> {
                            if (item.isAgreement) {
                                if (item.runs.lastOrNull()?.status == AgreementRunStatus.CLAIMED) {
                                    enqueue(context, item.id, 0L, force = false, recover = true)
                                } else if (item.nextTriggerAt != null) {
                                    schedule(context, item)
                                } else {
                                    FutureInstructionStore.recoverSchedule(context, item.id)
                                }
                            } else {
                                schedule(context, item)
                            }
                        }

                        FutureInstructionStatus.FIRED -> {
                            if (item.runs.lastOrNull()?.status == AgreementRunStatus.CLAIMED) {
                                enqueue(context, item.id, 0L, force = false, recover = true)
                            } else {
                                cancel(context, item.id)
                            }
                        }

                        else -> cancel(context, item.id)
                    }
                }
            }
        }

        /**
         * 「现在试一下 / 立即执行」：立即排一次强制任务。
         * 只接受 PENDING 条目（已暂停的约定要先恢复；一次性已触发/取消的不再重跑）。
         */
        fun triggerNow(context: Context, id: String): Boolean {
            val item = FutureInstructionStore.get(context, id) ?: return false
            if (item.status != FutureInstructionStatus.PENDING) return false
            enqueue(context, id, 0L, force = true, recover = false)
            return true
        }
    }
}
