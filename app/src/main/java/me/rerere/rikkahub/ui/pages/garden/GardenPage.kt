package me.rerere.rikkahub.ui.pages.garden

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenKind
import me.rerere.rikkahub.data.garden.GardenStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.pages.corner.CornerContent

private const val GARDEN_TAB_GARDEN = "garden"
private const val GARDEN_TAB_CORNER = "corner"

@Composable
fun GardenPage() {
    val context = LocalContext.current

    var kind by remember { mutableStateOf(GardenKind.DIARY) }
    var allEntries by remember { mutableStateOf(GardenStore.ofKind(context, kind)) }
    var selected by remember { mutableStateOf(LocalDate.now()) }
    var showAll by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<GardenEntry?>(null) }
    var composing by remember { mutableStateOf(false) }
    var lockedNotice by remember { mutableStateOf<GardenEntry?>(null) }
    // 顶部 tab：后花园 / 小角落。rememberSaveable 让转屏后仍停在原来的 tab。
    var tab by rememberSaveable { mutableStateOf(GARDEN_TAB_GARDEN) }
    // 列表滚动位置提升到页面级：切到小角落再切回来时，LazyColumn 重新组合也能回到原位置。
    val listState = rememberLazyListState()
    // tab 级可保存状态容器：保留每日一问等 rememberSaveable 状态，切 tab 再回来不丢。
    val tabStateHolder = rememberSaveableStateHolder()

    fun reload() {
        allEntries = GardenStore.ofKind(context, kind)
    }

    fun openEntry(entry: GardenEntry) {
        if (entry.isLocked()) {
            lockedNotice = entry
        } else {
            editing = entry
        }
    }

    if (composing || editing != null) {
        GardenEditor(
            entry = editing,
            kind = kind,
            onDismiss = {
                composing = false
                editing = null
                reload()
            },
        )
        return
    }

    val marked = remember(allEntries) { allEntries.map { it.toLocalDate() }.toSet() }
    val dayEntries = remember(allEntries, selected) {
        allEntries.filter { it.toLocalDate() == selected }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(GardenBgTop, GardenBgBottom)))
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackButton()
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "后花园",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.weight(1f))
                if (tab == GARDEN_TAB_GARDEN) {
                    Text(
                        text = if (showAll) "只看这天" else "全部",
                        fontSize = 12.sp,
                        color = MoonPurpleDeep,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { showAll = !showAll }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            // 后花园 / 小角落：和下面的分类用同一套 KindPill 样式
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KindPill(
                    label = "后花园",
                    selected = tab == GARDEN_TAB_GARDEN,
                    onClick = { tab = GARDEN_TAB_GARDEN },
                )
                KindPill(
                    label = "小角落",
                    selected = tab == GARDEN_TAB_CORNER,
                    onClick = { tab = GARDEN_TAB_CORNER },
                )
            }

            // 按 tab 保存 rememberSaveable 状态（每日一问展开/收起等），列表滚动位置另由 listState 持有。
            tabStateHolder.SaveableStateProvider(tab) {
                if (tab == GARDEN_TAB_CORNER) {
                    // 小角落自带 LazyColumn；嵌入时给 weight 占满剩余高度，外层不能再套可滚动容器。
                    CornerContent(
                        modifier = Modifier
                            .weight(1f)
                            .imePadding(),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            GlassCard {
                                GardenWeekStrip(
                                    marked = marked,
                                    selected = selected,
                                    onSelect = {
                                        selected = it
                                        showAll = false
                                    },
                                )
                            }
                        }

                        item { DailyQaCard() }

                        item {
                            TogetherDaysCard()
                        }

                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GardenKind.entries.forEach { item ->
                                    KindPill(
                                        label = item.label,
                                        selected = kind == item,
                                        onClick = {
                                            kind = item
                                            reload()
                                        },
                                    )
                                }
                            }
                        }

                        if (showAll) {
                            if (allEntries.isEmpty()) {
                                item { EmptyHint(kind) }
                            } else {
                                GardenStore.groupedByDay(allEntries).forEach { (day, entries) ->
                                    item {
                                        Text(
                                            text = day,
                                            fontSize = 12.sp,
                                            color = GardenMuted,
                                            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                                        )
                                    }
                                    item {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            entries.forEach { entry ->
                                                EntryRow(entry) { openEntry(entry) }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            if (dayEntries.isEmpty()) {
                                item { EmptyHint(kind) }
                            } else {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        dayEntries.forEach { entry ->
                                            EntryRow(entry) { openEntry(entry) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 写一封信的加号只属于后花园，小角落里没有它
        if (tab == GARDEN_TAB_GARDEN) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 28.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(52.dp)
                        .shadow(6.dp, CircleShape, spotColor = MoonPurple.copy(alpha = 0.35f))
                        .clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(MoonPurple, MoonPurpleDeep)))
                        .clickable {
                            editing = null
                            composing = true
                        },
                ) {
                    Text("+", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Light)
                }
            }
        }
    }

    val notice = lockedNotice
    if (notice != null) {
        AlertDialog(
            onDismissRequest = { lockedNotice = null },
            containerColor = Color.White,
            title = { Text("这封${notice.kind.label}还没到时间", color = GardenInk) },
            text = {
                Text(
                    "到 " +
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(notice.unlockAt)) +
                        " 才能拆开。",
                    color = GardenMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = { lockedNotice = null }) { Text("好", color = MoonPurpleDeep) }
            },
        )
    }
}

@Composable
private fun GlassCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .shadow(3.dp, RoundedCornerShape(20.dp), spotColor = MoonPurple.copy(alpha = 0.18f))
            .clip(RoundedCornerShape(20.dp))
            .background(GlassFill)
            .border(1.dp, GlassStroke, RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}

@Composable
private fun KindPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (selected) Modifier.background(MoonPurple)
                else Modifier
                    .background(Color.White.copy(alpha = 0.72f))
                    .border(1.dp, GlassStroke, RoundedCornerShape(14.dp))
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color.White else GardenMuted,
        )
    }
}

