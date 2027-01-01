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
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.isAssistantArchived
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/**
 * 每 15 分钟看一眼：到点就把最近的日子做一场梦，写成记忆。
 * 有没有新话、到没到点、今天做过没有，都由 [DreamRunner.runIfDue] 按助手 UUID 判断。
 *
 * ELO-002：任务名与输入参数都带助手 UUID，两个助手各自独立运行，不共享开关与进度。
 */
class DreamWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val assistantId = runCatching { Uuid.parse(inputData.getString(KEY_ASSISTANT_ID).orEmpty()) }.getOrNull()
            ?: return Result.success()
        val archived = runCatching {
            GlobalContext.get().get<SettingsStore>().settingsFlow.value.isAssistantArchived(assistantId)
        }.getOrDefault(false)
        if (archived) return Result.success()
        val force = inputData.getBoolean(KEY_FORCE, false)
        if (!force && !DreamStore.load(context, assistantId).auto.enabled) {
            return Result.success()
        }
        // 失败会在 DreamRunner 里记一条 error 的梦，不推进进度，下一次再试；这里不让 WorkManager 立刻重跑
        runCatching { DreamRunner.runIfDue(context, assistantId, force = force) }
        return Result.success()
    }

    companion object {
        const val KEY_FORCE = "force"
        const val KEY_ASSISTANT_ID = "assistant_id"

        fun workName(assistantId: Uuid): String = "dream_auto_$assistantId"

        fun ensureScheduled(context: Context, assistantId: Uuid) {
            val request = PeriodicWorkRequestBuilder<DreamWorker>(15, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_ASSISTANT_ID to assistantId.toString()))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(workName(assistantId), ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context, assistantId: Uuid) {
            WorkManager.getInstance(context).cancelUniqueWork(workName(assistantId))
        }

        /** 手动做一场梦（force=true）；force=false 时只问一句到点没有。 */
        fun runNow(context: Context, assistantId: Uuid, force: Boolean = true) {
            val request = OneTimeWorkRequestBuilder<DreamWorker>()
                .setInputData(workDataOf(KEY_FORCE to force, KEY_ASSISTANT_ID to assistantId.toString()))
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
