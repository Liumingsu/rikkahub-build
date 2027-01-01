package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

private const val PATROL_WORK_PREFIX = "sentinel_patrol_tick_"
private const val KEY_ASSISTANT_ID = "assistant_id"
private fun patrolWorkName(id: kotlin.uuid.Uuid) = PATROL_WORK_PREFIX + id

/**
 * 哨兵自主查岗的"心跳"：每 15 分钟醒一次，读真实行为信号（应用使用 / 晚安后玩手机 / 深夜亮屏 / 手环健康），
 * 过了冷却/每日上限/免打扰/规则闸门后，生成一段带信号的检查上下文交给 Agent 自主决定说什么，
 * 可选后台截屏附在这轮对话里，并用全屏通知把人拉回对话窗口（没有权限就退回普通通知）。
 *
 * 调度与 [HeartbeatWorker] 同步：哨兵总开关打开/关闭时一起排/撤；Worker 自身只负责唤醒，所有判断都在
 * [SentinelPatrol.tick] 里（总开关、查岗开关、冷却等），所以多排一个周期任务不会越过任何现有开关。
 */
class SentinelPatrolWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val assistantId = inputData.getString(KEY_ASSISTANT_ID)
            ?.let { runCatching { kotlin.uuid.Uuid.parse(it) }.getOrNull() }
            ?: return Result.success(workDataOf(KEY_OUTCOME to "no_assistant"))
        if (HeartbeatLoopStore.isEnabled(context, assistantId)) {
            return Result.success(workDataOf(KEY_OUTCOME to "superseded"))
        }
        return try {
            val outcome = SentinelPatrol.tick(context, assistantId)
            Result.success(workDataOf(KEY_OUTCOME to outcome))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            SentinelPatrol.recordFailure(context, assistantId, t)
            Result.success(workDataOf(KEY_OUTCOME to "error:" + (t.javaClass.simpleName)))
        }
    }

    companion object {
        const val KEY_OUTCOME = "outcome"

        /** 与心跳同频（15 分钟）；WorkManager 最小周期即 15 分钟。KEEP 不重置已有排期。 */
        fun ensureScheduled(context: Context, assistantId: kotlin.uuid.Uuid) {
            val request = PeriodicWorkRequestBuilder<SentinelPatrolWorker>(
                15, TimeUnit.MINUTES,
            ).setInputData(workDataOf(KEY_ASSISTANT_ID to assistantId.toString()))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(patrolWorkName(assistantId), ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context, assistantId: kotlin.uuid.Uuid) {
            WorkManager.getInstance(context).cancelUniqueWork(patrolWorkName(assistantId))
        }

        /** 立即跑一次（设置页「立即巡检」/排查用）；仍受总开关、查岗开关、冷却、上限约束。 */
        fun runOnceNow(context: Context, assistantId: kotlin.uuid.Uuid) {
            val request = OneTimeWorkRequestBuilder<SentinelPatrolWorker>()
                .setInputData(workDataOf(KEY_ASSISTANT_ID to assistantId.toString()))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                patrolWorkName(assistantId) + "_once",
                androidx.work.ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
