package me.rerere.rikkahub.data.usage

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage

/**
 * 运行时回合的收尾方式（由调用方按生成结果判定）。
 */
enum class TurnReceiptRunOutcome {
    /** 本轮正常结束（Completed 或 StepLimitReached）：落账最终回执。 */
    COMPLETED,

    /** 有工具在等待审批：回合尚未结束，只更新临时回执，等审批恢复后继续累加。 */
    AWAITING_APPROVAL,

    /** 被取消、失败或异常结束（finishReason == null）：按当前消息兜底落账中断回执。 */
    INTERRUPTED,
}

/**
 * 运行时回合小票记录器：把 ChatService / ChatRequestFactory 的最小钩子接到 [TurnReceiptStore]。
 *
 * 接入锚点（主代理统一合入，见 handoff-turn-receipt.md）：
 * 1. `ChatService.runTurn` 拿到 `turn` 后：`recorder.beginTurn(conversationId, model, target.continuedMessageId)`；
 * 2. `ChatRequestFactory.createAgent` 的 `hooks.finishStep` 末尾：`recorder.onStepFinished(turn.conversationId, finished, turn.assistant.streamOutput)`；
 * 3. `ChatService.runTurn` 的 `finally` 里 `session.finishGeneration()` 之后：`recorder.onRunFinished(conversationId, replyMessage, outcome)`。
 *
 * 设计约束：
 * - **不改 UIMessage、不影响流式**：这里只读 `finished`/最终消息，写独立的 SharedPreferences 小票库；
 *   生成中的消息不写任何内联 UI 状态，临时回执只进 pending 表，且内联组件不会为 provisional 条目渲染。
 * - **事实只来自消息与调用时序**：token 取 `message.usage`（多步累计），单次调用 token 由相邻两次
 *   finishStep 的累计值差分得到；耗时用墙钟；价格/币种一律不在这里算、不落库。
 * - **未返回 usage 不写 0**：`message.usage == null` 时 `aggregatedUsage = null`（MISSING）；单次调用差分为空
 *   或全 0 时该调用的 token 字段保持 null（未知）。
 * - **幂等/可恢复**：同会话同一时刻只保留一个活动回合；审批挂起恢复时沿用同一 turnId 与已记录的调用；
 *   新回合开始会丢弃上一个未收尾的活动状态并清理其临时条目。进程被杀后没有落账回执，重启后该消息走
 *   旧消息派生（LEGACY_DERIVED），不会伪造中断状态或工具耗时。
 * - 所有方法串行执行（内部 [Mutex]），可从任意线程/协程调用；写盘在 Store 内切到 IO。
 *
 * @param store 小票存储（独立 prefs，不碰会话数据库）。
 * @param clock 墙钟毫秒，仅用于开始/结束/单次调用时间戳；测试可注入。
 */
