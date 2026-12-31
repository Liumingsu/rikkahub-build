package me.rerere.rikkahub.data.mediagen

import kotlinx.serialization.Serializable
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * 图像创作工坊：一个任务（一次付费提交）的完整状态。
 *
 * 和「媒体创作」里的会话/记录不同，工坊任务是**带编号的队列项**：
 * 入队后由 WorkManager 单链串行执行，落盘在应用私有目录，重启可恢复，可取消、可显式重试。
 */
@Serializable
enum class WorkshopTaskState {
    /** AI（或界面）已生成待确认草稿：还没调供应商、不会扣费；用户确认后才入队。 */
    AWAITING_CONFIRMATION,

    /** 用户已确认，等待队列空闲；供应商请求尚未发出，取消不会产生费用。 */
    QUEUED,

    /** 正在准备输入素材（视频接口需要先上传参考图到远程存储）；还没调供应商。 */
    PREPARING,

    /** 已经向供应商发出提交请求（create 在途）。此状态下崩溃/异常 → 提交结果不确定，绝不自动重提。 */
    SUBMITTING,

    /** 供应商已受理并返回任务号，正在轮询结果。 */
    RUNNING,

    /** 供应商已返回成功，正在下载/落盘产出。 */
    DOWNLOADING,

    SUCCEEDED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == SUCCEEDED || this == FAILED || this == CANCELLED

    val isActive: Boolean
        get() = this == QUEUED || this == PREPARING || this == SUBMITTING || this == RUNNING || this == DOWNLOADING

    val canCancel: Boolean
        get() = this == AWAITING_CONFIRMATION || isActive
}

/** 任务快照下来的一张输入图：路径相对应用 filesDir，角色与「媒体创作」一致。 */
@Serializable
data class WorkshopAsset(
    val path: String,
    val role: ImageRole = ImageRole.REFERENCE,
)

/** 供应商返回的、还没落盘的产出描述（可持久化）。 */
@Serializable
data class WorkshopRemoteOutput(
    val url: String? = null,
    /** 同步接口内联返回的字节先落到 staging 文件，这里存相对 filesDir 的路径，重启后仍可继续落盘。 */
    val stagedPath: String? = null,
    val mimeType: String,
    val durationSeconds: Double? = null,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val lastFrameUrl: String? = null,
)

/** 已经落盘的一项产出，路径相对应用 filesDir。 */
@Serializable
data class WorkshopOutput(
    val path: String,
    val mimeType: String,
    val isVideo: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
    val durationSeconds: Double? = null,
    val posterPath: String? = null,
)

/**
 * 预估费用。
 *
 * [amount] 为 null 表示**未知**，界面必须显示「未知（以供应商实际扣费为准）」，绝不能显示成 0。
 * 只有用户自己在价目表里填了正数单价，才会得到 [amount] 有值。
 */
@Serializable
data class WorkshopCost(
    val amount: Double? = null,
    val currency: String = "CNY",
    val unit: String? = null,
    val note: String? = null,
) {
    val isKnown: Boolean
        get() = amount != null && amount.isFinite() && amount > 0.0

    fun display(): String {
        val value = amount
        if (value != null && value.isFinite() && value > 0.0) {
            val code = currency.uppercase(Locale.ROOT).ifBlank { "CNY" }
            val symbol = when (code) {
                "CNY", "RMB" -> "¥"
                "USD" -> "$"
                else -> "$code "
            }
            val money = String.format(Locale.ROOT, "%.2f", value)
            val suffix = listOfNotNull(unit?.takeIf(String::isNotBlank), note?.takeIf(String::isNotBlank))
            return "≈ $symbol$money" + if (suffix.isEmpty()) "" else "（${suffix.joinToString(" · ")}）"
        }
        return "未知（${note?.takeIf(String::isNotBlank) ?: "供应商未提供价目，以实际扣费为准"}）"
    }

    companion object {
        /** 默认估价：未知，不伪造 0。 */
        fun unknown(note: String? = null): WorkshopCost = WorkshopCost(amount = null, note = note)
    }
}

/**
 * 工坊任务。[id] 是展示给用户的「任务编号」。
 *
 * 幂等与防重复扣费要点：
 * - [requestId] 由调用方生成并持久化；同一个 requestId 只会建一个任务。
 * - [attempts] 记录「已开始向供应商提交」的次数；真正发 create 之前先落盘 SUBMITTING + attempts+1。
 *   因此任何崩溃/异常最多导致一次「不确定」失败，不会自动发出第二次 create。
 * - 重试是显式的：能免费续的（继续轮询 [remoteTaskId] / 继续下载 [remoteOutputs]）直接续；
 *   需要重新提交的失败会退回 [AWAITING_CONFIRMATION] 重新确认（可能再次扣费）。
 */
