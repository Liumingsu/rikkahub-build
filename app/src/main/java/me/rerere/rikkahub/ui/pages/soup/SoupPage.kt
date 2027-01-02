package me.rerere.rikkahub.ui.pages.soup

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.soup.SoupCatalogue
import me.rerere.rikkahub.data.soup.SoupCloud
import me.rerere.rikkahub.data.soup.SoupPuzzle
import me.rerere.rikkahub.data.soup.SoupRecord
import me.rerere.rikkahub.data.soup.SoupStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 海龟汤：云端题库（/rest/soup 的 397 道）优先，拉不到时回落到内置的 8 道小题。
 *
 * 这一页只是「看题 + 开局 + 看汤底」的目录；真正猜的时候回聊天里跟先生说
 * 「陪我玩海龟汤 / 接着猜」，他当主持人只回答 是 / 否 / 是也不是 / 无关。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoupPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember { mutableStateOf(SoupStore.load(context, assistantId)) }
    var revealing by remember { mutableStateOf<SoupPuzzle?>(null) }
    var playing by remember { mutableStateOf<SoupPuzzle?>(null) }
    var query by remember { mutableStateOf("") }
    var difficulty by remember { mutableStateOf("") }
    var version by remember { mutableStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        SoupCloud.applyCached(context)
        SoupCloud.ensure(context)
        version++
    }

    fun reload() {
        state = SoupStore.load(context, assistantId)
    }

    // 揭晓汤底：这一碗不算「没猜完」了；别的题正在玩就别动它
    fun reveal(puzzle: SoupPuzzle) {
        if (state.current?.puzzleId == puzzle.id) {
            SoupStore.clearCurrent(context, assistantId)
            reload()
        }
        revealing = puzzle
    }

    // 开一碗：写进续局，下次进来能接着猜
    fun start(puzzle: SoupPuzzle) {
        SoupStore.startCurrent(context, assistantId, puzzle)
        reload()
        playing = puzzle
    }

    // version 变化（云端题库装好/刷新完）触发重组读新列表
    @Suppress("UNUSED_VARIABLE")
    val tick = version
    val all = SoupCatalogue.puzzles
    val difficulties = all.map { it.difficulty.trim() }.filter { it.isNotEmpty() }.distinct()
    val keyword = query.trim()
    val filtered = all.filter { puzzle ->
        (difficulty.isEmpty() || puzzle.difficulty.trim() == difficulty) &&
            (keyword.isEmpty() ||
                puzzle.title.contains(keyword, ignoreCase = true) ||
                puzzle.surface.contains(keyword, ignoreCase = true) ||
                puzzle.solution.contains(keyword, ignoreCase = true))
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(settings = settings, selectedAssistantId = assistantId, onSelectAssistant = { scopeState.value = it })
            LargeFlexibleTopAppBar(
                title = { Text("海龟汤") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "hero") {
                SoupHero(
                    count = all.size,
                    cloud = SoupCatalogue.isCloud,
                )
            }

            item(key = "search") {
                MoonlightOutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    placeholder = { Text("搜汤面、标题、汤底") },
                    leadingIcon = {
                        Icon(
                            imageVector = HugeIcons.Search01,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }

            if (difficulties.isNotEmpty()) {
                item(key = "chips") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp),
                    ) {
                        item(key = "diff-all") {
                            MoonlightFilterChip(
                                selected = difficulty.isEmpty(),
                                onClick = { difficulty = "" },
                                label = { Text("全部") },
                            )
                        }
                        items(difficulties, key = { "diff-$it" }) { item ->
                            MoonlightFilterChip(
                                selected = difficulty == item,
                                onClick = { difficulty = item },
                                label = { Text(item) },
                            )
                        }
                    }
                }
            }

            val current = state.current
            val currentPuzzle = current?.let { SoupCatalogue.find(it.puzzleId) }
            if (current != null && currentPuzzle != null) {
                item(key = "resume") {
                    Card(
                        shape = RoundedCornerShape(26.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "没猜完的那碗",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                            )
                            Text(
                                text = currentPuzzle.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "已问 ${current.questionCount} 句 · ${soupTimeText(current.updatedAt)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                MoonlightTextButtonCompat(
                                    onClick = {
                                        SoupStore.clearCurrent(context, assistantId)
                                        reload()
                                    },
                                ) { Text("换一碗") }
                                MoonlightTextButtonCompat(onClick = { playing = currentPuzzle }) {
                                    Text("接着猜")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "howto") {
                Card(
                    shape = RoundedCornerShape(26.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "怎么玩",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "回聊天里跟先生说一句「陪我玩海龟汤」——他挑一道没玩过的当主持，" +
                                "只回答 是 / 否 / 是也不是 / 无关。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "list-header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "题库",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${filtered.size} 道 · ${if (SoupCatalogue.isCloud) "云端" else "内置"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MoonlightTextButtonCompat(
                        enabled = !refreshing,
                        onClick = {
                            refreshing = true
                            scope.launch {
                                SoupCloud.refresh(context)
                                version++
                                refreshing = false
                            }
                        },
                    ) {
                        Icon(
                            imageVector = HugeIcons.Refresh01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(if (refreshing) "刷新中…" else "刷新题库")
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "没找到这碗汤，换个词试试。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            } else {
                items(filtered, key = { it.id }) { puzzle ->
                    val record = state.records.firstOrNull { it.puzzleId == puzzle.id }
                    SoupCard(
                        puzzle = puzzle,
                        record = record,
                        onClick = { reveal(puzzle) },
                        onStart = { start(puzzle) },
                    )
                }
            }
        }
    }

    playing?.let { puzzle ->
        val mine = state.current?.takeIf { it.puzzleId == puzzle.id }
        MoonlightAlertDialog(
            onDismissRequest = { playing = null },
            title = { Text(puzzle.title) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("汤面", style = MaterialTheme.typography.labelMedium)
                    Text(puzzle.surface, style = MaterialTheme.typography.bodyMedium)
                    if (mine != null) {
                        Text("已问 ${mine.questionCount} 句", style = MaterialTheme.typography.labelMedium)
                        if (mine.notes.isNotEmpty()) {
                            Text(
                                mine.notes.takeLast(6).joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        "回聊天里跟先生说「接着猜」，他接着当主持，不会先漏汤底。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        playing = null
                        reveal(puzzle)
                    },
                ) { Text("看汤底") }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { playing = null }) { Text("知道了") }
            },
        )
    }

    revealing?.let { puzzle ->
        SoupDetailDialog(
            puzzle = puzzle,
            record = state.records.firstOrNull { it.puzzleId == puzzle.id },
            onDismiss = { revealing = null },
            onStart = { start(puzzle) },
        )
    }
}

@Composable
private fun SoupHero(count: Int, cloud: Boolean) {
    Card(
        shape = RoundedCornerShape(30.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.fillMaxWidth().height(190.dp)) {
            Image(
                painter = painterResource(R.drawable.soup_hero),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            ),
                        )
                    )
            )
            Column(
                modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "海龟汤",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "$count 道汤 · ${if (cloud) "云端的，慢慢喝" else "内置小题库"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoupCard(
    puzzle: SoupPuzzle,
    record: SoupRecord?,
    onClick: () -> Unit,
    onStart: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = puzzle.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (puzzle.difficulty.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(
                            text = puzzle.difficulty,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Text(
                text = puzzle.surface,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val status = when {
                    record == null -> "还没喝过"
                    record.solved -> "喝出来了 · 已猜中"
                    else -> "玩过 · 问了 ${record.questions} 句"
                }
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                MoonlightTextButtonCompat(
                    onClick = onStart,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) { Text("开局") }
            }
        }
    }
}

@Composable
private fun SoupDetailDialog(
    puzzle: SoupPuzzle,
    record: SoupRecord?,
    onDismiss: () -> Unit,
    onStart: () -> Unit,
) {
    var showSolution by remember(puzzle.id) { mutableStateOf(false) }
    MoonlightAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(puzzle.title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("汤面", style = MaterialTheme.typography.labelMedium)
                Text(puzzle.surface, style = MaterialTheme.typography.bodyMedium)
                if (record != null) {
                    Text(
                        text = if (record.solved) "你喝出来了，猜中过。" else "玩过 · 问了 ${record.questions} 句",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (showSolution) {
                    Text("汤底", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = puzzle.solution,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    MoonlightTextButtonCompat(onClick = { showSolution = true }) { Text("我还没猜，先看汤底") }
                }
            }
        },
        confirmButton = {
            MoonlightTextButtonCompat(onClick = onStart) { Text("开局") }
        },
        dismissButton = {
            MoonlightTextButtonCompat(onClick = onDismiss) { Text("收起") }
        },
    )
}

/** 续局卡片上的时间：没存过或读坏了都只显示「刚才」，不崩。 */
private fun soupTimeText(millis: Long): String {
    if (millis <= 0L) return "刚才"
    return runCatching {
        SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("刚才")
}
