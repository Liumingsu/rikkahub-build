package me.rerere.rikkahub.ui.pages.heartbeat

import me.rerere.rikkahub.data.heartbeat.HeartbeatRecord
import me.rerere.rikkahub.data.heartbeat.HeartbeatSection
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimeline
import me.rerere.rikkahub.data.heartbeat.TimelineDatePrecision
import me.rerere.rikkahub.data.heartbeat.TimelineSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeartbeatTimelinePresentationTest {
    private fun legacyEntry(text: String, sourceId: String = "legacy:1") =
        HeartbeatTimeline.buildLegacyEntry(
            HeartbeatRecord(
                id = sourceId.removePrefix("legacy:"),
                index = 1,
                dateLabel = "某一天",
                date = "2026-12-17",
                dateEstimated = false,
                text = text,
                importedAt = 0L,
            )
        )

    private fun loopEntry(message: String, note: String = "", nextMinutes: Int = 0, outcome: String = "spoke") =
        HeartbeatTimeline.buildLoopEntry(
            me.rerere.rikkahub.data.heartbeat.HeartbeatLoopBeat(
                id = "loop-1",
                at = 1_800_000_000_000L,
                outcome = outcome,
                note = note,
                message = message,
                nextMinutes = nextMinutes,
            ),
            nowMs = 1_800_000_000_000L,
        )

    @Test
    fun pageStateDistinguishesLoadingEmptyErrorAndContent() {
        val entry = loopEntry("一次心跳")
        assertEquals(HeartbeatTimelinePresentation.PageState.LOADING, HeartbeatTimelinePresentation.pageState(true, emptyList(), null))
        assertEquals(HeartbeatTimelinePresentation.PageState.ERROR, HeartbeatTimelinePresentation.pageState(false, emptyList(), "读取失败"))
        assertEquals(HeartbeatTimelinePresentation.PageState.EMPTY, HeartbeatTimelinePresentation.pageState(false, emptyList(), null))
        assertEquals(HeartbeatTimelinePresentation.PageState.CONTENT, HeartbeatTimelinePresentation.pageState(false, listOf(entry), null))
        // 已有条目时即使刷新报错也保留内容，错误以轻提示呈现。
        assertEquals(HeartbeatTimelinePresentation.PageState.CONTENT, HeartbeatTimelinePresentation.pageState(false, listOf(entry), "刷新失败"))
    }

    @Test
    fun legacySummaryUsesSectionsAndToolOutput() {
        val text = buildString {
            append("一段普通文字\n")
            append("Thinking\n清晨醒来，想起昨日未写完的信。\n")
            append("write_memory\n输入\n{\"content\":\"草稿\"}\n输出\n记忆已写入\n")
            append("[sleep:55 min]\n")
        }
        val entry = legacyEntry(text)
        val lines = HeartbeatTimelinePresentation.summaryLines(entry)
        assertEquals(4, lines.size)
        assertEquals("一段普通文字", lines[0])
        assertEquals("Thinking 清晨醒来，想起昨日未写完的信。", lines[1])
        assertEquals("write_memory 记忆已写入", lines[2])
        assertEquals("下一次醒来 · 55 分钟后", lines[3])
    }

    @Test
    fun legacySummaryRowsExposeLabelsForThemeAccent() {
        val text = buildString {
            append("一段普通文字\n")
            append("Thinking\n清晨醒来，想起昨日未写完的信。\n")
            append("write_memory\n输入\n{\"content\":\"草稿\"}\n输出\n记忆已写入\n")
            append("[sleep:55 min]\n")
        }
        val rows = HeartbeatTimelinePresentation.summaryRows(legacyEntry(text))
        assertEquals(4, rows.size)
        assertEquals(HeartbeatTimelinePresentation.SummaryRow(null, "一段普通文字"), rows[0])
        assertEquals(
            HeartbeatTimelinePresentation.SummaryRow("Thinking", "清晨醒来，想起昨日未写完的信。"),
            rows[1],
        )
        assertEquals(HeartbeatTimelinePresentation.SummaryRow("write_memory", "记忆已写入"), rows[2])
        assertEquals(HeartbeatTimelinePresentation.SummaryRow(null, "下一次醒来 · 55 分钟后"), rows[3])
    }

    @Test
    fun loopSummaryRowsHavePreviewOnly() {
        val entry = loopEntry(message = "记得看看窗外的光 [sleep:45 min]", note = "补记一句", nextMinutes = 45)
        val rows = HeartbeatTimelinePresentation.summaryRows(entry)
        assertEquals(
            listOf(
                HeartbeatTimelinePresentation.SummaryRow(null, "记得看看窗外的光"),
                HeartbeatTimelinePresentation.SummaryRow(null, "补记一句"),
                HeartbeatTimelinePresentation.SummaryRow(null, "下一次约 45 分钟后"),
            ),
            rows,
        )
    }

    @Test
    fun loopSummaryStripsSleepMarkerWithoutDuplicatingInterval() {
        val entry = loopEntry(message = "记得看看窗外的光 [sleep:45 min]", note = "补记一句", nextMinutes = 45)
        val lines = HeartbeatTimelinePresentation.summaryLines(entry)
        assertEquals(listOf("记得看看窗外的光", "补记一句", "下一次约 45 分钟后"), lines)
        assertEquals("记得看看窗外的光", HeartbeatTimelinePresentation.loopCleanMessage(entry))
        assertEquals("下一次约 45 分钟后", HeartbeatTimelinePresentation.intervalLabel(entry))
    }

    @Test
    fun loopWithEmptyBodyFallsBackToOutcomeLabel() {
        val entry = loopEntry(message = "[sleep:30 min]", note = "", nextMinutes = 30, outcome = "silent")
        assertEquals(listOf("只是安静着", "下一次约 30 分钟后"), HeartbeatTimelinePresentation.summaryLines(entry))
    }

    @Test
    fun legacyEntriesHaveNoIntervalCapsuleAndSectionKeysAreStable() {
        val entry = legacyEntry("Thinking\n一段思绪")
        assertEquals(TimelineSource.LEGACY, entry.source)
        assertEquals(TimelineDatePrecision.DAY, entry.datePrecision)
        assertNull(HeartbeatTimelinePresentation.intervalLabel(entry))
        assertEquals("${entry.stableId}#thought-0", HeartbeatTimelinePresentation.sectionKey(entry, "thought", 0))
        assertEquals("${entry.stableId}#tool-2", HeartbeatTimelinePresentation.sectionKey(entry, "tool", 2))
    }

    @Test
    fun sleepSummaryFallsBackToRawWhenMinutesUnknown() {
        val section = HeartbeatSection.Sleep(minutes = null, raw = "[sleep:soon]")
        assertEquals("[sleep:soon]", HeartbeatTimelinePresentation.sleepSummary(section))
    }
}
