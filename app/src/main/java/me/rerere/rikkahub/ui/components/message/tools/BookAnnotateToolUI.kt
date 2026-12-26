package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.library.chapterParagraphs
import me.rerere.rikkahub.data.library.companionName

/**
 * AI 批注提议（book_annotate）的展示。
 *
 * 人类唯一会看到的确认点：聊天里这条工具步骤（默认展开）。
 * 待确认时 Summary 直接铺开「书名 / 章段 / 原文段落 / 引文 / 批注 / 伙伴署名」，
 * 右边是宿主原生的 ✓（同意）与 ✕（拒绝并可写理由）按钮——
 * 同意之前服务端不会写库；这里只读 BookStore 取原文，不做任何写入。
 */
object BookAnnotateToolUI : ToolUIRenderer {
    override val toolName: String = "book_annotate"

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Book04

    @Composable
    override fun title(context: ToolUIContext): String {
        val pending = context.tool.isPending
        val success = context.content?.getStringContent("success")
        return when {
            pending -> "想写一条批注 · 待你确认"
            success == "true" -> "已写下批注"
            success == "false" -> "批注没有落库"
            else -> "写批注"
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        BookAnnotateView(context = context, compact = true)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        BookAnnotateView(context = context, compact = false)
    }
}

/**
 * 从 BookStore 只读查原文；书不存在/章被删/版本过期导致段号对不上时返回 null，
 * 界面退回显示 AI 提交的 quote，并明确提示以书里原文为准。
 */
private fun lookupParagraph(
    context: android.content.Context,
    bookId: String,
    chapter: Int?,
    paragraph: Int?,
): String? {
    if (bookId.isBlank() || chapter == null || paragraph == null) return null
    return runCatching {
        val chapters = BookStore.chapters(context, bookId)
        val text = chapters.getOrNull(chapter)?.text ?: return null
        chapterParagraphs(text).getOrNull(paragraph - 1)?.text
    }.getOrNull()
}

@Composable
private fun BookAnnotateView(context: ToolUIContext, compact: Boolean) {
    val appContext = LocalContext.current.applicationContext

    val args = context.arguments
    val bookId = args.getStringContent("book_id").orEmpty()
    val chapter = args.getStringContent("chapter")?.toIntOrNull()
    val paragraph = args.getStringContent("paragraph")?.toIntOrNull()
    val expectedRevision = args.getStringContent("expected_revision")?.toIntOrNull()
    val quote = args.getStringContent("quote").orEmpty()
    val note = args.getStringContent("note").orEmpty()

    val pending = context.tool.isPending
    val success = context.content?.getStringContent("success")?.toBooleanStrictOrNull()
    val error = context.content?.getStringContent("error").orEmpty()
    val message = context.content?.getStringContent("message").orEmpty()
    val alreadyCommitted = context.content?.getStringContent("already_committed") == "true"
    val signature = context.content?.getStringContent("author")?.takeIf { it.isNotBlank() }
        ?: companionName()

    val bookTitle = remember(context.tool.toolCallId, bookId) {
        runCatching {
            BookStore.all(appContext).firstOrNull { it.id == bookId }?.title
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: bookId
    }
    val paragraphText = remember(context.tool.toolCallId, bookId, chapter, paragraph) {
        lookupParagraph(appContext, bookId, chapter, paragraph)
    }.orEmpty()

    val container = MaterialTheme.colorScheme
    val (accentContainer, accentContent, statusIcon, headline) = when {
        pending -> Quad(
            container.tertiaryContainer,
            container.onTertiaryContainer,
            HugeIcons.Book04,
            "待你确认：同意后才会写进《$bookTitle》",
        )

        success == true -> Quad(
            container.primaryContainer,
            container.onPrimaryContainer,
            HugeIcons.Tick01,
            if (alreadyCommitted) "之前已确认过，这次没有重复写入" else "已写入《$bookTitle》",
        )

        success == false -> Quad(
            container.errorContainer,
            container.onErrorContainer,
            HugeIcons.Cancel01,
            "没有写入：这条批注没有落库",
        )

        else -> Quad(
            container.surfaceContainerHigh,
            container.onSurfaceVariant,
            HugeIcons.Book04,
            "正在提交批注提议…",
        )
    }

    val location = buildString {
        append("第 ")
        append(if (chapter != null) "${chapter + 1}" else "?")
        append(" 章 · 第 ")
        append(paragraph ?: "?")
        append(" 段")
    }

    val body: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = accentContent,
                    modifier = Modifier.size(16.dp),
                )
                Column(
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .weight(1f),
                ) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = accentContent,
                        maxLines = if (compact) 2 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = location + if (expectedRevision != null) " · 版本 r$expectedRevision" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = accentContent.copy(alpha = 0.8f),
                    )
                }
            }

            if (compact) {
                QuoteAndNote(
                    paragraphText = paragraphText,
                    quote = quote,
                    note = note,
                    signature = signature,
                    maxParagraphLines = 4,
                    maxNoteLines = 4,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "书：${bookTitle.ifBlank { "（未知）" }}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = accentContent,
                    )
                    if (expectedRevision != null) {
                        Text(
                            text = "AI 读到的版本：library_revision = $expectedRevision（书被人类改过就要重读后重新提议）",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentContent.copy(alpha = 0.8f),
                        )
                    }
                    SectionBlock(
                        label = if (paragraphText.isNotBlank()) "原文（书里这一段）" else "原文段落未找到（可能书已被改过）",
                        background = container.surface,
                        content = accentContent,
                    ) {
                        Text(
                            text = paragraphText.ifBlank { "（按 AI 提交的引文核对；点 ✕ 拒绝即可让它重读后再提）" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (paragraphText.isNotBlank()) accentContent else accentContent.copy(alpha = 0.75f),
                        )
                    }
                    if (quote.isNotBlank()) {
                        SectionBlock(label = "AI 要划出的句子", background = container.surface, content = accentContent) {
                            Text(
                                text = "「$quote」",
                                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                                color = accentContent,
                            )
                        }
                    }
                    if (note.isNotBlank()) {
                        SectionBlock(label = "批注内容", background = container.surface, content = accentContent) {
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodyLarge,
                                color = accentContent,
                            )
                            Text(
                                text = "—— $signature",
                                style = MaterialTheme.typography.labelMedium,
                                color = accentContent.copy(alpha = 0.85f),
                                textAlign = TextAlign.End,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }

            when {
                pending -> Text(
                    text = "同意前不会改动书。原文如有出入、或你不想让它写在这里，点 ✕ 拒绝；拒绝后可写理由。" +
                        "同意后以「$signature」署名写入批注，不会改正文。",
                    style = MaterialTheme.typography.labelSmall,
                    color = accentContent.copy(alpha = 0.85f),
                )

                success == false -> Text(
                    text = error.ifBlank { "没有写入。" },
                    style = MaterialTheme.typography.bodySmall,
                    color = accentContent,
                )

                success == true && !alreadyCommitted && message.isNotBlank() -> Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = accentContent.copy(alpha = 0.85f),
                )
            }

            if (!compact && pending) {
                Text(
                    text = "确认方式：关掉这个详情，在聊天里这条工具步骤右侧点 ✓（同意）或 ✕（拒绝）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = accentContent.copy(alpha = 0.75f),
                )
            }
        }
    }

    if (compact) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = accentContainer,
            contentColor = accentContent,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                content = { body() },
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxHeight(0.8f)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (pending) "批注确认" else "批注详情",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = accentContainer,
                contentColor = accentContent,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    content = { body() },
                )
            }
        }
    }
}

@Composable
private fun QuoteAndNote(
    paragraphText: String,
    quote: String,
    note: String,
    signature: String,
    maxParagraphLines: Int,
    maxNoteLines: Int,
) {
    val colors = MaterialTheme.colorScheme
    if (paragraphText.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "原文",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                text = paragraphText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurface,
                maxLines = maxParagraphLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else if (quote.isNotBlank()) {
        Text(
            text = "原文段落没取到，按 AI 提交的引文核对：",
            style = MaterialTheme.typography.labelSmall,
            color = colors.error,
        )
    }
    if (quote.isNotBlank()) {
        Text(
            text = "「$quote」",
            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
            color = colors.onSurface,
        )
    }
    if (note.isNotBlank()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = maxNoteLines,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "—— $signature",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun SectionBlock(
    label: String,
    background: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
    body: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = background,
        contentColor = content,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.7f),
            )
            body()
        }
    }
}

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)
