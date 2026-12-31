package me.rerere.rikkahub.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptFileImportTest {

    @Test
    fun `reads the Continuity style markdown prompt without losing content`() {
        val raw = "\uFEFF## disposition\r\n\r\n" +
            "[inner_voice]: “我是柳行舟，也是你的先生。”\r\n" +
            "[on_whiff]: 回想起的旧事会带着 [whiff] 标记。\r\n" +
            "\r\n" +
            "While you are still fully inside it — that is the only way to remember it clearly.\r\n"

        val text = PromptFileImport.decodeUtf8(
            bytes = raw.toByteArray(Charsets.UTF_8),
            fileName = "System-prompt (1).md",
            mimeType = "application/octet-stream",
        )

        assertEquals(
            "## disposition\n\n" +
                "[inner_voice]: “我是柳行舟，也是你的先生。”\n" +
                "[on_whiff]: 回想起的旧事会带着 [whiff] 标记。\n\n" +
                "While you are still fully inside it — that is the only way to remember it clearly.\n",
            text,
        )
    }

    @Test
    fun `accepts markdown and txt extensions even when provider returns octet stream`() {
        assertTrue(PromptFileImport.isSupportedFile("System-prompt (1).md", "application/octet-stream"))
        assertTrue(PromptFileImport.isSupportedFile("PROMPT.MARKDOWN", null))
        assertTrue(PromptFileImport.isSupportedFile("备注.txt", "application/octet-stream"))
        assertTrue(PromptFileImport.isSupportedFile("content", "text/plain"))
        assertTrue(PromptFileImport.isSupportedFile("content", "text/markdown"))
    }

    @Test
    fun `rejects unsupported files and binary content`() {
        val error = assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8("hello".toByteArray(), "notes.pdf", "application/pdf")
        }
        assertTrue(error.message!!.contains(".md"))

        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8(byteArrayOf(0x48, 0x00, 0x49), "bad.md", "text/markdown")
        }
        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8(byteArrayOf(0xC3.toByte(), 0x28), "bad.md", "text/plain")
        }
    }

    @Test
    fun `rejects empty, blank, oversized and control character content`() {
        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8(ByteArray(0), "empty.md", "text/markdown")
        }
        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8("\r\n \t ".toByteArray(), "blank.txt", "text/plain")
        }
        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8(ByteArray(PromptFileImport.MAX_FILE_BYTES + 1) { 'a'.code.toByte() }, "large.md", "text/markdown")
        }
        assertThrows(PromptFileImport.ImportException::class.java) {
            PromptFileImport.decodeUtf8("hello\u0001world".toByteArray(), "control.txt", "text/plain")
        }
    }

    @Test
    fun `rejects extensionless octet stream`() {
        assertFalse(PromptFileImport.isSupportedFile("prompt", "application/octet-stream"))
        assertFalse(PromptFileImport.isSupportedFile(null, null))
    }
}
