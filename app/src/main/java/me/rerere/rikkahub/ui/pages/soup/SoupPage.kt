package me.rerere.rikkahub.ui.pages.soup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.data.soup.SoupCatalogue
import me.rerere.rikkahub.data.soup.SoupPuzzle
import me.rerere.rikkahub.data.soup.SoupStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoupPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember { mutableStateOf(SoupStore.load(context)) }
    var revealing by remember { mutableStateOf<SoupPuzzle?>(null) }
    var playing by remember { mutableStateOf<SoupPuzzle?>(null) }

    fun reload() {
        state = SoupStore.load(context)
    }

    // 揭晓汤底：这一碗不算「没猜完」了；别的题正在玩就别动它
    fun reveal(puzzle: SoupPuzzle) {
        if (state.current?.puzzleId == puzzle.id) {
            SoupStore.clearCurrent(context)
            reload()
        }
        revealing = puzzle
    }

    // 开一碗：写进续局，下次进来能接着猜
    fun start(puzzle: SoupPuzzle) {
        SoupStore.startCurrent(context, puzzle)
        reload()
        playing = puzzle
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("海龟汤") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val current = state.current
            val currentPuzzle = current?.let { SoupCatalogue.find(it.puzzleId) }
            if (current != null && currentPuzzle != null) {
                item {
                    CardGroup {
                        item(
                            headlineContent = { Text("上次没猜完的那碗：${currentPuzzle.title}") },
                            supportingContent = {
                                Text(
                                    "已问 ${current.questionCount} 句 · ${soupTimeText(current.updatedAt)}"
                                )
                            },
                            trailingContent = {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            SoupStore.clearCurrent(context)
                                            reload()
                                        },
                                    ) { Text("换一碗") }
                                    TextButton(onClick = { playing = currentPuzzle }) {
                                        Text("接着猜")
                                    }
                                }
                            },
                        )
                    }
                }
            }

            item {
                CardGroup(title = { Text("怎么玩") }) {
                    item(
                        headlineContent = { Text("回聊天里跟它说一句") },
                        supportingContent = {
                            Text("「陪我玩海龟汤」——它挑一道没玩过的当主持，只回答 是 / 否 / 是也不是 / 无关")
                        },
                    )
                    item(
                        headlineContent = { Text("这里能看题目和汤底") },
                        supportingContent = { Text("玩过的会标出来。没玩过的别先看汤底，没意思了") },
                    )
                }
            }

            item {
                CardGroup(title = { Text("题库 · ${SoupCatalogue.puzzles.size} 道") }) {
                    SoupCatalogue.puzzles.forEach { puzzle ->
                        val record = state.records.firstOrNull { it.puzzleId == puzzle.id }
                        item(
                            onClick = { reveal(puzzle) },
                            headlineContent = { Text(puzzle.title) },
                            supportingContent = {
                                Text(
                                    buildString {
                                        append(puzzle.difficulty)
                                        if (record != null) {
                                            append(" · 玩过")
                                            if (record.solved) append(" · 猜出来了")
                                        }
                                    }
                                )
                            },
                            overlineContent = {
                                Text(puzzle.surface.take(50), maxLines = 2)
                            },
                            trailingContent = {
                                TextButton(onClick = { start(puzzle) }) { Text("开局") }
                            },
                        )
                    }
                }
            }
        }
    }

    playing?.let { puzzle ->
        val mine = state.current?.takeIf { it.puzzleId == puzzle.id }
        AlertDialog(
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
                TextButton(
                    onClick = {
                        playing = null
                        reveal(puzzle)
                    },
                ) { Text("看汤底") }
            },
            confirmButton = {
                TextButton(onClick = { playing = null }) { Text("知道了") }
            },
        )
    }

    revealing?.let { puzzle ->
        AlertDialog(
            onDismissRequest = { revealing = null },
            title = { Text(puzzle.title) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("汤面", style = MaterialTheme.typography.labelMedium)
                    Text(puzzle.surface, style = MaterialTheme.typography.bodyMedium)
                    Text("汤底", style = MaterialTheme.typography.labelMedium)
                    Text(
                        puzzle.solution,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { revealing = null }) { Text("知道了") }
            },
        )
    }
}

/** 续局卡片上的时间：没存过或读坏了都只显示「刚才」，不崩。 */
private fun soupTimeText(millis: Long): String {
    if (millis <= 0L) return "刚才"
    return runCatching {
        SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("刚才")
}
