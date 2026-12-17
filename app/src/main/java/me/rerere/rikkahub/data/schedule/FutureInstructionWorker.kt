package me.rerere.rikkahub.data.schedule

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.service.ChatService
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * 「给未来的指令」到点执行的那一步。
 *
 * 先试写进对话：用应用自己的收件箱放一条 Notice，空闲时会开一轮真实生成，
 * 助手直接把这条指令接了（和心跳同一个机制，能自动接话）。
 * 会话找不到/写不进去时退回一条高优先级系统通知，至少不会漏。
 * 两条路都不通（比如连通知权限都没有）就记 FAILED，页面里能看到。
 *
 * 去重：先 [FutureInstructionStore.claim]（PENDING→FIRED）再投递，
 * 同一个 worker 被重复调度也不会同一条触发两次。
 */
class FutureInstructionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params), KoinComponent {

    private val chatService: ChatService by inject()

    override suspend fun doWork(): Result {
        val context = applicationContext
        val id = inputData.getString(KEY_ITEM_ID) ?: return Result.success()
        val item = FutureInstructionStore.get(context, id) ?: return Result.success()
        if (item.status != FutureInstructionStatus.PENDING) return Result.success()

        val forced = inputData.getBoolean(KEY_FORCE, false)
        if (!forced && System.currentTimeMillis() + 1_000L < item.triggerAt) {
            // 偶尔会比预定时间早醒一小会儿：过会儿再来
            return Result.retry()
        }

        val claimed = FutureInstructionStore.claim(context, id) ?: return Result.success()
        val delivery = deliver(claimed)
        FutureInstructionStore.setDelivery(context, id, delivery)
        return Result.success()
    }

    private suspend fun deliver(item: FutureInstruction): FutureInstructionDelivery {
        val toChat = runCatching { deliverToChat(item) }.getOrDefault(false)
        if (toChat) return FutureInstructionDelivery.CHAT
        val notified = runCatching { notifyBySystem(item) }.getOrDefault(false)
        return if (notified) FutureInstructionDelivery.NOTIFICATION else FutureInstructionDelivery.FAILED
    }

    /** 写进对话：指定会话优先，没指定就用最近聊天的那个。成功返回 true。 */
    private suspend fun deliverToChat(item: FutureInstruction): Boolean {
        val context = applicationContext
        val rawId = item.conversationId ?: context
            .getSharedPreferences("rikkahub.preferences", Context.MODE_PRIVATE)
            .getString("lastConversationId", null)
        if (rawId.isNullOrBlank()) return false
        val conversationId = runCatching { Uuid.parse(rawId) }.getOrNull() ?: return false

        // 会话必须真的存在，否则这一轮会直接丢掉
        chatService.getConversation(conversationId) ?: return false

        chatService.postNotice(
            conversationId = conversationId,
            key = "future_instruction:${item.id}",
            notice = UIMessagePart.Notice(
                title = item.title.ifBlank { "给未来的指令" },
                text = item.instruction,
            ),
        )
        return true
    }

    /** 兜底通知：复用心跳的通知渠道和样式（点开进应用）。没通知权限时返回 false。 */
    private fun notifyBySystem(item: FutureInstruction): Boolean {
        val context = applicationContext
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val title = item.title.ifBlank { "给未来的指令" }
        val body = item.instruction
        val intent = Intent(context, RouteActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID_BASE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(notificationId(item.id), notification)
        return true
    }

    private fun notificationId(id: String): Int =
        NOTIFICATION_ID_BASE + ((id.hashCode() and 0x7fffffff) % 1000)

    companion object {
        const val KEY_ITEM_ID = "future_instruction_item_id"
        private const val KEY_FORCE = "future_instruction_force"
        private const val WORK_NAME_PREFIX = "future_instruction_"
        private const val NOTIFICATION_ID_BASE = 4200
        private const val TAG = "future_instruction"

        private fun workName(id: String): String = "$WORK_NAME_PREFIX$id"

        /** 给一条待触发的指令挂一次性工作；同一 id 重复挂会替换旧的。 */
        fun schedule(context: Context, item: FutureInstruction) {
            val delayMs = (item.triggerAt - System.currentTimeMillis()).coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<FutureInstructionWorker>()
                .setInputData(workDataOf(KEY_ITEM_ID to item.id))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(TAG)
                .build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(item.id),
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }

        /** 撤掉一条指令还没跑的工作。 */
        fun cancel(context: Context, id: String) {
            runCatching {
                WorkManager.getInstance(context).cancelUniqueWork(workName(id))
            }
        }

        /**
         * 启动时对齐一次：待触发的重新挂上（应用升级/恢复备份后补挂），已取消的清掉。
         * WorkManager 自己会把队列持久化，跨重启通常不用重挂；这里主要是兜底。
         */
        fun rescheduleAll(context: Context) {
            val state = FutureInstructionStore.load(context)
            val workManager = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
            for (item in state.items) {
                when (item.status) {
                    FutureInstructionStatus.PENDING -> schedule(context, item)
                    FutureInstructionStatus.CANCELLED -> runCatching {
                        workManager.cancelUniqueWork(workName(item.id))
                    }
                    FutureInstructionStatus.FIRED -> Unit
                }
            }
        }

        /** 立刻试一次（不等时间），页面上的「现在试一下」用。 */
        fun triggerNow(context: Context, id: String) {
            val request = OneTimeWorkRequestBuilder<FutureInstructionWorker>()
                .setInputData(workDataOf(KEY_ITEM_ID to id, KEY_FORCE to true))
                .addTag(TAG)
                .build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    workName(id),
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }
        }
    }
}
