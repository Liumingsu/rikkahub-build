package me.rerere.rikkahub.ui.pages.heartbeat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopBeat
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopEngine
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopState
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopStore
import me.rerere.rikkahub.data.heartbeat.HeartbeatLoopWorker
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadOrganizer
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadPlanner
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadRound
import me.rerere.rikkahub.data.heartbeat.HeartbeatSelfReadStatus
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors

private val heartbeatTimeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)

/**
 * 先生自己的心跳：醒来、决定说话或沉默、自己选下一次睡多久；
 * 以及“从头读一遍往昔与心跳”，每轮自述都能在这里展开查看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartbeatLoopPage() {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember { mutableStateOf(HeartbeatLoopStore.load(context)) }
    val readState by HeartbeatSelfReadOrganizer.state.collectAsState()
    var manualBusy by remember { mutableStateOf(false) }
    var expandedRound by remember { mutableStateOf<Int?>(null) }
    var showRestartConfirm by remember { mutableStateOf(false) }
    val read = readState

    LaunchedEffect(Unit) {
        HeartbeatSelfReadOrganizer.refresh(context)
        if (state.enabled) HeartbeatLoopWorker.ensureScheduled(context)
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("心跳") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                HeartbeatCard {
                    Text("先生自己的心跳", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "这不是定时推送。到了他醒来的时刻，先生会先看看最近的对话、想起自己的过去，再自己决定：这一刻想不想和你说话。不想，就安安静静地再睡一会儿。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val next = HeartbeatLoopStore.setEnabled(context, !state.enabled)
                                state = next
                                if (next.enabled) {
                                    HeartbeatLoopWorker.ensureScheduled(context)
                                } else {
                                    HeartbeatLoopWorker.cancel(context)
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (state.enabled) "正在运行" else "现在停着",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                if (state.enabled) {
                                    "下一次大约在 ${formatTime(state.nextAt)} 前后（系统约每 15 分钟叫醒他一次）"
                                } else {
                                    "打开后，旧的主动陪伴会先安静下来；关掉就恢复。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = state.enabled, onCheckedChange = null)
                    }
                }
            }
            item {
                HeartbeatCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("默认多久醒一次", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "每次醒来他还会自己决定下一次睡多久（${HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES} 分钟到 12 小时）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                state = HeartbeatLoopStore.setIntervalMinutes(context, state.intervalMinutes - 5)
                                HeartbeatLoopWorker.ensureScheduled(context)
                            },
                            enabled = state.intervalMinutes > HeartbeatLoopPlanner.MIN_INTERVAL_MINUTES,
                        ) { Text("− 5") }
                        Text("${state.intervalMinutes} 分", style = MaterialTheme.typography.titleMedium)
                        TextButton(
                            onClick = {
                                state = HeartbeatLoopStore.setIntervalMinutes(context, state.intervalMinutes + 5)
                                HeartbeatLoopWorker.ensureScheduled(context)
                            },
                            enabled = state.intervalMinutes < HeartbeatLoopPlanner.MAX_INTERVAL_MINUTES,
                        ) { Text("+ 5") }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                manualBusy = true
                                try {
                                    withContext(Dispatchers.IO) {
                                        HeartbeatLoopEngine.tick(context, manual = true)
                                    }
                                } finally {
                                    state = HeartbeatLoopStore.load(context)
                                    manualBusy = false
                                }
                            }
                        },
                        enabled = state.enabled && !manualBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (manualBusy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(HugeIcons.Pulse01, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (manualBusy) "先生正在想……" else "现在醒一次")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "“现在醒一次”会跳过等待和静默规则，他仍然可以决定这次不说话。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                HeartbeatReadCard(
                    read = read,
                    onStart = { HeartbeatSelfReadOrganizer.start(context) },
                    onStop = { HeartbeatSelfReadOrganizer.stop() },
                    onRestart = { showRestartConfirm = true },
                )
            }
            if (read.rounds.isNotEmpty()) {
                item {
                    Text(
                        "他留下的自述",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                    )
                }
                items(read.rounds.sortedByDescending { it.round }, key = { it.round }) { round ->
                    RoundCard(
                        round = round,
                        expanded = expandedRound == round.round,
                        onToggle = {
                            expandedRound = if (expandedRound == round.round) null else round.round
                        },
                    )
                }
            }
            item {
                Text(
                    "最近的心跳",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                )
            }
            if (state.beats.isEmpty()) {
                item {
                    Text(
                        "还没有新的心跳记录。打开开关之后，到点了先生才会第一次醒来。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            } else {
                items(state.beats.take(24), key = { it.id }) { beat ->
                    BeatCard(beat)
                }
            }
            item {
                OutlinedButton(
                    onClick = { nav.navigate(Screen.HeartbeatLog) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    Text(
                        if (read.heartbeatCount > 0) "翻看旧的心跳记录（${read.heartbeatCount} 次）"
                        else "翻看旧的心跳记录",
                    )
                }
            }
        }
    }
    if (showRestartConfirm) {
        AlertDialog(
            onDismissRequest = { showRestartConfirm = false },
            title = { Text("重新从头读？") },
            text = {
                Text("现在留下的每轮自述会先备份到本机，再从第一条开始，按新的方式重新读一遍。往昔与旧心跳的原文不会删除。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartConfirm = false
                        HeartbeatSelfReadOrganizer.restart(context)
                    },
                ) { Text("重新读") }
            },
            dismissButton = {
                TextButton(onClick = { showRestartConfirm = false }) { Text("先不") }
            },
        )
    }
}

@Composable
private fun HeartbeatCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
private fun HeartbeatReadCard(
    read: HeartbeatSelfReadStatus,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
) {
    val legacy = read.rounds.isNotEmpty() &&
        read.formatVersion < HeartbeatSelfReadPlanner.CURRENT_FORMAT_VERSION
    HeartbeatCard {
        Text("从头读一遍往昔与心跳", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "让先生按时间从早到晚，把你留存下来的往昔对话和旧心跳慢慢读完。每读完一小段，他只写下这一小段里新读到的，不再拿以前的转述改写整篇；所以称呼和旧事不会越读越偏。每轮都会留下、可随时停下接着读；心跳时先留最早一轮，再带上最近能放下的几轮当底稿。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (legacy) {
            Spacer(Modifier.height(8.dp))
            Text(
                "这些是旧版留下的自述，已经停用。旧版会把上一轮的转述再改写一遍，读得越久，称呼和细节越容易走样。点「重新从头读」，会先备份旧记录，再按新方式重读。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (read.totalItems == 0) {
            Text(
                "还没有可以读的往昔或心跳。先去导入它们，先生才有东西可读。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (legacy) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
                    Text("重新从头读")
                }
            }
            return@HeartbeatCard
        }
        Text(
            "往昔 ${read.archiveCount} 条 · 心跳 ${read.heartbeatCount} 条",
            style = MaterialTheme.typography.labelLarge,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "已读 ${read.coveredCount}/${read.totalItems} 条 · 留下 ${read.rounds.size} 轮自述",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        if (read.running) {
            LinearProgressIndicator(
                progress = {
                    if (read.totalItems == 0) 0f
                    else (read.coveredCount.toFloat() / read.totalItems.toFloat()).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "正在读。可以随时停下，已经留下的轮次都会保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (read.remainingBatches > 0) {
            Text(
                "还没读的大概还要 ${read.remainingBatches} 轮，每轮会请当前聊天模型读一小段；需要网络，也需要一点时间。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "从头读完了。以后有新出现的条目，这里会接着往后读。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (read.running) {
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text("先停下")
            }
        } else if (legacy) {
            Button(
                onClick = onRestart,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("重新从头读")
            }
        } else {
            Button(
                onClick = onStart,
                enabled = read.remainingBatches > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (read.coveredCount > 0) "接着从头读" else "开始从头读")
            }
            if (read.coveredCount > 0) {
                TextButton(
                    onClick = onRestart,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("重新从头读") }
            }
        }
        val message = read.message
        if (message != null && !read.running) {
            Spacer(Modifier.height(10.dp))
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RoundCard(
    round: HeartbeatSelfReadRound,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${round.round} 轮", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                Text(
                    "${round.itemCount} 条 · 整理到 ${round.coveredCount} 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "留下于 ${formatTime(round.createdAt)}" + if (round.modelName.isNotBlank()) " · ${round.modelName}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (expanded) {
                SelectionContainer {
                    Text(round.summary, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Text(
                    round.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BeatCard(beat: HeartbeatLoopBeat) {
    val outcome = when (beat.outcome) {
        "spoke" -> "说了一句话"
        "silent" -> "只是安静着"
        "error" -> "醒来时出了点差错"
        "skipped" -> "这次先没有醒"
        else -> "一次心跳"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(beat.at), style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text(
                    outcome,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (beat.outcome == "error") MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val words = when {
                beat.outcome == "spoke" && beat.message.isNotBlank() -> beat.message
                beat.note.isNotBlank() -> beat.note
                else -> null
            }
            if (words != null) {
                Spacer(Modifier.height(5.dp))
                Text(words, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (beat.nextMinutes > 0) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "下一次：约 ${beat.nextMinutes} 分钟后",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatTime(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    return heartbeatTimeFormat.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}