@Composable
private fun EntryRow(entry: GardenEntry, onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .width(46.dp)
                .padding(top = 12.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(entry.createdAt)),
                fontSize = 11.sp,
                color = GardenMuted,
            )
        }
        val mine = entry.author == "她"
        Box(
            modifier = Modifier
                .weight(1f)
                .shadow(
                    2.dp,
                    RoundedCornerShape(18.dp),
                    spotColor = if (mine) MoonPurple.copy(alpha = 0.10f) else MoonPurple.copy(alpha = 0.22f)
                )
                .clip(RoundedCornerShape(18.dp))
                .background(if (mine) GlassFill else MoonPurpleSoft)
                .border(
                    1.dp,
                    if (mine) GlassStroke else MoonPurple.copy(alpha = 0.28f),
                    RoundedCornerShape(18.dp)
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val locked = entry.isLocked()
                Text(
                    text = if (locked) "时间锁${entry.kind.label}" else entry.title.ifBlank { entry.body.take(14) },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = GardenInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (locked) {
                    Text(
                        text = "还没到时间，到 " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(entry.unlockAt)) +
                            " 才能拆开",
                        fontSize = 12.sp,
                        color = GardenMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (entry.body.isNotBlank()) {
                    Text(
                        text = entry.body.replace("\n", " "),
                        fontSize = 12.sp,
                        color = GardenMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(
                                if (mine) Color.White.copy(alpha = 0.85f) else MoonPurple
                            ),
                    ) {
                        Text(
                            text = entry.author.take(1),
                            fontSize = 9.sp,
                            color = if (mine) MoonPurpleDeep else Color.White,
                        )
                    }
                    Text(
                        text = entry.author,
                        fontSize = 10.sp,
                        color = if (mine) GardenMuted else MoonPurpleDeep,
                    )
                }
                if (!locked && entry.comments.isNotEmpty()) {
                    val last = entry.comments.last()
                    Text(
                        text = "${entry.comments.size} 条留言 · ${last.author}：${last.text.replace("\n", " ")}",
                        fontSize = 10.sp,
                        color = MoonPurpleDeep.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyHint(kind: GardenKind) {
    GlassCard {
        Text(
            text = "这天还没有${kind.label}",
            fontSize = 13.sp,
            color = GardenInk,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        Text(text = kind.hint, fontSize = 12.sp, color = GardenMuted)
    }
}

private fun GardenEntry.toLocalDate(): LocalDate =
    Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
