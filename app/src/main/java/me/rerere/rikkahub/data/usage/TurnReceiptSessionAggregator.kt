package me.rerere.rikkahub.data.usage

import java.math.BigDecimal

/**
 * 会话累计汇总：输入是"回执 + 当前价格设置下的估算结果"，只累加已知的部分，
 * 未知/部分未知的回合单独计数，绝不把未知当 0。
 *
 * 口径：
 * - totalTokens 只累加提供方返回的 total；没有 total 的回计 uncountedTokenEntries。
 * - prompt/completion/cached/reasoning 只累加非空值；一个都没有时结果为 null。
 * - 费用只汇总已计价（resolution.pricing != null）的回合，按显示币种分组；
 *   不同显示币种不混加（各自一行），组内给出输入/输出/缓存输入/推理部分合计；
 *   USD 组不受汇率影响；CNY 组如带等价 USD（结算时点按 1 USD = ? CNY）则同时给出。
 * - 全为未知费用时 costGroups 为空且 allCostsUnknown = true；已知的 0 元仍进组
 *   （total = "0.00"）并体现在 zeroPricedEntries 中。
 * - 金额是估算、不是账单：按当前价格设置实时计算，改价/改显示币种后历史回合的估算随之变化。
 */
object TurnSessionAggregator {
    private val ZERO: BigDecimal = BigDecimal.ZERO
    private val USD_FIRST: Comparator<Acc> = compareBy<Acc> { if (it.currency == TurnCurrency.USD) 0 else 1 }.thenBy { it.currency }

    private class Acc(val currency: String) {
        var total: BigDecimal = ZERO
        var inputCost: BigDecimal = ZERO
        var outputCost: BigDecimal = ZERO
        var cachedCost: BigDecimal = ZERO
        var reasoningPortion: BigDecimal = ZERO
        var reasoningSeen: Boolean = false
        var eqTotal: BigDecimal = ZERO
        var eqInput: BigDecimal = ZERO
        var eqOutput: BigDecimal = ZERO
        var eqSeen: Boolean = false
        var count: Int = 0
        val notes: LinkedHashSet<String> = LinkedHashSet()
    }

    fun summarize(conversationId: String, priced: List<TurnPricedReceipt>): TurnSessionSummary {
        val sorted = priced.sortedBy { it.entry.startedAtMs }
        var pricedCount = 0
        var unpriced = 0
        var legacy = 0
        var provisional = 0
        var interrupted = 0
        var missing = 0
        var partial = 0
        var inconsistent = 0
        var zeroPriced = 0

        var totalTokens = 0L
        var countedTokenEntries = 0
        var promptSum = 0L
        var promptSeen = false
        var completionSum = 0L
        var completionSeen = false
        var cachedSum = 0L
        var cachedSeen = false
        var reasoningSum = 0L
        var reasoningSeen = false

        val groups = LinkedHashMap<String, Acc>()
        val bases = LinkedHashSet<String>()

        sorted.forEach { item ->
            val entry = item.entry
            val resolution = item.resolution
            if (entry.receiptKind != TurnReceiptKind.RUNTIME) legacy += 1
            if (entry.provisional) provisional += 1
            if (entry.interrupted || entry.status == TurnReceiptStatus.INTERRUPTED) interrupted += 1

            val snapshot = entry.effectiveSnapshot()
            val state = TurnReceiptCalculator.classify(snapshot)
            when (state) {
                TurnUsageState.MISSING -> missing += 1
                TurnUsageState.PARTIAL -> partial += 1
                TurnUsageState.INCONSISTENT -> inconsistent += 1
                TurnUsageState.KNOWN -> Unit
            }
            if (state != TurnUsageState.INCONSISTENT) {
                val p = snapshot.promptTokens
                if (p != null) {
                    promptSeen = true
                    promptSum += p
                }
                val c = snapshot.completionTokens
                if (c != null) {
                    completionSeen = true
                    completionSum += c
                }
                val cached = snapshot.cachedTokens
                if (cached != null) {
                    cachedSeen = true
                    cachedSum += cached
                }
                val reasoning = snapshot.reasoningTokens
                if (reasoning != null) {
                    reasoningSeen = true
                    reasoningSum += reasoning
                }
                val total = snapshot.totalTokens
                if (total != null) {
                    totalTokens += total
                    countedTokenEntries += 1
                }
            }

            val cost = resolution.pricing
            if (cost == null) {
                unpriced += 1
                return@forEach
            }
            pricedCount += 1
            if (cost.isZero()) zeroPriced += 1
            resolution.basis?.let { bases += it.name }
            val acc = groups.getOrPut(cost.currencyCode) { Acc(cost.currencyCode) }
            acc.count += 1
            acc.total += cost.toBigDecimal()
            acc.inputCost += BigDecimal(cost.inputCost())
            acc.outputCost += BigDecimal(cost.outputCost)
            acc.cachedCost += BigDecimal(cost.cachedInputCost)
            val reasoningPortion = BigDecimal(cost.reasoningPortionCost)
            if (snapshot.reasoningTokens != null || reasoningPortion.compareTo(ZERO) != 0) {
                acc.reasoningSeen = true
                acc.reasoningPortion += reasoningPortion
            }
            cost.fxNote?.let { acc.notes += it }
            val eq = cost.equivalent
            if (eq != null) {
                acc.eqSeen = true
                acc.eqTotal += eq.toBigDecimal()
                acc.eqInput += BigDecimal(eq.inputCost())
                acc.eqOutput += BigDecimal(eq.outputCost)
            }
        }

        val orderedGroups = groups.values.sortedWith(USD_FIRST).map { acc ->
            val digits = TurnCurrency.minorUnitDigits(acc.currency)
            fun fmt(v: BigDecimal): String = v.setScale(digits, java.math.RoundingMode.HALF_UP).toPlainString()
            TurnSessionCostGroup(
                currencyCode = acc.currency,
                total = fmt(acc.total),
                inputCostTotal = fmt(acc.inputCost),
                outputCostTotal = fmt(acc.outputCost),
                cachedInputCostTotal = fmt(acc.cachedCost),
                reasoningPortionCostTotal = if (acc.reasoningSeen) fmt(acc.reasoningPortion) else null,
                equivalentUsdTotal = if (acc.eqSeen) fmt(acc.eqTotal) else null,
                equivalentUsdInputCostTotal = if (acc.eqSeen) fmt(acc.eqInput) else null,
                equivalentUsdOutputCostTotal = if (acc.eqSeen) fmt(acc.eqOutput) else null,
                entryCount = acc.count,
                fxNotes = acc.notes.toList(),
            )
        }

        val all = sorted.size
        return TurnSessionSummary(
            conversationId = conversationId,
            allEntries = all,
            pricedEntries = pricedCount,
            unpricedEntries = unpriced,
            legacyEntries = legacy,
            provisionalEntries = provisional,
            interruptedEntries = interrupted,
            unknownUsageEntries = missing,
            partialUsageEntries = partial,
            inconsistentUsageEntries = inconsistent,
            totalTokens = totalTokens,
            countedTokenEntries = countedTokenEntries,
            uncountedTokenEntries = all - countedTokenEntries,
            promptTokens = promptSum.takeIf { promptSeen },
            completionTokens = completionSum.takeIf { completionSeen },
            cachedTokens = cachedSum.takeIf { cachedSeen },
            reasoningTokens = reasoningSum.takeIf { reasoningSeen },
            costGroups = orderedGroups,
            zeroPricedEntries = zeroPriced,
            pricingBasisKeys = bases.toList(),
            allCostsUnknown = pricedCount == 0,
        )
    }
}
