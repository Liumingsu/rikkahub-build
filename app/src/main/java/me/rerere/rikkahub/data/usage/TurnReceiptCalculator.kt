package me.rerere.rikkahub.data.usage

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 027 回合小票费用计算器（纯函数、无 Android/Compose/provider 依赖，可在 JVM 单测直接跑）。
 *
 * 核心公式（所有金额先按最小货币单位 HALF_UP 舍入，再按分项相加得到合计）：
 *
 * 按模型价（每百万 token 单价，单位 = 模型价币种）：
 *   uncachedInput = prompt - cached            // cached 为命中缓存的输入子集
 *   uncachedCost  = round(uncachedInput × inputPerMillion / 1_000_000)
 *   cachedCost    = round(cached × cachedInputPerMillion / 1_000_000)
 *                   // 未单独填缓存价时按输入价计，不假设缓存折扣
 *   reasoningCost = round(reasoning × reasoningOutputPrice / 1_000_000)   // 仅作展示拆分
 *   outputCost    = round((completion - reasoning) × outputPerMillion / 1_000_000) + reasoningCost
 *                   // 未填推理输出价时按输出价计；reasoning 未知则整段 completion 按输出价计
 *   total         = uncachedCost + cachedCost + outputCost   （分项已舍入）
 *
 * 手动固定单价（手动价币种 / 回合计）：
 *   每次调用 = 输入固定价 + 输出固定价；按次计 = × 模型调用次数（未知按 1 次）；
 *   按回合计 = 只计 1 次（不再乘调用次数）。
 *
 * 币种与汇率（1 单位价格币种 = fxRateToDisplay 单位显示币种）：
 *   显示币种默认 USD；也可在会话里选 CNY 并填 "1 USD = ? CNY"。
 *   - 价格币种 == 显示币种：直接使用。
 *   - 不同：必须提供正数汇率，否则不估算（MISSING_FX_RATE），不擅自用某个默认汇率。
 *   显示金额 = round(原生金额 × 汇率, 显示币种最小单位)。
 *   fx 只影响显示换算；原生币种金额保留在 originalCurrencyCode/originalTotal。
 *
 * 已知的零（合法算出 0.00）会带 ZERO_AMOUNT 状态并保留 pricing；未知费用则 pricing == null，
 * 两者在展示层必须区分（"¥0.00（极小请求，四舍五入为 0）" vs "费用未知"）。
 */
object TurnReceiptCalculator {
    private val ONE_MILLION: BigDecimal = BigDecimal("1000000")
    private val ZERO: BigDecimal = BigDecimal.ZERO
    private const val MAX_FX_SCALE = 12

    private data class Components(
        val uncachedInputCost: BigDecimal,
        val cachedInputCost: BigDecimal,
        val outputCost: BigDecimal,
        val reasoningPortionCost: BigDecimal,
    ) {
        val inputCost: BigDecimal get() = uncachedInputCost + cachedInputCost
        val total: BigDecimal get() = inputCost + outputCost
    }

    // ------------------------------------------------------------------ usage 状态

    /**
     * 判断 token 快照的状态。
     * - null / 全未知 → MISSING
     * - 负数、total < prompt+completion、cached/cacheWrite > prompt、reasoning > completion → INCONSISTENT
     * - prompt 或 completion 缺失 → PARTIAL
     * - 其余 → KNOWN
     *
     * 注意：total 只作为提供方报告值展示与汇总；total > prompt+completion 不视为矛盾
     * （部分提供方会把隐藏/工具 token 计入 total），费用仍只按 prompt+completion 估。
     */
    fun classify(snapshot: TurnTokenSnapshot?): TurnUsageState {
        if (snapshot == null || snapshot.isEmpty) return TurnUsageState.MISSING
        val values = listOf(
            snapshot.promptTokens, snapshot.completionTokens, snapshot.totalTokens,
            snapshot.cachedTokens, snapshot.cacheWriteTokens, snapshot.reasoningTokens,
        )
        if (values.any { it != null && it < 0 }) return TurnUsageState.INCONSISTENT
        val prompt = snapshot.promptTokens
        val completion = snapshot.completionTokens
        val total = snapshot.totalTokens
        val cached = snapshot.cachedTokens
        val cacheWrite = snapshot.cacheWriteTokens
        val reasoning = snapshot.reasoningTokens
        if (prompt != null && completion != null && total != null && total < prompt + completion) {
            return TurnUsageState.INCONSISTENT
        }
        if (cached != null && prompt != null && cached > prompt) {
            return TurnUsageState.INCONSISTENT
        }
        if (cacheWrite != null && prompt != null && cacheWrite > prompt) {
            return TurnUsageState.INCONSISTENT
        }
        if (reasoning != null && completion != null && reasoning > completion) {
            return TurnUsageState.INCONSISTENT
        }
        if (prompt == null || completion == null) return TurnUsageState.PARTIAL
        return TurnUsageState.KNOWN
    }

