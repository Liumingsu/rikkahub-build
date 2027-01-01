package me.rerere.rikkahub.ui.pages.heartbeat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopBeat
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopEngine
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopState
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopWorker
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadOrganizer
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadRound
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadStatus
import kotlin.uuid.Uuid

/** 一次心跳的纯展示项：页面只拿已经拆好的字段来排版。 */
data class HeartbeatBeatItem(
    val id: String = "",
    val at: Long = 0L,
    val outcome: String = "silent",
    val note: String = "",
    val message: String = "",
    val nextMinutes: Int = 0,
)

/** 心跳循环的纯展示状态：开关、间隔、下次醒来的时间与最近的心跳。 */
data class HeartbeatLoopUiState(
    val enabled: Boolean = false,
    val intervalMinutes: Int = HeartbeatLoopPlanner.DEFAULT_INTERVAL_MINUTES,
    val minIntervalMinutes: Int = HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
    val maxIntervalMinutes: Int = HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
    val maxConsecutiveWakes: Int = HeartbeatLoopPlanner.DEFAULT_MAX_CONSECUTIVE_WAKES,
    val minConsecutiveWakes: Int = HeartbeatLoopPlanner.MIN_CONSECUTIVE_WAKES,
    val maxConsecutiveWakesLimit: Int = HeartbeatLoopPlanner.MAX_CONSECUTIVE_WAKES,
    val consecutiveWakes: Int = 0,
    val nextAt: Long = 0L,
    val beats: List<HeartbeatBeatItem> = emptyList(),
)

/** 一段自述摘要的纯展示项。 */
data class HeartbeatSelfReadRoundUi(
    val round: Int = 0,
    val summary: String = "",
    val itemCount: Int = 0,
    val coveredCount: Int = 0,
    val createdAt: Long = 0L,
    val modelName: String = "",
    val incremental: Boolean = false,
)

/** 「从头读一遍」的纯展示状态：进度、摘要、总摘要与提示。 */
data class HeartbeatSelfReadUiState(
    val running: Boolean = false,
    val archiveCount: Int = 0,
    val heartbeatCount: Int = 0,
    val totalItems: Int = 0,
    val coveredCount: Int = 0,
    val remainingBatches: Int = 0,
    val rounds: List<HeartbeatSelfReadRoundUi> = emptyList(),
    val message: String? = null,
    val legacy: Boolean = false,
    val finalSummary: String = "",
    val finalSummaryAt: Long = 0L,
    val finalSummaryModelName: String = "",
    val finalSummaryRoundCount: Int = 0,
    val needsFinalSummary: Boolean = false,
)

/**
 * 心跳页的状态持有者：打开开关与调整间隔、手动叫醒、从头读的启动/停下/重读
 * 都在这里落盘和调度；页面只读 [state]、[selfRead]、[manualBusy] 三个 Compose 状态。
 * 用页面传入的 [scope]（rememberCoroutineScope）承载协程，页面离开组合时随之取消。
 */
class HeartbeatLoopVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val assistantId: Uuid,
) {
    var state by mutableStateOf(HeartbeatLoopStore.load(appContext, assistantId).toUi())
        private set

    var selfRead by mutableStateOf(HeartbeatSelfReadOrganizer.state(assistantId).value.toUi())
        private set

    var manualBusy by mutableStateOf(false)
        private set

    init {
        // 与原来的 collectAsState 一致：进页面就订阅自读状态，离开组合即取消
        scope.launch {
            HeartbeatSelfReadOrganizer.state(assistantId).collect { next ->
                selfRead = next.toUi()
            }
        }
    }

    /** 首次进入页面时（LaunchedEffect(Unit)）刷新自读状态；开着就确保看门狗已排上。 */
    fun onEnter() {
        HeartbeatSelfReadOrganizer.refresh(appContext, assistantId)
        if (state.enabled) HeartbeatLoopWorker.ensureScheduled(appContext, assistantId)
    }

    /** 开关整行点击：落盘后按新状态排上或取消看门狗。 */
    fun toggleEnabled() {
        val next = HeartbeatLoopStore.setEnabled(appContext, assistantId, !state.enabled)
        state = next.toUi()
        if (next.enabled) {
            HeartbeatLoopWorker.ensureScheduled(appContext, assistantId)
        } else {
            HeartbeatLoopWorker.cancel(appContext, assistantId)
        }
    }

    /** 默认间隔加减（-5 / +5），落盘后确保看门狗已排上。 */
    fun changeInterval(deltaMinutes: Int) {
        state = HeartbeatLoopStore
            .setIntervalMinutes(appContext, assistantId, state.intervalMinutes + deltaMinutes)
            .toUi()
        HeartbeatLoopWorker.ensureScheduled(appContext, assistantId)
    }

    /** 默认间隔和连续醒来上限一起改；用户填多少就按合法范围落盘，下一次从改完的默认间隔排起。 */
    fun setSchedule(intervalMinutes: Int, maxConsecutiveWakes: Int) {
        state = HeartbeatLoopStore
            .setSchedule(appContext, assistantId, intervalMinutes, maxConsecutiveWakes)
            .toUi()
        if (state.enabled) HeartbeatLoopWorker.ensureScheduled(appContext, assistantId)
    }

    /** 「现在醒一次」：在 IO 线程叫醒，结束（含异常）后重新读状态并收起忙碌标记。 */
    fun tickNow() {
        scope.launch {
            manualBusy = true
            try {
                withContext(Dispatchers.IO) {
                    HeartbeatLoopEngine.tick(appContext, assistantId = assistantId, manual = true)
                }
            } finally {
                state = HeartbeatLoopStore.load(appContext, assistantId).toUi()
                manualBusy = false
            }
        }
    }

    fun startSelfRead() {
        HeartbeatSelfReadOrganizer.start(appContext, assistantId)
    }

    fun stopSelfRead() {
        HeartbeatSelfReadOrganizer.stop(assistantId)
    }

    fun restartSelfRead() {
        HeartbeatSelfReadOrganizer.restart(appContext, assistantId)
    }
}

private fun HeartbeatLoopState.toUi(): HeartbeatLoopUiState = HeartbeatLoopUiState(
    enabled = enabled,
    intervalMinutes = intervalMinutes,
    maxConsecutiveWakes = maxConsecutiveWakes,
    consecutiveWakes = consecutiveWakes,
    nextAt = nextAt,
    beats = beats.map { it.toUi() },
)

private fun HeartbeatLoopBeat.toUi(): HeartbeatBeatItem = HeartbeatBeatItem(
    id = id,
    at = at,
    outcome = outcome,
    note = note,
    message = message,
    nextMinutes = nextMinutes,
)

private fun HeartbeatSelfReadStatus.toUi(): HeartbeatSelfReadUiState = HeartbeatSelfReadUiState(
    running = running,
    archiveCount = archiveCount,
    heartbeatCount = heartbeatCount,
    totalItems = totalItems,
    coveredCount = coveredCount,
    remainingBatches = remainingBatches,
    rounds = rounds.map { it.toUi() },
    message = message,
    legacy = rounds.isNotEmpty() && formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
    finalSummary = finalSummary,
    finalSummaryAt = finalSummaryAt,
    finalSummaryModelName = finalSummaryModelName,
    finalSummaryRoundCount = finalSummaryRoundCount,
    needsFinalSummary = needsFinalSummary,
)

private fun HeartbeatSelfReadRound.toUi(): HeartbeatSelfReadRoundUi = HeartbeatSelfReadRoundUi(
    round = round,
    summary = summary,
    itemCount = itemCount,
    coveredCount = coveredCount,
    createdAt = createdAt,
    modelName = modelName,
    incremental = mode == HeartbeatSelfReadPlanner.INCREMENTAL_MODE,
)
