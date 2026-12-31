package me.rerere.rikkahub.data.ai.transformers

import androidx.core.net.toUri
import androidx.core.net.toFile
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.io.File

/**
 * Continuity 式附件占位：请求里只放 `[附件：原文件名 | 可读路径]`，
 * 不再把 PDF/DOCX/PPTX/EPUB 或文本附件全文直接塞进上下文。
 * 模型需要内容时用 read_file 按占位里的路径读取，读取时再解析文档。
 */
object DocumentAsPromptTransformer : InputMessageTransformer {
    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> = messages.map { message ->
        if (message.parts.none { it is UIMessagePart.Document }) return@map message
        message.copy(
            parts = message.parts.flatMap { part ->
                if (part is UIMessagePart.Document) {
                    listOf(UIMessagePart.Text(attachmentPlaceholder(part.fileName, resolveAttachmentPath(part))))
                } else {
                    listOf(part)
                }
            }
        )
    }

    internal fun attachmentPlaceholder(fileName: String, path: String?): String {
        val safeName = fileName
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace(']', '）')
            .trim()
            .ifBlank { "未命名附件" }
        val safePath = path
            ?.replace('\r', ' ')
            ?.replace('\n', ' ')
            ?.replace(']', '）')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "无法读取"
        return "[附件：$safeName | $safePath]"
    }

    // 上传文件保存在 filesDir/upload 下。占位里写应用私有相对路径 upload/<uuid>，
    // read_file 能通过 filesDir 解析它；不要带前导 /，否则会被当成不存在的绝对路径。
    private fun resolveAttachmentPath(document: UIMessagePart.Document): String? {
        val file = runCatching { document.url.toUri().toFile() }.getOrNull() ?: return null
        if (file.parentFile?.name == "upload") {
            return "upload/${file.name}"
        }
        return file.absolutePath
    }
}