    /**
     * 价格估算：按手动固定单价优先，其次模型价；都没有 → NO_PRICE。
     *
     * @param modelCallCount 已知的模型调用次数；仅手动"按次"计价时使用，null/<=0 时按 1 次。
     */
    fun priceUsage(
        snapshot: TurnTokenSnapshot?,
        context: TurnPricingContext,
        modelCallCount: Int? = null,
    ): TurnPriceResolution {
        val display = normalizeCurrency(context.displayCurrency)
        val manual = context.manualPrice
        if (manual != null) return priceManual(manual, display, context, modelCallCount, snapshot)
        val modelPrice = context.modelPrice
            ?: return TurnPriceResolution(
                status = TurnPriceStatus.NO_PRICE,
                currencyCode = display,
                message = "未填写模型价格；可在模型设置里填写单价，或在本会话手动填写固定价。",
            )
        return priceModel(snapshot, modelPrice, display, context)
    }

    /**
     * 对一条已存记录按"当前"设置/手动价实时估算费用：旧记录不存价格/金额，补填价目或改价后
     * 历史回合的估算随之变化（估算非账单）。模型调用次数取 modelCallCount → stepCount → calls.size。
     */
    fun priceForEntry(entry: TurnReceiptEntry, context: TurnPricingContext): TurnPriceResolution =
        priceUsage(
            snapshot = entry.effectiveSnapshot(),
            context = context,
            modelCallCount = entry.modelCallCount ?: entry.stepCount ?: entry.calls.size.takeIf { it > 0 },
        )

    // ------------------------------------------------------------------ 按模型价

