package me.rerere.rikkahub.data.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回合小票（027）展示层纯 JVM 逻辑测试：
 * - 消息底部"何时露出摘要"（多步 / 长耗时 / 产生费用 >0；普通单步且无费用不露出）；
 * - 生成速度 tok/s 只用模型生成耗时（generationTimeMs），缺失/≤0 显示未知，不用总耗时冒充；
 * - 明细行含"步数 / 模型调用次数 / 生成速度"，未知字段标未知；
 * - 设置新增 saveReceipts 默认 true（旧 JSON 兼容由 Codec 测试覆盖）。
 *
 * 不依赖 Android / Compose / Store / 网络；本机无 kotlinc / Android SDK，本次未执行（见 handoff-turn-receipt.md）。
 */
class TurnReceiptPresenterTest {

    // ------------------------------------------------------------------ 构造辅助

    private fun entry(
        stepCount: Int? = 1,
        modelCallCount: Int? = stepCount,
        toolCount: Int = 0,
        elapsedMs: Long? = 5_000,
        generationTimeMs: Long? = 4_000,
        prompt: Int? = 1_000,
        completion: Int? = 200,
        total: Int? = 1_200,
        receiptKind: TurnReceiptKind = TurnReceiptKind.RUNTIME,
        provisional: Boolean = false,
    ) = TurnReceiptEntry(
        id = "turn:c:1",
        conversationId = "c",
        startedAtMs = 1_000,
        finishedAtMs = if (elapsedMs != null) 1_000 + elapsedMs else null,
        elapsedMs = elapsedMs,
        generationTimeMs = generationTimeMs,
        stepCount = stepCount,
        modelCallCount = modelCallCount,
        toolCount = toolCount,
        provisional = provisional,
        receiptKind = receiptKind,
        aggregatedUsage = TurnTokenSnapshot(
            promptTokens = prompt,
            completionTokens = completion,
            totalTokens = total,
        ),
    )

    private fun cost(input: String, output: String) = TurnCostBreakdown(
        currencyCode = TurnCurrency.USD,
        uncachedInputCost = input,
        cachedInputCost = "0.00",
        outputCost = output,
        reasoningPortionCost = "0.00",
    )

    private val pricedUsd = TurnPriceResolution(
        status = TurnPriceStatus.PRICED,
        currencyCode = TurnCurrency.USD,
        pricing = cost("0.03", "0.06"),
        basis = TurnPricingBasis.MODEL_PRICE,
    )

    private val zeroPriced = TurnPriceResolution(
        status = TurnPriceStatus.ZERO_AMOUNT,
        currencyCode = TurnCurrency.USD,
        pricing = cost("0.00", "0.00"),
        basis = TurnPricingBasis.MODEL_PRICE,
    )

    private val unpriced = TurnPriceResolution(
        status = TurnPriceStatus.NO_PRICE,
        currencyCode = TurnCurrency.USD,
        pricing = null,
        message = "未配置模型价目表",
    )

    private fun viewOf(
        e: TurnReceiptEntry,
        pricing: TurnPriceResolution = pricedUsd,
        usageState: TurnUsageState = TurnUsageState.KNOWN,
    ) = TurnReceiptView(
        entry = e,
        resolution = pricing,
        usageState = usageState,
        longTurn = TurnReceiptPresenter.isLongTurn(e),
    )

    private fun line(view: TurnReceiptView, label: String): TurnLine? =
        TurnReceiptPresenter.detailLines(view).firstOrNull { it.label == label }

    // ------------------------------------------------------------------ isLongTurn

    @Test
    fun isLongTurn_total15s_orWaitBeforeGeneration10s() {
        // 总耗时 ≥ 15s → 长回合（即使生成耗时未知/接近总耗时）
        assertTrue(TurnReceiptPresenter.isLongTurn(entry(elapsedMs = 15_000, generationTimeMs = 14_000)))
        assertTrue(TurnReceiptPresenter.isLongTurn(entry(elapsedMs = 20_000, generationTimeMs = null)))
        // 总耗时 < 15s，但首 token 前等待（总耗时 - 生成耗时）≥ 10s → 长回合
        assertTrue(TurnReceiptPresenter.isLongTurn(entry(elapsedMs = 12_000, generationTimeMs = 1_000)))
        // 边界：等待 = 9_999ms 且总耗时 < 15s → 不是长回合
        assertFalse(TurnReceiptPresenter.isLongTurn(entry(elapsedMs = 12_000, generationTimeMs = 2_001)))
        // 耗时未知 → 不判长回合（不猜）
        assertFalse(TurnReceiptPresenter.isLongTurn(entry(elapsedMs = null, generationTimeMs = null)))
    }

    // ------------------------------------------------------------------ shouldShowInMessage

