package me.rerere.rikkahub.ui.pages.dream

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.rikkahub.data.dream.DreamAutoSettings
import me.rerere.rikkahub.data.dream.DreamRun
import me.rerere.rikkahub.data.dream.DreamRunner
import me.rerere.rikkahub.data.dream.DreamState
import me.rerere.rikkahub.data.dream.DreamStore
import me.rerere.rikkahub.data.dream.DreamWorker
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.homestead.sceneArt
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSegmentedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private fun formatDreamTime(at: Long): String {
    val dt = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = dt.toLocalDate()
    val dayText = when (day) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> "%d 月 %d 日".format(dt.monthValue, dt.dayOfMonth)
    }
    return "$dayText %02d:%02d".format(dt.hour, dt.minute)
}

private fun formatDayTime(at: Long): String {
    val dt = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    return "%d 月 %d 日 %02d:%02d".format(dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute)
}

private fun thoughtByline(author: String): String = if (author == "ai") "他记的" else "我记的"

private fun dreamByline(from: String): String = if (from == "ai") "他写的" else "我记的"

private fun nextChars(cur: Int): Int = when {
    cur < 200 -> 200
    cur < 300 -> 300
    cur < 400 -> 400
    cur < 600 -> 600
    cur < 800 -> 800
    else -> 200
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DreamPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember(assistantId) { mutableStateOf(DreamStore.load(context, assistantId)) }
    LaunchedEffect(assistantId) { state = DreamStore.load(context, assistantId) }
    var tab by remember { mutableStateOf(0) } // 0 念头，1 梦
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var runNote by remember { mutableStateOf("") }

    // 水彩贴图：念头池和梦各一套背景/按钮/卡片底框，没图就照旧
    val bgArt = remember(tab) { sceneArt(context, if (tab == 0) "bg_thoughts" else "bg_dream") }
    val addArt = remember(tab) {
        sceneArt(context, if (tab == 0) "btn_new_thought" else "btn_new_dream")
    }
    val frameArt = remember(tab) {
        sceneArt(context, if (tab == 0) "thought_card_frame" else "dream_card_frame")
    }

    val thoughts = state.thoughts.reversed()
    val dreams = state.dreams.reversed()
    val runs = state.runs.reversed()
    val shownCount = if (tab == 0) thoughts.size else dreams.size

    val saveAuto: (DreamAutoSettings) -> Unit = { next ->
        DreamStore.saveAuto(context, assistantId, next)
        val saved = DreamStore.load(context, assistantId).auto
        state = DreamStore.load(context, assistantId)
        if (saved.enabled) DreamWorker.ensureScheduled(context, assistantId) else DreamWorker.cancel(context, assistantId)
    }
    val runNow: () -> Unit = {
        if (!running) {
            running = true
            runNote = ""
            scope.launch {
                val result = DreamRunner.runIfDue(context, assistantId, force = true)
                runNote = result.fold(
                    onSuccess = { run ->
                        when {
                            run == null -> "最近没有新的话可整理。"
                            run.note.isNotBlank() -> run.note
                            run.status == "ok" -> "写进记忆 ${run.entries.size} 条。"
                            else -> "这次没写。"
                        }
                    },
                    onFailure = { it.message?.takeIf { m -> m.isNotBlank() } ?: "没能做成这场梦。" },
                )
                state = DreamStore.load(context, assistantId)
                running = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF6EFE0)),
    ) {
        if (bgArt != null) {
            Image(
                bitmap = bgArt,
                contentDescription = "念头池背景",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF6EFE0).copy(alpha = 0.30f)),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xB3000000),
                                Color(0x73000000),
                                Color.Transparent,
                            )
                        )
                    ),
            )
        }
        MoonlightPageScaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            topBar = {
                AssistantScopeBar(
                    settings = settings,
                    selectedAssistantId = assistantId,
                    onSelectAssistant = { scopeState.value = it },
                    label = "正在查看梦境",
                )
                LargeFlexibleTopAppBar(
                    title = { Text("念头池") },
                    navigationIcon = { BackButton() },
                    scrollBehavior = scrollBehavior,
                    colors = if (bgArt != null) {
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = Color.Transparent,
                            titleContentColor = Color.White,
                            navigationIconContentColor = Color.White,
                            actionIconContentColor = Color.White,
                        )
                    } else {
                        CustomColors.topBarColors
                    },
                )
            },
            floatingActionButton = {
                val onAdd: () -> Unit = {
                    draft = ""
                    adding = true
                }
                if (addArt != null) {
                    Image(
                        bitmap = addArt,
                        contentDescription = if (tab == 0) "记一条念头" else "记一个梦",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(88.dp)
                            .clickable(role = Role.Button, onClick = onAdd),
                    )
                } else {
                    MoonlightExtendedFAB(onClick = onAdd) {
                        Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            if (tab == 0) " 记一条念头" else " 记一个梦",
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            },
            containerColor = if (bgArt != null) Color.Transparent else CustomColors.topBarColors.containerColor,
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding)) {
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    listOf("念头 ${thoughts.size}", "梦 ${dreams.size + state.runs.count { it.status == "ok" }}")
                        .forEachIndexed { index, label ->
                            MoonlightSegmentedButton(
                                shape = SegmentedButtonDefaults.itemShape(index, 2),
                                selected = tab == index,
                                onClick = { tab = index },
                            ) { Text(label) }
                        }
                }

                if (tab == 1) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item {
                            DreamSettingsSection(
                                state = state,
                                running = running,
                                note = runNote,
                                onSave = saveAuto,
                                onRunNow = runNow,
                            )
                        }
                        if (runs.isNotEmpty()) {
                            item {
                                Text(
                                    "梦的记录",
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = if (bgArt != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
                                )
                            }
                            items(runs.size) { i ->
                                val run = runs[i]
                                DreamRunCard(
                                    run = run,
                                    onAccept = { idx ->
                                        scope.launch {
                                            DreamRunner.acceptItem(context, assistantId, run.id, idx).onFailure {
                                                runNote = it.message.orEmpty()
                                            }
                                            state = DreamStore.load(context, assistantId)
                                        }
                                    },
                                    onSkip = { idx ->
                                        scope.launch {
                                            DreamRunner.skipItem(context, assistantId, run.id, idx)
                                            state = DreamStore.load(context, assistantId)
                                        }
                                    },
                                    onDelete = { idx ->
                                        scope.launch {
                                            DreamRunner.deleteItem(context, assistantId, run.id, idx).onFailure {
                                                runNote = it.message.orEmpty()
                                            }
                                            state = DreamStore.load(context, assistantId)
                                        }
                                    },
                                )
                            }
                        }
                        if (dreams.isNotEmpty()) {
                            item {
                                Text(
                                    "手写的梦",
                                    style = MaterialTheme.typography.titleSmallEmphasized,
                                    color = if (bgArt != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
                                )
                            }
                            items(dreams.size) { i ->
                                val dream = dreams[i]
                                DreamEntryCard(
                                    text = dream.text,
                                    time = dream.at,
                                    byline = dreamByline(dream.from),
                                    frame = frameArt,
                                )
                            }
                        }
                        if (runs.isEmpty() && dreams.isEmpty()) {
                            item {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "还没有梦。可以让他写一个，或者你自己记下来。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (bgArt != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                } else if (shownCount == 0) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            "念头池还是空的。想到什么，随手记一句吧。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (bgArt != null) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(shownCount) { i ->
                            val thought = thoughts[i]
                            DreamEntryCard(
                                text = thought.text,
                                time = thought.at,
                                byline = thoughtByline(thought.author),
                                frame = frameArt,
                            )
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        MoonlightAlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(if (tab == 0) "记一条念头" else "记一个梦") },
            text = {
                MoonlightOutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text(if (tab == 0) "一句念头" else "一个梦") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    maxLines = 6,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        val t = draft.trim()
                        if (t.isNotEmpty()) {
                            if (tab == 0) {
                                DreamStore.addThought(context, assistantId, t, author = "her")
                            } else {
                                DreamStore.addDream(context, assistantId, t, from = "her")
                            }
                            state = DreamStore.load(context, assistantId)
                        }
                        adding = false
                    },
                    enabled = draft.isNotBlank(),
                ) { Text(if (tab == 0) "记下" else "写进去") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { adding = false }) { Text("算了") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DreamSettingsSection(
    state: DreamState,
    running: Boolean,
    note: String,
    onSave: (DreamAutoSettings) -> Unit,
    onRunNow: () -> Unit,
) {
    var showTime by remember { mutableStateOf(false) }
    var showQuiet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val bgArt = remember { sceneArt(context, "bg_dream") }
    val auto = state.auto
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardGroup(
            title = {
                Text(
                    "自动做梦",
                    color = if (bgArt != null) Color.White else Color.Unspecified,
                )
            }
        ) {
            switchItem(
                checked = auto.enabled,
                onCheckedChange = { onSave(auto.copy(enabled = it)) },
                headlineContent = { Text("让先生自己做梦") },
                supportingContent = {
                    Text("每隔一会儿看一眼：到点了就把最近没整理过的对话回味一遍，把值得留下的写成记忆。")
                },
            )
            item(
                onClick = onRunNow,
                headlineContent = { Text(if (running) "正在做梦…" else "现在做一场梦") },
                supportingContent = { Text(note.ifBlank { "不等时间，马上整理最近的话。" }) },
            )
            formItem(
                headlineContent = { Text("什么时候做") },
                supportingContent = {
                    Text(if (auto.schedule == "daily") "每天固定的时间做一场" else "她安静一会儿之后做一场")
                },
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    MoonlightSegmentedButton(
                                shape = SegmentedButtonDefaults.itemShape(0, 2),
                        selected = auto.schedule != "quiet",
                        onClick = { onSave(auto.copy(schedule = "daily")) },
                    ) { Text("按时间") }
                    MoonlightSegmentedButton(
                                shape = SegmentedButtonDefaults.itemShape(1, 2),
                        selected = auto.schedule == "quiet",
                        onClick = { onSave(auto.copy(schedule = "quiet")) },
                    ) { Text("安静后") }
                }
            }
            if (auto.schedule == "quiet") {
                item(
                    onClick = { showQuiet = true },
                    headlineContent = { Text("安静多久") },
                    trailingContent = { CardGroupValue("${auto.quietMinutes} 分钟") },
                )
            } else {
                item(
                    onClick = { showTime = true },
                    headlineContent = { Text("每天几点") },
                    trailingContent = { CardGroupValue(auto.dailyAt) },
                )
            }
            item(
                onClick = { onSave(auto.copy(maxPerDay = if (auto.maxPerDay >= 2) 1 else auto.maxPerDay + 1)) },
                headlineContent = { Text("每天最多") },
                trailingContent = { CardGroupValue("${auto.maxPerDay} 场") },
            )
            item(
                onClick = { onSave(auto.copy(maxEntries = if (auto.maxEntries >= 2) 1 else auto.maxEntries + 1)) },
                headlineContent = { Text("每场最多写") },
                trailingContent = { CardGroupValue("${auto.maxEntries} 条") },
            )
            item(
                onClick = { onSave(auto.copy(maxChars = nextChars(auto.maxChars))) },
                headlineContent = { Text("每条最多") },
                trailingContent = { CardGroupValue("${auto.maxChars} 字") },
            )
            item(
                onClick = {
                    onSave(auto.copy(collectMode = if (auto.collectMode == "candidate") "direct" else "candidate"))
                },
                headlineContent = { Text("写进去的方式") },
                supportingContent = {
                    Text(
                        if (auto.collectMode == "candidate") {
                            "先放候选，你在这里收下或跳过；收下才进记忆库。"
                        } else {
                            "做梦写成的直接进记忆库，想删可以在这里删。"
                        }
                    )
                },
                trailingContent = {
                    CardGroupValue(if (auto.collectMode == "candidate") "先放候选" else "直接进记忆")
                },
            )
        }
    }

    if (showTime) {
        var text by remember { mutableStateOf(auto.dailyAt) }
        val valid = text.matches(Regex("^([01]\\d|2[0-3]):[0-5]\\d$"))
        MoonlightAlertDialog(
            onDismissRequest = { showTime = false },
            title = { Text("每天几点做梦") },
            text = {
                MoonlightOutlinedTextField(
                    value = text,
                    onValueChange = { text = it.trim() },
                    label = { Text("HH:mm，例如 23:30") },
                    isError = text.isNotEmpty() && !valid,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        onSave(auto.copy(dailyAt = text))
                        showTime = false
                    },
                    enabled = valid,
                ) { Text("定下") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { showTime = false }) { Text("算了") } },
        )
    }

    if (showQuiet) {
        var text by remember { mutableStateOf(auto.quietMinutes.toString()) }
        val minutes = text.toIntOrNull()
        val valid = minutes != null && minutes in 10..720
        MoonlightAlertDialog(
            onDismissRequest = { showQuiet = false },
            title = { Text("安静多久后做梦") },
            text = {
                MoonlightOutlinedTextField(
                    value = text,
                    onValueChange = { text = it.filter { c -> c.isDigit() }.take(3) },
                    label = { Text("分钟，10–720") },
                    isError = text.isNotEmpty() && !valid,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        onSave(auto.copy(quietMinutes = minutes ?: auto.quietMinutes))
                        showQuiet = false
                    },
                    enabled = valid,
                ) { Text("定下") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { showQuiet = false }) { Text("算了") } },
        )
    }
}

