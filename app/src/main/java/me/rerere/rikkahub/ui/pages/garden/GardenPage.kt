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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.runtime.LaunchedEffect
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.components.ai.AssistantScopedContent
import kotlin.uuid.Uuid
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass
import me.rerere.rikkahub.ui.components.moonlight.moonlightHazeBackground
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private const val GARDEN_TAB_GARDEN = "garden"
private const val GARDEN_TAB_CORNER = "corner"

@Composable
fun GardenPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val hazeState = rememberHazeState()

    var kind by remember { mutableStateOf(GardenKind.DIARY) }
    var allEntries by remember(assistantId) { mutableStateOf(GardenStore.ofKind(context, assistantId, kind)) }
    var selected by remember { mutableStateOf(LocalDate.now()) }
    var showAll by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<GardenEntry?>(null) }
    var composing by remember { mutableStateOf(false) }
    var lockedNotice by remember { mutableStateOf<GardenEntry?>(null) }
    // 「整理今天 / 管理这一天」只作用于日记领域；整理结果一律新增，不覆盖旧稿。
    var organizingDay by remember { mutableStateOf<LocalDate?>(null) }
    var organizerFocus by remember { mutableStateOf<GardenEntry?>(null) }
    var managingDay by remember { mutableStateOf<LocalDate?>(null) }
    var manageAfterEdit by remember { mutableStateOf<LocalDate?>(null) }
    // 顶部 tab：后花园 / 小角落。rememberSaveable 让转屏后仍停在原来的 tab。
    var tab by rememberSaveable { mutableStateOf(GARDEN_TAB_GARDEN) }
    // 列表滚动位置提升到页面级：切到小角落再切回来时，LazyColumn 重新组合也能回到原位置。
    val listState = rememberLazyListState()
    // tab 级可保存状态容器：保留每日一问等 rememberSaveable 状态，切 tab 再回来不丢。
    val tabStateHolder = rememberSaveableStateHolder()

    LaunchedEffect(assistantId, kind) {
        allEntries = GardenStore.ofKind(context, assistantId, kind)
    }

    fun reload() {
        allEntries = GardenStore.ofKind(context, assistantId, kind)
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
            assistantId = assistantId,
            entry = editing,
            kind = kind,
            onDismiss = {
                composing = false
                editing = null
                reload()
                val backToManage = manageAfterEdit
                manageAfterEdit = null
                if (backToManage != null) managingDay = backToManage
            },
            onReorganize = { entry ->
                // 从阅读页直接重新整理：关掉阅读页进入整理页；整理结果另存新篇，不改这一篇。
                val entryDay = entry.toLocalDate()
                composing = false
                editing = null
                manageAfterEdit = null
                managingDay = null
                organizerFocus = entry
                organizingDay = entryDay
            },
        )
        return
    }

    val organizingDate = organizingDay
    if (organizingDate != null) {
        DiaryOrganizerScreen(
            assistantId = assistantId,
            date = organizingDate,
            focusEntry = organizerFocus,
            onDismiss = {
                organizingDay = null
                organizerFocus = null
                reload()
            },
            onSaved = { _ ->
                organizingDay = null
                organizerFocus = null
                kind = GardenKind.DIARY
                selected = organizingDate
                showAll = false
                reload()
            },
        )
        return
    }

    val managingDate = managingDay
    if (managingDate != null) {
        DiaryDayManagerScreen(
            assistantId = assistantId,
            date = managingDate,
            onBack = {
                managingDay = null
                reload()
            },
            onEdit = { entry ->
                // 时间锁稿在管理页只显示占位；不从这里打开阅读，避免绕过解锁时间。
                if (!entry.isLocked()) {
                    kind = GardenKind.DIARY
                    manageAfterEdit = managingDate
                    managingDay = null
                    editing = entry
                }
            },
            onOrganize = { focus ->
                organizerFocus = focus
                organizingDay = managingDate
                managingDay = null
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
            .moonlightHazeBackground(hazeState)
            .statusBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .moonlightGlass(hazeState = hazeState, shape = RoundedCornerShape(0.dp, 0.dp, 26.dp, 26.dp))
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

            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看后花园",
            )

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

                        item { DailyQaCard(assistantId = assistantId) }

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

                        if (kind == GardenKind.DIARY && !showAll) {
                            item {
                                DayDiaryActionCard(
        assistantId = assistantId,
                                    date = selected,
                                    entries = dayEntries,
                                    onOrganize = {
                                        organizerFocus = null
                                        organizingDay = selected
                                    },
                                    onReorganize = { entry ->
                                        organizerFocus = entry
                                        organizingDay = selected
                                    },
                                    onManage = { managingDay = selected },
                                )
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
        MoonlightAlertDialog(
            onDismissRequest = { lockedNotice = null },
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
                MoonlightTextButtonCompat(onClick = { lockedNotice = null }) { Text("好", color = MoonPurpleDeep) }
            },
        )
    }
}

@Composable
internal fun GlassCard(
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

/** 当天的日记操作卡：整理（新增）、管理这一天、对上次整理稿重新整理。 */
@Composable
private fun DayDiaryActionCard(
    assistantId: Uuid,
    date: LocalDate,
    entries: List<GardenEntry>,
    onOrganize: () -> Unit,
    onReorganize: (GardenEntry) -> Unit,
    onManage: () -> Unit,
) {
    val context = LocalContext.current
    val restorable = remember(entries, date) {
        GardenStore.restorableTrash(context.applicationContext, assistantId, date.toString()).size
    }
    val lastGenerated = remember(entries) {
        entries.filter { it.generation != null && !it.isLocked() }.maxByOrNull { it.createdAt }
    }
    val today = date == LocalDate.now()
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${gardenDateLabel(date)} · ${gardenWeekdayCn(date)}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GardenInk,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        entries.isEmpty() -> "这一天还没有日记"
                        entries.size == 1 -> "这一天有 1 篇日记"
                        else -> "这一天有 ${entries.size} 篇日记"
                    },
                    fontSize = 12.sp,
                    color = GardenMuted,
                )
            }
            if (entries.isNotEmpty()) {
                OrganizerPillButton(
                    text = "管理这一天",
                    onClick = onManage,
                    primary = false,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (entries.isEmpty()) {
                "从这一天的聊天里整理一篇：先看草稿，确认后才会存成新日记；手写稿和旧整理稿都不会被改动。"
            } else {
                "可以再整理一篇（新增，不覆盖旧稿），也可以在「管理这一天」里逐篇编辑、重新整理、标记「不参与回忆」或删掉。"
            },
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OrganizerPillButton(
                text = if (entries.isEmpty()) {
                    if (today) "整理今天" else "整理这一天"
                } else {
                    "再整理一篇"
                },
                onClick = onOrganize,
                modifier = Modifier.weight(1f),
                primary = true,
            )
            if (lastGenerated != null) {
                Text(
                    text = "重新整理上次稿",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MoonPurpleDeep,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(MoonPurpleSoft.copy(alpha = 0.6f))
                        .clickable { onReorganize(lastGenerated) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
        }
        if (restorable > 0) {
            Spacer(Modifier.height(5.dp))
            Text(
                text = "今天移走了 $restorable 篇，当天内还能恢复：",
                fontSize = 11.sp,
                color = GardenMuted,
            )
            Spacer(Modifier.height(5.dp))
            OrganizerPillButton(
                text = "去管理这一天恢复",
                onClick = onManage,
                modifier = Modifier.fillMaxWidth(),
                primary = false,
            )
        }
    }
}

@Composable
private fun EntryTag(text: String, tint: Color) {
    Text(
        text = text,
        fontSize = 9.sp,
        color = tint,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(tint.copy(alpha = 0.10f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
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
                if (!locked && (entry.generation != null || entry.recallExcluded)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        val generation = entry.generation
                        if (generation != null) {
                            EntryTag(
                                text = if (generation.partial) "未完成草稿" else "整理稿",
                                tint = if (generation.partial) Color(0xFFB07A3A) else MoonPurpleDeep,
                            )
                        }
                        if (entry.recallExcluded) {
                            EntryTag(text = "不参与回忆", tint = MoonPurpleDeep)
                        }
                    }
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

/**
 * 条目归属的一天：整理稿按 [GardenEntry.diaryDate]（补写旧日期时 createdAt 是整理时间，不能拿来归档）；
 * 手写稿或旧数据没写 diaryDate 时仍按 createdAt 的本地日期。
 */
private fun GardenEntry.toLocalDate(): LocalDate =
    runCatching { LocalDate.parse(dayKey()) }.getOrElse {
        Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
    }
