package me.rerere.rikkahub.ui.pages.localmemory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.localmemory.LocalMemoryEntry
import me.rerere.rikkahub.data.localmemory.LocalMemoryLimits
import me.rerere.rikkahub.data.localmemory.LocalMemoryPolicy
import me.rerere.rikkahub.data.localmemory.LocalMemoryRevision
import me.rerere.rikkahub.data.localmemory.LocalMemoryStatus
import me.rerere.rikkahub.data.localmemory.LocalMemoryText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 编辑对话框提交的字段值；[tags] 保留用户输入的原始分隔文本，保存时用 [LocalMemoryText.splitTags] 规范化。 */
internal data class LocalMemoryEditorValues(
    val content: String,
    val summary: String,
    val tags: String,
    val pinned: Boolean,
    val important: Boolean,
    val isPrivate: Boolean,
)

/**
 * 用户手动新建 / 编辑一条本机记忆。纯 UI（不直接读写存储），由 [LocalMemoryPage] 负责落库与错误回显：
 * - [entry] == null 表示新建；否则编辑（按 entry.id 重置字段状态）；
 * - [submitError] 为页面回传的保存失败原因（如置顶已满 5 条、版本冲突）；
 * - 用户手动操作：source=user、actor=user（由页面传入 Store）。
 */
