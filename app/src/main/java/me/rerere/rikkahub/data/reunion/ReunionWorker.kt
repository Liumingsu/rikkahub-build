package me.rerere.rikkahub.data.reunion

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.ChatRequestFactory
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
import me.rerere.rikkahub.data.ai.tools.deferred.estimateTextTokens
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.contextCheckpointMessage
import me.rerere.rikkahub.data.model.toMessageNode
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.uuid.Uuid

data class ReunionWorkerState(
    val archiveId: String = "",
    val running: Boolean = false,
    val stage: String = "",
    val progress: Int = 0,
    val progressTotal: Int = 0,
    val message: String = "",
    val isError: Boolean = false,
)

/** 大档案语义索引后台补齐状态；与主整理状态分开，补齐期间不阻塞打开重逢对话或滚动记忆。 */
data class ReunionVectorState(
    val archiveId: String = "",
    val running: Boolean = false,
    val paused: Boolean = false,
    val done: Boolean = false,
    val progress: Int = 0,
    val progressTotal: Int = 0,
    val message: String = "",
    val isError: Boolean = false,
)

/**
 * 重逢整理的流水线：分块 → 本地语义索引 → 按真实上下文用量滚动压缩记忆。
 *
 * 每次达到设置的上下文阈值（60%–80%）时，把「上一份记忆 + 这一段新原文」交给与聊天完全相同的
 * 压缩请求，写成先生本人的第一人称 assistant 记忆，再继续往后走；旧原文始终只读保存在
 * reunion.db，供重逢对话向上翻看。原文不删改，全部阶段可中断、可重试。
 */
object ReunionWorker : KoinComponent {
    private const val TAG = "ReunionWorker"
    // 18k 轮旧对话会切成上万段；全量本地向量化在手机上动辄几十分钟，不能在“开始整理”时堵住摘要。
    // 小档案保留语义索引，大档案先做全文检索 + 滚动记忆，避免界面长时间停在 0。
    private const val MAX_AUTO_SEMANTIC_CHUNKS = 200
    private const val VECTOR_PREFS = "reunion_vector_worker"
    private const val VECTOR_BATCH = 8
    private const val VECTOR_YIELD_MS = 24L

    private val settingsStore: SettingsStore by inject()
    private val requestFactory: ChatRequestFactory by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _states = MutableStateFlow<Map<String, ReunionWorkerState>>(emptyMap())
    val states: StateFlow<Map<String, ReunionWorkerState>> = _states.asStateFlow()

    // 后台语义索引：单独用单线程的 Default 调度器、串行执行；主整理任务存在时主动让路。
    private val vectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val vectorMutex = Mutex()
    private val vectorJobs = ConcurrentHashMap<String, Job>()
    private val vectorTokens = ConcurrentHashMap<String, Any>()
    private val _vectorStates = MutableStateFlow<Map<String, ReunionVectorState>>(emptyMap())
    val vectorStates: StateFlow<Map<String, ReunionVectorState>> = _vectorStates.asStateFlow()

    fun stateOf(archiveId: String): ReunionWorkerState = _states.value[archiveId] ?: ReunionWorkerState(archiveId = archiveId)
    fun isRunning(archiveId: String): Boolean = jobs[archiveId]?.isActive == true
    fun vectorStateOf(archiveId: String): ReunionVectorState = _vectorStates.value[archiveId] ?: ReunionVectorState(archiveId = archiveId)
    fun isVectorRunning(archiveId: String): Boolean = vectorJobs[archiveId]?.isActive == true || _vectorStates.value[archiveId]?.running == true