@Composable
private fun DreamRunCard(
    run: DreamRun,
    onAccept: (Int) -> Unit,
    onSkip: (Int) -> Unit,
    onDelete: (Int) -> Unit,
) {
    val statusText = when (run.status) {
        "ok" -> "做了梦"
        "nothing" -> "这次没记"
        else -> "没做成"
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    formatDreamTime(run.at),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        statusText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    "${run.messageCount} 条话 · ${run.conversationCount} 段对话",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (run.fromAt > 0L && run.toAt > 0L) {
                Text(
                    "整理范围：${formatDayTime(run.fromAt)} — ${formatDayTime(run.toAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (run.note.isNotBlank()) {
                Text(
                    run.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            run.entries.forEachIndexed { index, item ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        item.text,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            item.skipped -> Text(
                                "已跳过",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            item.accepted && item.memoryId != null -> {
                                Text(
                                    "已进记忆库",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                MoonlightTextButtonCompat(onClick = { onDelete(index) }) { Text("删掉") }
                            }
                            item.error.startsWith("已从记忆库删除") -> Text(
                                "已从记忆库删除",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> {
                                if (item.error.isNotBlank()) {
                                    Text(
                                        item.error,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                MoonlightTextButtonCompat(onClick = { onAccept(index) }) { Text("收下") }
                                MoonlightTextButtonCompat(onClick = { onSkip(index) }) { Text("跳过") }
                            }
                        }
                    }
                }
                if (index != run.entries.lastIndex) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }
        }
    }
}

@Composable
private fun DreamEntryCard(
    text: String,
    time: Long,
    byline: String,
    frame: ImageBitmap?,
) {
    if (frame != null) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                bitmap = frame,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.matchParentSize(),
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DreamEntryText(text = text, time = time, byline = byline, onFrame = true)
            }
        }
    } else {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DreamEntryText(text = text, time = time, byline = byline, onFrame = false)
            }
        }
    }
}

@Composable
private fun DreamEntryText(
    text: String,
    time: Long,
    byline: String,
    onFrame: Boolean,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = if (onFrame) Color(0xFF3B3348) else Color.Unspecified,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            formatDreamTime(time),
            style = MaterialTheme.typography.labelSmall,
            color = if (onFrame) Color(0xFF7A6E90) else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            byline,
            style = MaterialTheme.typography.labelSmall,
            color = if (onFrame) Color(0xFF8A6A3E) else MaterialTheme.colorScheme.primary,
        )
    }
}
