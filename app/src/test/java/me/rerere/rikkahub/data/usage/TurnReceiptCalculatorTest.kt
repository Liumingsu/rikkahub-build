package me.rerere.rikkahub.data.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回合小票（027）纯 JVM 逻辑测试：usage 状态判定、按 token 计价公式、手动固定价、
 * 币种折算、四舍五入（HALF_UP）与"未知 ≠ 0"。
 *
 * 不依赖 Android / Compose / Store / 网络，可直接跑：
 * `./gradlew :app:testGithubDebugUnitTest --tests "me.rerere.rikkahub.data.usage.*"`
 * （本机没有 Android SDK / gradle 依赖缓存，本次未执行；见 handoff-turn-receipt.md。）
 */
class TurnReceiptCalculatorTest {

    private fun snap(
        prompt: Int? = null,
        completion: Int? = null,
        total: Int? = null,
        cached: Int? = null,
        cacheWrite: Int? = null,
        reasoning: Int? = null,
    ) = TurnTokenSnapshot(
        promptTokens = prompt,
        completionTokens = completion,
        totalTokens = total,
        cachedTokens = cached,
        cacheWriteTokens = cacheWrite,
        reasoningTokens = reasoning,
    )

    private fun modelContext(
        input: String = "3",
        output: String? = "15",
        cached: String? = null,
        reasoning: String? = null,
        currency: String = TurnCurrency.USD,
        display: String = TurnCurrency.USD,
        fx: String? = null,
        usdRate: String? = null,
    ) = TurnPricingContext(
        displayCurrency = display,
        displayCurrencyUsdRate = usdRate,
        modelPrice = TurnModelPriceSnapshot(
            inputPerMillion = input,
            outputPerMillion = output,
            cachedInputPerMillion = cached,
            reasoningOutputPerMillion = reasoning,
            currency = currency,
        ),
        fxRateToDisplay = fx,
    )

    // ------------------------------------------------------------------ 状态判定