    @Synchronized
    fun start(context: Context, archiveId: String): Boolean {
        if (jobs[archiveId]?.isActive == true) return false
        val appContext = context.applicationContext
        publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = true, stage = "准备整理", message = "正在翻开重逢档案…"))
        val newJob = scope.launch {
            try {
                runArchive(appContext, archiveId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "重逢整理失败", e)
                val msg = "整理暂时停住：${e.message ?: "未知错误"}"
                runCatching { ReunionStore.updateStatus(context = appContext, archiveId = archiveId, stage = ReunionStore.STAGE_ERROR, message = msg) }
                publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, isError = true, message = msg))
            } finally {
                jobs.remove(archiveId)
            }
        }
        jobs[archiveId] = newJob
        return true
    }

    @Synchronized
    fun cancel() {
        jobs.values.toList().forEach { it.cancel() }
        vectorJobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        vectorJobs.clear()
        vectorTokens.clear()
    }

    /** 重新导入同一份档案时丢弃旧的后台索引状态，避免旧的“已补齐”状态挡住新分段。 */
    @Synchronized
    fun resetVectorState(context: Context, archiveId: String) {
        setVectorPaused(context.applicationContext, archiveId, false)
        _vectorStates.update { it - archiveId }
        vectorTokens.remove(archiveId)
        vectorJobs.remove(archiveId)?.cancel()
    }

    private fun publish(archiveId: String, st: ReunionWorkerState) {
        _states.update { it + (archiveId to st) }
    }

    private fun publishVector(archiveId: String, st: ReunionVectorState) {
        _vectorStates.update { it + (archiveId to st) }
    }

    private fun vectorPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(VECTOR_PREFS, Context.MODE_PRIVATE)

    private fun isVectorPaused(context: Context, archiveId: String): Boolean =
        vectorPrefs(context).getBoolean(archiveId, false)

    private fun setVectorPaused(context: Context, archiveId: String, paused: Boolean) {
        val editor = vectorPrefs(context).edit()
        if (paused) editor.putBoolean(archiveId, true) else editor.remove(archiveId)
        editor.apply()
    }

    /** 页面进入或刷新时调用：已就绪且未暂停的档案自动排队补齐缺失向量；暂停的恢复暂停显示。 */
    fun ensureVectorBackfill(context: Context, archives: List<ReunionArchive>) {
        val appContext = context.applicationContext
        for (archive in archives) {
            if (archive.stage != ReunionStore.STAGE_READY) continue
            val id = archive.id
            if (_vectorStates.value[id] != null || vectorJobs[id]?.isActive == true) continue
            if (isVectorPaused(appContext, id)) {
                vectorScope.launch {
                    val (done, total) = ReunionStore.vectorProgress(appContext, id)
                    if (_vectorStates.value[id] != null) return@launch
                    if (total == 0 || done >= total) {
                        publishVector(
                            id,
                            ReunionVectorState(
                                archiveId = id, done = true, progress = done, progressTotal = total,
                                message = if (total > 0) "语义索引已补齐（$done/$total 段）" else "",
                            ),
                        )
                    } else {
                        publishVector(
                            id,
                            ReunionVectorState(
                                archiveId = id, paused = true, progress = done, progressTotal = total,
                                message = "语义索引已暂停（已完成 $done/$total 段），可以随时继续。",
                            ),
                        )
                    }
                }
            } else {
                startVectorBackfill(appContext, id, automatic = true)
            }
        }
    }

    /** 用户点“暂停补索引”：取消当前补齐任务，已完成向量保留，后续进入页面也不自动恢复。 */
    @Synchronized
    fun pauseVectorBackfill(context: Context, archiveId: String) {
        val appContext = context.applicationContext
        setVectorPaused(appContext, archiveId, true)
        val previous = _vectorStates.value[archiveId]
        vectorJobs[archiveId]?.cancel()
        if (vectorJobs[archiveId]?.isActive != true) {
            publishVector(
                archiveId,
                ReunionVectorState(
                    archiveId = archiveId,
                    paused = true,
                    progress = previous?.progress ?: 0,
                    progressTotal = previous?.progressTotal ?: 0,
                    message = "语义索引已暂停（已完成 ${previous?.progress ?: 0}/${previous?.progressTotal ?: 0} 段），可以随时继续。",
                ),
            )
        }
    }

    /** 用户点“继续/重新补索引”：清除暂停标记并重新排队。 */
    fun resumeVectorBackfill(context: Context, archiveId: String): Boolean {
        val appContext = context.applicationContext
        setVectorPaused(appContext, archiveId, false)
        return startVectorBackfill(appContext, archiveId, automatic = false)
    }

    @Synchronized
    private fun startVectorBackfill(context: Context, archiveId: String, automatic: Boolean): Boolean {
        val appContext = context.applicationContext
        if (automatic && isVectorPaused(appContext, archiveId)) return false
        if (vectorJobs[archiveId]?.isActive == true) return false
        val existing = _vectorStates.value[archiveId]
        if (existing?.running == true || existing?.done == true) return false
        if (automatic && existing?.isError == true) return false
        if (!automatic) setVectorPaused(appContext, archiveId, false)
        publishVector(
            archiveId,
            ReunionVectorState(archiveId = archiveId, running = true, message = "已排入后台语义索引补齐队列…"),
        )
        val token = Any()
        vectorTokens[archiveId] = token
        val newJob = vectorScope.launch(start = CoroutineStart.LAZY) {
            try {
                vectorMutex.withLock { runVectorBackfill(appContext, archiveId) }
            } catch (ce: CancellationException) {
                val previous = _vectorStates.value[archiveId]
                val paused = isVectorPaused(appContext, archiveId)
                if (previous != null) {
                    publishVector(
                        archiveId,
                        ReunionVectorState(
                            archiveId = archiveId,
                            paused = paused,
                            progress = previous.progress,
                            progressTotal = previous.progressTotal,
                            message = if (paused) {
                                "语义索引已暂停（已完成 ${previous.progress}/${previous.progressTotal} 段），可以随时继续。"
                            } else {
                                "语义索引补齐已暂停，已完成 ${previous.progress}/${previous.progressTotal} 段，可以继续补齐。"
                            },
                        ),
                    )
                }
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "重逢语义索引补齐失败", e)
                val previous = _vectorStates.value[archiveId]
                if (previous != null) {
                    publishVector(
                        archiveId,
                        ReunionVectorState(
                            archiveId = archiveId,
                            progress = previous.progress,
                            progressTotal = previous.progressTotal,
                            message = "语义索引暂时停住：${e.message ?: "未知错误"}（已完成 ${previous.progress}/${previous.progressTotal} 段）",
                            isError = true,
                        ),
                    )
                }
            } finally {
                if (vectorTokens[archiveId] === token) {
                    vectorJobs.remove(archiveId)
                    vectorTokens.remove(archiveId)
                }
            }
        }
        vectorJobs[archiveId] = newJob
        newJob.start()
        return true
    }

    private suspend fun awaitMainIdle() {
        while (jobs.values.any { it.isActive }) {
            currentCoroutineContext().ensureActive()
            delay(500)
        }
    }

    private suspend fun awaitEmbeddingReady(timeoutMs: Long): ArchiveEmbeddingRuntime.State {
        val deadline = System.currentTimeMillis() + timeoutMs
        var state = ArchiveEmbeddingRuntime.snapshot()
        while (state is ArchiveEmbeddingRuntime.State.Loading && System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            delay(250)
            state = ArchiveEmbeddingRuntime.snapshot()
        }
        return state
    }

    /** 后台补齐缺失向量：整理论文/聊天优先，整理任务运行时自动让路；每段保存后即时更新进度。 */
    private suspend fun runVectorBackfill(context: Context, archiveId: String) {
        val initial = ReunionStore.vectorProgress(context, archiveId)
        var done = initial.first
        val total = initial.second
        if (total == 0) {
            publishVector(
                archiveId,
                ReunionVectorState(archiveId = archiveId, done = true, message = "还没有可建语义索引的对话分段。"),
            )
            return
        }
        if (done >= total) {
            publishVector(
                archiveId,
                ReunionVectorState(
                    archiveId = archiveId, done = true, progress = done, progressTotal = total,
                    message = "语义索引已补齐（$done/$total 段）",
                ),
            )
            return
        }

        publishVector(
            archiveId,
            ReunionVectorState(
                archiveId = archiveId, running = true, progress = done, progressTotal = total,
                message = "语义索引等待整理完成，随后在后台补齐…",
            ),
        )
        awaitMainIdle()

        var embedding = ArchiveEmbeddingRuntime.snapshot()
        if (embedding !is ArchiveEmbeddingRuntime.State.Ready) {
            ArchiveEmbeddingRuntime.ensureStarted(context)
            embedding = awaitEmbeddingReady(30_000L)
        }
        if (embedding !is ArchiveEmbeddingRuntime.State.Ready) {
            publishVector(
                archiveId,
                ReunionVectorState(
                    archiveId = archiveId, progress = done, progressTotal = total,
                    message = "语义索引暂时停住：${ArchiveEmbeddingRuntime.stateReason(embedding)}（已完成 $done/$total 段）。请先在记忆库设置里准备好本地语义模型，再回来点「重新补索引」。",
                    isError = true,
                ),
            )
            return
        }

        while (done < total) {
            awaitMainIdle()
            currentCoroutineContext().ensureActive()
            val batch = ReunionStore.listChunksWithoutVector(context, archiveId, -1, VECTOR_BATCH)
            if (batch.isEmpty()) break
            for (ch in batch) {
                awaitMainIdle()
                currentCoroutineContext().ensureActive()
                when (val result = ArchiveEmbeddingRuntime.encodeDocument(ch.text, 8000L)) {
                    is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                        ReunionStore.saveChunkVector(context, archiveId, ch.idx, result.vector)
                        done++
                        publishVector(
                            archiveId,
                            ReunionVectorState(
                                archiveId = archiveId, running = true, progress = done, progressTotal = total,
                                message = "后台补齐语义索引 $done / $total 段（整理和聊天优先，可暂停）…",
                            ),
                        )
                        delay(VECTOR_YIELD_MS)
                    }
                    is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                        publishVector(
                            archiveId,
                            ReunionVectorState(
                                archiveId = archiveId, progress = done, progressTotal = total,
                                message = "语义索引暂时停住：${result.reason}（已完成 $done/$total 段）",
                                isError = true,
                            ),
                        )
                        return
                    }
                }
            }
            delay(VECTOR_YIELD_MS)
        }

        val final = ReunionStore.vectorProgress(context, archiveId)
        val complete = final.first >= final.second && final.second > 0
        publishVector(
            archiveId,
            ReunionVectorState(
                archiveId = archiveId,
                done = complete,
                progress = final.first,
                progressTotal = final.second,
                message = if (complete) "语义索引已补齐（${final.first}/${final.second} 段）"
                else "语义索引暂时停住：还剩 ${(final.second - final.first).coerceAtLeast(0)} 段未能补齐（已完成 ${final.first}/${final.second} 段）",
                isError = !complete,
            ),
        )
    }

    private suspend fun runArchive(context: Context, archiveId: String) {
        val archive = ReunionStore.getArchive(context, archiveId) ?: run {
            val msg = "重逢档案不存在，请重新导入旧对话。"
            publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, isError = true, message = msg))
            return
        }
        if (archive.stage == ReunionStore.STAGE_PARSED) {
            ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_CHUNKING, 0, archive.messageCount, "正在把旧对话分成小段…")
        }
        try {
            val chunks = ReunionStore.listChunks(context, archiveId).ifEmpty {
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_CHUNKING, 0, archive.messageCount, "正在把旧对话分成小段…")
                val built = ReunionStore.buildChunks(ReunionStore.allMessages(context, archiveId))
                ReunionStore.saveChunks(context, archiveId, built)
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_INDEXING, 0, built.size, "旧对话已分成 ${built.size} 个小段")
                built
            }
            currentCoroutineContext().ensureActive()

            // 1) 本地 512 维语义索引；小档案才自动建，避免大档案数十分钟停在向量化。
            val missingVectors = chunks.filter { !it.hasVector }
            if (missingVectors.isNotEmpty()) {
                if (chunks.size > MAX_AUTO_SEMANTIC_CHUNKS) {
                    ReunionStore.updateStatus(
                        context, archiveId, ReunionStore.STAGE_INDEXING, chunks.size, chunks.size,
                        "档案较大（已分成 ${chunks.size} 段），先做全文检索与滚动记忆；整理完成后在后台补齐语义索引",
                    )
                    publish(
                        archiveId,
                        ReunionWorkerState(archiveId = archiveId, running = true, stage = ReunionStore.STAGE_INDEXING, progress = chunks.size, progressTotal = chunks.size, message = "档案较大，先开始滚动整理；语义索引会在整理完成后自动在后台补齐…"),
                    )
                    currentCoroutineContext().ensureActive()
                    // 先进入摘要；runArchive 末尾会排入后台语义索引补齐任务。
                } else {
                var semanticReady = true
                try {
                    ArchiveEmbeddingRuntime.ensureStarted(context)
                } catch (e: Exception) {
                    semanticReady = false
                }
                var done = chunks.size - missingVectors.size
                var skipSemantic = !semanticReady
                if (!skipSemantic) {
                    for (ch in missingVectors) {
                        currentCoroutineContext().ensureActive()
                        when (val r = ArchiveEmbeddingRuntime.encodeDocument(ch.text, 8000)) {
                            is ArchiveEmbeddingRuntime.EncodeResult.Success -> {
                                ReunionStore.saveChunkVector(context, archiveId, ch.idx, r.vector)
                                done++
                            }
                            is ArchiveEmbeddingRuntime.EncodeResult.Failure -> {
                                skipSemantic = true
                                Log.w(TAG, "重逢语义索引跳过：${r.reason}")
                                break
                            }
                        }
                        if (done % 5 == 0 || done == chunks.size) {
                            val msg = "正在建本地语义索引 $done / ${chunks.size} 段…"
                            ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_INDEXING, done, chunks.size, msg)
                            publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = true, stage = ReunionStore.STAGE_INDEXING, progress = done, progressTotal = chunks.size, message = msg))
                        }
                    }
                }
                val semanticMsg = if (skipSemantic) "本地语义模型未就绪，已保留关键词检索" else "本地语义索引完成"
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_INDEXING, done, chunks.size, semanticMsg)
                }
            }

            // 2) 滚动压缩：与安卓聊天用同一个 ChatRequestFactory，得到真实 usage 后校准下一批。
            val settings = settingsStore.settingsFlow.value
            val assistant = settings.assistants.firstOrNull { it.id.toString() == archive.assistantId }
                ?: run {
                    val msg = "这份重逢档案绑定的助手已不存在，不能借用其他助手继续整理。"
                    ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_ERROR, 0, archive.messageCount, msg)
                    publish(archiveId, ReunionWorkerState(archiveId = archiveId, isError = true, message = msg))
                    return
                }
            // 临时会话只用于组装请求。放 21 条占位消息，避开「新窗开头几轮」的往昔原文交接；
            // 使用新随机会话 id，不把整理请求绑定到某一份重逢档案的 reunion_search。
            val dummyNodes = List(21) { UIMessage.user("（整理重逢档案）").toMessageNode() }
            val tempConversation = Conversation.ofId(Uuid.random(), assistant.id, dummyNodes)
            val turn = try {
                requestFactory.createContext(settings, tempConversation, autoRecallAllowed = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "旧对话索引已完成，但还需要一个可用的聊天模型才能写重逢记忆。请先在设置里配好模型，再回来点「继续整理」。"
                Log.w(TAG, "无法为重逢压缩创建请求上下文", e)
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_ERROR, 0, archive.messageCount, msg)
                publish(archiveId, ReunionWorkerState(archiveId = archiveId, isError = true, message = msg))
                return
            }
            val model = turn.model
            val modelName = model.displayName.ifBlank { model.modelId }

            val before = ReunionStore.listSummaries(context, archiveId, ReunionSummary.KIND_ROLLING)
            if (before.isEmpty()) {
                // 旧版一次性 chapter/final 摘要不参与滚动压缩；没有 rolling 时全部清掉，从头开始。
                ReunionStore.deleteSummaries(context, archiveId)
            } else {
                ReunionStore.deleteSummaries(context, archiveId, ReunionSummary.KIND_CHAPTER)
                ReunionStore.deleteSummaries(context, archiveId, ReunionSummary.KIND_FINAL)
            }
            val latestBefore = before.lastOrNull()
            val allMessages = ReunionStore.allMessages(context, archiveId)
            val coveredOrder = latestBefore?.let { ReunionStore.orderIndexAtSeq(context, archiveId, it.seqEnd) } ?: 0
            var pendingTurns: List<List<ReunionMessage>> = groupTurns(
                if (latestBefore == null) allMessages else allMessages.filter { it.orderIndex > coveredOrder }
            )
            var summary: String? = latestBefore?.content?.trim()?.takeIf { it.isNotEmpty() }
            var rollingCount = before.size
            val totalMessages = allMessages.size.coerceAtLeast(1)
            var processedMessages = totalMessages - pendingTurns.sumOf { it.size }

            if (summary == null && pendingTurns.all { turn -> turn.all { it.content.isBlank() } }) {
                val msg = "没有可整理的对话内容。"
                saveFinalMemoryIfNeeded(context, archiveId, null, modelName)
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_READY, totalMessages, totalMessages, msg)
                publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, stage = ReunionStore.STAGE_READY, progress = totalMessages, progressTotal = totalMessages, message = msg))
                return
            }

            val contextLength = model.contextLength.coerceAtLeast(1)
            // 与聊天自动压缩同一口径：设置范围 60%–80%，实际用量达到阈值时压缩。
            val threshold = settings.autoCompressThreshold.coerceIn(0.6f, 0.8f)
            val targetTokens = (contextLength * threshold).toInt().coerceAtLeast(512)
            // 首次请求还不知道系统提示/工具定义/压缩指令的真实占用，先留一笔保守余量；拿到 usage 后校准。
            var overheadTokens = minOf(
                maxOf(8000, contextLength / 8),
                24000,
            ).coerceAtMost((contextLength / 4).coerceAtLeast(1000))
            // 单条原文过长时，仅在「送给压缩模型的内容」里保留头尾；数据库/界面上的原文完整不动。
            val maxCharsPerMessage = maxOf(1000, contextLength / 6)
            val compressPrompt = buildCompressPrompt(
                additionalPrompt = "",
                locale = Locale.getDefault().displayName,
                midTurn = false,
            )

            while (pendingTurns.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                var batchMessages = ArrayList<ReunionMessage>()
                var batchTurns = 0
                var reached = false
                // 线性累计估算：不能每加一整天都重建并重新分词整批 payload（18k 轮会变成 O(n²)）。
                var expected = estimateMessagesTokens(buildPayload(summary, emptyList(), maxCharsPerMessage)) + overheadTokens
                for (t in pendingTurns) {
                    batchMessages.addAll(t)
                    batchTurns++
                    for (m in t) {
                        if (m.content.isNotBlank()) {
                            expected += estimateTextTokens(trimForCompression(m.content, maxCharsPerMessage)) + 8
                        }
                    }
                    if (expected >= targetTokens) {
                        reached = true
                        break
                    }
                }
                if (!reached) break

                val payload = buildPayload(summary, batchMessages, maxCharsPerMessage)
                val payloadEstimate = estimateMessagesTokens(payload)
                val msg = "正在滚动压缩第 ${rollingCount + 1} 次（#${batchMessages.first().seq}–#${batchMessages.last().seq}，已整理 $processedMessages/$totalMessages 条）…"
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_SUMMARIZING, processedMessages, totalMessages, msg)
                publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = true, stage = ReunionStore.STAGE_SUMMARIZING, progress = processedMessages, progressTotal = totalMessages, message = msg))

                val result = requestFactory.generateCompressionSummaryWithUsage(
                    turn = turn,
                    messages = payload,
                    compressPrompt = compressPrompt,
                )
                val newSummary = result.summary.trim()
                val saved = ReunionSummary(
                    archiveId = archiveId,
                    kind = ReunionSummary.KIND_ROLLING,
                    seqStart = batchMessages.first().seq,
                    seqEnd = batchMessages.last().seq,
                    content = newSummary,
                    createdAt = System.currentTimeMillis(),
                    modelName = modelName,
                )
                ReunionStore.saveSummary(context, saved)
                summary = newSummary
                rollingCount++
                processedMessages += batchMessages.size
                pendingTurns = pendingTurns.drop(batchTurns)
                // 用模型报告的真实 promptTokens 校准固定开销（系统提示、工具、压缩指令、时间戳等）。
                result.promptTokens?.takeIf { it > 0 }?.let { real ->
                    overheadTokens = (real - payloadEstimate).coerceIn(0, contextLength)
                }
                val savedMsg = "已写完第 $rollingCount 份滚动记忆（覆盖 #${saved.seqStart}–#${saved.seqEnd}），继续向后整理…"
                ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_SUMMARIZING, processedMessages, totalMessages, savedMsg)
                publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = true, stage = ReunionStore.STAGE_SUMMARIZING, progress = processedMessages, progressTotal = totalMessages, message = savedMsg))
            }

            currentCoroutineContext().ensureActive()
            val latestRolling = ReunionStore.latestRollingSummary(context, archiveId)
            saveFinalMemoryIfNeeded(
                context = context,
                archiveId = archiveId,
                memory = latestRolling?.content,
                modelName = modelName,
            )
            val tailCount = pendingTurns.sumOf { it.size }
            val readyMsg = when {
                rollingCount == 0 && tailCount == 0 -> "没有可整理的对话内容。"
                rollingCount == 0 -> "旧对话还没达到上下文压缩阈值；打开重逢对话会带着最后 $tailCount 条原文继续。"
                tailCount > 0 -> "重逢记忆已滚动压缩 $rollingCount 次；最后 $tailCount 条原文会随重逢对话继续。"
                else -> "重逢记忆整理完成，已滚动压缩 $rollingCount 次，可以打开重逢对话了。"
            }
            ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_READY, totalMessages, totalMessages, readyMsg)
            publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, stage = ReunionStore.STAGE_READY, progress = totalMessages, progressTotal = totalMessages, message = readyMsg))
            // 滚动记忆已经可用，语义索引不再卡在整理路径上；交给后台低优先级任务补齐。
            startVectorBackfill(context, archiveId, automatic = true)
        } catch (e: CancellationException) {
            val msg = "整理已暂停，已写完的滚动记忆和索引都还在，可以再点「继续整理」。"
            ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_ERROR, 0, 0, msg)
            publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, isError = true, message = msg))
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "重逢整理失败", e)
            val msg = "整理暂时停住：${e.message ?: "模型没有回复"}"
            ReunionStore.updateStatus(context, archiveId, ReunionStore.STAGE_ERROR, 0, 0, msg)
            publish(archiveId, ReunionWorkerState(archiveId = archiveId, running = false, isError = true, message = msg))
        }
    }

    private fun saveFinalMemoryIfNeeded(context: Context, archiveId: String, memory: String?, modelName: String) {
        // finalMemory 仅保留「最新一份滚动记忆」供旧页面/预览兼容；真正继续对话时由 ReunionPage
        // 取最新 rolling 摘要 + 尚未压缩的尾段原文来构造重逢窗口。
        ReunionStore.saveFinalMemory(context, archiveId, memory.orEmpty(), modelName)
    }

    /** 把原始消息按「一条 user + 其后连续的 assistant」聚成轮次，压缩边界不拆开一轮对话。 */
    private fun groupTurns(messages: List<ReunionMessage>): List<List<ReunionMessage>> {
        if (messages.isEmpty()) return emptyList()
        val out = ArrayList<MutableList<ReunionMessage>>()
        for (m in messages) {
            if (out.isEmpty() || m.role == "user") out += mutableListOf(m) else out.last() += m
        }
        return out
    }

    /** 构造压缩请求中的对话历史：上一份记忆是 assistant 检查点，后面是本批原始消息。 */
    private fun buildPayload(summary: String?, messages: List<ReunionMessage>, maxCharsPerMessage: Int): List<UIMessage> = buildList {
        summary?.takeIf { it.isNotBlank() }?.let { add(contextCheckpointMessage(it)) }
        for (m in messages) {
            if (m.content.isBlank()) continue
            val trimmed = trimForCompression(m.content, maxCharsPerMessage)
            val created = parseReunionTimestamp(m.timestamp) ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
            val message = if (m.isUser) UIMessage.user(trimmed) else UIMessage.assistant(trimmed)
            add(message.copy(createdAt = created))
        }
    }

    private fun estimateMessagesTokens(messages: List<UIMessage>): Int =
        messages.sumOf { estimateTextTokens(it.toText()) + 8 } + 64

    private fun trimForCompression(content: String, maxChars: Int): String {
        if (content.length <= maxChars) return content
        val head = maxChars * 2 / 3
        val tail = maxChars - head
        return content.take(head) + "\n……（中间部分过长，摘要时已省略）……\n" + content.takeLast(tail)
    }

}
