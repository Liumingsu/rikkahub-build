package me.rerere.rikkahub.data.usage

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回合小票（027）运行时构造、旧消息派生、累计 usage → 单次调用差分、会话聚合与"未知 ≠ 0"展示。
 *
 * 纯 JVM（不依赖 android.* / Store / Compose）；不触网、不写盘、不改 UIMessage。
 * 本次未执行（无 Android SDK / gradle 缓存）。
 */
class TurnReceiptRuntimeTest {

    private val startLdt = LocalDateTime(2026, 1, 2, 3, 4, 5)
    private val finishedLdt = LocalDateTime(2026, 1, 2, 3, 4, 35)
    private val startMs = startLdt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
    private val finishedMs = finishedLdt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()

    private val sampleModel = TurnModelRef(
        providerId = "p1",
        providerKind = "openai",
        providerName = "Provider One",
        modelId = "gpt-x",
        modelDisplayName = "GPT X",
    )

    private fun assistantMessage(
        usage: TokenUsage? = TokenUsage(promptTokens = 1200, completionTokens = 300, cachedTokens = 0, totalTokens = 1500),
        generationTimeMs: Long? = 12_000L,
        stepCount: Int? = 2,
        finished: LocalDateTime? = finishedLdt,
    ) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(UIMessagePart.Text("hi")),
        createdAt = startLdt,
        finishedAt = finished,
        usage = usage,
        generationTimeMs = generationTimeMs,
        stepCount = stepCount,
    )

    // ------------------------------------------------------------------ Usage 适配：0 / 缺席 → 未知

    @Test
    fun usageAdapter_mapsZeroAndNonPositiveFieldsToUnknown_notZero() {
        assertNull(TurnReceiptUsageAdapter.fromTokenUsage(null))
        assertNull(TurnReceiptUsageAdapter.fromTokenUsage(TokenUsage()))
        val snapshot = TurnReceiptUsageAdapter.fromTokenUsage(
            TokenUsage(promptTokens = 1200, completionTokens = 300, cachedTokens = 0, totalTokens = 1500),
        )
        assertNotNull(snapshot)
        snapshot!!
        assertEquals(1200, snapshot.promptTokens ?: -1)
        assertEquals(300, snapshot.completionTokens ?: -1)
        assertEquals(1500, snapshot.totalTokens ?: -1)
        assertNull(snapshot.cachedTokens) // 0 = 未返回，不当作"缓存命中 0 tokens"
        assertNull(snapshot.reasoningTokens) // 现有 TokenUsage 无推理字段 → 永远未知
        assertNull(snapshot.cacheWriteTokens)
    }

    @Test
    fun imageTokens_estimateOnlyCountsKnownScreenshots() {
        assertNull(TurnReceiptImageTokens.estimate(0))
        assertNull(TurnReceiptImageTokens.estimate(-1))
        assertEquals(1024, TurnReceiptImageTokens.estimate(1) ?: -1)
        assertEquals(3072, TurnReceiptImageTokens.estimate(3) ?: -1)
    }

    // ------------------------------------------------------------------ 旧消息派生（只读）

    @Test
    fun legacy_derivesReadOnlyReceiptFromFinishedAssistantMessageWithEvidence() {
        val message = assistantMessage()
        val entry = TurnReceiptLegacy.fromAssistantMessage(message, "conv-1")
        assertNotNull(entry)
        entry!!
        assertEquals(TurnReceiptKind.LEGACY_DERIVED, entry.receiptKind)
        assertEquals(TurnReceiptSource.LEGACY_DERIVED, entry.source)
        assertEquals("legacy:conv-1:${message.id}", entry.id)
        assertEquals("conv-1", entry.conversationId)
        assertEquals(message.id.toString(), entry.assistantMessageId)
        assertEquals(startMs, entry.startedAtMs)
        assertEquals(finishedMs, entry.finishedAtMs ?: -1L)
        assertEquals(30_000L, entry.elapsedMs ?: -1L)
        assertEquals(1200, entry.promptTokens ?: -1)
        assertEquals(300, entry.completionTokens ?: -1)
        assertEquals(1500, entry.totalTokens ?: -1)
        assertNull(entry.cachedTokens) // 0 视为未知
        assertNull(entry.reasoningTokens)
        assertFalse(entry.provisional)
        assertFalse(entry.interrupted)
        assertEquals(TurnReceiptStatus.COMPLETED, entry.status)
        assertTrue(entry.calls.isEmpty()) // 旧消息没有调用级明细，不编造
        assertNull(entry.streamed) // 旧消息无法判断流式
        assertNull(entry.model) // 无 modelId / modelSnapshot → 模型未知（费用随之未知，不猜）
        // 旧消息没有调用级证据：调用次数沿用 stepCount（本消息 stepCount = 2）作参考，不编造单次明细
        assertEquals(2, entry.modelCallCount ?: -1)
        // 不写回原消息：usage 等保持原样
        assertEquals(1500, message.usage!!.totalTokens)
    }

    @Test
    fun legacy_skipsMessagesWithoutEvidence_orNotFinished_orNotAssistant() {
        assertNull(TurnReceiptLegacy.fromAssistantMessage(assistantMessage(usage = null), "conv-1"))
        assertNull(TurnReceiptLegacy.fromAssistantMessage(assistantMessage(finished = null), "conv-1"))
        // 全 0 usage：适配器视为无 usage 证据，且无工具/截图/Notice → 不派生
        assertNull(TurnReceiptLegacy.fromAssistantMessage(assistantMessage(usage = TokenUsage()), "conv-1"))
        val user = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("hi")),
            createdAt = startLdt,
            finishedAt = finishedLdt,
            usage = TokenUsage(promptTokens = 10, completionTokens = 5, totalTokens = 15),
        )
        assertNull(TurnReceiptLegacy.fromAssistantMessage(user, "conv-1"))
    }

    @Test
    fun longTurnThreshold_matchesLegacyConstant() {
        assertTrue(TurnReceiptLegacy.isLongTurn(15_000))
        assertTrue(TurnReceiptLegacy.isLongTurn(15_001))
        assertFalse(TurnReceiptLegacy.isLongTurn(14_999))
        assertFalse(TurnReceiptLegacy.isLongTurn(null))
    }

    // ------------------------------------------------------------------ 运行时构造

    @Test
    fun runtimeBuilder_combinesFinalMessageWithMeta() {
        val call1 = TurnReceiptCall(
            index = 1,
            startedAtMs = startMs,
            finishedAtMs = startMs + 5_000,
            elapsedMs = 5_000,
            generationTimeMs = 4_000,
            promptTokens = 900,
            completionTokens = 200,
            cachedTokens = 100,
            totalTokens = 1_100,
            streamed = true,
        )
        val call2 = TurnReceiptCall(
            index = 2,
            startedAtMs = startMs + 6_000,
            finishedAtMs = startMs + 20_000,
            elapsedMs = 14_000,
            generationTimeMs = 6_000,
            promptTokens = 300,
            completionTokens = 100,
            cachedTokens = null,
            totalTokens = 400,
            streamed = false,
        )
        val meta = TurnReceiptRuntimeMeta(
            turnId = "t1",
            conversationId = "c1",
            startedAtMs = startMs,
            model = sampleModel,
            callCount = 2,
            calls = listOf(call1, call2),
            streamed = true,
            toolCount = 1,
            toolTimedCount = 1,
            toolDurationMs = 2_500L,
        )
        val message = assistantMessage()
        val entry = TurnReceiptRuntimeBuilder.build(
            TurnReceiptRuntimeInput(meta = meta, message = message, endedAtMs = finishedMs + 999),
        )
        assertEquals("turn:c1:t1", entry.id)
        assertEquals("c1", entry.conversationId)
        assertEquals(message.id.toString(), entry.assistantMessageId)
        assertEquals(startMs, entry.startedAtMs)
        assertEquals(finishedMs, entry.finishedAtMs ?: -1L) // 取最终消息 finishedAt，而非 endedAtMs
        assertEquals(30_000L, entry.elapsedMs ?: -1L)
        assertEquals(12_000L, entry.generationTimeMs ?: -1L)
        assertEquals(2_500L, entry.toolDurationMs ?: -1L) // 消息无工具 → 用 meta 的记录
        assertEquals(2, entry.stepCount ?: -1)
        assertEquals(2, entry.modelCallCount ?: -1)
        assertEquals(listOf(call1, call2), entry.calls)
        assertEquals(1200, entry.promptTokens ?: -1)
        assertEquals(300, entry.completionTokens ?: -1)
        assertEquals(1500, entry.totalTokens ?: -1)
        assertNull(entry.cachedTokens)
        assertEquals(1, entry.toolCount)
        assertEquals(1, entry.toolTimedCount)
        assertEquals(true, entry.streamed)
        assertFalse(entry.provisional)
        assertFalse(entry.interrupted)
        assertEquals(TurnReceiptStatus.COMPLETED, entry.status)
        assertEquals(TurnReceiptKind.RUNTIME, entry.receiptKind)
        assertEquals(TurnReceiptSource.RUNTIME, entry.source)
        assertEquals(sampleModel, entry.model)
    }

    @Test
    fun runtimeBuilder_awaitingApproval_isProvisionalAndOpenEnded() {
        val meta = TurnReceiptRuntimeMeta(
            turnId = "t2",
            conversationId = "c1",
            startedAtMs = startMs,
            model = sampleModel,
            callCount = 1,
            streamed = true,
            toolCount = 1,
        )
        val message = assistantMessage(usage = null, generationTimeMs = null, stepCount = 1, finished = null)
        val entry = TurnReceiptRuntimeBuilder.build(
            TurnReceiptRuntimeInput(
                meta = meta,
                message = message,
                status = TurnReceiptStatus.AWAITING_APPROVAL,
                provisional = true,
                endedAtMs = startMs + 8_000,
            ),
        )
        assertTrue(entry.provisional)
        assertEquals(TurnReceiptStatus.AWAITING_APPROVAL, entry.status)
        assertNull(entry.finishedAtMs) // 未结束
        assertEquals(8_000L, entry.elapsedMs ?: -1L)
        assertNull(entry.aggregatedUsage) // usage 未返回 → null，不是 0
        assertNull(entry.promptTokens)
        assertNull(entry.totalTokens)
        assertEquals(true, entry.streamed) // 确实见过流式 chunk
        assertEquals(1, entry.stepCount ?: -1)
        assertFalse(entry.interrupted)
    }

    @Test
    fun runtimeBuilder_interrupted_keepsUnknownsAndPartialFacts() {
        val meta = TurnReceiptRuntimeMeta(
            turnId = "t3",
            conversationId = "c1",
            startedAtMs = startMs,
            model = null,
            callCount = 1,
            streamed = null,
        )
        val partialMessage = assistantMessage(usage = null, generationTimeMs = null, stepCount = null, finished = null)
        val entry = TurnReceiptRuntimeBuilder.interruptedFallback(
            meta = meta,
            message = partialMessage,
            nowMs = startMs + 5_000,
        )
        assertFalse(entry.provisional)
        assertTrue(entry.interrupted)
        assertEquals(TurnReceiptStatus.INTERRUPTED, entry.status)
        assertEquals(TurnReceiptSource.RUNTIME, entry.source)
        assertEquals(startMs + 5_000, entry.finishedAtMs ?: -1L)
        assertEquals(5_000L, entry.elapsedMs ?: -1L)
        assertNull(entry.aggregatedUsage)
        assertNull(entry.promptTokens)
        assertNull(entry.completionTokens)
        assertNull(entry.totalTokens)
        assertNull(entry.streamed) // 从未确认流式 → 不猜
        assertEquals(1, entry.stepCount ?: -1) // 消息无 stepCount → 用 meta.callCount
        assertEquals(1, entry.modelCallCount ?: -1)

        // 已经见过 chunk 且拿到了第一段 usage：部分事实照实保留，未知项仍为 null
        val withChunk = TurnReceiptRuntimeBuilder.interruptedFallback(
            meta = meta.copy(streamed = true),
            message = partialMessage.copy(
                usage = TokenUsage(promptTokens = 500, completionTokens = 20, totalTokens = 520),
            ),
            nowMs = startMs + 3_000,
        )
        assertEquals(true, withChunk.streamed)
        assertEquals(520, withChunk.totalTokens ?: -1)
        assertNull(withChunk.cachedTokens)
        assertNull(withChunk.reasoningTokens)
    }

    // ------------------------------------------------------------------ 累计值 → 单次调用差分

    @Test
    fun callDeltas_turnCumulativeUsageIntoPerCallFacts() {
        val first = TurnReceiptCallDeltas.tokenDelta(
            TokenUsage(promptTokens = 1000, completionTokens = 100, cachedTokens = 200, totalTokens = 1100),
            null,
        )
        assertNotNull(first)
        first!!
        assertEquals(1000, first.promptTokens ?: -1)
        assertEquals(100, first.completionTokens ?: -1)
        assertEquals(200, first.cachedTokens ?: -1)
        assertEquals(1100, first.totalTokens ?: -1)

        val second = TurnReceiptCallDeltas.tokenDelta(
            TokenUsage(promptTokens = 1500, completionTokens = 250, cachedTokens = 300, totalTokens = 1750),
            TokenUsage(promptTokens = 1000, completionTokens = 100, cachedTokens = 200, totalTokens = 1100),
        )
        assertNotNull(second)
        second!!
        assertEquals(500, second.promptTokens ?: -1)
        assertEquals(150, second.completionTokens ?: -1)
        assertEquals(100, second.cachedTokens ?: -1)
        assertEquals(650, second.totalTokens ?: -1)

        // 同一步的累计值重复上报 → 没有新 usage → null（该次调用 token 未知，不写 0）
        assertNull(
            TurnReceiptCallDeltas.tokenDelta(
                TokenUsage(promptTokens = 1500, completionTokens = 250, cachedTokens = 300, totalTokens = 1750),
                TokenUsage(promptTokens = 1500, completionTokens = 250, cachedTokens = 300, totalTokens = 1750),
            ),
        )
        // 本次没有 usage → null
        assertNull(
            TurnReceiptCallDeltas.tokenDelta(
                null,
                TokenUsage(promptTokens = 1000, completionTokens = 100, totalTokens = 1100),
            ),
        )
        // 缓存为 0 → 未知（沿用适配器口径）
        val noCache = TurnReceiptCallDeltas.tokenDelta(
            TokenUsage(promptTokens = 100, completionTokens = 50, cachedTokens = 0, totalTokens = 150),
            null,
        )
        assertNotNull(noCache)
        assertEquals(100, noCache!!.promptTokens ?: -1)
        assertNull(noCache.cachedTokens)
        // 异常数据导致差分为负 → 逐字段夹到 0 后没有有效值 → null（不出现负 token，也不写 0）
        val clamped = TurnReceiptCallDeltas.tokenDelta(
            TokenUsage(promptTokens = 50, completionTokens = 80, totalTokens = 130),
            TokenUsage(promptTokens = 100, completionTokens = 100, totalTokens = 200),
        )
        assertNull(clamped)
    }

    @Test
    fun callDeltas_turnCumulativeGenerationTimeIntoPerCallTime() {
        assertEquals(1000L, TurnReceiptCallDeltas.timeDeltaMs(1000L, null) ?: -1L)
        assertEquals(600L, TurnReceiptCallDeltas.timeDeltaMs(1000L, 400L) ?: -1L)
        assertEquals(0L, TurnReceiptCallDeltas.timeDeltaMs(0L, null) ?: -1L) // 真实 0ms 保留
        assertNull(TurnReceiptCallDeltas.timeDeltaMs(null, 400L))
        assertNull(TurnReceiptCallDeltas.timeDeltaMs(-5L, null))
        assertNull(TurnReceiptCallDeltas.timeDeltaMs(300L, 400L)) // 倒退的异常数据不写成负数
    }

    // ------------------------------------------------------------------ 会话聚合与展示：未知 ≠ 0

    private fun entry(
        id: String,
        startedAtMs: Long,
        usage: TurnTokenSnapshot?,
        kind: TurnReceiptKind = TurnReceiptKind.RUNTIME,
        model: TurnModelRef? = sampleModel,
    ) = TurnReceiptEntry(
        id = id,
        conversationId = "conv-agg",
        startedAtMs = startedAtMs,
        model = model,
        aggregatedUsage = usage,
        receiptKind = kind,
        source = if (kind == TurnReceiptKind.RUNTIME) TurnReceiptSource.RUNTIME else TurnReceiptSource.LEGACY_DERIVED,
    )

    @Test
    fun sessionAggregator_sumsKnownOnly_andCountsUnknownSeparately() {
        val s1 = TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 500_000, totalTokens = 1_500_000)
        val s2 = TurnTokenSnapshot(promptTokens = 1000, completionTokens = 500, cachedTokens = 200, totalTokens = 1500)
        val s3 = TurnTokenSnapshot(promptTokens = 2000, completionTokens = 1000, totalTokens = 3000)
        val pricedCtx = TurnPricingContext(
            displayCurrency = TurnCurrency.USD,
            modelPrice = TurnModelPriceSnapshot(inputPerMillion = "10", outputPerMillion = "20", currency = TurnCurrency.USD),
        )
        val e1 = entry("e1", 100, s1)
        val e2 = entry("e2", 200, s2)
        val e3 = entry("e3", 300, s3) // 有 usage，但没有价格 → 未计价
        val e4 = entry("e4", 400, null) // usage 未返回 → 未知
        val e5 = entry("e5", 500, s1, kind = TurnReceiptKind.LEGACY_DERIVED) // 旧消息派生
        val priced = listOf(
            TurnPricedReceipt(e1, TurnReceiptCalculator.priceForEntry(e1, pricedCtx)),
            TurnPricedReceipt(e2, TurnReceiptCalculator.priceForEntry(e2, pricedCtx)),
            TurnPricedReceipt(e3, TurnReceiptCalculator.priceForEntry(e3, TurnPricingContext())),
            TurnPricedReceipt(e4, TurnReceiptCalculator.priceForEntry(e4, pricedCtx)),
            TurnPricedReceipt(e5, TurnReceiptCalculator.priceForEntry(e5, TurnPricingContext())),
        )
        val summary = TurnSessionAggregator.summarize("conv-agg", priced)

        assertEquals(5, summary.allEntries)
        assertEquals(2, summary.pricedEntries) // e1, e2
        assertEquals(3, summary.unpricedEntries) // e3, e4, e5
        assertEquals(1, summary.unknownUsageEntries) // e4
        assertEquals(0, summary.partialUsageEntries)
        assertEquals(0, summary.inconsistentUsageEntries)
        assertEquals(1, summary.legacyEntries) // e5
        assertEquals(0, summary.provisionalEntries)
        assertEquals(0, summary.interruptedEntries)

        // token 只累加已返回的 total：e1/e2/e3/e5 有 total → 计入；e4 未计
        assertEquals(4, summary.countedTokenEntries)
        assertEquals(1, summary.uncountedTokenEntries)
        assertEquals(3_004_500L, summary.totalTokens)
        assertEquals(2_003_000L, summary.promptTokens ?: -1L)
        assertEquals(1_001_500L, summary.completionTokens ?: -1L)
        assertEquals(200L, summary.cachedTokens ?: -1L) // 只有 e2 返回了缓存命中
        assertNull(summary.reasoningTokens)

        // 费用只汇总已计价的 e1 + e2：输入 10.00 + 0.01，输出 10.00 + 0.01
        assertEquals(1, summary.costGroups.size)
        val group = summary.costGroups.single()
        assertEquals(TurnCurrency.USD, group.currencyCode)
        assertEquals("20.02", group.total)
        assertEquals("10.01", group.inputCostTotal)
        assertEquals("10.01", group.outputCostTotal)
        assertEquals("0.00", group.cachedInputCostTotal)
        assertNull(group.reasoningPortionCostTotal)
        assertNull(group.equivalentUsdTotal)
        assertEquals(2, group.entryCount)
        assertEquals(0, summary.zeroPricedEntries)
        assertEquals(listOf(TurnPricingBasis.MODEL_PRICE.name), summary.pricingBasisKeys)
        assertFalse(summary.allCostsUnknown)
    }

    @Test
    fun unknownPrices_neverRenderAsZero() {
        val e = entry("e1", 100, TurnTokenSnapshot(promptTokens = 1000, completionTokens = 500, totalTokens = 1500))
        val res = TurnReceiptCalculator.priceForEntry(e, TurnPricingContext())
        val summary = TurnSessionAggregator.summarize("conv-agg", listOf(TurnPricedReceipt(e, res)))
        assertTrue(summary.allCostsUnknown)
        assertTrue(summary.costGroups.isEmpty())
        val headline = TurnReceiptPresenter.costHeadline(summary)
        assertTrue(headline.contains("未知"))
        assertFalse(headline.contains("0.00"))
        assertFalse(headline.contains("≈"))
        val session = TurnReceiptPresenter.sessionHeadline(
            TurnReceiptSessionView(
                conversationId = "conv-agg",
                rows = emptyList(),
                summary = summary,
                settings = TurnReceiptSettings(),
                manualPrice = null,
                displayCurrency = TurnCurrency.USD,
                fxNote = null,
                modelLabel = null,
            ),
        )
        assertTrue(session.contains("共 1 回合"))
        assertFalse(session.contains("0.00"))
    }

    @Test
    fun presenterGroupsNumbersAndKeepsUnknownDistinctFromZero() {
        assertEquals("1,234,567", TurnReceiptPresenter.groupInt(1_234_567))
        assertEquals("-12,345", TurnReceiptPresenter.groupInt(-12_345))
        assertEquals("0", TurnReceiptPresenter.groupInt(0))
        assertEquals(TurnReceiptPresenter.UNKNOWN, TurnReceiptPresenter.formatTokens(null))
        assertEquals("1,234", TurnReceiptPresenter.formatTokens(1234))
        assertEquals(TurnReceiptPresenter.UNKNOWN, TurnReceiptPresenter.money("not-a-number", TurnCurrency.USD))
        assertEquals("\$1.01", TurnReceiptPresenter.money("1.005", TurnCurrency.USD))
        assertEquals("¥7.20", TurnReceiptPresenter.money("7.2", TurnCurrency.CNY))
        assertEquals("JPY8", TurnReceiptPresenter.money("7.6", "JPY")) // JPY/KRW 无小数，HALF_UP
    }
}