    @Test
    fun shouldShow_hidesPlainSingleStepTurn_whenNoCostAndNotLong() {
        val plain = entry(stepCount = 1, elapsedMs = 5_000, generationTimeMs = 4_000)
        // 普通单步、不慢：零费用（已知的 0）不露出
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(plain, zeroPriced)))
        // 普通单步、不慢：费用未知（未配置价格）不露出
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(plain, unpriced)))
        // 普通单步、不慢：tokens 未返回（usage 缺失）也不露出
        val noUsage = entry(stepCount = 1, elapsedMs = 5_000, generationTimeMs = 4_000, prompt = null, completion = null, total = null)
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(noUsage, unpriced, TurnUsageState.MISSING)))
        // 生成中/待审批的临时回执若无多步/长耗时/费用证据，同样不露出
        val provisional = entry(stepCount = 1, elapsedMs = null, generationTimeMs = null, provisional = true)
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(provisional, unpriced)))
    }

    @Test
    fun shouldShow_showsWhenCostIncurred_evenIfSingleStepShort() {
        val plain = entry(stepCount = 1, elapsedMs = 5_000, generationTimeMs = 4_000)
        // 已成功估算且金额 > 0 → 产生费用 → 露出
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(plain, pricedUsd)))
    }

    @Test
    fun shouldShow_showsForMultiStepOrToolUse() {
        val zeroPricedShort = { stepCount: Int?, toolCount: Int ->
            entry(stepCount = stepCount, toolCount = toolCount, elapsedMs = 5_000, generationTimeMs = 4_000)
        }
        // 多步（步数 > 1）
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(zeroPricedShort(2, 0), zeroPriced)))
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(zeroPricedShort(3, 0), unpriced)))
        // 有工具调用（即使步数未知/为 1，也意味着不止一次模型调用）
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(zeroPricedShort(1, 1), zeroPriced)))
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(zeroPricedShort(null, 2), unpriced)))
        // 旧消息派生：无步数、无工具、短、零费用 → 不露出
        val legacyPlain = entry(
            stepCount = null, elapsedMs = 5_000, generationTimeMs = null,
            receiptKind = TurnReceiptKind.LEGACY_DERIVED,
        )
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(legacyPlain, zeroPriced)))
    }

    @Test
    fun shouldShow_showsForLongTurn_evenIfSingleStepAndNoCost() {
        // 总耗时 ≥ 15s
        val longTotal = entry(stepCount = 1, elapsedMs = 15_000, generationTimeMs = 14_000)
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(longTotal, zeroPriced)))
        // 总耗时 < 15s，但首 token 前等待 ≥ 10s
        val slowFirstToken = entry(stepCount = 1, elapsedMs = 12_000, generationTimeMs = 1_000)
        assertTrue(TurnReceiptPresenter.shouldShowInMessage(viewOf(slowFirstToken, unpriced)))
        // 相似但不达标：总耗时 12s、生成 2.5s（等待 9.5s）→ 不露出
        val borderline = entry(stepCount = 1, elapsedMs = 12_000, generationTimeMs = 2_500)
        assertFalse(TurnReceiptPresenter.shouldShowInMessage(viewOf(borderline, zeroPriced)))
    }

    // ------------------------------------------------------------------ tokensPerSecond

    @Test
    fun tokensPerSecond_usesGenerationTimeOnly() {
        // 200 输出 tokens / 4s = 50.0 tok/s
        assertEquals(50.0, TurnReceiptPresenter.tokensPerSecond(viewOf(entry(elapsedMs = 10_000, generationTimeMs = 4_000)))!!, 1e-9)
        // 生成耗时缺失：即使总耗时已知也不计算（不用总耗时冒充）
        assertNull(TurnReceiptPresenter.tokensPerSecond(viewOf(entry(elapsedMs = 10_000, generationTimeMs = null))))
        // 生成耗时 ≤ 0：未知，不除零
        assertNull(TurnReceiptPresenter.tokensPerSecond(viewOf(entry(elapsedMs = 10_000, generationTimeMs = 0))))
        assertNull(TurnReceiptPresenter.tokensPerSecond(viewOf(entry(elapsedMs = 10_000, generationTimeMs = -5))))
        // 输出 tokens 未返回：未知
        assertNull(TurnReceiptPresenter.tokensPerSecond(viewOf(entry(completion = null))))
        // 输出 0 tokens 且生成耗时已知：已知的 0.0（不是未知）
        assertEquals(0.0, TurnReceiptPresenter.tokensPerSecond(viewOf(entry(completion = 0, generationTimeMs = 2_000)))!!, 1e-9)
    }

    // ------------------------------------------------------------------ inlineMetaLine

    @Test
    fun inlineMetaLine_listsStepsCallsElapsedAndSpeed() {
        // 3 步、3 次调用、42.0 秒、600 输出 tokens / 30s = 20.0 tok/s
        val e = entry(stepCount = 3, elapsedMs = 42_000, generationTimeMs = 30_000, completion = 600)
        assertEquals("3 步 · 3 次调用 · 42.0 秒 · 20.0 tok/s", TurnReceiptPresenter.inlineMetaLine(viewOf(e)))
    }

    @Test
    fun inlineMetaLine_marksMissingFactsUnknown() {
        // 旧消息：步数/调用次数/生成耗时均未知，只有总耗时；不编造 tok/s
        val legacy = entry(
            stepCount = null, elapsedMs = 20_000, generationTimeMs = null, completion = 600,
            receiptKind = TurnReceiptKind.LEGACY_DERIVED,
        )
        assertEquals("步数未知 · 调用次数未知 · 20.0 秒 · tok/s 未知", TurnReceiptPresenter.inlineMetaLine(viewOf(legacy)))
        // 耗时也未知
        val unknown = entry(stepCount = null, elapsedMs = null, generationTimeMs = null)
        assertTrue(TurnReceiptPresenter.inlineMetaLine(viewOf(unknown)).startsWith("步数未知 · 调用次数未知 · 耗时未知 · tok/s 未知"))
        // 步数未知但调用次数已知（模型调用数可独立记录）
        val callsKnown = entry(stepCount = null, modelCallCount = 2, elapsedMs = 3_000, generationTimeMs = 2_000, completion = 100)
        assertEquals("步数未知 · 2 次调用 · 3.0 秒 · 50.0 tok/s", TurnReceiptPresenter.inlineMetaLine(viewOf(callsKnown)))
    }

    // ------------------------------------------------------------------ detailLines

    @Test
    fun detailLines_hasStepsCallsAndGenerationSpeed() {
        val e = entry(stepCount = 2, elapsedMs = 9_000, generationTimeMs = 4_000, completion = 200)
        val view = viewOf(e)
        assertEquals("2 步", line(view, "步数")?.value)
        assertEquals(TurnLineTone.NORMAL, line(view, "步数")?.tone)
        assertEquals("2 次", line(view, "模型调用次数")?.value)
        assertEquals(TurnLineTone.NORMAL, line(view, "模型调用次数")?.tone)
        val speed = line(view, "生成速度")
        assertTrue(speed?.value?.startsWith("50.0 tokens/s") == true)
        assertEquals(TurnLineTone.NORMAL, speed?.tone)
        // 其余既有行保持不变
        assertEquals("9.0 秒", line(view, "回合耗时")?.value?.take(5))
    }

    @Test
    fun detailLines_marksUnknownSpeedAndCounts_whenGenerationTimeMissing() {
        // 旧消息/无生成耗时：tok/s 必须显示未知，不能拿总耗时算
        val legacy = entry(
            stepCount = null, elapsedMs = 9_000, generationTimeMs = null, completion = 200,
            receiptKind = TurnReceiptKind.LEGACY_DERIVED,
        )
        val view = viewOf(legacy)
        assertEquals("未知（未返回）", line(view, "步数")?.value)
        assertEquals(TurnLineTone.UNKNOWN, line(view, "步数")?.tone)
        assertEquals("未知（未返回）", line(view, "模型调用次数")?.value)
        assertEquals(TurnLineTone.UNKNOWN, line(view, "模型调用次数")?.tone)
        val speed = line(view, "生成速度")
        assertTrue(speed?.value?.startsWith("未知") == true)
        assertEquals(TurnLineTone.UNKNOWN, speed?.tone)
        assertFalse(speed?.value?.contains("tokens/s") == true)
    }

    @Test
    fun detailLines_modelCallsFallbackToStepCount_andGenerationZeroIsUnknown() {
        // modelCallCount 未单独记录时回退 stepCount
        val e = entry(stepCount = 3, modelCallCount = null, elapsedMs = 5_000, generationTimeMs = 0, completion = 100)
        val view = viewOf(e)
        assertEquals("3 次", line(view, "模型调用次数")?.value)
        val speed = line(view, "生成速度")
        assertTrue(speed?.value?.startsWith("未知") == true)
        assertEquals(TurnLineTone.UNKNOWN, speed?.tone)
    }

    // ------------------------------------------------------------------ settings

    @Test
    fun settings_saveReceiptsDefaultsToTrue() {
        assertTrue(TurnReceiptSettings().saveReceipts)
        assertFalse(TurnReceiptSettings(saveReceipts = false).saveReceipts)
        // 只改其它字段时仍默认保存
        assertTrue(TurnReceiptSettings(displayCurrency = TurnCurrency.CNY, usdToCnyRate = "7.2").saveReceipts)
    }
}
