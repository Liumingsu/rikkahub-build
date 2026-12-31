package me.rerere.rikkahub.utils

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads a user-picked Markdown or plain-text file for the system prompt editor.
 *
 * The picker is deliberately permissive about the reported MIME type because many Android
 * document providers report `.md` files as `application/octet-stream`. The file itself is then
 * validated as a reasonably sized, non-binary, strict UTF-8 text file.
 */
object PromptFileImport {
    const val MAX_FILE_BYTES = 512 * 1024

    private val supportedExtensions = setOf("md", "markdown", "txt", "text")

    data class ImportedPrompt(
        val fileName: String,
        val text: String,
    )

    class ImportException(message: String) : Exception(message)

    fun isSupportedFile(fileName: String?, mimeType: String?): Boolean {
        val extension = fileName
            ?.substringAfterLast('.', "")
            ?.lowercase()
            .orEmpty()
        return extension in supportedExtensions ||
            mimeType?.lowercase()?.startsWith("text/") == true
    }

    fun decodeUtf8(bytes: ByteArray, fileName: String?, mimeType: String?): String {
        if (!isSupportedFile(fileName, mimeType)) {
            throw ImportException("请选择 .md 或 .txt 文本文件")
        }
        if (bytes.size > MAX_FILE_BYTES) {
            throw ImportException("文件太大，最多支持 ${MAX_FILE_BYTES / 1024} KB")
        }
        if (bytes.isEmpty()) {
            throw ImportException("文件是空的")
        }
        if (bytes.any { it == 0.toByte() }) {
            throw ImportException("这个文件不是纯文本文件")
        }

        val offset = if (
            bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) 3 else 0

        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (e: CharacterCodingException) {
            throw ImportException("只支持 UTF-8 编码的文本文件")
        }

        val text = decoded
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        if (text.isBlank()) {
            throw ImportException("文件是空的")
        }
        if (text.any { it.isISOControl() && it != '\n' && it != '\t' }) {
            throw ImportException("这个文件不是纯文本文件")
        }
        return text
    }

    suspend fun read(context: Context, uri: Uri): ImportedPrompt = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val fileName = queryDisplayName(resolver, uri)
        val mimeType = resolver.getType(uri)
        if (!isSupportedFile(fileName, mimeType)) {
            throw ImportException("请选择 .md 或 .txt 文本文件")
        }
        val bytes = readBytesLimited(resolver, uri)
        val text = decodeUtf8(bytes, fileName, mimeType)
        ImportedPrompt(
            fileName = fileName?.takeIf { it.isNotBlank() } ?: "系统提示词.md",
            text = text,
        )
    }

    private fun readBytesLimited(resolver: ContentResolver, uri: Uri): ByteArray {
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: Exception) {
            throw ImportException("无法打开这个文件")
        } ?: throw ImportException("无法打开这个文件")

        val output = ByteArrayOutputStream()
        try {
            input.use { stream ->
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_FILE_BYTES) {
                        throw ImportException("文件太大，最多支持 ${MAX_FILE_BYTES / 1024} KB")
                    }
                    output.write(buffer, 0, count)
                }
            }
        } catch (e: ImportException) {
            throw e
        } catch (e: IOException) {
            throw ImportException("读取文件失败：${e.message ?: "未知错误"}")
        } catch (e: Exception) {
            throw ImportException("读取文件失败")
        }
        return output.toByteArray()
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }
}
