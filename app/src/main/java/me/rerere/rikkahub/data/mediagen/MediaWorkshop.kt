package me.rerere.rikkahub.data.mediagen

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.rikkahub.data.ai.ChatDelivery
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.remote.RemoteFileStore
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.koin.core.context.GlobalContext
import java.io.File
import kotlin.uuid.Uuid

/**
 * 图像创作工坊的门面（单例）：
 *
 * - 草稿/任务账本：[ledger]（[WorkshopLedger]，落盘 `filesDir/media_workshop/ledger.json`）；
 * - 参考图槽位：[slotStore]（[ReferenceSlotStore]，只存 `filesDir/reference_images/`）；
 * - 设置：付费总开关 / 视频模型 / 价格表：[settingsState]（[WorkshopSettings]）；
 * - 执行：唯一串行队列 [MediaWorkshopWorker] → [drain] → [WorkshopRunner]（[MediaWorkshopGateway] 走既有 mediagen 能力）；
 * - 结果回传：完成后把产物作为用户消息发回发起任务的会话（`answer = false`，不额外触发 AI 回复）。
 *
 * 关键安全边界：
 * 1. 任何付费请求都先落成 [WorkshopTaskState.AWAITING_CONFIRMATION] 草稿，**只有 [confirm] 之后才入队**；
 * 2. 付费总开关关闭时（[WorkshopSettingsState.paidToolsEnabled] 默认 false），AI 工具不暴露，[confirm] / [retry] / AI 请求直接拒绝；
 * 3. 供应商请求一旦发出（SUBMITTING）就绝不自动重提，防重复扣费；显式 [retry] 也只在没有供应商任务号时退回待确认；
 * 4. 参考图来源只允许应用私有目录 / 应用内导入 / 任务产物，越界路径一律拒绝（在 [ReferenceSlotStore] 与工具层校验）。
 */
class MediaWorkshop private constructor(context: Context) {

    val appContext: Context = context.applicationContext
    val filesDir: File get() = appContext.filesDir

    val settingsStore: SettingsStore
        get() = GlobalContext.get().get()

    val slotStore: ReferenceSlotStore = ReferenceSlotStore(appContext.filesDir)
    val settingsState: WorkshopSettings = WorkshopSettings(appContext)
    val ledger: WorkshopLedger = WorkshopLedger(File(appContext.filesDir, ROOT_DIR))

    private val gateway: MediaWorkshopGateway
        get() = MediaWorkshopGateway(
            settingsStore = settingsStore,
            slotStore = slotStore,
            remoteFileStore = GlobalContext.get().get(),
            filesDir = appContext.filesDir,
        )

    private val runner: WorkshopRunner<ResolvedWorkshopTarget> by lazy {
        WorkshopRunner(
            ledger = ledger,
            gateway = gateway,
            filesDir = appContext.filesDir,
        )
    }

    /** 短操作互斥：确认 / 重试 / 取消 / 创建草稿；**不会**被长轮询占住。 */
    private val stateMutex = Mutex()

    /** 队列排水互斥：同一时刻只有一个 drain 在跑（WorkManager 唯一队列之外的第二道保险）。 */
    private val drainMutex = Mutex()

    private val loadMutex = Mutex()

    @Volatile
    private var loaded = false

    // ------------------------------------------------------------------ 基础

    suspend fun ensureLoaded() {
        if (loaded) return
        loadMutex.withLock {
            if (loaded) return
            ledger.load()
            loaded = true
        }
    }

    /** 当前任务列表（[WorkshopLedger.tasks] 的 StateFlow）。 */
    val tasks: StateFlow<List<WorkshopTask>> get() = ledger.tasks

    fun task(taskId: String): WorkshopTask? = ledger.tasks.value.firstOrNull { it.id == taskId }

    fun now(): Long = System.currentTimeMillis()

    /** 同步的可用性快照：AI 工具暴露与 UI 开关提示共用。 */
    fun availability(): WorkshopAvailability =
        settingsStore.settingsFlow.value.workshopAvailability(settingsState.snapshot())

    fun aiTargets(): WorkshopAiTargets =
        settingsStore.settingsFlow.value.workshopAiTargets(settingsState.snapshot())

    fun modelOptions(): List<WorkshopModelOption> =
        settingsStore.settingsFlow.value.workshopModelOptions()

    /** 实时重新估价（UI 在草稿/确认面板显示；[WorkshopCost.display] 对未知费用不会显示 0）。 */
    fun estimateFor(kind: MediaKind, providerId: String, modelId: String, count: Int = 1, durationSeconds: Int? = null): WorkshopCost =
        settingsState.snapshot().priceBook.estimate(kind, providerId, modelId, count, durationSeconds)

