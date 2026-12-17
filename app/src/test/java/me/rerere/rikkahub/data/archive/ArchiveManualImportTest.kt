package me.rerere.rikkahub.data.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveManualImportTest {

    @Test
    fun `labeled conversation splits speakers and keeps multi-line bodies`() {
        val text = """
            我：今天有点累
            先生：那就先歇一会儿。

            我：好呀
            你刚才在看什么书？
            先生：在看那本讲雪原的。
        """.trimIndent()
        val parsed = ArchiveManualImport.parse(text, firstIsUser = true)
        assertEquals(ArchiveManualImport.Mode.LABELED, parsed.mode)
        assertEquals(
            listOf(
                "user" to "今天有点累",
                "assistant" to "那就先歇一会儿。",
                "user" to "好呀\n你刚才在看什么书？",
                "assistant" to "在看那本讲雪原的。",
            ),
            parsed.bubbles.map { it.kind to it.text },
        )
    }

    @Test
    fun `unlabeled paragraphs alternate starting from chosen speaker`() {
        val text = "第一句\n\n第二句\n第二句续行\n\n第三句"
        val asUser = ArchiveManualImport.parse(text, firstIsUser = true)
        assertEquals(ArchiveManualImport.Mode.ALTERNATING, asUser.mode)
        assertEquals(listOf("user", "assistant", "user"), asUser.bubbles.map { it.kind })
        assertEquals(listOf("第一句", "第二句\n第二句续行", "第三句"), asUser.bubbles.map { it.text })

        val asAssistant = ArchiveManualImport.parse(text, firstIsUser = false)
        assertEquals(listOf("assistant", "user", "assistant"), asAssistant.bubbles.map { it.kind })
    }

    @Test
    fun `unlabeled single lines alternate per line`() {
        val parsed = ArchiveManualImport.parse("你好呀\n晚上好", firstIsUser = true)
        assertEquals(ArchiveManualImport.Mode.ALTERNATING, parsed.mode)
        assertEquals(listOf("user", "assistant"), parsed.bubbles.map { it.kind })
    }

    @Test
    fun `minute time round trips and rejects invalid input`() {
        val at = ArchiveManualImport.parseMinute("2026-12-17 23:05")
        assertNotNull(at)
        assertEquals("2026-12-17 23:05", ArchiveManualImport.formatMinute(at!!))
        assertEquals(
            at,
            ArchiveManualImport.parseMinute("2026-12-17 23:05:00"),
        )
        assertEquals(at, ArchiveManualImport.parseMinute("2026年12月17日 23：05"))
        assertNull(ArchiveManualImport.parseMinute("昨天"))
        assertNull(ArchiveManualImport.parseMinute("2026-13-01 25:00"))
        assertNotNull(ArchiveManualImport.parseMinute("2026-12-17 23:05"))
        assertTrue(ArchiveManualImport.parseMinute("2026-12-17 23:05")!! < ArchiveManualImport.parseMinute("2026-12-17 23:06")!!)
    }
}