    private fun priceModel(
        snapshot: TurnTokenSnapshot?,
        price: TurnModelPriceSnapshot,
        display: String,
        context: TurnPricingContext,
    ): TurnPriceResolution {
        val priceCurrency = normalizeCurrency(price.currency)
        val input = parseDecimal(price.inputPerMillion)
        val outputRaw = price.outputPerMillion?.takeIf { it.isNotBlank() }
        val output = if (outputRaw == null) ZERO else parseDecimal(outputRaw)
        val cachedRaw = price.cachedInputPerMillion?.takeIf { it.isNotBlank() }
        val cachedPrice = if (cachedRaw == null) input else parseDecimal(cachedRaw)
        val reasoningRaw = price.reasoningOutputPerMillion?.takeIf { it.isNotBlank() }
        val reasoningPrice = if (reasoningRaw == null) output else parseDecimal(reasoningRaw)

        fun invalid(reason: String): TurnPriceResolution = TurnPriceResolution(
            status = TurnPriceStatus.NO_PRICE,
            currencyCode = display,
            message = "模型价格无效：$reason。请在模型列表检查单价（不能为负数或非数字）。",
        )
        if (input == null || input < ZERO) return invalid("输入单价缺失或不是非负数字")
        if (outputRaw != null && (output == null || output < ZERO)) return invalid("输出单价不是非负数字")
        if (cachedRaw != null && (cachedPrice == null || cachedPrice < ZERO)) return invalid("缓存输入单价不是非负数字")
        if (reasoningRaw != null && (reasoningPrice == null || reasoningPrice < ZERO)) return invalid("推理输出单价不是非负数字")

        val state = classify(snapshot)
        val fxRateForRef = if (priceCurrency != display) parseRateText(context.fxRateToDisplay) else null
        val priceRef = TurnPriceRef(
            providerId = price.providerId,
            providerName = price.providerName,
            modelId = price.modelId,
            modelDisplayName = price.modelDisplayName,
            priceId = price.priceId,
            inputPerMillion = price.inputPerMillion,
            outputPerMillion = price.outputPerMillion ?: "0",
            cachedInputPerMillion = price.cachedInputPerMillion,
            reasoningOutputPerMillion = price.reasoningOutputPerMillion,
            priceCurrency = priceCurrency,
            fxRateToDisplay = fxRateForRef,
        )
        if (state == TurnUsageState.MISSING) {
            return TurnPriceResolution(
                status = TurnPriceStatus.UNKNOWN_USAGE,
                currencyCode = display,
                priceRef = priceRef,
                message = "usage 未返回，无法按 token 估算费用。",
            )
        }
        if (state == TurnUsageState.INCONSISTENT) {
            return TurnPriceResolution(
                status = TurnPriceStatus.UNKNOWN_USAGE,
                currencyCode = display,
                priceRef = priceRef,
                message = "usage 数据不自洽（${inconsistencyReason(snapshot)}），未估算费用。",
            )
        }
        if (state == TurnUsageState.PARTIAL) {
            return TurnPriceResolution(
                status = TurnPriceStatus.UNKNOWN_USAGE,
                currencyCode = display,
                priceRef = priceRef,
                message = "usage 不完整（缺少${missingTokenFields(snapshot)}），未估算费用。",
            )
        }

        val prompt = snapshot!!.promptTokens!!
        val completion = snapshot.completionTokens!!
        val cachedTokens = snapshot.cachedTokens ?: 0
        val cachedKnown = snapshot.cachedTokens != null
        val reasoningTokens = snapshot.reasoningTokens
        val reasoningKnown = reasoningTokens != null
        val uncachedTokens = prompt - cachedTokens // classify 已保证 prompt >= cached
        val nonReasoningCompletion = if (reasoningKnown) completion - reasoningTokens!! else completion

        val uncachedExact = perMillion(uncachedTokens, input!!)
        val cachedExact = if (cachedTokens > 0) perMillion(cachedTokens, cachedPrice!!) else ZERO
        val reasoningExact = if (reasoningKnown) perMillion(reasoningTokens!!, reasoningPrice!!) else ZERO
        val outputExact = perMillion(nonReasoningCompletion, output!!) + reasoningExact
        val minor = TurnCurrency.minorUnitDigits(priceCurrency)

        val native = Components(
            uncachedInputCost = roundMoney(uncachedExact, priceCurrency),
            cachedInputCost = roundMoney(cachedExact, priceCurrency),
            outputCost = roundMoney(outputExact, priceCurrency),
            reasoningPortionCost = if (reasoningKnown) roundMoney(reasoningExact, priceCurrency) else ZERO.setScale(minor),
        )

        val notes = ArrayList<String>()
        if (!cachedKnown) notes += "缓存命中未返回：输入全部按未命中输入价估算（可能偏高）"
        if (!reasoningKnown) notes += "推理 token 未返回：输出按输出价整段估算"
        if (snapshot.totalTokens != null && snapshot.totalTokens != prompt + completion) {
            notes += "提供方 total=${snapshot.totalTokens} 与 prompt+completion=${prompt + completion} 不一致，费用按二者估算"
        }

        val displayResult = convertToDisplay(native, priceCurrency, display, context)
            ?: return TurnPriceResolution(
                status = TurnPriceStatus.MISSING_FX_RATE,
                currencyCode = display,
                priceRef = priceRef,
                message = "模型价以 $priceCurrency 计，显示币种为 $display，但未提供有效汇率，无法折算；不猜汇率。",
            )
        notes += displayResult.notes
        val breakdown = displayResult.breakdown
        val zero = breakdown.isZero()
        return TurnPriceResolution(
            status = if (zero) TurnPriceStatus.ZERO_AMOUNT else TurnPriceStatus.PRICED,
            currencyCode = display,
            pricing = breakdown,
            basis = displayResult.basis,
            priceRef = priceRef,
            message = notes.distinct().joinToString("；").ifEmpty { null },
        )
    }

