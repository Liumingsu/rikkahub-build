package me.rerere.rikkahub.data.usage

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 把"回执里的模型身份 + 小票设置（价目表/手动价/显示币种/汇率）"组装成计算器输入。
 *
 * 价格来源优先级：
 * 1. 本会话手动固定价（[TurnReceiptSettings.manualPrices]）——优先于模型价；
 * 2. 价目表 [TurnPriceBook] 里匹配 (providerId, modelId) 的规则；
 * 3. 都没有 → 计算器返回 NO_PRICE（费用未知，不显示 0）。
 *
 * 汇率口径：`usdToCnyRate` 表示 "1 USD = ? CNY"（不是 1 CNY = ? USD）。
 * - 价目币种 USD、显示 CNY：1 USD = rate CNY → fxRateToDisplay = rate。
 * - 价目币种 CNY、显示 USD：1 CNY = 1/rate USD → fxRateToDisplay = 1/rate（保留 12 位小数）。
 * - 相同币种无需汇率。
 * - 价目币种不是 USD/CNY 时无法换算 → 不传汇率，计算器返回 MISSING_FX_RATE。
 * - 汇率留空/<=0/非数字 → 不传汇率，跨币种金额显示"未填汇率，无法折算"，不猜。
 */
object TurnReceiptPricing {
    private const val FX_SCALE = 12

    fun contextFor(
        model: TurnModelRef?,
        settings: TurnReceiptSettings,
        conversationId: String,
    ): TurnPricingContext {
        val display = TurnCurrency.normalize(settings.displayCurrency).ifEmpty { TurnCurrency.USD }
        val usdToCny = TurnReceiptCalculator.parseDecimal(settings.usdToCnyRate)?.takeIf { it > BigDecimal.ZERO }
        val book = settings.priceBook
        val bookCurrency = TurnCurrency.normalize(book.currency).ifEmpty { TurnCurrency.USD }
        val rule = book.find(model)
        val manual = settings.manualPrices[conversationId]

        val modelPrice = rule?.let { r ->
            TurnModelPriceSnapshot(
                inputPerMillion = r.inputPerMillion,
                outputPerMillion = r.outputPerMillion.takeIf { it.isNotBlank() },
                cachedInputPerMillion = r.cachedInputPerMillion.takeIf { it.isNotBlank() },
                reasoningOutputPerMillion = r.reasoningOutputPerMillion.takeIf { it.isNotBlank() },
                currency = bookCurrency,
                priceId = "book:${r.providerId}:${r.modelId}",
                providerId = model?.providerId?.takeIf { it.isNotBlank() } ?: r.providerId,
                providerName = model?.providerName?.takeIf { it.isNotBlank() } ?: r.providerName,
                modelId = r.modelId,
                modelDisplayName = model?.modelDisplayName?.takeIf { it.isNotBlank() } ?: r.modelDisplayName,
            )
        }

        val priceCurrency = if (manual != null) {
            TurnCurrency.normalize(manual.currency).ifEmpty { display }
        } else {
            bookCurrency
        }
        val fxRate = if (priceCurrency != display) convertRate(usdToCny, priceCurrency, display) else null
        return TurnPricingContext(
            displayCurrency = display,
            displayCurrencyUsdRate = usdToCny?.toPlainString(),
            modelPrice = modelPrice,
            manualPrice = manual,
            fxRateToDisplay = fxRate,
        )
    }

    /**
     * 1 单位 from 币种 = ? 单位 to 币种；只支持 USD/CNY；缺汇率或不支持返回 null。
     */
    fun convertRate(usdToCny: BigDecimal?, from: String, to: String): String? {
        val f = TurnCurrency.normalize(from)
        val t = TurnCurrency.normalize(to)
        if (f == t) return null
        if (usdToCny == null || usdToCny <= BigDecimal.ZERO) return null
        return when {
            f == TurnCurrency.USD && t == TurnCurrency.CNY -> usdToCny.toPlainString()
            f == TurnCurrency.CNY && t == TurnCurrency.USD ->
                BigDecimal.ONE.divide(usdToCny, FX_SCALE, RoundingMode.HALF_UP).toPlainString()
            else -> null
        }
    }
}

/** 在价目表里按模型身份查找规则；匹配不到返回 null（→ 模型价未知，不是 0）。 */
fun TurnPriceBook.find(model: TurnModelRef?): TurnModelPriceRule? {
    if (model == null) return null
    val modelId = model.modelId
    if (modelId.isBlank()) return null
    val providerId = model.providerId
    if (providerId.isNotBlank()) {
        rules.firstOrNull { it.providerId == providerId && it.modelId == modelId }?.let { return it }
        rules.firstOrNull { it.providerId.isBlank() && it.modelId == modelId }?.let { return it }
        return null
    }
    // 旧消息查不到 provider 时：只有 modelId 唯一匹配时才采用；多家 provider 同 modelId → 不猜。
    val candidates = rules.filter { it.modelId == modelId }
    return candidates.singleOrNull()
}

/** 价目表编辑助手：按 (providerId, modelId) upsert 一条规则；空输入保存为空串。 */
fun TurnPriceBook.upsert(rule: TurnModelPriceRule): TurnPriceBook = copy(
    rules = rules.filterNot { it.providerId == rule.providerId && it.modelId == rule.modelId } + rule,
)