class TurnReceiptRecorder(
    private val store: TurnReceiptStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private class ActiveTurn(
        var meta: TurnReceiptRuntimeMeta,
        var message: UIMessage? = null,
        /** 最近一次 finishStep 拿到的累计 usage；用于算下一次调用的差分。 */
        var lastCumulativeUsage: TokenUsage? = null,
        /** 最近一次 finishStep 拿到的累计 generationTimeMs；用于算下一次调用的差分。 */
        var lastGenerationTimeMs: Long? = null,
        /** 上一次 finishStep 的时刻；作为下一次模型调用的开始时刻近似。 */
        var lastCallFinishedAtMs: Long? = null,
    )

    private val mutex = Mutex()
    private val active = HashMap<String, ActiveTurn>()

    /**
     * 回合开始（或审批恢复时再次进入同一回合）。
     *
     * @param conversationId 会话 id 字符串（Uuid.toString()）。
     * @param model 本回合使用的模型身份快照；恢复时若变化则以最新的为准。
     * @param continuingAssistantMessageId `target.continuedMessageId?.toString()`：本轮是接着哪条助手消息续写。
     *        与活动回合已记录的助手消息一致 → 视为审批恢复/续跑，沿用 startedAt 与已记录的调用；
     *        否则（null 或指向别的消息）视为新回合，丢弃旧活动状态与其临时条目。
     *
     * 幂等：同一回合内重复调用不会重置开始时间、不会清空已记录的调用。
     */
    suspend fun beginTurn(
        conversationId: String,
        model: TurnModelRef?,
        continuingAssistantMessageId: String? = null,
    ) {
        mutex.withLock {
            // 关闭本机保存后不建立活动回合（不落账、不写临时回执、不累计调用）。
            if (!store.settings.value.saveReceipts) return@withLock
            val existing = active[conversationId]
            if (existing != null) {
                val continuesActive = continuingAssistantMessageId != null &&
                    existing.message?.id?.toString() == continuingAssistantMessageId
                if (continuesActive) {
                    if (model != null) existing.meta = existing.meta.copy(model = model)
                    return
                }
                // 旧的活动回合已不对应当前续写消息（例如待审批时用户直接发了新消息）：
                // 丢弃旧状态并清掉它的临时条目，避免把上一回合的 startedAt/调用混进新回执。
                active.remove(conversationId)
                store.clearPending(conversationId)
            } else {
                // 新回合开始：兜底清理上一个未收尾回合留下的临时条目（已落账记录不受影响）。
                store.clearPending(conversationId)
            }
            active[conversationId] = ActiveTurn(
                meta = TurnReceiptRuntimeMeta(
                    turnId = TurnReceiptRuntimeBuilder.newTurnId(),
                    conversationId = conversationId,
                    startedAtMs = clock(),
                    model = model,
                ),
            )
        }
    }

    /**
     * 一次模型步骤完成（`hooks.finishStep` 末尾调用；`finished` 是经过输出转换的该步消息）。
     *
     * - 累计 usage：取 `finished.usage`；单次调用 token = 本次累计 − 上次累计（差分，逐字段不小于 0）。
     * - 累计生成耗时：取 `finished.generationTimeMs`；单次调用耗时 = 本次累计 − 上次累计。
     * - 写一份 provisional 临时回执（生成中/待审批），不落账、不写消息。
     *
     * 未先调用 [beginTurn] 时自建活动回合（startedAt 取消息 createdAt，模型未知），保证单独接
     * finishStep 钩子也能落账 token/tool 事实；但模型身份与回合总起点需靠 [beginTurn] 才准确。
     */
    suspend fun onStepFinished(conversationId: String, message: UIMessage, usedStreaming: Boolean) {
        mutex.withLock {
            // 关闭本机保存后不记录步骤、不写临时回执。
            if (!store.settings.value.saveReceipts) return@withLock
            val state = active[conversationId] ?: newActiveState(conversationId, message)
            val now = clock()
            val cumulativeUsage = message.usage
            val callSnapshot = TurnReceiptCallDeltas.tokenDelta(cumulativeUsage, state.lastCumulativeUsage)
            if (cumulativeUsage != null) state.lastCumulativeUsage = cumulativeUsage
            val cumulativeGen = message.generationTimeMs
            val generationDelta = TurnReceiptCallDeltas.timeDeltaMs(cumulativeGen, state.lastGenerationTimeMs)
            if (cumulativeGen != null && cumulativeGen >= 0) state.lastGenerationTimeMs = cumulativeGen
            val callStartedAt = state.lastCallFinishedAtMs ?: state.meta.startedAtMs
            val call = TurnReceiptCall(
                index = state.meta.calls.size + 1,
                startedAtMs = callStartedAt,
                finishedAtMs = now,
                elapsedMs = (now - callStartedAt).takeIf { it >= 0 },
                generationTimeMs = generationDelta,
                promptTokens = callSnapshot?.promptTokens,
                completionTokens = callSnapshot?.completionTokens,
                cachedTokens = callSnapshot?.cachedTokens,
                totalTokens = callSnapshot?.totalTokens,
                streamed = usedStreaming,
            )
            val stats = TurnMessageStatsCollector.collect(message)
            val meta = state.meta.copy(
                callCount = state.meta.calls.size + 1,
                calls = state.meta.calls + call,
                // 只有观察到流式才记 true；整轮都未流式时记 false 由 builder 按回合结果使用。
                streamed = if (usedStreaming) true else state.meta.streamed ?: false,
                toolCount = maxOf(state.meta.toolCount, stats.toolCount),
                toolTimedCount = maxOf(state.meta.toolTimedCount, stats.toolTimedCount),
                toolDurationMs = stats.toolDurationMs ?: state.meta.toolDurationMs,
            )
            state.meta = meta
            state.message = message
            state.lastCallFinishedAtMs = now
            val provisional = TurnReceiptRuntimeBuilder.build(
                TurnReceiptRuntimeInput(
                    meta = meta,
                    message = message,
                    status = TurnReceiptStatus.COMPLETED,
                    provisional = true,
                    endedAtMs = now,
                ),
            )
            store.upsertPending(provisional)
        }
    }

    /**
     * 一次 runTurn 收尾（`finally` 内、`session.finishGeneration()` 之后调用）。
     *
     * - [TurnReceiptRunOutcome.COMPLETED]：落账最终回执（token 取自最终消息累计 usage，工具/截图统计取自
     *   最终消息；调用明细与开始时间来自活动回合），并移除同消息的临时条目。
     * - [TurnReceiptRunOutcome.AWAITING_APPROVAL]：只更新临时的"待审批"回执，活动回合保留，审批恢复后继续累加。
     * - [TurnReceiptRunOutcome.INTERRUPTED]：按当前消息兜底落账中断回执（usage 若为空则保持未知；
     *   已拿到的部分照实展示；工具耗时只统计有完整起止的工具）。
     *
     * @param message 最终回复消息（`replyMessageId` 对应的消息）；null 时退回最近一次 finishStep 的消息。
     *                两者都没有（例如首次请求前就失败）→ 不产生回执，只清理状态与临时条目。
     */
    suspend fun onRunFinished(
        conversationId: String,
        message: UIMessage?,
        outcome: TurnReceiptRunOutcome,
    ) {
        mutex.withLock {
            // 关闭本机保存后不落账；同时丢弃可能残留的活动回合与临时条目。
            if (!store.settings.value.saveReceipts) {
                active.remove(conversationId)
                store.clearPending(conversationId)
                return@withLock
            }
            val existing = active[conversationId]
            val state = existing ?: message?.let { newActiveState(conversationId, it) }
            if (state == null) {
                if (existing != null) active.remove(conversationId)
                store.clearPending(conversationId)
                return
            }
            val resolved = message ?: state.message
            if (resolved == null) {
                active.remove(conversationId)
                store.clearPending(conversationId)
                return
            }
            val now = clock()
            when (outcome) {
                TurnReceiptRunOutcome.AWAITING_APPROVAL -> {
                    state.message = resolved
                    val entry = TurnReceiptRuntimeBuilder.build(
                        TurnReceiptRuntimeInput(
                            meta = state.meta,
                            message = resolved,
                            status = TurnReceiptStatus.AWAITING_APPROVAL,
                            provisional = true,
                            endedAtMs = now,
                        ),
                    )
                    store.upsertPending(entry)
                }

                TurnReceiptRunOutcome.COMPLETED -> {
                    val entry = TurnReceiptRuntimeBuilder.build(
                        TurnReceiptRuntimeInput(
                            meta = state.meta,
                            message = resolved,
                            status = TurnReceiptStatus.COMPLETED,
                            provisional = false,
                            endedAtMs = now,
                        ),
                    )
                    active.remove(conversationId)
                    store.bookRuntimeReceipt(entry)
                }

                TurnReceiptRunOutcome.INTERRUPTED -> {
                    val entry = TurnReceiptRuntimeBuilder.interruptedFallback(
                        meta = state.meta,
                        message = resolved,
                        nowMs = now,
                    )
                    active.remove(conversationId)
                    store.bookRuntimeReceipt(entry)
                }
            }
        }
    }

    /** 清空某会话的活动状态与临时条目（例如会话被删除时；由 ChatService 删除流程可选调用）。 */
    suspend fun forget(conversationId: String) {
        mutex.withLock {
            active.remove(conversationId)
            store.clearPending(conversationId)
        }
    }

    /** 仅测试/诊断：当前是否有活动回合。 */
    fun hasActiveTurn(conversationId: String): Boolean = active.containsKey(conversationId)

    /** 自建活动回合时的兜底起点：助手消息创建时间（本地时区→epoch ms）；拿不到用当前墙钟。 */
    private fun newActiveState(conversationId: String, message: UIMessage): ActiveTurn {
        val createdAtMs = message.createdAt
            .toInstant(TimeZone.currentSystemDefault())
            .toEpochMilliseconds()
            .takeIf { it > 0 }
            ?: clock()
        val state = ActiveTurn(
            meta = TurnReceiptRuntimeMeta(
                turnId = TurnReceiptRuntimeBuilder.newTurnId(),
                conversationId = conversationId,
                startedAtMs = createdAtMs,
            ),
        )
        active[conversationId] = state
        return state
    }
}