    // ------------------------------------------------------------------ 手动固定单价

    private fun priceManual(
        manual: TurnManualPrice,
        display: String,
        context: TurnPricingContext,
        modelCallCount: Int?,
        snapshot: TurnTokenSnapshot?,
    ): TurnPriceResolution {
        val manualCurrency = normalizeCurrency(manual.currency)
        val inputRaw = manual.inputPrice?.takeIf { it.isNotBlank() }
        val outputRaw = manual.outputPrice?.takeIf { it.isNotBlank() }
        val input = if (inputRaw == null) ZERO else parseDecimal(inputRaw)
        val output = if (outputRaw == null) ZERO else parseDecimal(outputRaw)
        if (input == null || input < ZERO || output == null || output < ZERO) {
            return TurnPriceResolution(
                status = TurnPriceStatus.INVALID_MANUAL_PRICE,
                currencyCode = display,
                message = "手动单价无效：请输入非负数字（留空按 0）。",
            )
        }
        if (inputRaw == null && outputRaw == null) {
            return TurnPriceResolution(
                status = TurnPriceStatus.NO_PRICE,
                currencyCode = display,
                message = "手动单价为空，未估算费用。",
            )
        }
        val knownCalls = modelCallCount?.takeIf { it > 0 }
        val units: Int
        val notes = ArrayList<String>()
        when (manual.mode) {
            TurnManualPriceMode.FIXED_PER_TURN -> {
                units = 1
            }
            TurnManualPriceMode.FIXED_PER_CALL -> {
                if (knownCalls == null) {
                    units = 1
                    notes += "模型调用次数未知，手动按次价按 1 次计算"
                } else {
                    units = knownCalls
                }
            }
        }
        val minor = TurnCurrency.minorUnitDigits(manualCurrency)
        val inputNative = roundMoney(input, manualCurrency).multiply(BigDecimal(units)).setScale(minor, RoundingMode.HALF_UP)
        val outputNative = roundMoney(output, manualCurrency).multiply(BigDecimal(units)).setScale(minor, RoundingMode.HALF_UP)
        val native = Components(
            uncachedInputCost = inputNative,
            cachedInputCost = ZERO.setScale(minor),
            outputCost = outputNative,
            reasoningPortionCost = ZERO.setScale(minor),
        )
        when (classify(snapshot)) {
            TurnUsageState.MISSING -> notes += "usage 未返回；以上为手动固定单价，非按量估算"
            TurnUsageState.PARTIAL -> notes += "usage 不完整；以上为手动固定单价，非按量估算"
            TurnUsageState.INCONSISTENT -> notes += "usage 数据不自洽；以上为手动固定单价，非按量估算"
            TurnUsageState.KNOWN -> Unit
        }
        val priceRef = TurnPriceRef(
            providerId = context.modelPrice?.providerId,
            providerName = context.modelPrice?.providerName,
            modelId = context.modelPrice?.modelId,
            modelDisplayName = context.modelPrice?.modelDisplayName,
            fixedInputPrice = inputRaw ?: "0",
            fixedOutputPrice = outputRaw ?: "0",
            priceCurrency = manualCurrency,
            priceId = "manual:${manual.mode.name}",
        )
        val displayResult = convertToDisplay(native, manualCurrency, display, context)
            ?: return TurnPriceResolution(
                status = TurnPriceStatus.MISSING_FX_RATE,
                currencyCode = display,
                priceRef = priceRef.copy(fxRateToDisplay = context.fxRateToDisplay),
                message = "手动价以 $manualCurrency 计，显示币种为 $display，但未提供有效汇率，无法折算；不猜汇率。",
            )
        notes += displayResult.notes
        val breakdown = displayResult.breakdown
        return TurnPriceResolution(
            status = if (breakdown.isZero()) TurnPriceStatus.ZERO_AMOUNT else TurnPriceStatus.PRICED,
            currencyCode = display,
            pricing = breakdown,
            basis = displayResult.basis,
            priceRef = priceRef.copy(fxRateToDisplay = if (displayResult.basis == TurnPricingBasis.SESSION_FX) parseRateText(context.fxRateToDisplay) else null),
            message = notes.distinct().joinToString("；").ifEmpty { null },
        )
    }

