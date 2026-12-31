package me.rerere.rikkahub.data.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/**
 * 回合小票（027）价目匹配 / 币种汇率口径 / 手动价优先级的纯 JVM 测试。
 *
 * 汇率口径：`usdToCnyRate` 恒为 "1 USD = ? CNY"；留空/非法不做任何折算，金额显示未知。
 * 本次未执行（无 Android SDK / gradle 缓存）。
 */
class TurnReceiptPricingTest {

    private val gpt = TurnModelRef(
        providerId = "p1",
        providerName = "Provider One",
        modelId = "gpt-x",
        modelDisplayName = "GPT X",
    )

    private fun rule(
        providerId: String = "p1",
        providerName: String = "Provider One",
        modelId: String = "gpt-x",
        input: String = "3",
        output: String = "15",
        cached: String = "",
        reasoning: String = "",
    ) = TurnModelPriceRule(
        providerId = providerId,
        providerName = providerName,
        modelId = modelId,
        modelDisplayName = "GPT X",
        inputPerMillion = input,
        outputPerMillion = output,
        cachedInputPerMillion = cached,
        reasoningOutputPerMillion = reasoning,
    )

    // ------------------------------------------------------------------ 价目匹配

    @Test
    fun find_prefersExactProvider_thenGeneric_fallsBackOnlyWhenUnambiguous() {
        val exact = rule(providerId = "p1", input = "1")
        val generic = rule(providerId = "", input = "2")
        val other = rule(providerId = "p2", input = "9")
        assertEquals("1", listOf(exact, generic).find(gpt)?.inputPerMillion)
        assertEquals("2", listOf(generic).find(gpt)?.inputPerMillion)
        assertNull(listOf(other).find(gpt))
        // 旧消息只有 modelId：多家 provider 都有同 modelId 且无通用规则 → 不猜
        assertNull(listOf(other, exact).find(TurnModelRef(modelId = "gpt-x")))
        val only = rule(providerId = "p2", input = "5")
        assertEquals("5", listOf(only).find(TurnModelRef(modelId = "gpt-x"))?.inputPerMillion)
        assertNull(listOf(only).find(null))
        assertNull(listOf(rule(providerId = "", modelId = "")).find(TurnModelRef(modelId = "")))
    }

    @Test
    fun upsert_replacesSameProviderAndModelOnly() {
        val book = TurnPriceBook(currency = TurnCurrency.USD)
            .upsert(rule(providerId = "p1", modelId = "gpt-x", input = "1"))
            .upsert(rule(providerId = "p2", modelId = "gpt-x", input = "2"))
            .upsert(rule(providerId = "p1", modelId = "gpt-x", input = "3"))
        assertEquals(2, book.rules.size)
        assertEquals("3", book.rules.first { it.providerId == "p1" }.inputPerMillion)
        assertEquals("2", book.rules.first { it.providerId == "p2" }.inputPerMillion)
    }

    // ------------------------------------------------------------------ 设置默认值 / 汇率

