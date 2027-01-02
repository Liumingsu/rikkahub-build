package me.rerere.rikkahub.ui.pages.heartbeat

import me.rerere.rikkahub.data.heartbeat.HeartbeatSection
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimeline
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimelineEntry
import me.rerere.rikkahub.data.heartbeat.TimelineSource

/**
 * 时间线只读展示的纯逻辑：摘要行、正文剥离、间隔胶囊文案与页面状态判定。
 * 不依赖 Compose，可在纯 JVM 单测中覆盖空/仅旧/仅新/加载/错误/部分损坏等状态。
 */
internal object HeartbeatTimelinePresentation {
    /** 折叠摘要的一行：label 用主题色强调，preview 用正文墨色。 */
    data class SummaryRow(
        val label: String?,
        val preview: String,
    )

    enum class PageState {
        LOADING,
        EMPTY,
        ERROR,
        CONTENT,
    }

    fun pageState(
        loading: Boolean,
        entries: List<HeartbeatTimelineEntry>,
        loadError: String?,
    ): PageState = when {
        loading && entries.isEmpty() -> PageState.LOADING
        loadError != null && entries.isEmpty() -> PageState.ERROR
        entries.isEmpty() -> PageState.EMPTY
        else -> PageState.CONTENT
    }

    /** 旧记录按原文分段取摘要（工具优先输出、睡眠只显示间隔），新记录剥离 sleep 标记后按正文/备注/间隔组织。 */
    fun summaryRows(entry: HeartbeatTimelineEntry): List<SummaryRow> =
        if (entry.source == TimelineSource.LEGACY) {
            entry.sections.mapNotNull { section ->
                when (section) {
                    is HeartbeatSection.Thought -> summaryRow("Thinking", section.text)
                    is HeartbeatSection.Plain -> summaryRow(null, section.text)
                    is HeartbeatSection.Tool -> {
                        val detail = section.output.lines().firstOrNull { it.isNotBlank() }
                            ?: section.input.lines().firstOrNull { it.isNotBlank() }
                        summaryRow(section.name, detail.orEmpty())
                    }
                    is HeartbeatSection.Sleep -> summaryRow(null, sleepSummary(section))
                }
            }
        } else {
            buildList<SummaryRow> {
                val body = loopCleanMessage(entry)
                if (body.isNotBlank()) summaryRow(null, body)?.let(::add)
                val note = entry.note.trim()
                if (note.isNotBlank() && note != body) summaryRow(null, note)?.let(::add)
                if (body.isBlank() && note.isBlank()) {
                    summaryRow(null, HeartbeatTimeline.outcomeLabel(entry.outcome))?.let(::add)
                }
                intervalLabel(entry)?.let { label -> summaryRow(null, label)?.let(::add) }
            }
        }.filter { !it.label.isNullOrBlank() || it.preview.isNotBlank() }

    /** 旧接口：合并为带标签的纯文本行，供导出/测试等不需要富文本样式的地方使用。 */
    fun summaryLines(entry: HeartbeatTimelineEntry): List<String> =
        summaryRows(entry).map { row ->
            val label = row.label
            if (label != null) {
                listOf(label, row.preview).filter { it.isNotBlank() }.joinToString(" ")
            } else {
                row.preview
            }
        }

    private fun summaryRow(label: String?, text: String): SummaryRow? {
        val cleanLabel = label?.let(::normalizeSummaryText)?.takeIf { it.isNotBlank() }
        val cleanText = normalizeSummaryText(text)
        return if (cleanLabel == null && cleanText.isEmpty()) {
            null
        } else {
            SummaryRow(cleanLabel, cleanText)
        }
    }

    private fun normalizeSummaryText(text: String): String =
        text.trim().replace('\n', ' ').replace(Regex("\\s+"), " ")

    /** 新心跳正文：去掉 `[sleep:...]` 标记，不把标记和间隔胶囊重复展示。 */
    fun loopCleanMessage(entry: HeartbeatTimelineEntry): String =
        HeartbeatTimeline.stripSleepMarker(entry.message).ifBlank { entry.rawText.trim() }

    fun intervalLabel(entry: HeartbeatTimelineEntry): String? =
        if (entry.source == TimelineSource.LOOP && entry.nextMinutes > 0) {
            "下一次约 ${entry.nextMinutes} 分钟后"
        } else {
            null
        }

    fun sleepSummary(section: HeartbeatSection.Sleep): String =
        section.minutes?.let { "下一次醒来 · $it 分钟后" } ?: section.raw.trim()

    /** 卡片内分段展开键，与页面级 rememberSaveable 集合共用。 */
    fun sectionKey(entry: HeartbeatTimelineEntry, prefix: String, index: Int): String =
        "${entry.stableId}#$prefix-$index"
}
