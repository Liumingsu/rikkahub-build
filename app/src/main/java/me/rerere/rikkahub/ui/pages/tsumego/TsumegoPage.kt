package me.rerere.rikkahub.ui.pages.tsumego

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.ChartScatter
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Target01
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.go.GoEngine
import me.rerere.rikkahub.data.go.TsumegoProblem
import me.rerere.rikkahub.data.go.TsumegoStore
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private val BoardColor = Color(0xFFE3C08A)
private val LineColor = Color(0xFF6B4F2A)
private val BlackStone = Color(0xFF23232B)
private val WhiteStone = Color(0xFFF7F4EC)
private val PendingMark = Color(0xFF4C8BF5)

private val TOPIC_ICONS: List<Pair<String, ImageVector>> = listOf(
    "提子" to HugeIcons.Target01,
    "死活" to HugeIcons.Puzzle,
    "做活" to HugeIcons.Favourite,
    "破眼" to HugeIcons.Delete01,
    "手筋" to HugeIcons.Idea01,
    "布局" to HugeIcons.GridView,
    "官子" to HugeIcons.Target01,
    "定式" to HugeIcons.Book03,
    "中盘" to HugeIcons.ChartScatter,
)

private fun iconFor(topic: String): ImageVector =
    TOPIC_ICONS.firstOrNull { it.first == topic }?.second ?: HugeIcons.Puzzle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TsumegoPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var problems by remember { mutableStateOf(TsumegoStore.loadAll(context)) }
    var progress by remember { mutableStateOf(TsumegoStore.progress(context)) }
    var openedTopic by remember { mutableStateOf<Pair<String, List<TsumegoProblem>>?>(null) }
    var solving by remember { mutableStateOf<TsumegoProblem?>(null) }
    var solvingList by remember { mutableStateOf<List<TsumegoProblem>>(emptyList()) }
    var message by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            message = "这个文件读不出来"
        } else {
            val n = TsumegoStore.importSgf(context, text)
            problems = TsumegoStore.loadAll(context)
            message = if (n > 0) "导进来 $n 题" else "没认出题目，可能不是 SGF"
        }
    }

    val grouped = remember(problems) {
        val order = TOPIC_ICONS.map { it.first }
        problems.groupBy { it.topic.ifBlank { "其他" } }
            .toList()
            .sortedBy { (topic, _) ->
                val i = order.indexOf(topic)
                if (i >= 0) i else 99
            }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("围棋题") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        floatingActionButton = {
            MoonlightExtendedFAB(onClick = { picker.launch(arrayOf("*/*")) }) {
                Text("导入 SGF")
            }
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            item {
                Text(
                    "进度 ${progress.solved.size} / ${problems.size} · 挑一个题型",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            items(grouped.size) { index ->
                val (topic, list) = grouped[index]
                val done = list.count { it.id in progress.solved }
                TopicTile(
                    topic = topic,
                    total = list.size,
                    done = done,
                    onClick = { openedTopic = topic to list },
                )
            }
        }
    }

    // 题号网格
    openedTopic?.let { (topic, list) ->
        NumberPickerDialog(
            topic = topic,
            problems = list,
            solved = progress.solved.toSet(),
            onPick = { p ->
                solvingList = list
                openedTopic = null
                solving = p
            },
            onClose = { openedTopic = null },
        )
    }

    solving?.let { problem ->
        val list = solvingList.ifEmpty { problems }
        TsumegoSolvePage(
            problem = problem,
            index = list.indexOfFirst { it.id == problem.id } + 1,
            total = list.size,
            onClose = { solving = null },
            onSolved = {
                TsumegoStore.markSolved(context, problem.id)
                progress = TsumegoStore.progress(context)
            },
        )
    }
}

@Composable
private fun TopicTile(topic: String, total: Int, done: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    iconFor(topic),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(topic, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Text(
                    "$done / $total 做对了",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NumberPickerDialog(
    topic: String,
    problems: List<TsumegoProblem>,
    solved: Set<String>,
    onPick: (TsumegoProblem) -> Unit,
    onClose: () -> Unit,
) {
    MoonlightAlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(topic), contentDescription = null, modifier = Modifier.size(18.dp))
                Text("$topic · ${problems.size} 题")
            }
        },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                modifier = Modifier.fillMaxWidth().height(340.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(problems.size) { i ->
                    val p = problems[i]
                    val done = p.id in solved
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .background(
                                if (done) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                                RoundedCornerShape(8.dp),
                            )
                            .clickable { onPick(p) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "${i + 1}",
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                            color = if (done) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { MoonlightTextButtonCompat(onClick = onClose) { Text("关掉") } },
    )
}
