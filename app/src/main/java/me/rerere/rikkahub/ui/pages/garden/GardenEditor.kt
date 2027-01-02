package me.rerere.rikkahub.ui.pages.garden

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.garden.GardenComment
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenKind
import me.rerere.rikkahub.data.garden.GardenStore
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@Composable
internal fun GardenEditor(
    assistantId: Uuid,
    entry: GardenEntry?,
    kind: GardenKind,
    onDismiss: () -> Unit,
    onReorganize: (GardenEntry) -> Unit = {},
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(entry?.title.orEmpty()) }
    var body by remember { mutableStateOf(entry?.body.orEmpty()) }
    var author by remember { mutableStateOf(entry?.author ?: "她") }
    var unlockDays by remember { mutableStateOf(initialUnlockDays(entry)) }
    var askDelete by remember { mutableStateOf(false) }
    var comments by remember(entry?.id) { mutableStateOf(entry?.comments.orEmpty()) }
    var commentText by remember(entry?.id) { mutableStateOf("") }
    // 「不参与回忆」开关为即时生效；取消返回也不会把它拨回去。
    var recallExcluded by remember(entry?.id) { mutableStateOf(entry?.recallExcluded ?: false) }

    fun save() {
        if (body.isBlank()) return
        val days = unlockDays.toIntOrNull()?.coerceIn(0, 3650) ?: 0
        val lockKind = kind == GardenKind.LETTER || kind == GardenKind.DIARY
        val unlockAt = if (lockKind && days > 0) {
            System.currentTimeMillis() + days.toLong() * 24L * 60L * 60L * 1000L
        } else {
            0L
        }
        if (entry == null) {
            GardenStore.add(
                context = context,
                assistantId = assistantId,
                kind = kind,
                title = title,
                body = body,
                author = author,
                unlockAt = unlockAt,
            )
        } else {
            GardenStore.update(
            context,
            assistantId,
                entry.copy(
                    title = title.trim().ifBlank { body.trim().take(20) },
                    body = body,
                    author = author,
                    unlockAt = unlockAt,
                    recallExcluded = recallExcluded,
                ),
            )
        }
        onDismiss()
    }

    fun submitComment() {
        val current = entry ?: return
        if (commentText.isBlank()) return
        if (GardenStore.addComment(context, assistantId, current.id, "她", commentText) != null) {
            comments = GardenStore.find(context, assistantId, current.id)?.comments.orEmpty()
            commentText = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(GardenBgTop, GardenBgBottom)))
            .statusBarsPadding()
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            // 顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "取消",
                    fontSize = 14.sp,
                    color = GardenMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (entry == null) "写${kind.label}" else "改${kind.label}",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.weight(1f))
                val canSave = body.isNotBlank()
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (canSave) MoonPurple else Color.White.copy(alpha = 0.6f)
                        )
                        .clickable(enabled = canSave) { save() }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "保存",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (canSave) Color.White else GardenMuted.copy(alpha = 0.7f),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 标题
            GlassField {
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = TextStyle(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = GardenInk,
                    ),
                    cursorBrush = SolidColor(MoonPurpleDeep),
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text(
                                text = "标题",
                                fontSize = 17.sp,
                                color = GardenMuted.copy(alpha = 0.6f),
                            )
                        }
                        inner()
                    },
                )
            }

            if (kind == GardenKind.LETTER || kind == GardenKind.DIARY) {
                Spacer(Modifier.height(10.dp))
                MoonlightOutlinedTextField(
                    value = unlockDays,
                    onValueChange = { input -> unlockDays = input.filter { it.isDigit() }.take(4) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("几天后才能拆（0 = 现在就能看）") },
                )
            }

            Spacer(Modifier.height(10.dp))

            // 正文
            GlassField(verticalPadding = 14.dp) {
                Box(modifier = Modifier.heightIn(min = 300.dp)) {
                    BasicTextField(
                        value = body,
                        onValueChange = { body = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 300.dp),
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            lineHeight = 24.sp,
                            color = GardenInk,
                        ),
                        cursorBrush = SolidColor(MoonPurpleDeep),
                        decorationBox = { inner ->
                            if (body.isEmpty()) {
                                Text(
                                    text = kind.hint,
                                    fontSize = 15.sp,
                                    color = GardenMuted.copy(alpha = 0.55f),
                                )
                            }
                            inner()
                        },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // 谁写的 + 字数
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Spacer(Modifier.weight(1f))
                Text(text = "${body.length} 字", fontSize = 11.sp, color = GardenMuted.copy(alpha = 0.8f))
            }

            if (entry != null && kind == GardenKind.DIARY) {
                Spacer(Modifier.height(16.dp))
                DiarySettingsPanel(
                    entry = entry,
                    recallExcluded = recallExcluded,
                    onRecallExcludedChange = { checked ->
                        recallExcluded = checked
                        GardenStore.setRecallExcluded(context, assistantId, entry.id, checked)
                    },
                    onReorganize = { onReorganize(entry) },
                )
            }

            if (entry != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "留言",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.height(6.dp))
                if (comments.isEmpty()) {
                    Text(
                        text = "还没有留言",
                        fontSize = 12.sp,
                        color = GardenMuted,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        comments.forEach { comment ->
                            GardenCommentRow(comment)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                MoonlightOutlinedTextField(
                    value = commentText,
                    onValueChange = { commentText = it.take(2000) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("给这条${kind.label}留句话") },
                    maxLines = 4,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MoonlightTextButtonCompat(
                        onClick = { submitComment() },
                        enabled = commentText.isNotBlank(),
                    ) {
                        Text(
                            text = "留言",
                            color = if (commentText.isNotBlank()) MoonPurpleDeep else GardenMuted,
                        )
                    }
                }
            }

            if (entry != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "删掉这条",
                    fontSize = 13.sp,
                    color = Color(0xFFC96A6A),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { askDelete = true }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                )
            }

            Spacer(Modifier.height(28.dp))
        }
    }

    if (askDelete && entry != null) {
        MoonlightAlertDialog(
            onDismissRequest = { askDelete = false },
            title = {
                Text(
                    if (kind == GardenKind.DIARY) "删掉这篇日记？" else "删掉这条${kind.label}？",
                    color = GardenInk,
                )
            },
            text = {
                Text(
                    if (kind == GardenKind.DIARY) {
                        "删掉后会先收进「管理这一天」里的「今天移走的」，今天内可以恢复；过了今天才会彻底清掉。"
                    } else {
                        "删了就找不回来了。"
                    },
                    color = GardenMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    // 日记走「当天可恢复」的软删；其它类型仍由 GardenStore 硬删。
                    GardenStore.remove(context, assistantId, entry.id)
                    askDelete = false
                    onDismiss()
                }) { Text("删掉", color = Color(0xFFC96A6A)) }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { askDelete = false }) { Text("算了", color = GardenMuted) }
            },
        )
    }
}