    @Test
    fun classify_distinguishesMissingPartialKnownInconsistent() {
        assertEquals(TurnUsageState.MISSING, TurnReceiptCalculator.classify(null))
        assertEquals(TurnUsageState.MISSING, TurnReceiptCalculator.classify(snap()))
        assertEquals(TurnUsageState.PARTIAL, TurnReceiptCalculator.classify(snap(prompt = 100)))
        assertEquals(TurnUsageState.PARTIAL, TurnReceiptCalculator.classify(snap(completion = 50)))
        assertEquals(TurnUsageState.KNOWN, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 150)))
        // 缓存/推理字段缺失不算 PARTIAL：它们按"未返回"备注口径估算
        assertEquals(TurnUsageState.KNOWN, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 150, cached = null, reasoning = null)))
        // 提供方 total 大于 prompt+completion（隐藏/工具 token）：不矛盾，费用仍只按 prompt/completion 估
        assertEquals(TurnUsageState.KNOWN, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 200)))
        // 自相矛盾：不估算
        assertEquals(TurnUsageState.INCONSISTENT, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 100)))
        assertEquals(TurnUsageState.INCONSISTENT, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 150, cached = 120)))
        assertEquals(TurnUsageState.INCONSISTENT, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 150, cacheWrite = 200)))
        assertEquals(TurnUsageState.INCONSISTENT, TurnReceiptCalculator.classify(snap(prompt = 100, completion = 50, total = 150, reasoning = 60)))
        assertEquals(TurnUsageState.INCONSISTENT, TurnReceiptCalculator.classify(snap(prompt = -1, completion = 50, total = 49)))
    }

    // ------------------------------------------------------------------ 模型价（按量）

    @Test
    fun modelPrice_usesUncachedInput_cachedInput_andOutput_withPerLineRounding() {
        val snapshot = snap(prompt = 1000, completion = 500, total = 1500, cached = 200)
        val res = TurnReceiptCalculator.priceUsage(snapshot, modelContext(input = "3", output = "15"))
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals(TurnCurrency.USD, res.currencyCode)
        assertEquals(TurnPricingBasis.MODEL_PRICE, res.basis)
        val pricing = res.pricing!!
        assertEquals("0.00", pricing.uncachedInputCost) // 800 * 3 / 1e6 = 0.0024 → 0.00
        assertEquals("0.00", pricing.cachedInputCost) // 200 * 3 / 1e6 = 0.0006 → 0.00（未填缓存价 → 用输入价）
        assertEquals("0.01", pricing.outputCost) // 500 * 15 / 1e6 = 0.0075 → 0.01（HALF_UP）
        assertEquals("0.00", pricing.reasoningPortionCost)
        assertEquals("0.00", pricing.inputCost())
        assertEquals("0.01", pricing.total())
        assertEquals("0.01", pricing.money())
        assertTrue(res.message!!.contains("推理 token 未返回"))
        assertFalse(res.message!!.contains("缓存命中未返回"))
    }

    @Test
    fun modelPrice_roundsHalfUpAtCurrencyMinorUnit() {
        val snapshot = snap(prompt = 1_000_000, completion = 1, total = 1_000_001)
        val res = TurnReceiptCalculator.priceUsage(snapshot, modelContext(input = "1.005", output = "1"))
        assertEquals(TurnPriceStatus.PRICED, res.status)
        val pricing = res.pricing!!
        assertEquals("1.01", pricing.uncachedInputCost) // 1_000_000 * 1.005 / 1e6 = 1.005 → HALF_UP 1.01
        assertEquals("0.00", pricing.outputCost) // 1 * 1 / 1e6 = 0.000001 → 0.00
        assertEquals("1.01", pricing.total())
    }

    @Test
    fun modelPrice_billsCachedTokensAtCachedRate_andRestAtInputRate() {
        val snapshot = snap(prompt = 1_000_000, completion = 100_000, total = 1_100_000, cached = 400_000)
        val res = TurnReceiptCalculator.priceUsage(
            snapshot,
            modelContext(input = "2", output = "10", cached = "0.5"),
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        val pricing = res.pricing!!
        assertEquals("1.20", pricing.uncachedInputCost) // (1_000_000 - 400_000) * 2 / 1e6
        assertEquals("0.20", pricing.cachedInputCost) // 400_000 * 0.5 / 1e6
        assertEquals("1.00", pricing.outputCost) // 100_000 * 10 / 1e6
        assertEquals("1.40", pricing.inputCost())
        assertEquals("2.40", pricing.total())
        assertEquals("0.20", pricing.cachedMoney())
        assertTrue(res.message!!.contains("推理 token 未返回"))
    }

    @Test
    fun modelPrice_splitsReasoningTokensIntoReasoningPortion() {
        val snapshot = snap(prompt = 1000, completion = 500, total = 1500, cached = 100, reasoning = 200)
        val res = TurnReceiptCalculator.priceUsage(
            snapshot,
            modelContext(input = "3", output = "15", cached = "1", reasoning = "20"),
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        val pricing = res.pricing!!
        assertEquals("0.00", pricing.uncachedInputCost) // 900 * 3 / 1e6 = 0.0027
        assertEquals("0.00", pricing.cachedInputCost) // 100 * 1 / 1e6 = 0.0001
        // 300 非推理输出 * 15 / 1e6 = 0.0045，200 推理输出 * 20 / 1e6 = 0.004；合计 0.0085 → 0.01
        assertEquals("0.01", pricing.outputCost)
        assertEquals("0.00", pricing.reasoningPortionCost)
        assertEquals("0.01", pricing.total())
        assertNull(res.message)
    }

    @Test
    fun modelPrice_tinyRequest_isKnownZero_notUnknown() {
        val snapshot = snap(prompt = 100, completion = 10, total = 110)
        val res = TurnReceiptCalculator.priceUsage(snapshot, modelContext(input = "0.1", output = "0.2"))
        assertEquals(TurnPriceStatus.ZERO_AMOUNT, res.status)
        assertNotNull(res.pricing) // 有明细：这是"已知的 0"
        assertEquals("0.00", res.pricing!!.total())
        assertTrue(res.message!!.contains("缓存命中未返回"))
        assertTrue(res.message!!.contains("推理 token 未返回"))
    }

    @Test
    fun modelPrice_missingPartialOrInconsistentUsage_isUnknownNeverZero() {
        val ctx = modelContext()

        val missing = TurnReceiptCalculator.priceUsage(null, ctx)
        assertEquals(TurnPriceStatus.UNKNOWN_USAGE, missing.status)
        assertNull(missing.pricing)
        assertNotNull(missing.priceRef) // 价格已找到，只是无法算
        assertTrue(missing.message!!.contains("usage 未返回"))

        val partial = TurnReceiptCalculator.priceUsage(snap(prompt = 100), ctx)
        assertEquals(TurnPriceStatus.UNKNOWN_USAGE, partial.status)
        assertNull(partial.pricing)
        assertTrue(partial.message!!.contains("usage 不完整"))

        val inconsistent = TurnReceiptCalculator.priceUsage(snap(prompt = 100, completion = 50, total = 100), ctx)
        assertEquals(TurnPriceStatus.UNKNOWN_USAGE, inconsistent.status)
        assertNull(inconsistent.pricing)
        assertTrue(inconsistent.message!!.contains("不自洽"))
    }

    @Test
    fun modelPrice_totalAbovePromptPlusCompletion_isAllowedAndNoted() {
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 1000, completion = 500, total = 1800),
            modelContext(input = "3", output = "15"),
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals("0.01", res.pricing!!.total())
        assertTrue(res.message!!.contains("total=1800"))
        assertTrue(res.message!!.contains("不一致"))
    }

    @Test
    fun noPrice_neverProducesZeroOrFakeAmount() {
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 1000, completion = 500, total = 1500),
            TurnPricingContext(),
        )
        assertEquals(TurnPriceStatus.NO_PRICE, res.status)
        assertNull(res.pricing)
        assertEquals(TurnCurrency.USD, res.currencyCode)
        assertTrue(res.message!!.contains("未填写模型价格"))
    }

    @Test
    fun invalidModelPrice_isRejectedAsNoPrice() {
        val snapshot = snap(prompt = 1000, completion = 500, total = 1500)
        listOf(
            modelContext(input = "abc"),
            modelContext(input = "-1"),
            modelContext(input = ""),
            modelContext(input = "3", output = "-2"),
            modelContext(input = "3", cached = "x"),
            modelContext(input = "3", reasoning = "-0.1"),
        ).forEach { ctx ->
            val res = TurnReceiptCalculator.priceUsage(snapshot, ctx)
            assertEquals(TurnPriceStatus.NO_PRICE, res.status)
            assertNull(res.pricing)
            assertTrue(res.message!!.contains("模型价格无效"))
        }
    }

    @Test
    fun crossCurrencyWithoutRate_isMissingFxRate_notZero() {
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 1000, completion = 500, total = 1500),
            modelContext(input = "3", output = "15", display = TurnCurrency.CNY),
        )
        assertEquals(TurnPriceStatus.MISSING_FX_RATE, res.status)
        assertNull(res.pricing)
        assertEquals(TurnCurrency.CNY, res.currencyCode)
        assertTrue(res.message!!.contains("未提供有效汇率"))
    }

    // ------------------------------------------------------------------ 手动固定价

    @Test
    fun manualPerCall_multipliesByKnownModelCallCount() {
        val ctx = TurnPricingContext(
            manualPrice = TurnManualPrice(
                mode = TurnManualPriceMode.FIXED_PER_CALL,
                currency = TurnCurrency.USD,
                inputPrice = "0.01",
                outputPrice = "0.02",
            ),
        )
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 1000, completion = 500, total = 1500),
            ctx,
            modelCallCount = 3,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals(TurnPricingBasis.MANUAL_FIXED, res.basis)
        val pricing = res.pricing!!
        assertEquals("0.03", pricing.uncachedInputCost) // 0.01 * 3 次
        assertEquals("0.06", pricing.outputCost) // 0.02 * 3 次
        assertEquals("0.00", pricing.cachedInputCost)
        assertEquals("0.09", pricing.total())
        assertNull(res.message)
        assertEquals("manual:FIXED_PER_CALL", res.priceRef!!.priceId)
        assertEquals("0.01", res.priceRef!!.fixedInputPrice)
    }

    @Test
    fun manualPerCall_withoutCallCount_assumesOnceAndSaysSo() {
        val ctx = TurnPricingContext(
            manualPrice = TurnManualPrice(mode = TurnManualPriceMode.FIXED_PER_CALL, inputPrice = "0.02"),
        )
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 10, completion = 5, total = 15),
            ctx,
            modelCallCount = null,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals("0.02", res.pricing!!.total())
        assertTrue(res.message!!.contains("模型调用次数未知"))
    }

    @Test
    fun manualPerTurn_ignoresCallCount() {
        val ctx = TurnPricingContext(
            manualPrice = TurnManualPrice(
                mode = TurnManualPriceMode.FIXED_PER_TURN,
                inputPrice = "0.10",
                outputPrice = "0.20",
            ),
        )
        val res = TurnReceiptCalculator.priceUsage(
            snap(prompt = 10, completion = 5, total = 15),
            ctx,
            modelCallCount = 5,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals("0.30", res.pricing!!.total())
        assertEquals("manual:FIXED_PER_TURN", res.priceRef!!.priceId)
        assertNull(res.message)
    }

    @Test
    fun manualPrice_worksWhenUsageMissing_butSaysItIsNotUsageBased() {
        val ctx = TurnPricingContext(
            manualPrice = TurnManualPrice(mode = TurnManualPriceMode.FIXED_PER_TURN, inputPrice = "0.05"),
        )
        val res = TurnReceiptCalculator.priceUsage(null, ctx)
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals("0.05", res.pricing!!.total())
        assertTrue(res.message!!.contains("usage 未返回"))
        assertTrue(res.message!!.contains("手动固定单价"))
    }

    @Test
    fun manualPrice_emptyInvalidOrZero_areDistinguished() {
        val snapshot = snap(prompt = 10, completion = 5, total = 15)

        val empty = TurnReceiptCalculator.priceUsage(snapshot, TurnPricingContext(manualPrice = TurnManualPrice()))
        assertEquals(TurnPriceStatus.NO_PRICE, empty.status)
        assertNull(empty.pricing)
        assertTrue(empty.message!!.contains("手动单价为空"))

        val negative = TurnReceiptCalculator.priceUsage(
            snapshot,
            TurnPricingContext(manualPrice = TurnManualPrice(inputPrice = "-1")),
        )
        assertEquals(TurnPriceStatus.INVALID_MANUAL_PRICE, negative.status)
        assertNull(negative.pricing)

        val nan = TurnReceiptCalculator.priceUsage(
            snapshot,
            TurnPricingContext(manualPrice = TurnManualPrice(outputPrice = "abc")),
        )
        assertEquals(TurnPriceStatus.INVALID_MANUAL_PRICE, nan.status)
        assertNull(nan.pricing)

        // 明确填了 0：这是"已知的 0"，与"未知"不同（pricing 非空）
        val explicitZero = TurnReceiptCalculator.priceUsage(
            snapshot,
            TurnPricingContext(manualPrice = TurnManualPrice(inputPrice = "0", outputPrice = "0")),
        )
        assertEquals(TurnPriceStatus.ZERO_AMOUNT, explicitZero.status)
        assertNotNull(explicitZero.pricing)
        assertEquals("0.00", explicitZero.pricing!!.total())
    }

    @Test
    fun manualPrice_inForeignCurrencyNeedsRate() {
        val ctx = TurnPricingContext(
            displayCurrency = TurnCurrency.USD,
            manualPrice = TurnManualPrice(
                mode = TurnManualPriceMode.FIXED_PER_TURN,
                currency = TurnCurrency.CNY,
                inputPrice = "7.2",
            ),
        )
        val res = TurnReceiptCalculator.priceUsage(snap(prompt = 10, completion = 5, total = 15), ctx)
        assertEquals(TurnPriceStatus.MISSING_FX_RATE, res.status)
        assertNull(res.pricing)
        assertEquals(TurnCurrency.USD, res.currencyCode)
        assertTrue(res.message!!.contains("未提供有效汇率"))
    }
}
