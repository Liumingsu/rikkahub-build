package me.rerere.rikkahub.data.mediagen

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/**
 * 图像创作工坊的唯一队列 Worker。
 *
 * 设计要点：
 * - **串行**：唯一 work 名 [MediaWorkshop.QUEUE_WORK_NAME] + `APPEND_OR_REPLACE`；[MediaWorkshop.drain] 内部按
 *   `createdAt` 升序逐个跑，进程内还有 drain 互斥，所以任意时刻最多只有一个任务在向供应商提交 / 轮询；
 * - **联网前检查**：`NetworkType.CONNECTED` 约束；没网时不启动，任务留在账本里，联网后由 WorkManager 自动续跑；
 * - **重启恢复**：任务状态全在 `ledger.json`；Worker 被系统重启后，QUEUED / RUNNING / DOWNLOADING 会继续，
 *   SUBMITTING（提交中崩溃）只判「提交结果未知」的失败，绝不自动重提；已在供应商侧出图但没下载完的会续下载；
 * - **取消**：取消只改账本状态（[WorkshopTaskState.CANCELLED]），**不**调用 `cancelUniqueWork`，以免连带杀掉队列链；
 * - **回传**：每次排水后把已完成且未回传的结果发回发起会话（[MediaWorkshop.deliverPending]）。
 */
class MediaWorkshopWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val workshop = MediaWorkshop.get(applicationContext)
            workshop.ensureLoaded()
            workshop.drain()
            workshop.deliverPending()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 未预期的异常（磁盘/IO 等）：让 WorkManager 以退避重试一两次；仍失败则由下次 confirm / recover 再排水。
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.success()
        }
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 2
    }
}
