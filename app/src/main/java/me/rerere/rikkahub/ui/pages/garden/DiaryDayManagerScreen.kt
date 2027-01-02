package me.rerere.rikkahub.ui.pages.garden

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenKind
import me.rerere.rikkahub.data.garden.GardenStore
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.ai.AssistantScopeLabel
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 「管理这一天」：单日日记的集中管理页。
 *
 * - 同一天多篇都能在这里浏览（手写、整理稿、时间锁稿）；时间锁未到的只显示占位，不泄露正文。
 * - 可以逐篇编辑、重新整理、标记/取消「不参与回忆」、删掉。
 * - 日记删除后进入「今天移走的」，当天内可恢复；跨天后旧删除项不再展示，并在下次写入时清掉。
 * - 旧入口（周条/月历/全部/阅读编辑/书签）仍在 GardenPage 主页面，本页只是单日管理入口。
 */
@Composable
internal fun DiaryDayManagerScreen(
    assistantId: Uuid,
    date: LocalDate,
    onBack: () -> Unit,
    onEdit: (GardenEntry) -> Unit,
    onOrganize: (GardenEntry?) -> Unit,
) {
    val context = LocalContext.current
    // 本页内的增删改（恢复、开关、重新整理返回）都靠 version 触发重读。
    var version by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<GardenEntry?>(null) }

    val settings = LocalSettings.current
    val entries = remember(version, date) {
        GardenStore.ofKind(context, assistantId, GardenKind.DIARY)
            .filter { it.dayKey() == date.toString() }
            .sortedWith(compareByDescending<GardenEntry> { it.createdAt }.thenByDescending { it.id })
    }
    val trash = remember(version, date) {
        GardenStore.restorableTrash(context.applicationContext, assistantId, date.toString())
    }
    val isToday = date == LocalDate.now()

    fun titleOf(entry: GardenEntry): String =
        if (entry.isLocked()) "时间锁日记" else entry.title.trim().ifBlank { "未命名日记" }

    fun toggleRecall(entry: GardenEntry, checked: Boolean) {
        val ok = GardenStore.setRecallExcluded(context, assistantId, entry.id, checked)
        version += 1
        notice = if (!ok) {
            "没找到这篇日记，可能已经被移走了。"
        } else if (checked) {
            "已把《${titleOf(entry)}》标为「不参与回忆」：之后的自动回忆、整理和月度回望都不会读它。"
        } else {
            "《${titleOf(entry)}》已恢复参与回忆。"
        }
    }

    fun moveToTrash(entry: GardenEntry) {
        GardenStore.remove(context, assistantId, entry.id)
        pendingDelete = null
        version += 1
        notice = "已把《${titleOf(entry)}》移走；今天内可以在下面的「今天移走的」里恢复。"
    }

    fun restore(entry: GardenEntry) {
        val ok = GardenStore.restore(context, assistantId, entry.id)
        version += 1
        notice = if (ok) {
            "已恢复《${titleOf(entry)}》。"
        } else {
            "《${titleOf(entry)}》已经过了可恢复的时间，没法再恢复了。"
        }
    }

    BackHandler { onBack() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(GardenBgTop, GardenBgBottom)))
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            AssistantScopeLabel(assistantId = assistantId, label = "正在查看")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "返回",
                    fontSize = 14.sp,
                    color = GardenMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "管理这一天",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(44.dp))
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spacer(Modifier.height(2.dp))

                GlassCard {
                    Text(
                        text = "${gardenDateLabel(date)} · ${gardenWeekdayCn(date)}",
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (entries.isEmpty()) {
                            "这一天还没有日记"
                        } else {
                            "这一天有 ${entries.size} 篇日记（手写、整理稿和时间锁稿都算）"
                        },
                        fontSize = 12.sp,
                        color = GardenMuted,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "「整理」会读这一天的聊天，先给你看草稿，确认后才新增一篇；不会改动已有手写稿或旧整理稿。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = GardenMuted,
                    )
                    Spacer(Modifier.height(10.dp))
                    OrganizerPillButton(
                        text = when {
                            entries.isNotEmpty() -> "再整理一篇"
                            isToday -> "整理今天"
                            else -> "整理这一天"
                        },
                        onClick = { onOrganize(null) },
                        modifier = Modifier.fillMaxWidth(),
                        primary = true,
                    )
                }

                if (notice != null) {
                    GlassCard {
                        Text(
                            text = notice.orEmpty(),
                            fontSize = 12.sp,
                            lineHeight = 19.sp,
                            color = MoonPurpleDeep,
                        )
                    }
                }

                if (entries.isEmpty()) {
                    GlassCard {
                        Text(
                            text = "这一天还没有日记",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = GardenInk,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "点上面「整理今天 / 整理这一天」，从当天的聊天里整理出第一篇；也可以返回花园点右下角 + 自己写。",
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            color = GardenMuted,
                        )
                    }
                } else {
                    Text(
                        text = "这一天的日记",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                    entries.forEach { entry ->
                        DiaryManagerCard(
                            entry = entry,
                            onEdit = { onEdit(entry) },
                            onReorganize = { onOrganize(entry) },
                            onToggleRecall = { checked -> toggleRecall(entry, checked) },
                            onDelete = { pendingDelete = entry },
                        )
                    }
                }

                if (trash.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "今天移走的（当天内可恢复）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = GardenInk,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                    Text(
                        text = "这里只保留今天删掉的日记；过了今天就不能再恢复，之后会在下次写入时清掉。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = GardenMuted,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                    trash.forEach { entry ->
                        TrashCard(entry = entry, onRestore = { restore(entry) })
                    }
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }

    val pending = pendingDelete
    if (pending != null) {
        MoonlightAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删掉这篇日记？", color = GardenInk) },
            text = {
                Text(
                    "删掉后会先收进「今天移走的」，今天内可以在「管理这一天」里恢复；过了今天就不能再恢复，之后会被清掉。",
                    color = GardenMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { moveToTrash(pending) }) {
                    Text("删掉", color = Color(0xFFC96A6A))
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { pendingDelete = null }) {
                    Text("算了", color = GardenMuted)
                }
            },
        )
    }
}

