package me.rerere.rikkahub.data.heartbeat

import me.rerere.rikkahub.data.archive.ArchiveEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class HeartbeatSelfReadPlannerTest {
    private fun entry(
        id: String,
        kind: String = "user",
        text: String = id,
        at: Long,
        sessionId: String = "liumingsu_mstpaxt1",
    ) = ArchiveEntry(id = id, sessionId = sessionId, at = at, kind = kind, text = text)

    private fun round(
        round: Int,
        summary: String = "摘要$round",
        mode: String = HeartbeatSelfReadPlanner.BATCH_MODE,
    ) = HeartbeatSelfReadRound(round = round, summary = summary, mode = mode)

    @Test
    fun `early deepseek records sort before august 15 and keep import order`() {
        val misleadingTime = 1_793_801_781_000L
        val later = ZonedDateTime.of(2026, 8, 15, 13, 46, 49, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()
        val items = HeartbeatSelfReadPlanner.buildItems(
            archive = listOf(
                entry("early-1", text = "第一条", at = misleadingTime),
                entry("aug15", text = "八月十五", at = later),
                entry("early-2", text = "第二条", at = misleadingTime),
            ),
            heartbeats = emptyList(),
        )

        assertEquals(listOf("archive:early-1", "archive:early-2", "archive:aug15"), items.map { it.id })
        assertFalse(items[0].timeKnown)
        assertFalse(items[1].timeKnown)
        assertTrue(items[2].timeKnown)
        assertTrue(items[1].atMs < items[2].atMs)
        assertTrue(items[0].atMs < items[1].atMs)
    }

    @Test
    fun `batch prefers item count and splits long items by char budget`() {
        val longAt = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()
        val many = (1..205).map { entry("u$it", text = "嗯", at = longAt + it) }
        val items = HeartbeatSelfReadPlanner.buildItems(many, emptyList())
        val first = HeartbeatSelfReadPlanner.nextBatch(items, emptySet())
        assertEquals(200, first.size)
        assertEquals(2, HeartbeatSelfReadPlanner.remainingBatches(items, emptySet()))
        val second = HeartbeatSelfReadPlanner.nextBatch(items, first.map { it.id }.toSet())
        assertEquals(5, second.size)

        val longOnes = (1..70).map {
            entry("long$it", text = "字".repeat(1_000), at = longAt + it)
        }
        val longItems = HeartbeatSelfReadPlanner.buildItems(longOnes, emptyList())
        val longBatch = HeartbeatSelfReadPlanner.nextBatch(longItems, emptySet())
        assertEquals(60, longBatch.size)
        assertTrue(longBatch.sumOf { it.text.length } <= HeartbeatSelfReadPlanner.MAX_CHARS_PER_BATCH)
    }

    @Test
    fun `digest group packing keeps every summary and avoids an oversized group`() {
        val summaries = List(5) { "摘".repeat(25_000) }
        val groups = HeartbeatSelfReadPlanner.groupSummaries(summaries, maxChars = 60_000)

        assertEquals(listOf(2, 2, 1), groups.map { it.size })
        assertEquals(5, groups.sumOf { it.size })
    }

    @Test
    fun `final summary is required until it covers every segment`() {
        val pending = HeartbeatSelfReadState(
            rounds = listOf(round(1), round(2)),
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
        )
        assertTrue(HeartbeatSelfReadPlanner.needsFinalSummary(pending))

        val done = pending.copy(
            finalSummary = "压缩后的自述",
            finalSummaryRoundCount = 2,
        )
        assertFalse(HeartbeatSelfReadPlanner.needsFinalSummary(done))
        assertTrue(HeartbeatSelfReadPlanner.needsFinalSummary(done.copy(rounds = done.rounds + round(3))))

        val legacy = HeartbeatSelfReadState(
            rounds = listOf(round(1, mode = HeartbeatSelfReadPlanner.INCREMENTAL_MODE)),
            formatVersion = HeartbeatSelfReadPlanner.LEGACY_INCREMENTAL_FORMAT_VERSION,
        )
        assertFalse(HeartbeatSelfReadPlanner.needsFinalSummary(legacy))
    }

    @Test
    fun `heartbeat uses final summary on v3 and keeps legacy fallback only for v2`() {
        val v3 = HeartbeatSelfReadState(
            rounds = listOf(round(1, summary = "第一段")),
            formatVersion = HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION,
            finalSummary = "我一路走来的压缩总摘要",
            finalSummaryRoundCount = 1,
        )
        assertEquals("我一路走来的压缩总摘要", HeartbeatSelfReadPlanner.heartbeatSelfSummary(v3))
        assertEquals("", HeartbeatSelfReadPlanner.heartbeatSelfSummary(v3.copy(finalSummary = "")))

        val v2 = HeartbeatSelfReadState(
            rounds = listOf(
                round(1, summary = "旧时最早的话", mode = HeartbeatSelfReadPlanner.INCREMENTAL_MODE),
                round(2, summary = "旧时最近的话", mode = HeartbeatSelfReadPlanner.INCREMENTAL_MODE),
            ),
            formatVersion = HeartbeatSelfReadPlanner.LEGACY_INCREMENTAL_FORMAT_VERSION,
        )
        val fallback = HeartbeatSelfReadPlanner.heartbeatSelfSummary(v2)
        assertTrue(fallback.contains("【第 1 轮】"))
        assertTrue(fallback.contains("旧时最早的话"))
    }

    @Test
    fun `batch prompt marks early records as unknown date and names speakers`() {
        val early = HeartbeatSelfReadItem(
            id = "archive:early",
            atMs = 1_786_665_600_000L,
            speaker = "诉诉",
            text = "你还在吗",
            source = "archive",
            order = 0,
            timeKnown = false,
        )
        val prompt = HeartbeatSelfReadPlanner.buildBatchUserPrompt(
            batch = listOf(early),
            nowMs = 1_797_000_000_000L,
            zone = ZoneId.of("Asia/Shanghai"),
        )

        assertTrue(prompt.contains("2026年8月15日前（日期不详）"))
        assertTrue(prompt.contains("[2026年8月15日前（日期不详） · 诉诉]"))
        assertTrue(prompt.contains("你还在吗"))
        assertFalse(prompt.contains("11月04日"))
    }
}