/**
 * 日记的「来路」与「不参与回忆」：整理稿显示归属日、批次、模型、来源会话与消息数量；
 * 直接写下的日记（手写或 garden_write）没有批次信息，也照样可以重新整理。
 */
@Composable
private fun DiarySettingsPanel(
    entry: GardenEntry,
    recallExcluded: Boolean,
    onRecallExcludedChange: (Boolean) -> Unit,
    onReorganize: () -> Unit,
) {
    val gen = entry.generation
    GlassField {
        Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "不参与回忆",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "打开后，这篇日记不会进入自动回忆、整理这一天的参考和月度回望；手动阅读不受影响。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = GardenMuted,
                )
            }
            Spacer(Modifier.width(10.dp))
            MoonlightSwitch(
                checked = recallExcluded,
                onCheckedChange = onRecallExcludedChange,
            )
        }

        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(GlassStroke)
        )
        Spacer(Modifier.height(10.dp))

        Text(
            text = "这篇日记的来路",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(4.dp))

        if (gen == null) {
            Text(
                text = "这篇是直接写下的日记，没有整理批次信息。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        } else {
            if (gen.partial) {
                Text(
                    text = "上次整理在成文前中断，这篇保存的是分段小结草稿；来源与批次仍如实记录。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = Color(0xFFB07A3A),
                )
                Spacer(Modifier.height(3.dp))
            }
            val modelLabel = gen.modelName.ifBlank { gen.modelId }.ifBlank { "未记录模型" }
            val timeLabel = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(gen.generatedAt))
            val finalCalls = if (gen.partial) 0 else 1
            Text(
                text = "归属日期 ${entry.dayKey()} · 整理于 $timeLabel · 模型 $modelLabel",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
            Text(
                text = "读取 ${gen.messageCount} 条消息 / ${gen.conversationCount} 个会话 · 参考 ${gen.referencedDiaryIds.size} 篇日记 · 模型调用 ${gen.callCount} 次（分段摘要 ${gen.chunkCount} 次 + 成文 $finalCalls 次）",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
            if (gen.sourceConversations.isNotEmpty()) {
                Text(
                    text = "来源会话：" + gen.sourceConversations.joinToString("；") { item ->
                        "《${item.title.ifBlank { "未命名会话" }}》${item.messageCount} 条"
                    },
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = GardenMuted,
                )
            }
            if (gen.focusDiaryId.isNotBlank()) {
                Text(
                    text = "这次是在旧稿的基础上重新整理；旧稿仍保留在花园里。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = GardenMuted,
                )
            }
            Text(
                text = "批次 ${gen.batchId.ifBlank { "（未记录）" }}",
                fontSize = 10.sp,
                lineHeight = 16.sp,
                color = GardenMuted.copy(alpha = 0.85f),
            )
            Text(
                text = "来源消息 id 共 ${gen.sourceMessageIds.size} 个，已随这篇日记记录在本机。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onReorganize)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "重新整理这一天",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MoonPurpleDeep,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "按当天聊天重新整理一篇新稿，这篇日记保留不动。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = GardenMuted,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(text = "›", fontSize = 20.sp, color = MoonPurpleDeep)
        }
        }
    }
}

