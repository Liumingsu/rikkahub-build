package me.rerere.rikkahub.data.mediagen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import me.rerere.mediagen.model.MediaGenerationOutput
import me.rerere.mediagen.model.MediaGenerationStatus
import me.rerere.mediagen.model.MediaGenerationTask
import java.io.File
import java.util.Locale

/** 网关层可预期的「配置/能力」错误：消息会原样给用户看，不自动重试。 */
class WorkshopGatewayException(message: String) : Exception(message)

/**
 * 工坊与真实媒体后端之间的边界。Runner 只依赖这个接口，因此状态机可在 JVM 里用假网关完整单测。
 *
 * [T] 是网关解析出来的目标（真实实现里是 provider setting + model + capabilities）。
 */
interface WorkshopGateway<T> {
    /** 按任务里记录的供应商/模型 id 重新解析当前配置；模型被删/不再支持对应能力时抛 [WorkshopGatewayException]。 */
    suspend fun resolve(task: WorkshopTask): T

    /** 准备输入素材：本地可用的接口返回绝对路径；需要公网 URL 的接口把参考图逐个上传后返回 URL。顺序与 [WorkshopTask.assets] 一致。 */
    suspend fun prepareInputs(task: WorkshopTask, target: T): List<String>

    /** 向供应商提交生成请求（可能扣费）。只有 Runner 在落盘 SUBMITTING 之后才会调用。 */
    suspend fun create(task: WorkshopTask, target: T, inputUrls: List<String>): MediaGenerationTask

    /** 查询供应商任务状态与产出（不扣费）。 */
    suspend fun query(task: WorkshopTask, target: T, remoteTaskId: String): MediaGenerationTask

    /** 把一个远程产出落盘到 [targetFile]（staged 文件复制 / URL 下载）。 */
    suspend fun downloadOutput(task: WorkshopTask, target: T, index: Int, remote: WorkshopRemoteOutput, targetFile: File)

    /** 补充图片宽高、视频时长/封面等元数据，返回最终产出描述（path 相对 filesDir）。 */
    suspend fun finishOutput(task: WorkshopTask, target: T, index: Int, remote: WorkshopRemoteOutput, file: File): WorkshopOutput
}

/**
 * 工坊任务的执行状态机（单一队列串行执行，一次只跑一个任务）。
 *
 * 防重复扣费的核心约定（单测覆盖）：
 * 1. 发 create 之前先落盘 `SUBMITTING + attempts+1`；此后任何异常/崩溃都只会得到 `submit_uncertain` 失败，**绝不自动重提**。
 * 2. 只有 `state == QUEUED` 且 `attempts == runToken` 的队列项才允许进入提交流程；旧队列项（token 过期）直接跳过。
 * 3. 已经拿到 `remoteTaskId` 的任务重试只续查；已经拿到 `remoteOutputs` 的任务重试只续下载；两者都不会再次 create。
 * 4. 用户取消后不再发起新的 create；若 create 已发出且随后返回，只记录远程任务号，不改回完成态。
 */