@Composable
private fun DiaryManagerCard(
    entry: GardenEntry,
    onEdit: () -> Unit,
    onReorganize: () -> Unit,
    onToggleRecall: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val locked = entry.isLocked()
    val gen = entry.generation
    val timeLabel = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(entry.createdAt))

    GlassCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (gen != null) {
                        ManagerTag(
                            text = if (gen.partial) "未完成草稿" else "整理稿",
                            tint = if (gen.partial) Color(0xFFB07A3A) else MoonPurpleDeep,
                        )
                    } else {
                        ManagerTag(text = "手写 / 直写", tint = GardenMuted)
                    }
                    if (entry.recallExcluded) {
                        ManagerTag(text = "不参与回忆", tint = MoonPurpleDeep)
                    }
                    if (locked) {
                        ManagerTag(text = "时间锁", tint = Color(0xFFB07A3A))
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = if (locked) "时间锁日记" else entry.title.ifBlank { entry.body.take(14).ifBlank { "未命名日记" } },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "$timeLabel · ${entry.author}",
                    fontSize = 10.sp,
                    color = GardenMuted,
                )
                Spacer(Modifier.height(5.dp))
                if (locked) {
                    Text(
                        text = "还没到时间，到 " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(entry.unlockAt)) +
                            " 才能拆开。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = GardenMuted,
                    )
                } else if (entry.body.isNotBlank()) {
                    Text(
                        text = entry.body.replace("\n", " "),
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = GardenMuted,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.comments.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "${entry.comments.size} 条留言",
                            fontSize = 10.sp,
                            color = MoonPurpleDeep.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MoonPurpleSoft.copy(alpha = 0.55f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "不参与回忆",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = GardenInk,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (entry.recallExcluded) {
                        "已标记：之后的自动回忆、整理和月度回望都不会读它；手动阅读不受影响。"
                    } else {
                        "参与回忆：自动回忆、整理参考和月度回望可能读到它。"
                    },
                    fontSize = 10.sp,
                    lineHeight = 16.sp,
                    color = GardenMuted,
                )
            }
            Spacer(Modifier.width(8.dp))
            MoonlightSwitch(
                checked = entry.recallExcluded,
                onCheckedChange = onToggleRecall,
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (!locked) {
                ManagerAction(text = "编辑", onClick = onEdit)
                ManagerAction(text = "重新整理", onClick = onReorganize)
            } else {
                Text(
                    text = "到时间后可以阅读、编辑、重新整理或删除",
                    fontSize = 11.sp,
                    color = GardenMuted,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            // 时间锁未到的稿子连删除入口也不给：先由时间锁保护，到点后再由她决定去留。
            if (!locked) {
                ManagerAction(text = "删掉", onClick = onDelete, tint = Color(0xFFC96A6A))
            }
        }
    }
}

@Composable
private fun TrashCard(entry: GardenEntry, onRestore: () -> Unit) {
    // 回收站里的稿子也同样尊重时间锁：未到点只显示占位，不泄露标题/正文。
    val locked = entry.isLocked()
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (locked) "时间锁日记" else entry.title.ifBlank { entry.body.take(14).ifBlank { "未命名日记" } },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = GardenInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "原属 ${entry.dayKey()} · 删除于 " +
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(entry.deletedAt)),
                    fontSize = 11.sp,
                    color = GardenMuted,
                )
            }
            Spacer(Modifier.width(8.dp))
            OrganizerPillButton(
                text = "恢复",
                onClick = onRestore,
                primary = false,
            )
        }
    }
}

@Composable
private fun ManagerTag(text: String, tint: Color) {
    Text(
        text = text,
        fontSize = 10.sp,
        color = tint,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.11f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun ManagerAction(
    text: String,
    onClick: () -> Unit,
    tint: Color = MoonPurpleDeep,
) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = tint,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
    )
}
