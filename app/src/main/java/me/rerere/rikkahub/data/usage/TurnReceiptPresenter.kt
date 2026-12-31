package me.rerere.rikkahub.data.usage

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 展示行语气：NORMAL = 已知值；UNKNOWN = 未知（不是 0）；WARN = 需要用户注意的异常/提醒。 */
enum class TurnLineTone { NORMAL, UNKNOWN, WARN }

data class TurnLine(val label: String, val value: String, val tone: TurnLineTone = TurnLineTone.NORMAL)

/** 单条回执的展示视图：回执事实 + 当前价格设置下的估算结果。 */
data class TurnReceiptView(
    val entry: TurnReceiptEntry,
    val resolution: TurnPriceResolution,
    val usageState: TurnUsageState,
    val longTurn: Boolean,
)

/** 一个会话的回执页完整视图（消息底部摘要、小票页、导出共用）。 */
data class TurnReceiptSessionView(
    val conversationId: String,
    val rows: List<TurnReceiptView>,
    val summary: TurnSessionSummary,
    val settings: TurnReceiptSettings,
    val manualPrice: TurnManualPrice?,
    val displayCurrency: String,
    val fxNote: String?,
    val modelLabel: String?,
) {
    val latest: TurnReceiptView? get() = rows.lastOrNull()
}

/**
 * 027 展示层纯逻辑：文本、摘要、口径说明。Android UI（TurnReceiptSheet）只负责排版，
 * 所有"未知/0/估算"的口径都在这里统一生成，便于单测与导出复用。
 *
 * 固定口径：
 * - 估算金额一律带 "≈" 与 "估算，实际以账单为准"；不是账单。
 * - 未知费用显示"费用未知"+原因，绝不出现 0.00；只有 calculator 返回 ZERO_AMOUNT 才显示 0.00
 *   并注明"四舍五入/固定价为 0"。
 * - 缓存写入/推理 token 当前数据层拿不到 → 显示"未知（未返回）"，不当作 0。
 * - 旧消息派生记录会标注"旧消息只读推导，未回写消息"。
 */
object TurnReceiptPresenter {
    const val ESTIMATE_DISCLAIMER: String = "估算，实际以账单为准"
    const val LEGACY_NOTE: String = "旧消息只读推导，未回写消息；无调用级明细/缓存写入/推理明细"
    const val UNKNOWN_COST: String = "费用未知"
    const val UNKNOWN: String = "未知"
    const val NOT_RETURNED: String = "未返回"

    private const val SLOW_FIRST_TOKEN_MS = 10_000L

    fun present(
        conversationId: String,
        entries: List<TurnReceiptEntry>,
        settings: TurnReceiptSettings,
    ): TurnReceiptSessionView {
        val sorted = entries.sortedBy { it.startedAtMs }
        val priced = sorted.map { entry ->
            val context = TurnReceiptPricing.contextFor(entry.model, settings, conversationId)
            TurnPricedReceipt(entry, TurnReceiptCalculator.priceForEntry(entry, context))
        }
        val summary = TurnSessionAggregator.summarize(conversationId, priced)
        val rows = priced.map { p ->
            TurnReceiptView(
                entry = p.entry,
                resolution = p.resolution,
                usageState = TurnReceiptCalculator.classify(p.entry.effectiveSnapshot()),
                longTurn = isLongTurn(p.entry),
            )
        }
        val manual = settings.manualPrices[conversationId]
        val display = TurnCurrency.normalize(settings.displayCurrency).ifEmpty { TurnCurrency.USD }
        val rate = TurnReceiptCalculator.parseDecimal(settings.usdToCnyRate)?.takeIf { it > java.math.BigDecimal.ZERO }
        val fxNote = when {
            display == TurnCurrency.USD -> "显示币种：美元 USD（默认）；USD 金额不换算"
            display == TurnCurrency.CNY && rate != null -> "显示币种：人民币 CNY；汇率 1 USD = ${rate.toPlainString()} CNY（用于折算显示）"
            display == TurnCurrency.CNY -> "显示币种：人民币 CNY；未填有效汇率（1 USD = ? CNY）——跨币种金额将显示为无法折算"
            else -> "显示币种：$display"
        }
        return TurnReceiptSessionView(
            conversationId = conversationId,
            rows = rows,
            summary = summary,
            settings = settings,
            manualPrice = manual,
            displayCurrency = display,
            fxNote = fxNote,
            modelLabel = sorted.lastOrNull()?.modelLabel(),
        )
    }