    // ------------------------------------------------------------------ 币种换算

    private data class DisplayResult(
        val breakdown: TurnCostBreakdown,
        val basis: TurnPricingBasis,
        val notes: String,
    )

    /**
     * 原生金额（价格币种）→ 显示币种。价格币种与显示币种不同且汇率缺失/非正数 → null。
     * 每个分项独立换算并舍入，合计 = 显示分项之和（与原生口径的"分项舍入后相加"一致）。
     */
    private fun convertToDisplay(
        native: Components,
        priceCurrency: String,
        display: String,
        context: TurnPricingContext,
    ): DisplayResult? {
        val usdRate = parsePositive(context.displayCurrencyUsdRate)
        if (priceCurrency == display) {
            val fxNote = null
            val breakdown = native.toBreakdown(display, fxNote = fxNote, originalCurrencyCode = null, originalTotal = null)
            return DisplayResult(
                breakdown = breakdown.copy(equivalent = equivalentUsd(native, priceCurrency, display, usdRate)),
                basis = currentBasis(context),
                notes = "",
            )
        }
        val rate = parsePositive(context.fxRateToDisplay) ?: return null
        val displayComponents = Components(
            uncachedInputCost = roundMoney(scale(native.uncachedInputCost, rate), display),
            cachedInputCost = roundMoney(scale(native.cachedInputCost, rate), display),
            outputCost = roundMoney(scale(native.outputCost, rate), display),
            reasoningPortionCost = roundMoney(scale(native.reasoningPortionCost, rate), display),
        )
        val fxNote = "金额按 $priceCurrency → $display 汇率 $rate 折算（1 $priceCurrency = $rate $display，结算时点）"
        val breakdown = displayComponents.toBreakdown(
            display,
            fxNote = fxNote,
            originalCurrencyCode = priceCurrency,
            originalTotal = native.total.toPlainString(),
            equivalent = equivalentUsd(native, priceCurrency, display, usdRate),
        )
        return DisplayResult(
            breakdown = breakdown,
            basis = TurnPricingBasis.SESSION_FX,
            notes = fxNote,
        )
    }

    private fun currentBasis(context: TurnPricingContext): TurnPricingBasis =
        if (context.manualPrice != null) TurnPricingBasis.MANUAL_FIXED else TurnPricingBasis.MODEL_PRICE

    private fun Components.toBreakdown(
        currency: String,
        fxNote: String?,
        originalCurrencyCode: String?,
        originalTotal: String?,
        equivalent: TurnCostBreakdown? = null,
    ): TurnCostBreakdown = TurnCostBreakdown(
        currencyCode = currency,
        uncachedInputCost = uncachedInputCost.toPlainString(),
        cachedInputCost = cachedInputCost.toPlainString(),
        outputCost = outputCost.toPlainString(),
        reasoningPortionCost = reasoningPortionCost.toPlainString(),
        fxNote = fxNote,
        originalCurrencyCode = originalCurrencyCode,
        originalTotal = originalTotal,
        equivalent = equivalent,
    )

    /**
     * 等价 USD 金额：仅当显示币种不是 USD 时给出，供会话汇总换口径展示。
     * - 价格币种本来就是 USD：直接用原生 USD 分项（不经过先折 CNY 再折回 USD 的二次舍入）。
     * - 否则若提供了 "1 USD = ? 显示币种"：用显示分项 ÷ 该汇率。
     * - 都没给：null（不猜）。
     */
    private fun equivalentUsdComponents(
        native: Components,
        priceCurrency: String,
        display: String,
        usdRate: BigDecimal?,
    ): Components? {
        if (display == TurnCurrency.USD) return null
        if (priceCurrency == TurnCurrency.USD) return native
        if (usdRate == null) return null
        return Components(
            uncachedInputCost = roundMoney(divide(native.uncachedInputCost, usdRate), TurnCurrency.USD),
            cachedInputCost = roundMoney(divide(native.cachedInputCost, usdRate), TurnCurrency.USD),
            outputCost = roundMoney(divide(native.outputCost, usdRate), TurnCurrency.USD),
            reasoningPortionCost = roundMoney(divide(native.reasoningPortionCost, usdRate), TurnCurrency.USD),
        )
    }