@Serializable
data class WorkshopTask(
    val id: String,
    val requestId: String = id,
    val kind: MediaKind = MediaKind.IMAGE,
    val providerId: String = "",
    val providerName: String = "",
    val modelUuid: String = "",
    val modelId: String = "",
    val modelName: String = "",
    val prompt: String = "",
    val count: Int = 1,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val durationSeconds: Int? = null,
    val generateAudio: Boolean? = null,
    val watermark: Boolean? = null,
    val seed: Long? = null,
    val assets: List<WorkshopAsset> = emptyList(),
    val referenceSlot: String? = null,
    val state: WorkshopTaskState = WorkshopTaskState.AWAITING_CONFIRMATION,
    val progress: Int? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val retryable: Boolean = false,
    val attempts: Int = 0,
    val remoteTaskId: String? = null,
    val remoteOutputs: List<WorkshopRemoteOutput> = emptyList(),
    val outputs: List<WorkshopOutput> = emptyList(),
    val estimate: WorkshopCost = WorkshopCost(),
    /** "ui"（用户在工坊手动创建）或 "ai"（AI 申请、等待用户确认）。 */
    val origin: String = "ui",
    /** 由哪个会话里的 AI 工具发起；完成后把结果回传这个会话。 */
    val originConversationId: String? = null,
    /** 结果是否已回传到会话（最多尝试一次，重试恢复时补发）。 */
    val delivered: Boolean = false,
    val note: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val submittedAt: Long? = null,
    val finishedAt: Long? = null,
) {
    val isAwaitingConfirmation: Boolean
        get() = state == WorkshopTaskState.AWAITING_CONFIRMATION

    val canRetry: Boolean
        get() = state == WorkshopTaskState.FAILED && retryable

    /**
     * 失败重试是否意味着「要重新向供应商提交、可能再次扣费」。
     * 有 remoteTaskId（可继续查）或有 remoteOutputs（可继续下载）时都不需要重新提交。
     */
    val retryNeedsPaidConfirmation: Boolean
        get() = state == WorkshopTaskState.FAILED && remoteTaskId == null && remoteOutputs.isEmpty()

    /** 任务是否占用「活动请求」去重窗口（同一个请求内容在途时不重复建单）。 */
    val isInFlight: Boolean
        get() = isAwaitingConfirmation || state.isActive
}

/** 工具/界面提交给工坊的请求：已经过 [WorkshopPlanner] 校验与槽位解析。 */
data class WorkshopRequest(
    val kind: MediaKind,
    val providerId: String,
    val providerName: String,
    val modelUuid: String,
    val modelId: String,
    val modelName: String,
    val prompt: String,
    val count: Int = 1,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val durationSeconds: Int? = null,
    val generateAudio: Boolean? = null,
    val watermark: Boolean? = null,
    val seed: Long? = null,
    val assets: List<WorkshopAsset> = emptyList(),
    val referenceSlot: String? = null,
    val estimate: WorkshopCost = WorkshopCost(),
    val origin: String = "ui",
    val originConversationId: String? = null,
    val requestId: String? = null,
) {
    /** 内容指纹：用于对「同一会话里内容完全一致且在途」的请求去重，防止工具重试造成重复扣费。 */
    fun fingerprint(): String = listOf(
        kind.name,
        providerId,
        modelId,
        prompt.trim(),
        count.toString(),
        resolution.orEmpty(),
        aspectRatio.orEmpty(),
        durationSeconds?.toString().orEmpty(),
        generateAudio?.toString().orEmpty(),
        watermark?.toString().orEmpty(),
        seed?.toString().orEmpty(),
        assets.joinToString(",") { "${it.role.name}:${it.path}" },
        originConversationId.orEmpty(),
    ).joinToString("|")
}

/** 产出的任务编号生成器：人类可读、按时间大致有序、带随机后缀防碰撞。 */
object WorkshopIds {
    fun newTaskId(nowMillis: Long = System.currentTimeMillis(), suffix: String = Uuid.random().toString().take(4)): String {
        val stamp = nowMillis.toString(36)
        return "mw-$stamp-$suffix"
    }

    fun newRequestId(): String = "req-" + Uuid.random().toString()
}

/** 工坊任务的简易分流结果。 */
sealed interface WorkshopEnqueueResult {
    data class Created(val task: WorkshopTask, val deduplicated: Boolean = false) : WorkshopEnqueueResult
    data class Rejected(val code: String, val message: String) : WorkshopEnqueueResult
}

/** 显式重试的结果：直接续查/续下载（不重复扣费），或退回待确认（重新提交可能再次扣费），或不允许。 */
sealed interface WorkshopRetryResult {
    data class Resumed(val task: WorkshopTask) : WorkshopRetryResult
    data class NeedsConfirmation(val task: WorkshopTask) : WorkshopRetryResult
    data class Rejected(val message: String) : WorkshopRetryResult
}