    /** 长回合：首 token 前等待 ≥10s（总耗时-生成耗时）或总耗时 ≥15s。旧消息无生成耗时时按总耗时≥15s。 */
    fun isLongTurn(entry: TurnReceiptEntry): Boolean {
        val elapsed = entry.elapsedMs ?: return false
        if (TurnReceiptLegacy.isLongTurn(elapsed)) return true
        val gen = entry.generationTimeMs
        return gen != null && elapsed - gen >= SLOW_FIRST_TOKEN_MS
    }

    // ------------------------------------------------------------------ 数字与时间

    fun groupInt(value: Long): String {
        val negative = value < 0
        val digits = kotlin.math.abs(value).toString()
        val sb = StringBuilder()
        for ((i, ch) in digits.withIndex()) {
            if (i > 0 && (digits.length - i) % 3 == 0) sb.append(',')
            sb.append(ch)
        }
        return if (negative) "-$sb" else sb.toString()
    }

    fun formatTokens(value: Int?): String = value?.let { groupInt(it.toLong()) } ?: UNKNOWN

    fun formatDuration(ms: Long?): String {
        if (ms == null) return UNKNOWN
        if (ms < 0) return UNKNOWN
        if (ms < 1_000) return "$ms ms"
        val totalSeconds = ms / 1000.0
        if (totalSeconds < 60) return String.format(Locale.US, "%.1f 秒", totalSeconds)
        val minutes = (ms / 60_000)
        val seconds = (ms % 60_000) / 1000.0
        return String.format(Locale.US, "%d 分 %.1f 秒", minutes, seconds)
    }

    fun formatTime(ms: Long?): String {
        if (ms == null) return UNKNOWN
        return try {
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
        } catch (_: Exception) {
            UNKNOWN
        }
    }

    /** 金额文本：符号 + 固定小数位（USD/CNY 2 位，JPY/KRW 0 位，其他 2 位）。 */
    fun money(amount: String, currencyCode: String): String {
        val value = TurnReceiptCalculator.parseDecimal(amount) ?: return UNKNOWN
        val digits = TurnCurrency.minorUnitDigits(currencyCode)
        val text = value.setScale(digits, java.math.RoundingMode.HALF_UP).toPlainString()
        return "${TurnCurrency.symbol(currencyCode)}$text"
    }

    fun moneyOf(cost: TurnCostBreakdown): String = money(cost.total(), cost.currencyCode)

    /** 例如 "US$0.0123" 这种带币种代码的写法？—— 统一用符号，币种在行尾/说明里带代码。 */
    fun moneyWithCode(amount: String, currencyCode: String): String = "${money(amount, currencyCode)} ${TurnCurrency.normalize(currencyCode)}"

    // ------------------------------------------------------------------ 消息底部摘要（一行）

    fun compactTokenLine(view: TurnReceiptView): String {
        val s = view.entry.effectiveSnapshot()
        return when (view.usageState) {
            TurnUsageState.KNOWN -> "输入 ${formatTokens(s.promptTokens)} · 输出 ${formatTokens(s.completionTokens)} · 缓存 ${cachedCompact(s)} · 总计 ${formatTokens(s.totalTokens)}"
            TurnUsageState.PARTIAL -> "输入 ${formatKnownOrUnknown(s.promptTokens)} · 输出 ${formatKnownOrUnknown(s.completionTokens)} · 缓存 ${cachedCompact(s)} · 总计 ${formatKnownOrUnknown(s.totalTokens)}（部分未返回）"
            TurnUsageState.MISSING -> "tokens $NOT_RETURNED"
            TurnUsageState.INCONSISTENT -> "tokens 数据异常（字段不自洽），未估算"
        }
    }

