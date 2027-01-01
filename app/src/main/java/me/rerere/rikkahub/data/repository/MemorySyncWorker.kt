package me.rerere.rikkahub.data.repository

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

/**
 * 每 12 小时把云端记忆库完整同步到本地 SQLite（[MemoryLocalStore]）。
 *
 * - 没配云端地址 / 口令时什么都不做，直接成功（不报错、不重试）。
 * - 只有联网时才跑；同步失败（网络错误、云端数据不完整等）返回 retry，让 WorkManager 按退避再试。
 * - 同步失败不会覆盖本地旧数据：[MemoryLocalStore.sync] 校验通过后才会在单事务里整体替换。
 */
class MemorySyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!MemoryCloudClient.isConfigured()) return Result.success()
        return try {
            val settings = GlobalContext.get().get<SettingsStore>().settingsFlow.value
            val scopes = settings.assistants.map { CloudMemoryIdentity.memoryCharacterFor(it) }.distinct()
            // 按每个助手的独立 scope 同步独立镜像；不再拉全库、也不使用全局当前助手兜底。
            for (scope in scopes) {
                MemoryLocalStore.sync(applicationContext, scope)
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 失败重试；不推进任何状态，本地仍是上一次成功的快照
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "memory_library_sync"
        private const val SYNC_INTERVAL_HOURS = 12L

        /** 调度每 12 小时一次的联网同步；已排过就保留原来的（KEEP），不会重置计时。 */
        fun ensureScheduled(context: Context) {
            val request = PeriodicWorkRequestBuilder<MemorySyncWorker>(SYNC_INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
