package me.rerere.rikkahub.data.dream

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * 每 15 分钟看一眼：到点就把最近的日子做一场梦，写成记忆。
 * 有没有新话、到没到点、今天做过没有，都由 [DreamRunner.runIfDue] 判断。
 */
class DreamWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!inputData.getBoolean(KEY_FORCE, false) && !DreamStore.load(context).auto.enabled) {
            return Result.success()
        }
        // 失败会在 DreamRunner 里记一条 error 的梦，不推进进度，下一次再试；这里不让 WorkManager 立刻重跑
        runCatching { DreamRunner.runIfDue(context, force = inputData.getBoolean(KEY_FORCE, false)) }
        return Result.success()
    }

    companion object {
        const val KEY_FORCE = "force"
        private const val WORK_NAME = "dream_auto"

        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<DreamWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        /** 手动做一场梦（force=true）；force=false 时只问一句到点没有。 */
        fun runNow(context: Context, force: Boolean = true) {
            val request = OneTimeWorkRequestBuilder<DreamWorker>()
                .setInputData(workDataOf(KEY_FORCE to force))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueue(request)
        }
    }
}
