package me.rerere.rikkahub.data.usage

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 027 导出（纯字符串生成，无 Android 依赖，可单测）：CSV（明细，含逐调用列）与 Markdown（可读报告）。
 *
 * 口径与界面一致：
 * - 金额带"估算"声明；未计价写"未知"而不是 0/空；"费用状态"列给出未知原因。
 * - 所有值来自当前设置下实时计算的结果（TurnReceiptPresenter.present），不是落库金额。
 * - 原始数值列不带千分位，便于表格计算；未知用"未知"/"未返回"文字，避免被 SUM 当成 0。
 */
object TurnReceiptExport {
    const val CSV_MIME: String = "text/csv"
    const val MARKDOWN_MIME: String = "text/markdown"

    private val CSV_HEADER: List<String> = listOf(
        "回合序号", "回执ID", "消息ID", "回执类型", "记录来源", "状态",
        "开始时间", "结束时间", "回合耗时ms", "生成耗时ms", "工具耗时ms",
        "模型", "模型调用次数",
        "输入tokens(prompt)", "输出tokens(completion)", "缓存命中tokens", "缓存写入tokens", "推理tokens", "总计tokens(提供方)",
        "用量状态", "工具调用次数", "截图输入张数", "Notice条数", "流式生成",
        "费用估算(显示币种)", "费用币种", "费用状态", "价格依据", "估算说明",
        "输入费用", "输出费用", "缓存输入费用", "口径头原生币种", "口径头原生金额", "折算USD参考",
        "生成中临时记录", "中断", "模型调用明细",
    )

    fun csv(view: TurnReceiptSessionView, exportedAtMs: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder("\uFEFF")
        sb.append(CSV_HEADER.joinToString(",") { csvCell(it) }).append("\r\n")
        view.rows.forEachIndexed { index, row ->
            val e = row.entry
            val s = e.effectiveSnapshot()
            val pricing = row.resolution.pricing
            val cells = listOf(
                (index + 1).toString(),
                e.id,
                e.assistantMessageId ?: "未知",
                e.receiptKind.name,
                e.source.name,
                e.status.name,
                TurnReceiptPresenter.formatTime(e.startedAtMs),
                e.finishedAtMs?.let { TurnReceiptPresenter.formatTime(it) } ?: "未结束",
                e.elapsedMs?.toString() ?: "未知",
                e.generationTimeMs?.toString() ?: "未知",
                e.toolDurationMs?.toString() ?: "未知",
                e.modelLabel(),
                e.modelCallCount?.toString() ?: "未知",
                s.promptTokens?.toString() ?: "未知",
                s.completionTokens?.toString() ?: "未知",
                s.cachedTokens?.toString() ?: "未知",
                s.cacheWriteTokens?.toString() ?: "未知",
                s.reasoningTokens?.toString() ?: "未知",
                s.totalTokens?.toString() ?: "未知",
                row.usageState.name,
                e.toolCount.toString(),
                e.imageInputCount.toString(),
                e.noticeCount.toString(),
                when (e.streamed) { true -> "是"; false -> "否"; null -> "未知" },
                pricing?.total() ?: "未知",
                if (pricing != null) row.resolution.currencyCode else "",
                TurnReceiptPresenter.pricingStatusText(row.resolution.status),
                row.resolution.basis?.name ?: "",
                row.resolution.message ?: "",
                pricing?.uncachedInputCost ?: "",
                pricing?.outputCost ?: "",
                pricing?.cachedInputCost ?: "",
                pricing?.originalCurrencyCode ?: "",
                pricing?.originalTotal ?: "",
                pricing?.equivalent?.total() ?: "",
                if (e.provisional) "是" else "否",
                if (e.interrupted || e.status == TurnReceiptStatus.INTERRUPTED) "是" else "否",
                e.calls.joinToString(" | ") { call -> "#${call.index + 1} " + TurnReceiptPresenter.callDetail(call) },
            )
            sb.append(cells.joinToString(",") { csvCell(it) }).append("\r\n")
        }
        // 尾部说明行：不参与数据口径，但对表格读者明确"估算非账单"与时间。
        sb.append("\r\n")
        sb.append(csvCell("# 说明")).append(",").append(
            csvCell(
                "由 Elowen 回合小票导出（${TurnReceiptPresenter.formatTime(exportedAtMs)}）。金额为按当前价目/手动价/汇率实时估算，非供应商账单；" +
                    "费用未知的回合不计入任何金额，CSV 中写'未知'不写 0。"
            )
        ).append("\r\n")
        return sb.toString()
    }

    fun markdown(view: TurnReceiptSessionView, exportedAtMs: Long = System.currentTimeMillis()): String {
        val sb = StringBuilder()
        sb.append("# 会话小票（费用为估算）\n\n")
        sb.append("- 会话：`${view.conversationId}`\n")
        sb.append("- 导出时间：${TurnReceiptPresenter.formatTime(exportedAtMs)}\n")
        sb.append("- 估算声明：${TurnReceiptPresenter.ESTIMATE_DISCLAIMER}；按导出时的价格设置实时计算，改价/改汇率/改显示币种后历史回合的估算会变化。\n\n")
        sb.append("## 会话累计\n\n")
        TurnReceiptPresenter.summaryLines(view).forEach { line ->
            sb.append("- **${line.label}**：${line.value}\n")
        }
        sb.append("\n## 逐回合明细\n\n")
        view.rows.forEachIndexed { index, row ->
            sb.append("### ${TurnReceiptPresenter.turnTitle(row, index)}\n\n")
            TurnReceiptPresenter.detailLines(row).forEach { line ->
                sb.append("- **${line.label}**：${line.value}\n")
            }
            sb.append("\n")
        }
        sb.append("---\n\n")
        sb.append("> ${TurnReceiptPresenter.ESTIMATE_DISCLAIMER}。tokens / 耗时来自消息与运行时采集；缺失字段标为「未知」/「未返回」，不按 0 处理。\n")
        return sb.toString()
    }

    /** 导出文件名：小票_<会话短id>_<yyyyMMdd-HHmmss>.csv（仅 ASCII 扩展名 + 中文前缀，Android 存储友好）。 */
    fun fileName(conversationId: String, extension: String, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        val shortId = conversationId.take(8).ifBlank { "session" }
        val ext = extension.trimStart('.').ifBlank { "csv" }
        return "小票_${shortId}_$stamp.$ext"
    }

    private fun csvCell(raw: String): String {
        val needsQuote = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuote) "\"" + raw.replace("\"", "\"\"") + "\"" else raw
    }
}