class WorkshopRunner<T>(
    private val ledger: WorkshopLedger,
    private val gateway: WorkshopGateway<T>,
    private val filesDir: File,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val maxPollIntervalMs: Long = DEFAULT_MAX_POLL_INTERVAL_MS,
    private val maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
    private val maxQueryFailures: Int = DEFAULT_MAX_QUERY_FAILURES,
    private val downloadAttempts: Int = DEFAULT_DOWNLOAD_ATTEMPTS,
    /** 等待 [ms] 毫秒；若期间用户取消则提前返回 true。 */
    private val pause: suspend (taskId: String, ms: Long) -> Boolean = { _, ms ->
        delay(ms)
        false
    },
    private val isCancelled: suspend (taskId: String) -> Boolean = { id ->
        ledger.get(id)?.state == WorkshopTaskState.CANCELLED
    },
) {
    /** 执行一个队列项。[runToken] 是入队时任务的 attempts；用于让过期队列项失效。 */
    suspend fun run(taskId: String, runToken: Int) {
        val task = ledger.get(taskId) ?: return
        when (task.state) {
            WorkshopTaskState.QUEUED, WorkshopTaskState.PREPARING -> {
                if (task.attempts == runToken) submitFlow(task, runToken)
            }

            WorkshopTaskState.SUBMITTING -> {
                // 上一次 Worker 在 create 在途时被杀/崩溃 → 不确定供应商是否已受理。绝不自动重提。
                if (task.attempts == runToken + 1) {
                    markFailed(task.id, E_SUBMIT_UNCERTAIN, SUBMIT_UNCERTAIN_MESSAGE, retryable = true)
                }
            }

            WorkshopTaskState.RUNNING, WorkshopTaskState.DOWNLOADING -> {
                if (task.attempts == runToken || task.attempts == runToken + 1) resumeFlow(task)
            }

            else -> Unit
        }
    }

    private suspend fun resumeFlow(task: WorkshopTask) {
        when (task.state) {
            WorkshopTaskState.RUNNING -> {
                val remoteId = task.remoteTaskId
                if (remoteId.isNullOrBlank()) {
                    markFailed(task.id, E_POLL_FAILED, "任务缺少供应商任务号，无法继续查询；请取消后重新提交。", retryable = false)
                    return
                }
                val target = resolveOrFail(task) ?: return
                pollAndFinish(task, target, remoteId)
            }

            WorkshopTaskState.DOWNLOADING -> downloadFlow(task)
            else -> Unit
        }
    }

    // ------------------------------------------------------------------ 提交流程

    private suspend fun submitFlow(initial: WorkshopTask, runToken: Int) {
        var task = ledger.get(initial.id) ?: return
        if (task.state.isTerminal || task.state == WorkshopTaskState.CANCELLED) return
        if (isCancelled(task.id)) return

        val target = resolveOrFail(task) ?: return
        if (isCancelled(task.id)) return

        if (task.state == WorkshopTaskState.QUEUED) {
            task = ledger.update(task.id, now()) { current ->
                if (current.state != WorkshopTaskState.QUEUED) current
                else current.copy(
                    state = WorkshopTaskState.PREPARING,
                    progress = null,
                    error = null,
                    errorCode = null,
                    retryable = false,
                    finishedAt = null,
                )
            } ?: return
            if (task.state != WorkshopTaskState.PREPARING) return
        }

        // 准备输入素材（上传参考图等）；失败不扣费，可直接重试（重试会退回待确认再提交）。
        val inputUrls = try {
            gateway.prepareInputs(task, target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isCancelled(task.id)) return
            markFailed(task.id, E_PREPARE_FAILED, "准备参考素材失败：${e.displayMessage()}。未向供应商提交，不会扣费。", retryable = true)
            return
        }
        if (isCancelled(task.id)) return

        // ★ 关键：先落盘「提交中 + attempts+1」，再发 create。之后任何异常都不能自动重提。
        val submitting = ledger.update(task.id, now()) { current ->
            if (current.state != WorkshopTaskState.PREPARING) current
            else current.copy(
                state = WorkshopTaskState.SUBMITTING,
                attempts = runToken + 1,
                progress = null,
                error = null,
                errorCode = null,
                retryable = false,
                finishedAt = null,
            )
        } ?: return
        if (submitting.state != WorkshopTaskState.SUBMITTING) return
        if (isCancelled(submitting.id)) return

        val created = try {
            gateway.create(submitting, target, inputUrls)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isCancelled(submitting.id)) {
                ledger.update(submitting.id, now()) { current ->
                    if (current.state == WorkshopTaskState.CANCELLED) {
                        current.copy(note = "已取消等待；但提交请求已发出且结果未知，供应商可能已受理并计费，请到供应商后台核对。")
                    } else {
                        current
                    }
                }
                return
            }
            markFailed(submitting.id, E_SUBMIT_UNCERTAIN, SUBMIT_UNCERTAIN_MESSAGE + "（${e.displayMessage()}）", retryable = true)
            return
        }

        val after = ledger.get(submitting.id) ?: return
        if (after.state == WorkshopTaskState.CANCELLED) {
            // create 在取消之后才返回：只补记远程任务号与说明，保持 CANCELLED。
            if (created.id.isNotBlank()) {
                ledger.update(submitting.id, now()) { current ->
                    if (current.state == WorkshopTaskState.CANCELLED) {
                        current.copy(
                            remoteTaskId = current.remoteTaskId ?: created.id,
                            note = "已取消等待；但供应商已受理（远程任务 ${created.id}），可能继续生成并计费。",
                        )
                    } else {
                        current
                    }
                }
            }
            return
        }

        if (created.id.isBlank()) {
            markFailed(submitting.id, E_SUBMIT_UNCERTAIN, SUBMIT_UNCERTAIN_MESSAGE + "（供应商没有返回任务号）", retryable = true)
            return
        }

        if (created.isTerminal) {
            // 同步接口：create 直接返回终态与产出
            val marked = ledger.update(submitting.id, now()) { current ->
                current.copy(remoteTaskId = created.id, submittedAt = current.submittedAt ?: now())
            } ?: return
            handleTerminal(marked, target, created)
            return
        }

        val running = ledger.update(submitting.id, now()) { current ->
            if (current.state != WorkshopTaskState.SUBMITTING) current
            else current.copy(
                state = WorkshopTaskState.RUNNING,
                remoteTaskId = created.id,
                submittedAt = current.submittedAt ?: now(),
                // 真实后端任务只有状态、没有百分比进度；按状态给一个粗粒度进度（10=排队，50=生成中）。
                progress = if (created.status == MediaGenerationStatus.RUNNING) 50 else 10,
                error = null,
                errorCode = null,
                retryable = false,
            )
        } ?: return
        if (running.state != WorkshopTaskState.RUNNING) return
        pollAndFinish(running, target, created.id)
    }

    // ------------------------------------------------------------------ 轮询

    private suspend fun pollAndFinish(task: WorkshopTask, target: T, remoteTaskId: String) {
        val deadline = (task.submittedAt ?: now()) + maxWaitMs
        var failures = 0
        var current = task
        while (true) {
            if (isCancelled(current.id)) return
            val result = runCatching { gateway.query(current, target, remoteTaskId) }
            val remote = result.getOrNull()
            if (remote != null) {
                failures = 0
                if (remote.isTerminal) {
                    val latest = ledger.get(current.id) ?: return
                    handleTerminal(latest, target, remote)
                    return
                }
                var afterUpdate: WorkshopTask? = null
                ledger.update(current.id, now()) { t ->
                    if (t.state == WorkshopTaskState.RUNNING) {
                        t.copy(
                            progress = when (remote.status) {
                                MediaGenerationStatus.QUEUED -> 10
                                MediaGenerationStatus.RUNNING -> 50
                                else -> t.progress
                            },
                        )
                    } else {
                        t
                    }
                }?.let { afterUpdate = it }
                current = afterUpdate ?: return
                if (current.state == WorkshopTaskState.CANCELLED || current.state.isTerminal) return
            } else {
                val error = result.exceptionOrNull()
                if (error is CancellationException) throw error
                failures++
                if (failures >= maxQueryFailures) {
                    markFailed(
                        current.id,
                        E_POLL_FAILED,
                        "查询生成进度连续失败（${error?.displayMessage() ?: "未知错误"}）。重试会继续查询同一任务，不会重复提交或再次扣费。",
                        retryable = true,
                        keepRemoteTaskId = true,
                    )
                    return
                }
            }

            if (now() >= deadline) {
                markFailed(
                    current.id,
                    E_POLL_TIMEOUT,
                    "等待生成结果超时。重试会继续查询同一任务，不会重复提交或再次扣费。",
                    retryable = true,
                    keepRemoteTaskId = true,
                )
                return
            }
            val delayMs = pollDelay(failures)
            val cancelledWhileWaiting = pause(current.id, delayMs)
            if (cancelledWhileWaiting || isCancelled(current.id)) return
        }
    }

    private fun pollDelay(failures: Int): Long {
        val base = pollIntervalMs.coerceAtLeast(1L)
        val multiplier = 1L shl failures.coerceIn(0, 4)
        val candidate = if (base > Long.MAX_VALUE / multiplier) Long.MAX_VALUE else base * multiplier
        return candidate.coerceAtMost(maxPollIntervalMs.coerceAtLeast(base))
    }

    // ------------------------------------------------------------------ 终态处理

    private suspend fun handleTerminal(task: WorkshopTask, target: T, remote: MediaGenerationTask) {
        if (task.state == WorkshopTaskState.CANCELLED || task.state.isTerminal) return
        when (remote.status) {
            MediaGenerationStatus.SUCCEEDED -> {
                val staged = try {
                    stageOutputs(task, remote.outputs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    markFailed(
                        task.id,
                        E_STAGE_FAILED,
                        "供应商已生成成功，但暂存结果失败（${e.displayMessage()}）。重试会重新查询/处理同一任务，不会重复提交或再次扣费。",
                        retryable = true,
                        keepRemoteTaskId = true,
                    )
                    return
                }
                if (staged.isEmpty()) {
                    markFailed(
                        task.id,
                        E_NO_OUTPUT,
                        "供应商返回成功但没有产出。重试需要重新提交，可能再次扣费（会先让你确认）。",
                        retryable = true,
                    )
                    return
                }
                var downloading: WorkshopTask? = null
                ledger.update(task.id, now()) { current ->
                    if (current.state == WorkshopTaskState.RUNNING || current.state == WorkshopTaskState.SUBMITTING) {
                        current.copy(
                            state = WorkshopTaskState.DOWNLOADING,
                            remoteOutputs = staged,
                            remoteTaskId = null,
                            progress = 90,
                            error = null,
                            errorCode = null,
                            retryable = false,
                        )
                    } else {
                        current
                    }
                }?.let { downloading = it }
                val ready = downloading ?: return
                if (ready.state != WorkshopTaskState.DOWNLOADING) return
                if (isCancelled(ready.id)) return
                downloadFlow(ready)
            }

            else -> {
                val reason = remote.error?.let { error -> listOfNotNull(error.code, error.message).joinToString(" · ") }
                    ?.takeIf(String::isNotBlank)
                    ?: "供应商返回状态 ${remote.status.name}"
                markFailed(
                    task.id,
                    "provider_${remote.status.name.lowercase(Locale.ROOT)}",
                    "供应商生成失败：$reason。重试需要重新提交并可能再次扣费（会先让你确认）。",
                    retryable = true,
                )
            }
        }
    }

    /** 把这次远程返回的产出描述持久化下来：内联字节先写 staging 文件，URL 原样记下。 */
    private suspend fun stageOutputs(task: WorkshopTask, outputs: List<MediaGenerationOutput>): List<WorkshopRemoteOutput> {
        val stagingDir = File(filesDir, STAGING_DIR).apply { mkdirs() }
        val rootCanonical = filesDir.canonicalFile
        val result = ArrayList<WorkshopRemoteOutput>(outputs.size)
        outputs.forEachIndexed { index, out ->
            val mime = out.mimeType.ifBlank { if (task.kind == me.rerere.mediagen.model.MediaKind.VIDEO) "video/mp4" else "image/png" }
            val data = out.data
            if (data != null && data.isNotEmpty()) {
                val ext = extensionForMime(mime, out.url)
                val staged = File(stagingDir, "${task.id}-$index.$ext")
                try {
                    staged.writeBytes(data)
                    if (!ReferenceSlotStore.isInside(rootCanonical, staged.canonicalFile)) {
                        throw IllegalStateException("staging 路径越界")
                    }
                    result += WorkshopRemoteOutput(
                        url = out.url,
                        stagedPath = staged.canonicalFile.relativeTo(rootCanonical).path.replace('\\', '/'),
                        mimeType = mime,
                        durationSeconds = out.durationSeconds,
                        resolution = out.resolution,
                        aspectRatio = out.aspectRatio,
                        lastFrameUrl = out.lastFrameUrl,
                    )
                } catch (e: Exception) {
                    // 写不了 staging 但有可下载 URL：退回按 URL 下载
                    if (!out.url.isNullOrBlank()) {
                        result += WorkshopRemoteOutput(
                            url = out.url,
                            mimeType = mime,
                            durationSeconds = out.durationSeconds,
                            resolution = out.resolution,
                            aspectRatio = out.aspectRatio,
                            lastFrameUrl = out.lastFrameUrl,
                        )
                    } else {
                        throw e
                    }
                }
            } else if (!out.url.isNullOrBlank()) {
                result += WorkshopRemoteOutput(
                    url = out.url,
                    mimeType = mime,
                    durationSeconds = out.durationSeconds,
                    resolution = out.resolution,
                    aspectRatio = out.aspectRatio,
                    lastFrameUrl = out.lastFrameUrl,
                )
            }
        }
        return result
    }

    // ------------------------------------------------------------------ 下载/落盘

    private suspend fun downloadFlow(initial: WorkshopTask) {
        val task = ledger.get(initial.id) ?: return
        if (task.state != WorkshopTaskState.DOWNLOADING) return
        if (isCancelled(task.id)) return
        val target = resolveOrFail(task) ?: return
        val remotes = task.remoteOutputs
        if (remotes.isEmpty()) {
            markFailed(task.id, E_DOWNLOAD_FAILED, "任务没有可下载的产出记录。重试需要重新提交，可能再次扣费（会先让你确认）。", retryable = true)
            return
        }
        val outDir = File(filesDir, "$OUTPUT_DIR/${task.id}").apply { mkdirs() }
        val results = ArrayList<WorkshopOutput>(remotes.size)
        remotes.forEachIndexed { index, remote ->
            if (isCancelled(task.id)) return
            val ext = extensionForMime(remote.mimeType.ifBlank { "application/octet-stream" }, remote.url)
            val targetFile = File(outDir, "out-$index.$ext")
            var lastError: Exception? = null
            var ok = false
            for (attempt in 1..downloadAttempts.coerceAtLeast(1)) {
                if (isCancelled(task.id)) return
                try {
                    targetFile.delete()
                    gateway.downloadOutput(task, target, index, remote, targetFile)
                    if (targetFile.isFile && targetFile.length() > 0L) {
                        ok = true
                        break
                    }
                    lastError = IllegalStateException("下载结果为空文件")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
                if (attempt < downloadAttempts.coerceAtLeast(1)) {
                    if (pause(task.id, pollIntervalMs.coerceAtLeast(1L))) return
                }
            }
            if (!ok) {
                // 已付费的结果只差下载：保留 remoteOutputs，重试（或重启恢复）只续下载，不会再提交。
                markFailed(
                    task.id,
                    E_DOWNLOAD_FAILED,
                    "结果已生成但下载失败（${lastError?.displayMessage() ?: "未知错误"}）。重试只会重新下载，不会重复提交或再次扣费。",
                    retryable = true,
                    keepRemoteOutputs = true,
                )
                return
            }
            val finished = try {
                gateway.finishOutput(task, target, index, remote, targetFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 元数据/封面提取失败不影响产出本身：用基础信息兜底
                WorkshopOutput(
                    path = relativeToFilesDir(targetFile),
                    mimeType = remote.mimeType.ifBlank { mimeFromExtension(ext) },
                    isVideo = remote.mimeType.startsWith("video/") || task.kind == me.rerere.mediagen.model.MediaKind.VIDEO,
                    durationSeconds = remote.durationSeconds,
                )
            }
            results += finished
        }
        if (isCancelled(task.id)) return
        val note = if (results.size < task.count) {
            "供应商实际返回 ${results.size} 张/条（申请 ${task.count}），全部已保存。"
        } else {
            null
        }
        ledger.update(task.id, now()) { current ->
            if (current.state == WorkshopTaskState.DOWNLOADING) {
                current.copy(
                    state = WorkshopTaskState.SUCCEEDED,
                    outputs = results,
                    progress = 100,
                    error = null,
                    errorCode = null,
                    retryable = false,
                    remoteOutputs = emptyList(),
                    remoteTaskId = null,
                    delivered = false,
                    note = note ?: current.note,
                    finishedAt = now(),
                )
            } else {
                current
            }
        }
    }

    // ------------------------------------------------------------------ 工具函数

    private suspend fun resolveOrFail(task: WorkshopTask): T? {
        return try {
            gateway.resolve(task)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markFailed(
                task.id,
                E_CONFIG_INVALID,
                "无法继续：${e.displayMessage()}。任务已停止，不会重试或重复提交。",
                retryable = false,
            )
            null
        }
    }

    private suspend fun markFailed(
        taskId: String,
        code: String,
        message: String,
        retryable: Boolean,
        keepRemoteTaskId: Boolean = false,
        keepRemoteOutputs: Boolean = false,
    ) {
        ledger.update(taskId, now()) { current ->
            if (current.state == WorkshopTaskState.CANCELLED) {
                current
            } else {
                current.copy(
                    state = WorkshopTaskState.FAILED,
                    error = message,
                    errorCode = code,
                    retryable = retryable,
                    progress = null,
                    finishedAt = now(),
                    remoteTaskId = if (keepRemoteTaskId) current.remoteTaskId else null,
                    remoteOutputs = if (keepRemoteOutputs) current.remoteOutputs else emptyList(),
                )
            }
        }
    }

    private fun relativeToFilesDir(file: File): String {
        val root = filesDir.canonicalFile
        val canonical = file.canonicalFile
        return canonical.relativeTo(root).path.replace('\\', '/')
    }

    companion object {
        const val STAGING_DIR = "media_workshop/staging"
        const val OUTPUT_DIR = "media_workshop/outputs"

        const val DEFAULT_POLL_INTERVAL_MS = 5_000L
        const val DEFAULT_MAX_POLL_INTERVAL_MS = 60_000L
        const val DEFAULT_MAX_WAIT_MS = 60L * 60L * 1000L
        const val DEFAULT_MAX_QUERY_FAILURES = 20
        const val DEFAULT_DOWNLOAD_ATTEMPTS = 3

        const val E_SUBMIT_UNCERTAIN = "submit_uncertain"
        const val E_PREPARE_FAILED = "prepare_failed"
        const val E_POLL_FAILED = "poll_failed"
        const val E_POLL_TIMEOUT = "poll_timeout"
        const val E_DOWNLOAD_FAILED = "download_failed"
        const val E_STAGE_FAILED = "stage_failed"
        const val E_NO_OUTPUT = "no_output"
        const val E_CONFIG_INVALID = "config_invalid"
        const val E_CANCELLED = "cancelled"

        const val SUBMIT_UNCERTAIN_MESSAGE =
            "提交结果不确定：供应商可能已经受理并计费。为避免重复扣费，应用不会自动重新提交。请先确认供应商侧是否有该任务，再决定是否在任务卡片上手动重试（重试会先让你确认可能产生的费用）。"
    }
}

private fun Throwable.displayMessage(): String = message?.takeIf(String::isNotBlank) ?: javaClass.simpleName

/** 由 MIME/URL 推断文件扩展名；用于落盘文件名（不参与 MIME 判定）。 */
fun extensionForMime(mimeType: String, urlOrPath: String? = null): String {
    val mime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return when (mime) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/svg+xml" -> "svg"
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/x-matroska" -> "mkv"
        else -> urlExtension(urlOrPath) ?: if (mime.startsWith("video/")) "mp4" else if (mime.startsWith("image/")) "png" else "bin"
    }
}

private fun urlExtension(urlOrPath: String?): String? {
    val raw = urlOrPath?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val name = raw.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return ext.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}

private fun mimeFromExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "mp4" -> "video/mp4"
    "webm" -> "video/webm"
    "mov" -> "video/quicktime"
    else -> "application/octet-stream"
}
