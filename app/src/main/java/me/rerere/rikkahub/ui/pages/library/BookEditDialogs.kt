package me.rerere.rikkahub.ui.pages.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.library.Book
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 藏书阁「人类编辑」的一整套弹窗。
 *
 * 约定：弹窗只管收集输入和显示 busy/error；真正写盘（BookStore.* 带 expectedRevision）
 * 由阅读页/书架页负责，成功后版本号 +1，失败或版本过期把 error 回填到这里。
 * AI 不能调用这些入口——它只能经 book_annotate 提交提议。
 */
@Composable
internal fun BookEditMenuDialog(
    book: Book,
    chapterIndex: Int,
    chapterCount: Int,
    chapterTitle: String,
    onDismiss: () -> Unit,
    onEditChapter: () -> Unit,
    onRenameBook: () -> Unit,
    onAppendChapter: () -> Unit,
    onDeleteChapter: () -> Unit,
) {
    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑这本书") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "《${book.title}》 · 书库版本 r${book.libraryRevision} · 共 $chapterCount 章",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "改动会直接写回本机书库，并把版本号加 1；还拿着旧版本号的 AI 批注提议会被拒绝，需要重新读。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                EditMenuRow(
                    title = "改书名",
                    subtitle = "现在叫《${book.title}》",
                    onClick = onRenameBook,
                )
                if (chapterCount > 0 && chapterIndex in 0 until chapterCount) {
                    EditMenuRow(
                        title = "改这一章",
                        subtitle = "第 ${chapterIndex + 1} 章 · $chapterTitle",
                        onClick = onEditChapter,
                    )
                }
                EditMenuRow(
                    title = "往后追加一章",
                    subtitle = "接在最后一章后面，原来的章节、书签、进度都不动",
                    onClick = onAppendChapter,
                )
                if (chapterCount > 1 && chapterIndex in 0 until chapterCount) {
                    EditMenuRow(
                        title = "删掉这一章",
                        subtitle = "第 ${chapterIndex + 1} 章 · $chapterTitle（需要再确认一次）",
                        danger = true,
                        onClick = onDeleteChapter,
                    )
                }
                if (chapterCount > 1 && chapterIndex < chapterCount - 1) {
                    Text(
                        "想删别的章，先用底部「下一章」翻到那一章，再点「编辑」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "书只存在这台手机里，不会上传云端。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(onClick = onDismiss) { Text("关上") }
        },
    )
}

@Composable
private fun EditMenuRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (danger) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (danger) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 通用的「名称 + 正文」编辑框：改书名（不显示正文）、改章节（章节名 + 正文）、
 * 新建书（书名 + 首章名 + 正文）、追加章节（章节名 + 正文）。
 *
 * 草稿只活在这个弹窗里；父级保存成功后关掉弹窗。版本过期时父级把 error 传回来，
 * 草稿不丢，用户看完提示再决定。
 */
@Composable
internal fun BookTextEditDialog(
    title: String,
    nameLabel: String,
    initialName: String,
    textLabel: String? = null,
    initialText: String = "",
    namePlaceholder: String = "",
    textPlaceholder: String = "",
    confirmLabel: String = "保存",
    busy: Boolean = false,
    error: String = "",
    hint: String = "",
    onDismiss: () -> Unit,
    onConfirm: (name: String, text: String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var text by remember { mutableStateOf(initialText) }
    val needsText = textLabel != null
    val canSave = !busy && name.isNotBlank() && (!needsText || text.isNotBlank())

    MoonlightAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hint.isNotBlank()) {
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                MoonlightOutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(80) },
                    label = { Text(nameLabel) },
                    placeholder = { if (namePlaceholder.isNotBlank()) Text(namePlaceholder) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (needsText) {
                    MoonlightOutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text(textLabel.orEmpty()) },
                        placeholder = { if (textPlaceholder.isNotBlank()) Text(textPlaceholder) },
                        enabled = !busy,
                        minLines = 6,
                        maxLines = 14,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 170.dp, max = 300.dp),
                    )
                }
                if (error.isNotBlank()) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(
                onClick = { onConfirm(name.trim(), text) },
                enabled = canSave,
            ) { Text(if (busy) "正在保存…" else confirmLabel) }
        },
        dismissButton = {
            MoonlightTextButtonCompat(onClick = onDismiss, enabled = !busy) { Text("算了") }
        },
    )
}

/** 删除章节前的最终确认：说清正文不可撤销、批注/书签会怎样。 */
@Composable
internal fun BookDeleteChapterDialog(
    bookTitle: String,
    chapterIndex: Int,
    chapterTitle: String,
    chapterCount: Int,
    busy: Boolean = false,
    error: String = "",
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    MoonlightAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("删掉第 ${chapterIndex + 1} 章？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "《$bookTitle》的「$chapterTitle」整章正文会从手机书库删掉，删了就找不回来。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "这一章自己的批注和笔记会一起删掉；后面章节的批注、书签、阅读进度会跟着往前挪一章。" +
                        "如果是最后一章（现在共 $chapterCount 章），删完章数就少一章。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (error.isNotBlank()) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(onClick = onConfirm, enabled = !busy) {
                Text(if (busy) "正在删…" else "确认删掉")
            }
        },
        dismissButton = {
            MoonlightTextButtonCompat(onClick = onDismiss, enabled = !busy) { Text("先不删") }
        },
    )
}