    @Test
    fun settings_defaults_doNotGuessRateOrPrices() {
        val s = TurnReceiptSettings()
        assertEquals(TurnCurrency.USD, s.displayCurrency)
        assertEquals("", s.usdToCnyRate) // 留空，不预填/不猜汇率
        assertTrue(s.priceBook.rules.isEmpty())
        assertTrue(s.manualPrices.isEmpty())

        val ctx = TurnReceiptPricing.contextFor(gpt, s, "conv-1")
        assertEquals(TurnCurrency.USD, ctx.displayCurrency)
        assertNull(ctx.displayCurrencyUsdRate)
        assertNull(ctx.modelPrice)
        assertNull(ctx.manualPrice)
        assertNull(ctx.fxRateToDisplay)

        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 1000, completionTokens = 500, totalTokens = 1500),
            ctx,
        )
        assertEquals(TurnPriceStatus.NO_PRICE, res.status)
        assertNull(res.pricing)
    }

    @Test
    fun convertRate_supportsOnlyUsdCny_pairs_andRefusesMissingRate() {
        val rate = BigDecimal("7.2")
        assertEquals("7.2", TurnReceiptPricing.convertRate(rate, TurnCurrency.USD, TurnCurrency.CNY))
        val inverse = TurnReceiptPricing.convertRate(rate, TurnCurrency.CNY, TurnCurrency.USD)
        assertNotNull(inverse)
        assertEquals(0, BigDecimal("0.138888888889").compareTo(BigDecimal(inverse!!)))
        assertNull(TurnReceiptPricing.convertRate(rate, TurnCurrency.USD, TurnCurrency.USD))
        assertNull(TurnReceiptPricing.convertRate(null, TurnCurrency.USD, TurnCurrency.CNY))
        assertNull(TurnReceiptPricing.convertRate(BigDecimal.ZERO, TurnCurrency.CNY, TurnCurrency.USD))
        assertNull(TurnReceiptPricing.convertRate(rate, "EUR", TurnCurrency.USD))
    }

    @Test
    fun usdPriceBook_displayCny_convertsWithUsdToCnyRate_andKeepsUsdOriginal() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.CNY,
            usdToCnyRate = "7.2",
            priceBook = TurnPriceBook(currency = TurnCurrency.USD, rules = listOf(rule(input = "10", output = "20"))),
        )
        val ctx = TurnReceiptPricing.contextFor(gpt, settings, "conv-1")
        assertEquals(TurnCurrency.CNY, ctx.displayCurrency)
        assertEquals("7.2", ctx.fxRateToDisplay)
        assertEquals("7.2", ctx.displayCurrencyUsdRate)

        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 1_000_000, totalTokens = 2_000_000),
            ctx,
            modelCallCount = 1,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals(TurnCurrency.CNY, res.currencyCode)
        assertEquals(TurnPricingBasis.SESSION_FX, res.basis)
        val pricing = res.pricing!!
        assertEquals("72.00", pricing.uncachedInputCost) // 10 USD * 7.2
        assertEquals("144.00", pricing.outputCost) // 20 USD * 7.2
        assertEquals("216.00", pricing.total())
        assertEquals(TurnCurrency.USD, pricing.originalCurrencyCode)
        assertEquals("30.00", pricing.originalTotal)
        assertNotNull(pricing.equivalent)
        assertEquals("30.00", pricing.equivalent!!.total())
        assertEquals("7.2", res.priceRef!!.fxRateToDisplay)
        assertTrue(pricing.fxNote!!.contains("USD → CNY"))
        assertTrue(res.message!!.contains("缓存命中未返回")) // 加价说明与汇率说明并列
        assertTrue(res.message!!.contains("USD → CNY 汇率 7.2"))
    }

    @Test
    fun crossCurrency_withoutRate_isUnknown_notGuessed() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.CNY,
            usdToCnyRate = "",
            priceBook = TurnPriceBook(currency = TurnCurrency.USD, rules = listOf(rule(input = "10", output = "20"))),
        )
        val ctx = TurnReceiptPricing.contextFor(gpt, settings, "conv-1")
        assertNull(ctx.fxRateToDisplay)
        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 100, totalTokens = 1_000_100),
            ctx,
        )
        assertEquals(TurnPriceStatus.MISSING_FX_RATE, res.status)
        assertNull(res.pricing)
        assertEquals(TurnCurrency.CNY, res.currencyCode)
        assertTrue(res.message!!.contains("未提供有效汇率"))
    }

    @Test
    fun cnyPriceBook_displayUsd_usesInverseRate_withoutEquivalentUsdColumn() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.USD,
            usdToCnyRate = "7.2",
            priceBook = TurnPriceBook(currency = TurnCurrency.CNY, rules = listOf(rule(input = "7.2", output = "14.4"))),
        )
        val ctx = TurnReceiptPricing.contextFor(gpt, settings, "conv-1")
        assertNotNull(ctx.fxRateToDisplay)
        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 500_000, totalTokens = 1_500_000),
            ctx,
            modelCallCount = 1,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals(TurnCurrency.USD, res.currencyCode)
        assertEquals(TurnPricingBasis.SESSION_FX, res.basis)
        val pricing = res.pricing!!
        assertEquals("1.00", pricing.uncachedInputCost) // 7.20 CNY → 1.00 USD
        assertEquals("1.00", pricing.outputCost) // 500k * 14.4 / 1e6 = 7.20 CNY → 1.00 USD
        assertEquals("2.00", pricing.total())
        assertEquals(TurnCurrency.CNY, pricing.originalCurrencyCode)
        assertEquals("14.40", pricing.originalTotal)
        assertNull(pricing.equivalent) // 显示币种已是 USD，不再重复给等价 USD 列
    }

    @Test
    fun sameCurrency_needsNoRate() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.USD,
            usdToCnyRate = "",
            priceBook = TurnPriceBook(currency = TurnCurrency.USD, rules = listOf(rule(input = "10", output = "20"))),
        )
        val ctx = TurnReceiptPricing.contextFor(gpt, settings, "conv-1")
        assertNull(ctx.fxRateToDisplay)
        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 1_000_000, totalTokens = 2_000_000),
            ctx,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals("30.00", res.pricing!!.total())
        assertEquals(TurnPricingBasis.MODEL_PRICE, res.basis)
    }

    // ------------------------------------------------------------------ 手动价优先级与币种

    @Test
    fun manualPrice_isPerConversation_andOverridesModelPrice() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.USD,
            priceBook = TurnPriceBook(currency = TurnCurrency.USD, rules = listOf(rule(input = "10", output = "20"))),
            manualPrices = mapOf(
                "conv-manual" to TurnManualPrice(
                    mode = TurnManualPriceMode.FIXED_PER_TURN,
                    currency = TurnCurrency.USD,
                    inputPrice = "0.25",
                ),
            ),
        )
        val snapshot = TurnTokenSnapshot(promptTokens = 1_000_000, completionTokens = 1_000_000, totalTokens = 2_000_000)
        val manualEntry = TurnReceiptEntry(
            id = "r-manual",
            conversationId = "conv-manual",
            startedAtMs = 1_000L,
            model = gpt,
            aggregatedUsage = snapshot,
            stepCount = 2,
            modelCallCount = 2,
        )
        val modelEntry = manualEntry.copy(id = "r-model", conversationId = "conv-plain")

        val manualCtx = TurnReceiptPricing.contextFor(manualEntry.model, settings, manualEntry.conversationId)
        val manualRes = TurnReceiptCalculator.priceForEntry(manualEntry, manualCtx)
        assertEquals(TurnPriceStatus.PRICED, manualRes.status)
        assertEquals(TurnPricingBasis.MANUAL_FIXED, manualRes.basis)
        assertEquals("0.25", manualRes.pricing!!.total())
        assertEquals("manual:FIXED_PER_TURN", manualRes.priceRef!!.priceId)

        val modelCtx = TurnReceiptPricing.contextFor(modelEntry.model, settings, modelEntry.conversationId)
        val modelRes = TurnReceiptCalculator.priceForEntry(modelEntry, modelCtx)
        assertEquals(TurnPriceStatus.PRICED, modelRes.status)
        assertEquals(TurnPricingBasis.MODEL_PRICE, modelRes.basis)
        assertEquals("30.00", modelRes.pricing!!.total())
    }

    @Test
    fun manualPrice_cny_displayUsd_convertsAtInverseRate_andKeepsManualBasis() {
        val settings = TurnReceiptSettings(
            displayCurrency = TurnCurrency.USD,
            usdToCnyRate = "7.2",
            manualPrices = mapOf(
                "conv-1" to TurnManualPrice(
                    mode = TurnManualPriceMode.FIXED_PER_CALL,
                    currency = TurnCurrency.CNY,
                    inputPrice = "7.2",
                    outputPrice = "7.2",
                    modelCallCount = 2,
                ),
            ),
        )
        val ctx = TurnReceiptPricing.contextFor(gpt, settings, "conv-1")
        val res = TurnReceiptCalculator.priceUsage(
            TurnTokenSnapshot(promptTokens = 10, completionTokens = 5, totalTokens = 15),
            ctx,
            modelCallCount = 2,
        )
        assertEquals(TurnPriceStatus.PRICED, res.status)
        assertEquals(TurnPricingBasis.SESSION_FX, res.basis)
        val pricing = res.pricing!!
        // 原生：输入 7.20 CNY × 2 次 = 14.40，输出 7.20 × 2 次 = 14.40，合计 28.80 CNY
        assertEquals("28.80", pricing.originalTotal)
        assertEquals(TurnCurrency.CNY, pricing.originalCurrencyCode)
        // 显示 USD：14.40 × (1/7.2) = 2.00
        assertEquals("2.00", pricing.uncachedInputCost)
        assertEquals("2.00", pricing.outputCost)
        assertEquals("4.00", pricing.total())
        assertEquals("manual:FIXED_PER_CALL", res.priceRef!!.priceId)
        assertTrue(pricing.fxNote!!.contains("CNY → USD"))
    }
}
