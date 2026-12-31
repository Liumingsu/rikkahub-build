package me.rerere.rikkahub.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ArchiveSummaryPlannerTest {
    private fun entry(
        id: String,
        kind: String = "user",
        text: String = id,
        at: Long = 0L,
        sessionId: String = "s1",
    ) = ArchiveEntry(id = id, sessionId = sessionId, at = at, kind = kind, text = text)

    private fun summary(
        id: String,
        source: String = ArchiveSummary.SOURCE_ARCHIVE,
        round: Int = 1,
        text: String = "摘要$id",
        covered: List<String> = emptyList(),
    ) = ArchiveSummary(
        id = id,
        sessionId = "s1",
        source = source,
        round = round,
        summary = text,
        coveredEntryIds = covered,
        coveredCount = covered.size,
    )

    @Test
    fun `next batch skips non-conversation entries and already covered originals`() {
        val entries = listOf(
            entry("u1", "user", "你好"),
            entry("a1", "assistant", "我在"),
            entry("t1", "thinking", "只在心里想一想"),
            entry("tool1", "tool", "工具结果"),
            entry("u2", "user", "记得喝茶"),
        )
        val archiveSummaries = listOf(
            summary("ar1", round = 1, text = "上一轮：约好晚上喝茶", covered = listOf("u1", "a1")),
            // 上下文压缩摘要也带 coveredEntryIds 时，不能拿来跳过往昔里还没整理的原文
            summary("ctx1", source = ArchiveSummary.SOURCE_CONTEXT, round = 9, covered = listOf("u2")),
        )

        val batch = ArchiveSummaryPlanner.nextBatch(entries, archiveSummaries)!!

        assertEquals(listOf("u2"), batch.entries.map { it.id })
        assertEquals(2, batch.round)
        assertEquals("上一轮：约好晚上喝茶", batch.previousSummary)
    }

    @Test
    fun `next batch honors entry count batch char budget and extra covered ids`() {
        val many = (1..45).map { entry("u$it", at = it.toLong()) }
        assertEquals(
            (1..ArchiveSummaryPlanner.MAX_BATCH_ENTRIES).map { "u$it" },
            ArchiveSummaryPlanner.nextBatch(many, emptyList())!!.entries.map { it.id },
        )

        val longOnes = (1..6).map { entry("long$it", text = "字".repeat(3000), at = it.toLong()) }
        val limited = ArchiveSummaryPlanner.nextBatch(longOnes, emptyList())!!
        assertTrue(limited.entries.size < 6)
        assertTrue(limited.entries.sumOf { it.text.length.coerceAtMost(ArchiveSummaryPlanner.MAX_ENTRY_CHARS) } <=
            ArchiveSummaryPlanner.MAX_BATCH_CHARS)

        val afterExtra = ArchiveSummaryPlanner.nextBatch(
            entries = listOf(entry("u1"), entry("u2"), entry("u3")),
            summaries = emptyList(),
            extraCoveredIds = setOf("u1", "u2"),
        )!!
        assertEquals(listOf("u3"), afterExtra.entries.map { it.id })
        assertEquals(1, afterExtra.round)
        assertEquals("", afterExtra.previousSummary)
    }

    @Test
    fun `everything covered or blank gives no batch`() {
        assertNull(ArchiveSummaryPlanner.nextBatch(emptyList(), emptyList()))
        assertNull(ArchiveSummaryPlanner.nextBatch(listOf(entry("u1", text = "   ")), emptyList()))
        assertNull(
            ArchiveSummaryPlanner.nextBatch(
                entries = listOf(entry("u1")),
                summaries = listOf(summary("ar1", covered = listOf("u1"))),
            )
        )
    }

    @Test
    fun `transcript keeps speaker names time and truncation marker`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val at = ZonedDateTime.of(2026, 12, 29, 10, 5, 0, 0, zone).toInstant().toEpochMilli()
        val transcript = ArchiveSummaryPlanner.formatTranscript(
            listOf(
                entry("u1", "user", "你好", at = at),
                entry("a1", "assistant", "我在", at = at + 60_000),
                entry("u2", "user", "字".repeat(ArchiveSummaryPlanner.MAX_ENTRY_CHARS + 5)),
                entry("u3", "user", "时间不详"),
            ),
            zone = zone,
        )

        assertTrue(transcript.contains("[2026-12-29 10:05] 诉诉：你好"))
        assertTrue(transcript.contains("先生：我在"))
        assertTrue(transcript.contains("…（这一条太长，后面节略了）"))
        assertTrue(transcript.contains("[时间不详] 诉诉：时间不详"))
        assertFalse(transcript.contains("字".repeat(ArchiveSummaryPlanner.MAX_ENTRY_CHARS + 1)))
    }

    @Test
    fun `user prompt carries the previous cumulative summary`() {
        val entries = listOf(entry("u1", "user", "新的约定"))
        val previous = summary("ar1", round = 1, text = "旧的约定", covered = listOf("old"))
        val batch = ArchiveSummaryPlanner.nextBatch(entries, listOf(previous))!!

        val prompt = ArchiveSummaryPlanner.buildArchiveSummaryUserPrompt(
            sessionTitle = "关于茶",
            batch = batch,
            transcript = "【对话】",
        )

        assertTrue(prompt.contains("《关于茶》的第 2 轮整理"))
        assertTrue(prompt.contains("【上一轮留下的摘要】"))
        assertTrue(prompt.contains("旧的约定"))
        assertTrue(prompt.contains("【这段新对话】"))
        assertTrue(prompt.contains("【对话】"))

        val first = ArchiveSummaryPlanner.buildArchiveSummaryUserPrompt(
            sessionTitle = "",
            batch = ArchiveSummaryPlanner.Batch(entries = entries, round = 1, previousSummary = ""),
            transcript = "【对话】",
        )
        assertTrue(first.contains("这是第一轮"))
        assertTrue(first.contains("未命名往昔"))
        assertFalse(first.contains("【上一轮留下的摘要】"))
    }

    @Test
    fun `summary labels distinguish archive and context sources`() {
        assertEquals("往昔整理", summary("a").sourceLabel)
        assertEquals("上下文压缩", summary("c", source = ArchiveSummary.SOURCE_CONTEXT).sourceLabel)
    }
}
