package me.rerere.rikkahub.data.library

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * 导入一本书：认编码，拦掉二进制和超大文件。
 *
 * 支持 UTF-8、GBK/GB18030、带 BOM 的 UTF-16。
 */
object BookImport {
    const val MAX_BOOK_BYTES = 32 * 1024 * 1024

    fun read(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size().toLong() + count <= MAX_BOOK_BYTES) { "book_too_large" }
            bytes.write(buffer, 0, count)
        }
        return decode(bytes.toByteArray())
    }

    fun decode(bytes: ByteArray): String {
        require(bytes.size <= MAX_BOOK_BYTES) { "book_too_large" }
        require(bytes.isNotEmpty()) { "book_empty" }

        fun starts(vararg prefix: Int) = bytes.size >= prefix.size &&
            prefix.indices.all { bytes[it].toInt() and 255 == prefix[it] }

        // PDF 是二进制容器，目前没有 OCR/PDF 解析器：明确拦截，别解成乱码存进书库
        if (starts(0x25, 0x50, 0x44, 0x46, 0x2d)) throw IllegalArgumentException("book_ocr_required")

        fun strict(charset: Charset, skip: Int = 0): String = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip)).toString()

        val text = try {
            when {
                starts(0xef, 0xbb, 0xbf) -> strict(Charsets.UTF_8, 3)
                starts(0xff, 0xfe) -> strict(Charsets.UTF_16LE, 2)
                starts(0xfe, 0xff) -> strict(Charsets.UTF_16BE, 2)
                else -> runCatching { strict(Charsets.UTF_8) }
                    .getOrElse { strict(Charset.forName("GB18030")) }
            }
        } catch (_: Exception) {
            throw IllegalArgumentException("book_encoding")
        }

        require(text.isNotBlank()) { "book_empty" }
        require(text.none { it.isISOControl() && it !in "\t\n\r\u000c" }) { "book_binary" }
        return text
    }

    fun errorMessage(failure: Exception): String = when (failure.message) {
        "book_too_large" -> "单本最多 32 MB。"
        "book_empty" -> "这份文件没有可读正文。"
        "book_encoding", "book_binary" -> "认不出文字。支持 UTF-8、GBK，以及带 BOM 的 UTF-16 的 TXT / Markdown。"
        "book_ocr_required" -> "这是 PDF 文件（或扫描件）。App 还没有做 OCR，暂时读不了，也不能生成技能卡（OCR_REQUIRED）；请先导入带文字的 TXT / Markdown，或先把扫描件 OCR 成文字。"
        else -> "没能读取，可能没给文件权限，或者文件被移动了。"
    }
}