/**
 * 纯计算的差分工具（无 Android 依赖，可 JVM 单测）。
 *
 * `AgentLoop.withStepStats` 把每一步的 usage/generationTimeMs 累加到之前步骤上：
 * `usage = stepBase.usage.sum(usage)`、`generationTimeMs = base + stepTime`。所以 finishStep 拿到的是
 * **累计值**；单次调用的值 = 相邻两次累计值之差。
 */
object TurnReceiptCallDeltas {
    /**
     * 单次调用 token = 本次累计 − 上次累计；逐字段不小于 0。
     * - 本次累计为 null（该步没有返回 usage）→ null（未知，不是 0）。
     * - 差分为全 0（或只有 <=0 的字段）→ null（没有新 usage 可记）。
     * - cached 等 0 值按 [TurnReceiptUsageAdapter] 口径视为未知。
     */
    fun tokenDelta(cumulative: TokenUsage?, previous: TokenUsage?): TurnTokenSnapshot? {
        if (cumulative == null) return null
        val base = previous ?: TokenUsage()
        return TurnReceiptUsageAdapter.fromTokenUsage(
            TokenUsage(
                promptTokens = (cumulative.promptTokens - base.promptTokens).coerceAtLeast(0),
                completionTokens = (cumulative.completionTokens - base.completionTokens).coerceAtLeast(0),
                cachedTokens = (cumulative.cachedTokens - base.cachedTokens).coerceAtLeast(0),
                totalTokens = (cumulative.totalTokens - base.totalTokens).coerceAtLeast(0),
            ),
        )
    }

    /**
     * 单次调用生成耗时 = 本次累计 generationTimeMs − 上次累计。
     * 累计为 null/负数 → null；差分负数（异常数据）→ null；真实 0ms 保留为 0。
     */
    fun timeDeltaMs(cumulativeMs: Long?, previousMs: Long?): Long? {
        if (cumulativeMs == null || cumulativeMs < 0) return null
        val base = previousMs?.takeIf { it >= 0 } ?: 0L
        return (cumulativeMs - base).takeIf { it >= 0 }
    }
}