    private fun formatKnownOrUnknown(value: Int?): String = value?.let { groupInt(it.toLong()) } ?: "$UNKNOWN"

    private fun cachedCompact(s: TurnTokenSnapshot): String = when {
        s.cachedTokens == null -> "$UNKNOWN（$NOT_RETURNED）"
        else -> formatTokens(s.cachedTokens)
    }

    /** 消息底部第二行：估算费用或"费用未知"。 */
    fun compactCostLine(view: TurnReceiptView): String {
        val pricing = view.resolution.pricing
        return when {
            pricing != null && pricing.isZero() -> "≈ ${moneyOf(pricing)}（估算；四舍五入/固定价为 0）"
            pricing != null -> "≈ ${moneyOf(pricing)}（估算，非账单）"
            else -> UNKNOWN_COST
        }
    }

    /** 消息底部单行完整摘要。 */
    fun messageFootnote(view: TurnReceiptView): String {
        val parts = ArrayList<String>()
        if (view.entry.provisional) parts += "生成中"
        if (view.entry.status == TurnReceiptStatus.AWAITING_APPROVAL) parts += "等待审批"
        if (view.entry.interrupted || view.entry.status == TurnReceiptStatus.INTERRUPTED) parts += "已中断"
        if (view.entry.status == TurnReceiptStatus.FAILED) parts += "失败"
        if (view.longTurn) parts += "长耗时 ${formatDuration(view.entry.elapsedMs)}"
        parts += compactTokenLine(view)
        parts += compactCostLine(view)
        if (view.entry.receiptKind != TurnReceiptKind.RUNTIME) parts += "旧消息派生"
        return parts.joinToString(" · ")
    }

    /**
     * 消息底部是否露出小票摘要入口。
     *
     * 按文档 027："仅当一个回合包含多步、耗时较长或产生费用时露出摘要"——
     * - 多步：步数 > 1，或有工具调用（工具调用本身意味着不止一步）；旧消息无步数时按工具证据判断；
     * - 长耗时：[isLongTurn]（总耗时 ≥15s，或生成前等待 ≥10s）；
     * - 产生费用：已成功估算且金额 > 0（未知价格、未返回 usage、固定价/四舍五入为 0 均不算"产生费用"）。
     *
     * 不满足以上条件的普通单步回复不露出摘要；但会话小票页仍列出全部回执（含 tokens 未返回/零费用/未知价），
     * 导出与累计也包含它们，避免"没露出 = 没发生"。生成中/待审批的临时回执若尚无以上证据也不露出。
     */
    fun shouldShowInMessage(view: TurnReceiptView): Boolean {
        val e = view.entry
        val multiStep = (e.stepCount ?: 0) > 1 || e.toolCount > 0
        val priced = view.resolution.pricing
        val hasCost = priced != null && !priced.isZero()
        return multiStep || view.longTurn || hasCost
    }

    /**
     * 平均生成速度（输出 tokens / 秒）。只使用"模型生成耗时"（generationTimeMs），
     * 分母缺失或 ≤0 时返回 null（界面显示未知）；绝不用回合总耗时冒充生成耗时（旧消息/中断回合不计算）。
     */
    fun tokensPerSecond(view: TurnReceiptView): Double? {
        val e = view.entry
        val output = e.effectiveSnapshot().completionTokens ?: return null
        val gen = e.generationTimeMs?.takeIf { it > 0 } ?: return null
        if (output < 0) return null
        return output * 1000.0 / gen
    }

