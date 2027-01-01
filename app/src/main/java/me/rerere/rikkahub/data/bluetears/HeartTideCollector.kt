package me.rerere.rikkahub.data.bluetears

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.active.PresenceStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.repository.FavoriteRepository
import me.rerere.rikkahub.data.repository.MemoryLocalStore
import me.rerere.rikkahub.data.schedule.FutureInstructionStatus
import me.rerere.rikkahub.data.schedule.FutureInstructionStore
import me.rerere.rikkahub.data.todo.TodoStore
import org.koin.core.context.GlobalContext
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity

/**
 * 把 App 里已经存在的本地记录收成一份 [HeartTideSignals]。
 *
 * 只读本地数据：收藏（Room）、待办/约定/此刻状态的本地 JSON、记忆库本地镜像、
 * 心跳记录。所有读取失败都当作该项没有数据，不让心潮页面崩掉。
 */
internal object HeartTideCollector {
    suspend fun collect(context: Context, assistantId: Uuid): HeartTideSignals = withContext(Dispatchers.IO) {
        val app = context.applicationContext

        val memories = runCatching { MemoryLocalStore.load(app, CloudMemoryIdentity.scopeFor(assistantId)) }.getOrNull()
        val favoriteCount = runCatching {
            GlobalContext.get().get<FavoriteRepository>().listAll().first().size
        }.getOrDefault(0)
        val todos = runCatching {
            TodoStore.load(app, assistantId)
            TodoStore.items(assistantId).value
        }.getOrDefault(emptyList())
        val instructions = runCatching { FutureInstructionStore.all(app, assistantId) }.getOrDefault(emptyList())
        val agreements = instructions.filter { it.agreement != null }
        val presence = runCatching { PresenceStore.load(app, assistantId) }.getOrNull()
        val tears = runCatching { BlueTearsStore.load(app) }.getOrNull()
        val lastEmotion = tears?.history?.maxByOrNull { it.at }

        HeartTideSignals(
            lastTalkAt = HeartbeatStore.lastUserMessageAt(app, assistantId),
            memoryCount = memories?.items?.size ?: 0,
            pinnedMemoryCount = memories?.items?.count { it.pinned } ?: 0,
            favoriteCount = favoriteCount,
            todoDoneTotal = todos.count { it.done },
            agreementActive = agreements.count { it.status == FutureInstructionStatus.PENDING },
            agreementSuccessTotal = agreements.sumOf { it.successCount },
            manualMood = presence?.manualMood.orEmpty(),
            manualEnergy = presence?.manualEnergy ?: 3,
            manualMoodAt = presence?.updatedAtMs ?: 0L,
            blueTearsEmotionId = lastEmotion?.emotionId.orEmpty(),
            blueTearsEmotionAt = lastEmotion?.at ?: 0L,
        )
    }
}

/**
 * 页面和开关共用的一层：取本地信号 → 推演 → 落盘。
 * 不联网、不调用模型。
 */
internal object HeartTideRuntime {
    suspend fun settle(
        context: Context,
        assistantId: Uuid,
        now: Long = System.currentTimeMillis(),
    ): HeartTideState = withContext(Dispatchers.IO) {
        val previous = HeartTideStore.load(context)
        if (!previous.on) return@withContext previous
        val signals = HeartTideCollector.collect(context, assistantId)
        HeartTideStore.update(context) { state ->
            HeartTideEngine.settle(state, signals, now)
        }
    }

    /** 开关只改变是否推进；关掉期间不结算、不记录，重新打开时从当下重新起步。 */
    fun setOn(context: Context, on: Boolean): HeartTideState =
        HeartTideStore.update(context) { previous ->
            when {
                previous.on == on -> previous
                on -> previous.copy(on = true, resumeBaselinePending = true)
                else -> previous.copy(on = false)
            }
        }

    fun snapshot(context: Context): HeartTidePayloadDto {
        val state = HeartTideStore.load(context.applicationContext)
        return HeartTidePayloadDto(
            on = state.on,
            view = if (state.on && state.seeded) HeartTideViewFactory.fromState(state) else null,
        )
    }
}