    // ------------------------------------------------------------------ 参考图槽位

    suspend fun listSlots(): List<ReferenceSlot> = slotStore.list()

    /** 设置/追加槽位（来源为应用内选择的图片字节）。 */
    suspend fun setSlot(name: String, images: List<PickedImage>, append: Boolean = false): ReferenceSlot =
        slotStore.set(name, images, append)

    suspend fun clearSlot(name: String): Int = slotStore.clear(name)

    suspend fun clearAllSlots(): Int = slotStore.clearAll()

    /** 从系统图片选择器的 Uri 读取并写入槽位；不是图片/读不到会以 [IllegalArgumentException] 失败。 */
    suspend fun importSlotFromUris(name: String, uris: List<Uri>, append: Boolean = false): Result<ReferenceSlot> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = appContext.contentResolver
                val images = uris.map { uri ->
                    val bytes = resolver.openInputStream(uri)?.use { input -> input.readBytes() }
                        ?: throw IllegalArgumentException("无法读取所选图片。")
                    val extension = ReferenceSlotStore.detectImageExtension(bytes)
                        ?: throw IllegalArgumentException("所选文件不是可识别的图片（仅支持 PNG / JPEG / WebP / GIF）。")
                    PickedImage(bytes, extension)
                }
                slotStore.set(name, images, append)
            }
        }

    /** 从工坊任务的产物里挑出图片，写入参考图槽位（用于「把上一张结果当参考图再改」）。 */
    suspend fun importSlotFromTask(taskId: String, slot: String, append: Boolean = false): Result<ReferenceSlot> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureLoadedQuiet()
                val task = ledger.get(taskId) ?: throw IllegalArgumentException("找不到任务 $taskId。")
                val images = task.outputs
                    .filter { it.mimeType.startsWith("image/", ignoreCase = true) || !it.isVideo }
                    .map { output ->
                        val file = slotStore.resolvePrivateFile(output.path)
                        if (!file.isFile) throw IllegalArgumentException("任务 $taskId 的产物文件已不存在：${output.path}")
                        val bytes = file.readBytes()
                        val extension = ReferenceSlotStore.detectImageExtension(bytes)
                            ?: throw IllegalArgumentException("任务 $taskId 的产物不是可识别的图片。")
                        PickedImage(bytes, extension)
                    }
                if (images.isEmpty()) throw IllegalArgumentException("任务 $taskId 没有可用的图片产物。")
                slotStore.set(slot, images, append)
            }
        }

    private suspend fun ensureLoadedQuiet() {
        runCatching { ensureLoaded() }
    }

    // ------------------------------------------------------------------ AI / UI 请求（→ 草稿）

    /**
     * AI 工具发起的申请：校验付费总开关与可用性后调用 [WorkshopPlanner] 做能力校验、快照参考图、估算费用，
     * 落成「待确认」草稿。**不入队、不扣费**。返回给 AI 的结果由工具层拼接。
     */
    suspend fun requestFromAi(
        kind: MediaKind,
        input: WorkshopPlanInput,
        conversationId: String?,
    ): WorkshopEnqueueResult {
        ensureLoaded()
        val switch = settingsState.snapshot()
        if (!switch.paidToolsEnabled) {
            return WorkshopEnqueueResult.Rejected(
                "paid_disabled",
                "付费生成总开关当前关闭（默认关闭）。请告诉用户：先在「媒体创作 → 图像创作工坊」打开「允许 AI 发起付费生成」，再重新申请；本次没有创建任务，也没有扣费。",
            )
        }
        val targets = aiTargets()
        val target = if (kind == MediaKind.IMAGE) targets.image else targets.video
        if (target == null) {
            val reason = if (kind == MediaKind.IMAGE) targets.imageUnavailableReason else targets.videoUnavailableReason
            return WorkshopEnqueueResult.Rejected(
                "target_unavailable",
                reason ?: if (kind == MediaKind.IMAGE) "当前没有可用的图像生成模型。" else "当前没有可用的视频生成模型。",
            )
        }
        val origin = "ai"
        return createDraft(
            kind = kind,
            target = target,
            input = input,
            origin = origin,
            conversationId = conversationId?.takeIf(String::isNotBlank),
            explicitRequestId = null,
        )
    }

    /** 用户在工坊里手动申请：校验所选模型（必须仍存在于当前配置），落成「待确认」草稿；不入队。 */
    suspend fun requestFromUi(modelKey: String, input: WorkshopPlanInput): WorkshopEnqueueResult {
        ensureLoaded()
        val switch = settingsState.snapshot()
        if (!switch.paidToolsEnabled) {
            return WorkshopEnqueueResult.Rejected(
                "paid_disabled",
                "付费生成总开关当前关闭。请先在工坊顶部打开「允许 AI 发起付费生成」后再申请；本次没有创建任务，也没有扣费。",
            )
        }
        val option = modelOptions().firstOrNull { it.key == modelKey }
            ?: return WorkshopEnqueueResult.Rejected("model_unavailable", "所选模型已不可用（可能供应商或模型已被移除），请重新选择后重试。")
        return createDraft(
            kind = option.kind,
            target = option,
            input = input,
            origin = "ui",
            conversationId = null,
            explicitRequestId = null,
        )
    }

    /**
     * 落草稿（带互斥）。幂等：
     * - 显式 requestId 命中已有任务 → 直接返回该任务（`deduplicated = true`）；
     * - AI 在同一会话里对**完全相同的进行中请求**重复调用（重复工具调用 / 模型重试）→ 返回已有任务，不建第二份。
     *   已经结束的任务不参与去重，因此用户确实想要两张一样的图时，可在上一张结束后再申请。
     */
    private suspend fun createDraft(
        kind: MediaKind,
        target: WorkshopModelOption,
        input: WorkshopPlanInput,
        origin: String,
        conversationId: String?,
        explicitRequestId: String?,
    ): WorkshopEnqueueResult = stateMutex.withLock {
        val switch = settingsState.snapshot()
        if (!switch.paidToolsEnabled) {
            return@withLock WorkshopEnqueueResult.Rejected(
                "paid_disabled",
                "付费生成总开关当前关闭（默认关闭）。请先在「媒体创作 → 图像创作工坊」打开「允许 AI 发起付费生成」；本次没有创建任务，也没有扣费。",
            )
        }
        val plan = when (val result = WorkshopPlanner.plan(kind, target.modelName, target.capabilities, target.defaults, input)) {
            is WorkshopPlanResult.Ok -> result.plan
            is WorkshopPlanResult.Rejected -> return@withLock WorkshopEnqueueResult.Rejected(result.code, result.message)
        }
        val assets = when (val snap = slotStore.snapshot(plan.references, plan.firstFrame, plan.lastFrame)) {
            is ReferenceSlotStore.SlotSnapshotResult.Ok -> snap.assets
            is ReferenceSlotStore.SlotSnapshotResult.Rejected -> return@withLock WorkshopEnqueueResult.Rejected(snap.code, snap.message)
        }
        if (assets.isNotEmpty() && target.capabilities.requiresRemoteInputs) {
            val remoteReady = runCatching { GlobalContext.get().get<RemoteFileStore>().isConfigured }.getOrDefault(false)
            if (!remoteReady) {
                return@withLock WorkshopEnqueueResult.Rejected(
                    "remote_storage_required",
                    "当前视频接口要求参考图 / 首尾帧必须是公网可访问的链接，但尚未配置远程文件存储；请先在设置中配置远程存储后再试。本次没有创建任务，也没有扣费。",
                )
            }
        }
        val estimate = switch.priceBook.estimate(kind, target.providerId, target.modelId, plan.count, plan.durationSeconds)
        if (!explicitRequestId.isNullOrBlank()) {
            ledger.findByRequestId(explicitRequestId)?.let { existing ->
                return@withLock WorkshopEnqueueResult.Created(existing, deduplicated = true)
            }
        }
        val fingerprint = fingerprintOf(kind, target, plan, assets, conversationId)
        if (origin == "ai" && conversationId != null) {
            val duplicate = ledger.tasks.value.firstOrNull { existing ->
                existing.isInFlight &&
                    existing.origin == "ai" &&
                    existing.originConversationId == conversationId &&
                    fingerprintOf(existing) == fingerprint
            }
            if (duplicate != null) {
                return@withLock WorkshopEnqueueResult.Created(duplicate, deduplicated = true)
            }
        }
        val timestamp = now()
        val requestId = explicitRequestId?.takeIf(String::isNotBlank) ?: WorkshopIds.newRequestId()
        val task = WorkshopTask(
            id = WorkshopIds.newTaskId(timestamp),
            requestId = requestId,
            kind = kind,
            providerId = target.providerId,
            providerName = target.providerName,
            modelUuid = target.modelUuid,
            modelId = target.modelId,
            modelName = target.modelName,
            prompt = plan.prompt,
            count = plan.count,
            resolution = plan.resolution,
            aspectRatio = plan.aspectRatio,
            durationSeconds = plan.durationSeconds,
            generateAudio = plan.generateAudio,
            watermark = plan.watermark,
            seed = plan.seed,
            assets = assets,
            referenceSlot = plan.references.firstOrNull(),
            state = WorkshopTaskState.AWAITING_CONFIRMATION,
            estimate = estimate,
            origin = origin,
            originConversationId = conversationId,
            delivered = false,
            createdAt = timestamp,
            updatedAt = timestamp,
        )
        val created = ledger.create(task)
            ?: return@withLock WorkshopEnqueueResult.Rejected("duplicate_task", "任务编号冲突，请重试。")
        WorkshopEnqueueResult.Created(created)
    }

    // ------------------------------------------------------------------ 确认 / 取消 / 重试 / 移除

    /**
     * 用户确认：**唯一**让任务入队的入口。会重新解析目标模型、复核能力、按当前价格表刷新预估费用。
     * 付费总开关关闭、模型不可用或能力不再满足时拒绝，并保持「待确认」状态（用户仍可取消）。
     */
    suspend fun confirm(taskId: String): WorkshopEnqueueResult {
        ensureLoaded()
        return stateMutex.withLock {
            val task = ledger.get(taskId)
                ?: return@withLock WorkshopEnqueueResult.Rejected("task_missing", "找不到任务 $taskId。")
            if (task.state != WorkshopTaskState.AWAITING_CONFIRMATION) {
                return@withLock WorkshopEnqueueResult.Rejected(
                    "state_invalid",
                    "任务 ${task.id} 当前为「${stateLabel(task.state)}」，不能再次确认提交。",
                )
            }
            if (!settingsState.snapshot().paidToolsEnabled) {
                return@withLock WorkshopEnqueueResult.Rejected(
                    "paid_disabled",
                    "付费生成总开关当前关闭，任务 ${task.id} 未入队。请先打开「允许 AI 发起付费生成」，再确认提交。",
                )
            }
            // 草稿记的是槽位图片的相对路径（不复制文件）：若确认前槽位被清空/覆盖，参考图可能已不存在。
            // 在入队前拦住，避免提交后才在准备阶段失败；此时尚未调用供应商，不会扣费。
            val missingAssets = task.assets.count { asset ->
                !runCatching { slotStore.resolvePrivateFile(asset.path).isFile }.getOrDefault(false)
            }
            if (missingAssets > 0) {
                return@withLock WorkshopEnqueueResult.Rejected(
                    "reference_missing",
                    "任务 ${task.id} 未入队：引用的 $missingAssets 张参考图已不存在（槽位可能被清空或覆盖）。请重新设置参考图后再确认；本次不会提交，也不会扣费。",
                )
            }
            val target = try {
                gateway.resolve(task)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock WorkshopEnqueueResult.Rejected(
                    "target_unavailable",
                    "无法确认任务 ${task.id}：${e.message ?: "所选模型当前不可用"}。任务仍保留为「待确认」，可取消。",
                )
            }
            val invalid = validateTaskAgainstCapabilities(task, target.capabilities)
            if (invalid != null) {
                return@withLock WorkshopEnqueueResult.Rejected("capability_unsupported", "任务 ${task.id} 未入队：$invalid")
            }
            if (task.assets.isNotEmpty() && target.capabilities.requiresRemoteInputs) {
                val remoteReady = runCatching { GlobalContext.get().get<RemoteFileStore>().isConfigured }.getOrDefault(false)
                if (!remoteReady) {
                    return@withLock WorkshopEnqueueResult.Rejected(
                        "remote_storage_required",
                        "任务 ${task.id} 未入队：当前视频接口要求参考图 / 首尾帧为公网可访问链接，但尚未配置远程文件存储。",
                    )
                }
            }
            val estimate = settingsState.snapshot().priceBook.estimate(
                task.kind,
                task.providerId,
                task.modelId,
                task.count,
                task.durationSeconds,
            )
            val queued = ledger.update(taskId, now()) { current ->
                if (current.state != WorkshopTaskState.AWAITING_CONFIRMATION) current
                else current.copy(
                    state = WorkshopTaskState.QUEUED,
                    estimate = estimate,
                    error = null,
                    errorCode = null,
                    retryable = false,
                    progress = null,
                    finishedAt = null,
                    note = null,
                )
            } ?: return@withLock WorkshopEnqueueResult.Rejected("task_missing", "找不到任务 $taskId。")
            if (queued.state != WorkshopTaskState.QUEUED) {
                return@withLock WorkshopEnqueueResult.Rejected("state_invalid", "任务 ${task.id} 状态已变化，未入队，请刷新后重试。")
            }
            kickQueue()
            WorkshopEnqueueResult.Created(queued)
        }
    }

    /** 取消：只改账本状态（让 Runner 的轮询/等待尽快退出），**绝不**取消 WorkManager 队列本身。 */
    suspend fun cancel(taskId: String): Boolean {
        ensureLoaded()
        return stateMutex.withLock {
            val task = ledger.get(taskId) ?: return@withLock false
            if (!task.state.canCancel) return@withLock false
            val updated = ledger.update(taskId, now()) { current ->
                if (!current.state.canCancel) current
                else current.copy(
                    state = WorkshopTaskState.CANCELLED,
                    progress = null,
                    retryable = false,
                    finishedAt = now(),
                    note = appendNote(current.note, cancelNote(current)),
                )
            }
            updated?.state == WorkshopTaskState.CANCELLED
        }
    }

    /**
     * 显式重试（只对失败任务）：
     * - 已拿到供应商任务号：只续查，不重提（[WorkshopRetryResult.Resumed]）；
     * - 已拿到产出列表：只续下载，不重提（[WorkshopRetryResult.Resumed]）；
     * - 以上都没有：退回「待确认」，由用户核对费用后再次 [confirm]（[WorkshopRetryResult.NeedsConfirmation]）——
     *   因为重新提交可能再次扣费，绝不自动确认。
     */
    suspend fun retry(taskId: String): WorkshopRetryResult {
        ensureLoaded()
        return stateMutex.withLock {
            val task = ledger.get(taskId) ?: return@withLock WorkshopRetryResult.Rejected("找不到任务 $taskId。")
            if (task.state != WorkshopTaskState.FAILED) {
                return@withLock WorkshopRetryResult.Rejected(
                    "任务 ${task.id} 当前为「${stateLabel(task.state)}」，只有失败的任务可以重试。",
                )
            }
            if (!task.retryable) {
                return@withLock WorkshopRetryResult.Rejected(
                    "任务 ${task.id} 的失败原因不支持重试：${task.error ?: "未知错误"}。请取消该任务后重新创建。",
                )
            }
            if (!settingsState.snapshot().paidToolsEnabled) {
                return@withLock WorkshopRetryResult.Rejected(
                    "付费生成总开关当前关闭，任务 ${task.id} 未重试。请先打开「允许 AI 发起付费生成」。",
                )
            }
            if (!task.remoteTaskId.isNullOrBlank()) {
                val updated = ledger.update(taskId, now()) { current ->
                    if (current.state != WorkshopTaskState.FAILED) current
                    else current.copy(
                        state = WorkshopTaskState.RUNNING,
                        error = null,
                        errorCode = null,
                        retryable = false,
                        progress = null,
                        finishedAt = null,
                        note = appendNote(current.note, "用户重试：继续查询原任务 ${current.remoteTaskId}，不会重复提交。"),
                    )
                } ?: return@withLock WorkshopRetryResult.Rejected("找不到任务 $taskId。")
                if (updated.state != WorkshopTaskState.RUNNING) {
                    return@withLock WorkshopRetryResult.Rejected("任务 ${task.id} 状态已变化，未重试，请刷新后重试。")
                }
                kickQueue()
                return@withLock WorkshopRetryResult.Resumed(updated)
            }
            if (task.remoteOutputs.isNotEmpty()) {
                val updated = ledger.update(taskId, now()) { current ->
                    if (current.state != WorkshopTaskState.FAILED) current
                    else current.copy(
                        state = WorkshopTaskState.DOWNLOADING,
                        error = null,
                        errorCode = null,
                        retryable = false,
                        progress = null,
                        finishedAt = null,
                        note = appendNote(current.note, "用户重试：只重新下载已生成的产物，不会重复提交。"),
                    )
                } ?: return@withLock WorkshopRetryResult.Rejected("找不到任务 $taskId。")
                if (updated.state != WorkshopTaskState.DOWNLOADING) {
                    return@withLock WorkshopRetryResult.Rejected("任务 ${task.id} 状态已变化，未重试，请刷新后重试。")
                }
                kickQueue()
                return@withLock WorkshopRetryResult.Resumed(updated)
            }
            // 没有任何供应商侧凭证：只能重新提交 → 退回待确认。
            val target = try {
                gateway.resolve(task)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock WorkshopRetryResult.Rejected("无法重新提交：${e.message ?: "所选模型当前不可用"}")
            }
            val invalid = validateTaskAgainstCapabilities(task, target.capabilities)
            if (invalid != null) return@withLock WorkshopRetryResult.Rejected("无法重新提交：$invalid")
            if (task.assets.isNotEmpty() && target.capabilities.requiresRemoteInputs) {
                val remoteReady = runCatching { GlobalContext.get().get<RemoteFileStore>().isConfigured }.getOrDefault(false)
                if (!remoteReady) {
                    return@withLock WorkshopRetryResult.Rejected("无法重新提交：当前视频接口要求参考图为公网链接，但尚未配置远程文件存储。")
                }
            }
            val updated = ledger.update(taskId, now()) { current ->
                if (current.state != WorkshopTaskState.FAILED) current
                else current.copy(
                    state = WorkshopTaskState.AWAITING_CONFIRMATION,
                    error = null,
                    errorCode = null,
                    retryable = false,
                    progress = null,
                    finishedAt = null,
                    submittedAt = null,
                    remoteTaskId = null,
                    remoteOutputs = emptyList(),
                    note = appendNote(
                        current.note,
                        "上次失败未拿到供应商任务号；已退回「待确认」。重新提交可能再次向供应商发起请求并扣费，请核对费用后再次确认。",
                    ),
                )
            } ?: return@withLock WorkshopRetryResult.Rejected("找不到任务 $taskId。")
            if (updated.state != WorkshopTaskState.AWAITING_CONFIRMATION) {
                return@withLock WorkshopRetryResult.Rejected("任务 ${task.id} 状态已变化，未重试，请刷新后重试。")
            }
            WorkshopRetryResult.NeedsConfirmation(updated)
        }
    }

    /** 删除一条任务记录（仅终态任务或待确认草稿；不删除已落盘的产物文件，避免误删回传会话里的引用）。 */
    suspend fun remove(taskId: String): Boolean {
        ensureLoaded()
        return stateMutex.withLock {
            val task = ledger.get(taskId) ?: return@withLock false
            if (!task.state.isTerminal && task.state != WorkshopTaskState.AWAITING_CONFIRMATION) return@withLock false
            ledger.remove(taskId)
        }
    }

    // ------------------------------------------------------------------ 队列

    /** 触发一次队列排水（WorkManager 唯一队列 + APPEND_OR_REPLACE；已取消的任务不会被重新拉起）。 */
    fun kickQueue() {
        val request = OneTimeWorkRequestBuilder<MediaWorkshopWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .addTag(QUEUE_WORK_TAG)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            QUEUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
    }

    /**
     * 应用启动 / 重新打开工坊时调用：确保账本已读入并补一次排水。
     * 未完成的任务（QUEUED / PREPARING / RUNNING / DOWNLOADING）会被恢复；
     * SUBMITTING 的任务只判定为「提交结果未知」的失败（绝不自动重提）；SUCCEEDED 未回传的会补回传。
     */
    suspend fun recover() {
        ensureLoaded()
        kickQueue()
    }

    /**
     * 串行排空队列：一次只跑一个任务（按 createdAt 升序），RUNNING 任务会按供应商任务号续查。
     * 任务状态流转全部由 [WorkshopRunner] 落到账本。
     */
    suspend fun drain() {
        ensureLoaded()
        drainMutex.withLock {
            while (true) {
                val next = ledger.tasks.value
                    .filter { it.state in DRAIN_STATES }
                    .minWithOrNull(compareBy<WorkshopTask> { it.createdAt }.thenBy { it.id })
                    ?: break
                try {
                    runner.run(next.id, next.attempts)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val current = ledger.get(next.id)
                    if (current != null && (current.state == WorkshopTaskState.QUEUED || current.state == WorkshopTaskState.PREPARING)) {
                        ledger.update(next.id, now()) { item ->
                            if (item.state != WorkshopTaskState.QUEUED && item.state != WorkshopTaskState.PREPARING) item
                            else item.copy(
                                state = WorkshopTaskState.FAILED,
                                error = "队列处理异常：${e.message ?: e.javaClass.simpleName}。未拿到供应商任务号，重试不会重复扣费。",
                                errorCode = "E_INTERNAL",
                                retryable = true,
                                progress = null,
                                finishedAt = now(),
                            )
                        }
                    }
                    break
                }
                val after = ledger.get(next.id)
                if (after != null && after.state in DRAIN_STATES) {
                    // 状态没有推进（token 过期 / 被其他流程接管等）→ 让出队列，避免忙等。
                    break
                }
            }
        }
        deliverPending()
    }

    // ------------------------------------------------------------------ 结果回传

    /** 把已完成但尚未回传的结果发回发起会话（尽量一次；失败保留 delivered=false，下次排水/启动时补发）。 */
    suspend fun deliverPending() {
        val pending = ledger.tasks.value.filter { task ->
            task.state == WorkshopTaskState.SUCCEEDED &&
                !task.delivered &&
                !task.originConversationId.isNullOrBlank()
        }
        if (pending.isEmpty()) return
        for (task in pending) {
            runCatching { deliverOne(task) }
        }
    }

    private suspend fun deliverOne(task: WorkshopTask) {
        val conversationId = runCatching { Uuid.parse(task.originConversationId!!) }.getOrNull()
        if (conversationId == null) {
            markDelivered(task.id, "原会话编号无法识别，结果保留在图像创作工坊。")
            return
        }
        val repository = runCatching { GlobalContext.get().get<ConversationRepository>() }.getOrNull()
        val exists = if (repository == null) true else runCatching { repository.getConversationById(conversationId) != null }.getOrDefault(true)
        if (!exists) {
            markDelivered(task.id, "原会话已不存在，结果保留在图像创作工坊。")
            return
        }
        val chatDelivery = runCatching { GlobalContext.get().get<ChatDelivery>() }.getOrNull()
            ?: return
        val parts = buildDeliveryParts(task)
        if (parts.isEmpty()) return
        chatDelivery.sendMessage(conversationId, parts, answer = false)
        ledger.update(task.id, now()) { current -> current.copy(delivered = true, updatedAt = current.updatedAt) }
    }

    private suspend fun markDelivered(taskId: String, note: String) {
        ledger.update(taskId, now()) { current ->
            if (current.delivered) current
            else current.copy(delivered = true, note = appendNote(current.note, note))
        }
    }

    private fun buildDeliveryParts(task: WorkshopTask): List<UIMessagePart> {
        val files = task.outputs.mapNotNull { output ->
            runCatching { slotStore.resolvePrivateFile(output.path) }.getOrNull()?.takeIf { it.isFile }?.let { output to it }
        }
        if (files.isEmpty()) return emptyList()
        val noun = if (task.kind == MediaKind.VIDEO) "视频" else "图片"
        val header = buildString {
            append("🎨 图像创作工坊：任务 ").append(task.id).append(" 已完成，共 ").append(files.size).append(" ").append(noun)
            append("（申请 ").append(task.count).append(" ").append(noun).append("）。")
            append("供应商：").append(task.providerName).append("；模型：").append(task.modelName).append("。")
            append("预估费用：").append(task.estimate.display()).append("。")
            if (!task.note.isNullOrBlank()) append("备注：").append(task.note).append("。")
        }
        return buildList {
            add(UIMessagePart.Text(header))
            for ((output, file) in files) {
                val url = Uri.fromFile(file).toString()
                if (output.isVideo) add(UIMessagePart.Video(url = url)) else add(UIMessagePart.Image(url = url))
            }
        }
    }

    // ------------------------------------------------------------------ 内部校验

    private fun validateTaskAgainstCapabilities(task: WorkshopTask, capabilities: MediaGenerationCapabilities): String? {
        if (task.count < 1 || task.count > WORKSHOP_MAX_IMAGES) {
            return "申请数量 ${task.count} 不在 1–$WORKSHOP_MAX_IMAGES 范围内。"
        }
        if (task.kind == MediaKind.VIDEO && task.count != 1) return "视频生成一次只能产出 1 条。"
        if (task.count > 1 && MediaGenerationParameter.COUNT !in capabilities.parameters) {
            return "当前模型不支持一次生成多张（申请了 ${task.count} 张），请改成 1 张后重试。"
        }
        val roles = task.assets.map { it.role }.toSet()
        if (ImageRole.REFERENCE in roles && ImageRole.REFERENCE !in capabilities.imageRoles) {
            return "当前模型 / 接口不支持参考图或改图，请先清空参考图再申请。"
        }
        if (ImageRole.FIRST_FRAME in roles && ImageRole.FIRST_FRAME !in capabilities.imageRoles) {
            return "当前模型 / 接口不支持首帧图。"
        }
        if (ImageRole.LAST_FRAME in roles && ImageRole.LAST_FRAME !in capabilities.imageRoles) {
            return "当前模型 / 接口不支持尾帧图。"
        }
        if (capabilities.framesExcludeReferences &&
            ImageRole.REFERENCE in roles &&
            (ImageRole.FIRST_FRAME in roles || ImageRole.LAST_FRAME in roles)
        ) {
            return "当前接口不允许把参考图与首帧 / 尾帧混用。"
        }
        if (capabilities.requiresPrompt && task.prompt.isBlank()) return "当前模型要求填写提示词。"
        if (task.resolution == null && MediaGenerationParameter.RESOLUTION in capabilities.requiredParameters) {
            return "缺少必填参数：分辨率。"
        }
        if (task.aspectRatio == null && MediaGenerationParameter.ASPECT_RATIO in capabilities.requiredParameters) {
            return "缺少必填参数：宽高比。"
        }
        if (task.durationSeconds == null && MediaGenerationParameter.DURATION in capabilities.requiredParameters) {
            return "缺少必填参数：时长。"
        }
        if (task.generateAudio == null && MediaGenerationParameter.GENERATE_AUDIO in capabilities.requiredParameters) {
            return "缺少必填参数：是否生成音频。"
        }
        if (task.watermark == null && MediaGenerationParameter.WATERMARK in capabilities.requiredParameters) {
            return "缺少必填参数：是否加水印。"
        }
        if (task.seed == null && MediaGenerationParameter.SEED in capabilities.requiredParameters) {
            return "缺少必填参数：随机种子。"
        }
        return null
    }

    private fun fingerprintOf(
        kind: MediaKind,
        target: WorkshopModelOption,
        plan: WorkshopPlan,
        assets: List<WorkshopAsset>,
        conversationId: String?,
    ): String = listOf(
        kind.name,
        target.providerId,
        target.modelId,
        plan.prompt.trim(),
        plan.count.toString(),
        plan.resolution.orEmpty(),
        plan.aspectRatio.orEmpty(),
        plan.durationSeconds?.toString().orEmpty(),
        plan.generateAudio?.toString().orEmpty(),
        plan.watermark?.toString().orEmpty(),
        plan.seed?.toString().orEmpty(),
        assets.joinToString(",") { "${it.role}:${it.path}" },
        conversationId.orEmpty(),
    ).joinToString("|")

    private fun fingerprintOf(task: WorkshopTask): String = listOf(
        task.kind.name,
        task.providerId,
        task.modelId,
        task.prompt.trim(),
        task.count.toString(),
        task.resolution.orEmpty(),
        task.aspectRatio.orEmpty(),
        task.durationSeconds?.toString().orEmpty(),
        task.generateAudio?.toString().orEmpty(),
        task.watermark?.toString().orEmpty(),
        task.seed?.toString().orEmpty(),
        task.assets.joinToString(",") { "${it.role}:${it.path}" },
        task.originConversationId.orEmpty(),
    ).joinToString("|")

    private fun cancelNote(task: WorkshopTask): String = when (task.state) {
        WorkshopTaskState.RUNNING -> "已取消：停止查询供应商任务；供应商可能已在生成并计费，请到供应商后台核对。"
        WorkshopTaskState.SUBMITTING -> "已取消：提交请求可能已发出且结果未知，供应商可能已受理并计费，请到供应商后台核对。"
        WorkshopTaskState.DOWNLOADING -> "已取消：停止下载已生成的产物（可能已在供应商侧计费）。"
        else -> "用户已取消（未向供应商提交请求，不会扣费）。"
    }

    private fun appendNote(existing: String?, extra: String): String = when {
        existing.isNullOrBlank() -> extra
        existing.contains(extra) -> existing
        else -> "$existing；$extra"
    }

    companion object {
        const val ROOT_DIR = "media_workshop"
        const val QUEUE_WORK_NAME = "media_workshop_queue"
        const val QUEUE_WORK_TAG = "media-workshop"
        const val WORKER_INPUT_TASK_ID = "task_id"
        const val WORKER_INPUT_REASON = "reason"
        const val WORKSHOP_MAX_IMAGES = 4

        /** 同一时刻这条队列只串行处理一个任务；这些状态的账本项都是排水候选。 */
        private val DRAIN_STATES = setOf(
            WorkshopTaskState.QUEUED,
            WorkshopTaskState.PREPARING,
            WorkshopTaskState.SUBMITTING,
            WorkshopTaskState.RUNNING,
            WorkshopTaskState.DOWNLOADING,
        )

        @Volatile
        private var instance: MediaWorkshop? = null

        fun get(context: Context): MediaWorkshop =
            instance ?: synchronized(this) {
                instance ?: MediaWorkshop(context.applicationContext).also { instance = it }
            }
    }
}

/** 任务状态的中文标签（工具层 / UI 共用）。 */
fun stateLabel(state: WorkshopTaskState): String = when (state) {
    WorkshopTaskState.AWAITING_CONFIRMATION -> "待确认"
    WorkshopTaskState.QUEUED -> "排队中"
    WorkshopTaskState.PREPARING -> "准备输入素材"
    WorkshopTaskState.SUBMITTING -> "正在提交"
    WorkshopTaskState.RUNNING -> "生成中"
    WorkshopTaskState.DOWNLOADING -> "下载产物"
    WorkshopTaskState.SUCCEEDED -> "已完成"
    WorkshopTaskState.FAILED -> "失败"
    WorkshopTaskState.CANCELLED -> "已取消"
}