    /**
     * 消息底部小票条第三行：步数 · 模型调用次数 · 总耗时 · 平均生成速度（tok/s）。
     * 任何一项缺失都显示"…未知"，不估算、不用别的字段顶替（如旧消息无生成耗时时 tok/s = 未知）。
     */
    fun inlineMetaLine(view: TurnReceiptView): String {
        val e = view.entry
        val steps = e.stepCount?.let { "$it 步" } ?: "步数未知"
        val calls = (e.modelCallCount ?: e.stepCount)?.let { "$it 次调用" } ?: "调用次数未知"
        val elapsed = e.elapsedMs?.takeIf { it >= 0 }?.let { formatDuration(it) } ?: "耗时未知"
        val speed = tokensPerSecond(view)?.let { String.format(Locale.US, "%.1f tok/s", it) } ?: "tok/s 未知"
        return "$steps · $calls · $elapsed · $speed"
    }

    // ------------------------------------------------------------------ 标题与单条明细

    fun turnTitle(view: TurnReceiptView, index: Int): String {
        val e = view.entry
        val base = "第 ${index + 1} 回合"
        val tags = ArrayList<String>()
        if (e.receiptKind != TurnReceiptKind.RUNTIME) tags += "旧消息派生"
        if (e.provisional) tags += "生成中·临时"
        if (e.status == TurnReceiptStatus.AWAITING_APPROVAL) tags += "等待审批"
        if (e.interrupted || e.status == TurnReceiptStatus.INTERRUPTED) tags += "已中断"
        if (e.status == TurnReceiptStatus.FAILED) tags += "失败"
        if (view.longTurn) tags += "长耗时"
        return if (tags.isEmpty()) base else "$base · ${tags.joinToString(" · ")}"
    }

