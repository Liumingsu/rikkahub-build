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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

@Composable
internal fun GardenEditor(
    entry: GardenEntry?,
    kind: GardenKind,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(entry?.title.orEmpty()) }
    var body by remember { mutableStateOf(entry?.body.orEmpty()) }
    var author by remember { mutableStateOf(entry?.author ?: "她") }
    var unlockDays by remember { mutableStateOf(initialUnlockDays(entry)) }
    var askDelete by remember { mutableStateOf(false) }
    var comments by remember(entry?.id) { mutableStateOf(entry?.comments.orEmpty()) }
    var commentText by remember(entry?.id) { mutableStateOf("") }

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
                kind = kind,
                title = title,
                body = body,
                author = author,
                unlockAt = unlockAt,
            )
        } else {
            GardenStore.update(
                context,
                entry.copy(
                    title = title.trim().ifBlank { body.trim().take(20) },
                    body = body,
                    author = author,
                    unlockAt = unlockAt,
                ),
            )
        }
        onDismiss()
    }

    fun submitComment() {
        val current = entry ?: return
        if (commentText.isBlank()) return
        if (GardenStore.addComment(context, current.id, "她", commentText) != null) {
            comments = GardenStore.find(context, current.id)?.comments.orEmpty()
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
                OutlinedTextField(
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
                OutlinedTextField(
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
                    TextButton(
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
        AlertDialog(
            onDismissRequest = { askDelete = false },
            containerColor = Color.White,
            title = { Text("删掉这条${kind.label}？", color = GardenInk) },
            text = { Text("删了就找不回来了。", color = GardenMuted, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    GardenStore.remove(context, entry.id)
                    askDelete = false
                    onDismiss()
                }) { Text("删掉", color = Color(0xFFC96A6A)) }
            },
            dismissButton = {
                TextButton(onClick = { askDelete = false }) { Text("算了", color = GardenMuted) }
            },
        )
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
