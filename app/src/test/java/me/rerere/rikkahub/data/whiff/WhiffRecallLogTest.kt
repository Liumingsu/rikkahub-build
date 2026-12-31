package me.rerere.rikkahub.data.whiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhiffRecallLogTest {
    @Test
    fun `blank recall text is not logged`() {
        assertNull(WhiffRecallLog.record(now = 1_000L, query = " q ", text = "  "))
    }

    @Test
    fun `record trims and caps query and text`() {
        val record = WhiffRecallLog.record(
            now = 1_000L,
            query = "q".repeat(WhiffRecallLog.MAX_QUERY_CHARS + 10),
            text = "t".repeat(WhiffRecallLog.MAX_TEXT_CHARS + 10),
        )!!
        assertEquals(WhiffRecallLog.MAX_QUERY_CHARS, record.query.length)
        assertEquals(WhiffRecallLog.MAX_TEXT_CHARS, record.text.length)
        assertEquals(1_000L, record.at)
    }

    @Test
    fun `append only keeps the newest records`() {
        val existing = (1..WhiffRecallLog.MAX_RECORDS).map {
            WhiffRecallRecord(at = it.toLong(), query = "q$it", text = "t$it")
        }
        val next = WhiffRecallLog.append(existing, WhiffRecallRecord(at = 999L, query = "new", text = "new"))
        assertEquals(WhiffRecallLog.MAX_RECORDS, next.size)
        assertEquals(2L, next.first().at)
        assertEquals(999L, next.last().at)
    }

    @Test
    fun `render shows newest first with read-only warning and no-record state`() {
        val records = listOf(
            WhiffRecallRecord(at = 1_000L, query = "旧", text = "旧正文"),
            WhiffRecallRecord(at = 2_000L, query = "新", text = "新正文"),
        )
        val text = WhiffRecallLog.render(records, limit = 2)
        assertTrue(text.contains("只读，不是新消息"))
        assertTrue(text.contains("可能记错时间"))
        val newIndex = text.indexOf("新正文")
        val oldIndex = text.indexOf("旧正文")
        assertTrue(newIndex >= 0 && oldIndex > newIndex)
        assertTrue(text.contains("当次检索词：新"))
        assertEquals("还没有可回看的自动回想记录。", WhiffRecallLog.render(emptyList()))
    }
}