    /** 单条明细行；小票页与导出共用。 */
    fun detailLines(view: TurnReceiptView): List<TurnLine> {
        val e = view.entry
        val s = e.effectiveSnapshot()
        val lines = ArrayList<TurnLine>()

        lines += TurnLine("开始时间", formatTime(e.startedAtMs))
        lines += TurnLine("结束时间", if (e.finishedAtMs != null) formatTime(e.finishedAtMs) else "未结束（生成中/等待审批）")
        lines += TurnLine("模型", e.modelLabel())
        lines += TurnLine("回合耗时", elapsedText(e))
        val speed = tokensPerSecond(view)
        lines += TurnLine(
            "生成速度",
            if (speed != null) {
                String.format(Locale.US, "%.1f tokens/s（生成 %s，仅模型生成；不含工具/审批/首 token 前等待）", speed, formatDuration(e.generationTimeMs))
            } else {
                "$UNKNOWN（生成耗时或输出 tokens 未返回）"
            },
            if (speed == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL,
        )

        val promptText = if (s.promptTokens != null) formatTokens(s.promptTokens) else "$UNKNOWN（$NOT_RETURNED）"
        val completionText = if (s.completionTokens != null) formatTokens(s.completionTokens) else "$UNKNOWN（$NOT_RETURNED）"
        lines += TurnLine("输入 tokens（prompt）", promptText, if (s.promptTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("输出 tokens（completion）", completionText, if (s.completionTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("缓存输入（命中）", cachedDetail(s), if (s.cachedTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("缓存写入 tokens", s.cacheWriteTokens?.let { formatTokens(it) } ?: "$UNKNOWN（$NOT_RETURNED）", if (s.cacheWriteTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("推理 tokens", s.reasoningTokens?.let { formatTokens(it) } ?: "$UNKNOWN（$NOT_RETURNED）", if (s.reasoningTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("总计 tokens（提供方 total）", totalDetail(s), if (s.totalTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)

        lines += TurnLine("步数", e.stepCount?.let { "$it 步" } ?: "$UNKNOWN（$NOT_RETURNED）", if (e.stepCount == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        val modelCalls = e.modelCallCount ?: e.stepCount
        lines += TurnLine("模型调用次数", modelCalls?.let { "$it 次" } ?: "$UNKNOWN（$NOT_RETURNED）", if (modelCalls == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        if (e.toolCount > 0) {
            lines += TurnLine("工具调用", "${e.toolCount} 次" + if (e.toolTimedCount < e.toolCount) "（${e.toolCount - e.toolTimedCount} 次无起止时间，未计入耗时）" else "")
            lines += TurnLine("工具耗时", formatDuration(e.toolDurationMs), if (e.toolDurationMs == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        } else {
            lines += TurnLine("工具调用", "0 次")
        }
        if (e.imageInputCount > 0) {
            val est = e.imageInputEstimatedTokens
            lines += TurnLine(
                "图片输入（手机截图）",
                "${e.imageInputCount} 张" + if (est != null) "；约 ${formatTokens(est)} tokens 量级参考（每张按 ${TurnReceiptImageTokens.TOKENS_PER_SCREENSHOT} 估算，实际因模型/分辨率差异大）" else "",
                TurnLineTone.WARN,
            )
        }
        if (e.noticeCount > 0) {
            lines += TurnLine("系统提示（Notice）", "${e.noticeCount} 条" + if (e.imageInputCount > 0) "（其中的截图已计入图片输入）" else "")
        }
        lines += TurnLine("流式生成", streamedText(e), if (e.streamed == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("费用估算", costLine(view), if (view.resolution.pricing == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        val basis = basisText(view)
        if (basis != null) lines += TurnLine("估算口径", basis)
        if (view.resolution.message != null) {
            lines += TurnLine("备注", view.resolution.message, if (view.resolution.pricing == null) TurnLineTone.WARN else TurnLineTone.NORMAL)
        }
        if (e.calls.isNotEmpty()) {
            e.calls.forEachIndexed { i, call ->
                lines += TurnLine("调用 #${i + 1}", callDetail(call))
            }
        }
        return lines
    }

    private fun elapsedText(e: TurnReceiptEntry): String {
        if (e.elapsedMs == null) return UNKNOWN
        val sb = StringBuilder(formatDuration(e.elapsedMs))
        val gen = e.generationTimeMs
        if (gen != null) {
            sb.append("（生成 ").append(formatDuration(gen)).append("，其余 ")
            val rest = (e.elapsedMs - gen).coerceAtLeast(0)
            sb.append(formatDuration(rest)).append("：首 token 前等待/工具/审批等）")
        }
        if (e.receiptKind != TurnReceiptKind.RUNTIME) sb.append("；旧消息耗时按 createdAt→finishedAt 推导")
        return sb.toString()
    }

    private fun cachedDetail(s: TurnTokenSnapshot): String {
        val cached = s.cachedTokens ?: return "$UNKNOWN（$NOT_RETURNED）"
        val prompt = s.promptTokens
        return if (prompt != null && prompt > 0) {
            val pct = String.format(Locale.US, "%.1f%%", cached * 100.0 / prompt)
            "${formatTokens(cached)}（占输入 $pct）"
        } else {
            formatTokens(cached)
        }
    }

    private fun totalDetail(s: TurnTokenSnapshot): String {
        val total = s.totalTokens
        if (total != null) {
            val p = s.promptTokens
            val c = s.completionTokens
            return if (p != null && c != null && total != p + c) {
                "${formatTokens(total)}（提供方 total 与 prompt+completion=${groupInt((p + c).toLong())} 不一致；费用仍按二者估算）"
            } else {
                formatTokens(total)
            }
        }
        return if (s.promptTokens != null && s.completionTokens != null) {
            "$UNKNOWN（提供方未返回 total；可用 prompt+completion=${groupInt((s.promptTokens + s.completionTokens).toLong())} 参考）"
        } else {
            "$UNKNOWN（$NOT_RETURNED）"
        }
    }

    private fun streamedText(e: TurnReceiptEntry): String = when (e.streamed) {
        true -> "是"
        false -> "否（非流式/一次性返回）"
        null -> if (e.provisional || e.interrupted || e.status != TurnReceiptStatus.COMPLETED) "$UNKNOWN（尚未收到首块或已中断）" else "$UNKNOWN（旧消息无此字段）"
    }

    fun callDetail(call: TurnReceiptCall): String {
        val parts = ArrayList<String>()
        parts += "输入 ${formatTokens(call.promptTokens)}"
        parts += "输出 ${formatTokens(call.completionTokens)}"
        parts += "缓存 ${call.cachedTokens?.let { formatTokens(it) } ?: UNKNOWN}"
        if (call.reasoningTokens != null) parts += "推理 ${formatTokens(call.reasoningTokens)}"
        parts += "总计 ${formatTokens(call.totalTokens)}"
        parts += "耗时 ${formatDuration(call.elapsedMs)}"
        if (call.generationTimeMs != null) parts += "生成 ${formatDuration(call.generationTimeMs)}"
        call.streamed?.let { parts += "流式 ${if (it) "是" else "否"}" }
        call.finishReason?.let { parts += "结束：$it" }
        if (call.toolCount > 0) parts += "工具 ${call.toolCount} 次"
        return parts.joinToString(" · ")
    }

    fun costLine(view: TurnReceiptView): String {
        val r = view.resolution
        val pricing = r.pricing
        return when {
            pricing == null -> "$UNKNOWN_COST（${r.message ?: statusReason(r.status)}）"
            pricing.isZero() -> "≈ ${moneyOf(pricing)}（估算；已知的 0：${zeroReason(r.status)}）"
            else -> "≈ ${moneyOf(pricing)}（$ESTIMATE_DISCLAIMER）"
        }
    }

    private fun zeroReason(status: TurnPriceStatus): String = when (status) {
        TurnPriceStatus.ZERO_AMOUNT -> "用量极小或固定价为 0，按最小货币单位四舍五入后为 0"
        else -> "单价/固定价为 0"
    }

    fun basisText(view: TurnReceiptView): String? {
        val r = view.resolution
        val pricing = r.pricing ?: return null
        return when (r.basis) {
            TurnPricingBasis.MANUAL_FIXED -> {
                val ref = r.priceRef
                "手动固定单价：输入 ${ref?.fixedInputPrice ?: "0"} + 输出 ${ref?.fixedOutputPrice ?: "0"} / ${if (ref?.priceId?.contains("FIXED_PER_TURN") == true) "回合" else "模型调用"}（${pricing.currencyCode}）"
            }
            TurnPricingBasis.MODEL_PRICE -> "按当前模型价目表（每百万 token 单价，${pricing.currencyCode}）逐项估算后相加"
            TurnPricingBasis.SESSION_FX -> "按当前价目/手动价（${pricing.originalCurrencyCode ?: "?"}）估算，再按汇率折算为 ${pricing.currencyCode}：${pricing.fxNote ?: ""}"
            null -> null
        }
    }

    private fun statusReason(status: TurnPriceStatus): String = when (status) {
        TurnPriceStatus.NO_PRICE -> "未配置模型价格/手动价"
        TurnPriceStatus.UNKNOWN_USAGE -> "usage 未返回或不完整，无法按 token 估算"
        TurnPriceStatus.INVALID_MANUAL_PRICE -> "手动单价无效"
        TurnPriceStatus.MISSING_FX_RATE -> "币种不同且未提供有效汇率，无法折算"
        TurnPriceStatus.ZERO_AMOUNT -> "已知的 0（见口径）"
        TurnPriceStatus.PRICED -> "已估算"
    }

    // ------------------------------------------------------------------ 会话头部与口径说明

    /** 小票页/聊天页头部的一句话累计。 */
    fun sessionHeadline(view: TurnReceiptSessionView): String {
        val s = view.summary
        val parts = ArrayList<String>()
        parts += "共 ${s.allEntries} 回合"
        parts += if (s.countedTokenEntries == 0) "累计 tokens $UNKNOWN（未返回）" else {
            val base = "累计 ${groupInt(s.totalTokens)} tokens"
            if (s.uncountedTokenEntries > 0) "$base（${s.uncountedTokenEntries} 回合未计）" else base
        }
        parts += costHeadline(s)
        return parts.joinToString(" · ")
    }

    fun costHeadline(summary: TurnSessionSummary): String {
        if (summary.costGroups.isEmpty()) {
            val why = when {
                summary.allEntries == 0 -> "暂无回合"
                summary.unknownUsageEntries == summary.allEntries -> "usage 未返回"
                else -> "未配置价格或无法折算（见明细）"
            }
            return "累计费用 $UNKNOWN（$why）"
        }
        val total = summary.costGroups.joinToString(" + ") { "≈ ${money(it.total, it.currencyCode)}" }
        val tail = if (summary.unpricedEntries > 0) "（另有 ${summary.unpricedEntries} 回合费用未知，未计入）" else ""
        return "累计费用估算 $total$tail"
    }

    /** 会话累计区块（小票页与导出共用）。 */
    fun summaryLines(view: TurnReceiptSessionView): List<TurnLine> {
        val s = view.summary
        val lines = ArrayList<TurnLine>()
        lines += TurnLine("本会话回合", "${s.allEntries} 回合（已计价 ${s.pricedEntries} · 未计价 ${s.unpricedEntries}）")
        if (s.legacyEntries > 0 || s.provisionalEntries > 0 || s.interruptedEntries > 0) {
            val bits = ArrayList<String>()
            if (s.legacyEntries > 0) bits += "旧消息派生 ${s.legacyEntries}"
            if (s.provisionalEntries > 0) bits += "临时（生成中）${s.provisionalEntries}"
            if (s.interruptedEntries > 0) bits += "中断/未完成 ${s.interruptedEntries}"
            lines += TurnLine("记录构成", bits.joinToString(" · "), TurnLineTone.WARN)
        }
        val counted = "已计入 ${s.countedTokenEntries} 回合" + if (s.uncountedTokenEntries > 0) "，未计 ${s.uncountedTokenEntries} 回合" else ""
        lines += TurnLine(
            "累计 tokens",
            if (s.countedTokenEntries == 0) "$UNKNOWN（没有可用的 total）" else "${groupInt(s.totalTokens)}（$counted）",
            if (s.countedTokenEntries == 0) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL,
        )
        lines += TurnLine("累计输入（prompt）", s.promptTokens?.let { groupInt(it) } ?: "$UNKNOWN（未返回）", if (s.promptTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("累计输出（completion）", s.completionTokens?.let { groupInt(it) } ?: "$UNKNOWN（未返回）", if (s.completionTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("累计缓存输入（命中）", s.cachedTokens?.let { groupInt(it) } ?: "$UNKNOWN（未返回）", if (s.cachedTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)
        lines += TurnLine("累计推理 tokens", s.reasoningTokens?.let { groupInt(it) } ?: "$UNKNOWN（未返回）", if (s.reasoningTokens == null) TurnLineTone.UNKNOWN else TurnLineTone.NORMAL)

        if (s.costGroups.isEmpty()) {
            lines += TurnLine("累计费用估算", "$UNKNOWN_COST（未计入 0；原因见各回合）", TurnLineTone.UNKNOWN)
        } else {
            s.costGroups.forEach { g ->
                val code = g.currencyCode
                val sb = StringBuilder()
                sb.append("≈ ").append(money(g.total, code)).append(" ").append(TurnCurrency.normalize(code))
                sb.append("（输入 ").append(money(g.inputCostTotal, code))
                sb.append(" + 输出 ").append(money(g.outputCostTotal, code))
                if (java.math.BigDecimal(g.cachedInputCostTotal).compareTo(java.math.BigDecimal.ZERO) != 0) {
                    sb.append("，其中缓存输入 ").append(money(g.cachedInputCostTotal, code))
                }
                if (g.reasoningPortionCostTotal != null) {
                    sb.append("，其中推理部分 ").append(money(g.reasoningPortionCostTotal, code))
                }
                sb.append("；").append(g.entryCount).append(" 回合）")
                lines += TurnLine("累计费用估算（$code）", sb.toString())
                if (g.equivalentUsdTotal != null) {
                    lines += TurnLine("　折合 USD 参考", "≈ ${money(g.equivalentUsdTotal, TurnCurrency.USD)} USD（按当前汇率口径）")
                }
                if (g.fxNotes.isNotEmpty()) {
                    lines += TurnLine("　汇率口径", g.fxNotes.joinToString("；"))
                }
            }
            if (s.unpricedEntries > 0) {
                lines += TurnLine("未计价回合", "${s.unpricedEntries} 回合费用未知，未计入上述合计（不是 0）", TurnLineTone.UNKNOWN)
            }
            if (s.zeroPricedEntries > 0) {
                lines += TurnLine("已知的 0", "${s.zeroPricedEntries} 回合估算为 0（用量极小四舍五入为 0，或手动固定价为 0）")
            }
        }
        val basisNames = s.pricingBasisKeys.map {
            when (it) {
                TurnPricingBasis.MANUAL_FIXED.name -> "手动固定价"
                TurnPricingBasis.MODEL_PRICE.name -> "模型价目表"
                TurnPricingBasis.SESSION_FX.name -> "汇率折算"
                else -> it
            }
        }
        if (basisNames.isNotEmpty()) lines += TurnLine("价格依据", basisNames.distinct().joinToString(" + "))
        lines += TurnLine("汇率口径", view.fxNote ?: "未知")
        if (view.manualPrice != null) {
            val m = view.manualPrice
            lines += TurnLine(
                "本会话手动价",
                "输入 ${m.inputPrice?.ifBlank { "0" } ?: "0"} + 输出 ${m.outputPrice?.ifBlank { "0" } ?: "0"} " +
                    "${TurnCurrency.normalize(m.currency).ifEmpty { "USD" }} / ${if (m.mode == TurnManualPriceMode.FIXED_PER_CALL) "模型调用（按次）" else "回合（只计一次）"}；优先于模型价目表",
            )
        }
        lines += TurnLine("重要说明", "所有金额均为估算，$ESTIMATE_DISCLAIMER；按当前价格设置实时计算，改价/改币种后历史回合的估算也会变化；不是供应商账单。", TurnLineTone.WARN)
        if (s.legacyEntries > 0) lines += TurnLine("旧消息说明", "旧消息只读推导，未迁移未回写；旧回合无调用级明细/缓存写入/推理明细，缓存与推理显示未知。")
        if (s.unknownUsageEntries > 0 || s.partialUsageEntries > 0 || s.inconsistentUsageEntries > 0) {
            lines += TurnLine(
                "用量缺失",
                "usage 未返回 ${s.unknownUsageEntries} 回合 · 不完整 ${s.partialUsageEntries} 回合 · 数据不自洽 ${s.inconsistentUsageEntries} 回合；缺失部分未按 0 计入。",
                TurnLineTone.WARN,
            )
        }
        return lines
    }

    /** CSV 导出用状态文字。 */
    fun pricingStatusText(status: TurnPriceStatus): String = when (status) {
        TurnPriceStatus.PRICED -> "已估算"
        TurnPriceStatus.ZERO_AMOUNT -> "已估算（已知的 0）"
        TurnPriceStatus.NO_PRICE -> "费用未知-未配置价格"
        TurnPriceStatus.UNKNOWN_USAGE -> "费用未知-usage不可用"
        TurnPriceStatus.INVALID_MANUAL_PRICE -> "费用未知-手动价无效"
        TurnPriceStatus.MISSING_FX_RATE -> "费用未知-缺汇率"
    }
}