    private fun equivalentUsd(
        native: Components,
        priceCurrency: String,
        display: String,
        usdRate: BigDecimal?,
    ): TurnCostBreakdown? = equivalentUsdComponents(native, priceCurrency, display, usdRate)?.toBreakdown(
        currency = TurnCurrency.USD,
        fxNote = null,
        originalCurrencyCode = null,
        originalTotal = null,
    )

    private fun parseRateText(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    // ------------------------------------------------------------------ 舍入与解析工具

    /** 金额按币种最小单位 HALF_UP 四舍五入（USD/CNY=2 位、JPY/KRW=0 位、其他=2 位）。 */
    fun roundMoney(value: BigDecimal, currencyCode: String): BigDecimal =
        value.setScale(TurnCurrency.minorUnitDigits(currencyCode), RoundingMode.HALF_UP)

    /** 把某个 token 数按"每百万 token 单价"折算成未舍入金额：tokens × price / 1_000_000。 */
    fun perMillion(tokens: Int, pricePerMillion: BigDecimal): BigDecimal =
        BigDecimal(tokens).multiply(pricePerMillion).divide(ONE_MILLION, 12, RoundingMode.HALF_UP)

    /** 解析十进制数；空白或非数字返回 null（负数由调用方按"必须非负"拒绝）。 */
    fun parseDecimal(raw: String?): BigDecimal? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return try {
            BigDecimal(text)
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun parsePositive(raw: String?): BigDecimal? =
        parseDecimal(raw)?.takeIf { it > ZERO }

    private fun scale(value: BigDecimal, rate: BigDecimal): BigDecimal =
        value.multiply(rate).setScale(MAX_FX_SCALE, RoundingMode.HALF_UP)

    private fun divide(value: BigDecimal, divisor: BigDecimal): BigDecimal =
        value.divide(divisor, MAX_FX_SCALE, RoundingMode.HALF_UP)

    private fun normalizeCurrency(raw: String?): String =
        TurnCurrency.normalize(raw).ifEmpty { TurnCurrency.USD }

    private fun missingTokenFields(snapshot: TurnTokenSnapshot?): String {
        if (snapshot == null) return "全部字段"
        val missing = ArrayList<String>()
        if (snapshot.promptTokens == null) missing += "输入 prompt"
        if (snapshot.completionTokens == null) missing += "输出 completion"
        return missing.joinToString("、").ifEmpty { "未知字段" }
    }

    private fun inconsistencyReason(snapshot: TurnTokenSnapshot?): String {
        if (snapshot == null) return "空快照"
        val prompt = snapshot.promptTokens
        val completion = snapshot.completionTokens
        val total = snapshot.totalTokens
        val cached = snapshot.cachedTokens
        val cacheWrite = snapshot.cacheWriteTokens
        val reasoning = snapshot.reasoningTokens
        val reasons = ArrayList<String>()
        if (prompt != null && prompt < 0) reasons += "prompt<0"
        if (completion != null && completion < 0) reasons += "completion<0"
        if (total != null && total < 0) reasons += "total<0"
        if (cached != null && cached < 0) reasons += "cached<0"
        if (prompt != null && completion != null && total != null && total < prompt + completion) {
            reasons += "total 小于 prompt+completion"
        }
        if (prompt != null && cached != null && cached > prompt) reasons += "cached 大于 prompt"
        if (prompt != null && cacheWrite != null && cacheWrite > prompt) reasons += "cacheWrite 大于 prompt"
        if (completion != null && reasoning != null && reasoning > completion) reasons += "reasoning 大于 completion"
        return reasons.joinToString("、").ifEmpty { "字段矛盾" }
    }
}
