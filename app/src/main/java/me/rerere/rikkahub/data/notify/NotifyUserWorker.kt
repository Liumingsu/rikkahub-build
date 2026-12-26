package me.rerere.rikkahub.data.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * 延迟提醒到点执行：从待发表里按 jobId 找到自己的那条，再走 [NotifyUserNotifier.deliver] 的完整检查。
 *
 * 覆盖/取消安全：
 * - 同一会话重新排程时，新 jobId 覆盖待发表里的旧条目，并用唯一任务名 REPLACE 取消旧任务；
 * - 即使旧任务在取消前一刻已经在跑，它按自己的 jobId 找不到待发条目就会静默退出，不会把旧内容发出去；
 * - 到点发现被取消/覆盖、权限被撤、静默时段、超频等一律不重试，只在审计里留记录（结果已由 deliver 写入）。
 */
class NotifyUserWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.success()
        val pending = NotifyUserPrefs.pending(context).firstOrNull { it.jobId == jobId }
            ?: return Result.success()
        NotifyUserPrefs.removePending(context, jobId)

        val request = NotifyUserRequest(
            title = pending.title,
            body = pending.body,
            priority = NotifyUserPriority.fromWire(pending.priority) ?: NotifyUserPriority.NORMAL,
            delaySeconds = 0,
        )
        runCatching {
            NotifyUserNotifier.deliver(
                context = context,
                assistantId = pending.assistantId,
                conversationId = pending.conversationId,
                request = request,
                fingerprint = pending.fingerprint,
                source = "delayed",
            )
        }
        return Result.success()
    }

    companion object {
        const val KEY_JOB_ID = "notify_user_job_id"
    }
}