@Composable
private fun GardenCommentRow(comment: GardenComment) {
    val mine = comment.author == "她"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (mine) GlassFill else MoonPurpleSoft)
            .border(
                1.dp,
                if (mine) GlassStroke else MoonPurple.copy(alpha = 0.24f),
                RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = comment.author,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (mine) MoonPurpleDeep else MoonPurple,
            )
            Text(
                text = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(comment.createdAt)),
                fontSize = 10.sp,
                color = GardenMuted,
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = comment.text,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = GardenInk,
        )
    }
}

/** 玻璃输入框：半透明白底 + 细白边 + 淡紫投影。 */
@Composable
private fun GlassField(
    verticalPadding: androidx.compose.ui.unit.Dp = 12.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(2.dp, RoundedCornerShape(18.dp), spotColor = MoonPurple.copy(alpha = 0.12f))
            .clip(RoundedCornerShape(18.dp))
            .background(GlassFill)
            .border(1.dp, GlassStroke, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp)
            .padding(vertical = verticalPadding),
    ) {
        content()
    }
}

/** 编辑已有时间锁条目时，把剩余时间折算成「几天后可以拆」。 */
private fun initialUnlockDays(entry: GardenEntry?): String {
    val unlockAt = entry?.unlockAt ?: 0L
    if (unlockAt <= 0L) return "0"
    val remain = unlockAt - System.currentTimeMillis()
    if (remain <= 0L) return "0"
    val days = ((remain + 86_400_000L - 1) / 86_400_000L).toInt()
    return days.toString()
}