@Composable
internal fun LocalMemoryEditorDialog(
    entry: LocalMemoryEntry?,
    saving: Boolean,
    submitError: String?,
    onDismiss: () -> Unit,
    onSubmit: (LocalMemoryEditorValues) -> Unit,
) {
    var content by remember(entry?.id) { mutableStateOf(entry?.content ?: "") }
    var summary by remember(entry?.id) { mutableStateOf(entry?.summary ?: "") }
    var tags by remember(entry?.id) { mutableStateOf(entry?.tags?.joinToString("、") ?: "") }
    var pinned by remember(entry?.id) { mutableStateOf(entry?.pinned ?: false) }
    var important by remember(entry?.id) { mutableStateOf(entry?.important ?: false) }
    var isPrivate by remember(entry?.id) { mutableStateOf(entry?.isPrivate ?: false) }
    var localError by remember(entry?.id) { mutableStateOf<String?>(null) }

    val errorText = localError ?: submitError

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (entry == null) "新建本机记忆" else "编辑本机记忆") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it; localError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("正文") },
                    placeholder = { Text("要记住的事、偏好或约定…") },
                    minLines = 3,
                    maxLines = 8,
                    enabled = !saving,
                    supportingText = {
                        Text("${LocalMemoryText.codepointLength(content.trim())} / ${LocalMemoryLimits.MAX_CONTENT_CODEPOINTS} 字")
                    },
                )
                OutlinedTextField(
                    value = summary,
                    onValueChange = { summary = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("摘要（可选，留空自动生成）") },
                    singleLine = true,
                    enabled = !saving,
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("标签（用逗号或顿号分隔，可选）") },
                    singleLine = true,
                    enabled = !saving,
                )
                SwitchRow(
                    label = "置顶（每轮固定以原文注入，最多 ${LocalMemoryLimits.PIN_LIMIT} 条）",
                    checked = pinned,
                    enabled = !saving,
                    onCheckedChange = { pinned = it },
                )
                SwitchRow(
                    label = "重要（被语义/关键词命中时更可能带原文）",
                    checked = important,
                    enabled = !saving,
                    onCheckedChange = { important = it },
                )
                SwitchRow(
                    label = "私密（不参与自动回忆、搜索与列表；仅凭 id 可读）",
                    checked = isPrivate,
                    enabled = !saving,
                    onCheckedChange = { isPrivate = it },
                )
                if (entry != null) {
                    Text(
                        "当前 v${entry.version}；保存时会校验版本，若期间被模型改动会提示冲突，请关闭后重新打开再改。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!errorText.isNullOrBlank()) {
                    Text(
                        errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    val trimmed = content.trim()
                    localError = when {
                        trimmed.isEmpty() -> "正文不能为空"
                        LocalMemoryText.codepointLength(trimmed) > LocalMemoryLimits.MAX_CONTENT_CODEPOINTS ->
                            "正文最多 ${LocalMemoryLimits.MAX_CONTENT_CODEPOINTS} 字（按字符计），请精简或拆成多条"
                        else -> null
                    }
                    if (localError == null) {
                        onSubmit(
                            LocalMemoryEditorValues(
                                content = content,
                                summary = summary,
                                tags = tags,
                                pinned = pinned,
                                important = important,
                                isPrivate = isPrivate,
                            ),
                        )
                    }
                },
            ) {
                Text(if (saving) "保存中…" else "保存")
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(modifier = Modifier.height(0.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/**
 * 历史版本对话框。仅“已删除”条目可直接恢复：恢复指定版本（[onRestore] 非空版本）或恢复删除前最新内容（null）。
 * 活跃条目只展示历史，提示删除后可从这里恢复旧版本（与 Store.restore 语义一致）。
 */
@Composable
internal fun LocalMemoryHistoryDialog(
    entry: LocalMemoryEntry,
    revisions: List<LocalMemoryRevision>,
    loading: Boolean,
    restoring: Boolean,
    onDismiss: () -> Unit,
    onRestore: (Int?) -> Unit,
) {
    val deleted = entry.status == LocalMemoryStatus.DELETED
    AlertDialog(
        onDismissRequest = { if (!restoring) onDismiss() },
        title = { Text("历史 · ${entry.summary.take(20)}") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (deleted) {
                        "这条记忆已软删除。可恢复到任一历史版本；恢复会产生一个新版本并重新变为 active。"
                    } else {
                        "共 ${revisions.size} 个历史版本（只读）。仅已删除条目可一键恢复旧版本；需要回退时先删除，再从这里恢复指定版本。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (loading) {
                    Text("正在读取历史…", style = MaterialTheme.typography.bodySmall)
                } else if (revisions.isEmpty()) {
                    Text("还没有历史版本。", style = MaterialTheme.typography.bodySmall)
                } else {
                    revisions.forEach { rev ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "v${rev.version} · ${actionLabel(rev.action)} · ${formatTime(rev.createdAt)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (rev.status == LocalMemoryStatus.DELETED) {
                                        Text(
                                            "已删除",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                                Text(
                                    rev.contentPreviewForDisplay(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val meta = buildString {
                                    append("状态 ${statusLabel(rev.status)}")
                                    if (rev.pinned) append(" · 置顶")
                                    if (rev.important) append(" · 重要")
                                    if (rev.isPrivate) append(" · 私密")
                                    append(" · ${actorLabel(rev.actor)}")
                                    rev.restoredFromVersion?.let { append(" · 来自 v$it") }
                                }
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (deleted) {
                                    TextButton(
                                        enabled = !restoring,
                                        onClick = { onRestore(rev.version) },
                                    ) { Text("恢复到此版本") }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (deleted) {
                TextButton(enabled = !restoring, onClick = { onRestore(null) }) { Text("恢复删除前最新") }
            } else {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            if (deleted) {
                TextButton(enabled = !restoring, onClick = onDismiss) { Text("关闭") }
            }
        },
    )
}

internal fun actionLabel(action: String): String = when (action) {
    LocalMemoryPolicy.REVISION_CREATED -> "新建"
    LocalMemoryPolicy.REVISION_UPDATED -> "修改"
    LocalMemoryPolicy.REVISION_DELETED -> "删除"
    LocalMemoryPolicy.REVISION_RESTORED -> "恢复"
    else -> action
}

internal fun actorLabel(actor: String): String = when (actor) {
    LocalMemoryPolicy.ACTOR_USER -> "用户"
    LocalMemoryPolicy.ACTOR_MODEL -> "助手"
    else -> actor
}

internal fun statusLabel(status: LocalMemoryStatus): String = when (status) {
    LocalMemoryStatus.ACTIVE -> "启用"
    LocalMemoryStatus.PAUSED -> "暂停"
    LocalMemoryStatus.DELETED -> "已删除"
}

private fun LocalMemoryRevision.contentPreviewForDisplay(): String =
    LocalMemoryText.takeCodePoints(content, LocalMemoryLimits.HISTORY_PREVIEW_CODEPOINTS, "…")

/** 管理页统一的时间格式（本地时区，精确到分钟）。 */
internal fun formatTime(ts: Long): String {
    if (ts <= 0L) return "—"
    return runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts)) }
        .getOrDefault("—")
}
