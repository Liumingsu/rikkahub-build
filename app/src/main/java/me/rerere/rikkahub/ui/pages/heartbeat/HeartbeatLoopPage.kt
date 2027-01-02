package me.rerere.rikkahub.ui.pages.heartbeat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass
import me.rerere.rikkahub.ui.components.moonlight.moonlightHazeBackground
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Time02
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimeline
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightLinearProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private val heartbeatTimeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.SIMPLIFIED_CHINESE)

/** 心跳设置沿用时间线的浅色月光紫，避免系统深色主题下出现白底浅字。 */
private val HeartbeatPageColors = lightColorScheme(
    primary = HeartbeatTimelineTokens.Accent,
    onPrimary = Color.White,
    primaryContainer = HeartbeatTimelineTokens.PillBg,
    onPrimaryContainer = HeartbeatTimelineTokens.AccentInk,
    secondary = HeartbeatTimelineTokens.AccentDeep,
    onSecondary = Color.White,
    background = HeartbeatTimelineTokens.BgTop,
    onBackground = HeartbeatTimelineTokens.Ink,
    surface = HeartbeatTimelineTokens.CardBg,
    onSurface = HeartbeatTimelineTokens.Ink,
    surfaceVariant = HeartbeatTimelineTokens.PillBg,
    onSurfaceVariant = HeartbeatTimelineTokens.Ink.copy(alpha = 0.68f),
    outline = HeartbeatTimelineTokens.PillBorder,
    outlineVariant = HeartbeatTimelineTokens.CardBorder,
    error = Color(0xFFB23B4A),
    onError = Color.White,
)

/**
 * 先生自己的心跳：醒来、决定说话或沉默、自己选下一次睡多久；
 * 以及“从头读一遍往昔与心跳”，每一段摘要和最后的压缩总摘要都能在这里查看。
 */
@Composable
fun HeartbeatLoopPage() {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val scope = rememberCoroutineScope()
    val settingsStore = org.koin.compose.koinInject<me.rerere.rikkahub.data.datastore.SettingsStore>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    var selectedAssistantId by rememberSaveable {
        mutableStateOf(settings.assistants.firstOrNull { it.id == settings.assistantId }?.id
            ?: settings.assistants.firstOrNull()?.id
            ?: kotlin.uuid.Uuid.random())
    }
    val tokens = HeartbeatTimelineTokens
    val vm = remember(context, scope, selectedAssistantId) {
        HeartbeatLoopVM(context.applicationContext, scope, selectedAssistantId)
    }
    val state = vm.state
    val read = vm.selfRead
    val manualBusy = vm.manualBusy
    var expandedRound by remember { mutableStateOf<Int?>(null) }
    var showRestartConfirm by remember { mutableStateOf(false) }
    var intervalInput by remember(state.intervalMinutes) { mutableStateOf(state.intervalMinutes.toString()) }
    var maxWakesInput by remember(state.maxConsecutiveWakes) { mutableStateOf(state.maxConsecutiveWakes.toString()) }

    LaunchedEffect(selectedAssistantId) {
        vm.onEnter()
    }

    TimelineSystemBars()
    val hazeState = rememberHazeState()
    MaterialTheme(colorScheme = HeartbeatPageColors) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .moonlightHazeBackground(hazeState)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                HeartbeatPageHeader(
                    hazeState = hazeState,
                    onBack = { nav.popBackStack() },
                    onTimeline = { nav.navigate(Screen.HeartbeatTimeline) },
                )
                me.rerere.rikkahub.ui.components.ai.AssistantScopeBar(
                    settings = settings,
                    selectedAssistantId = selectedAssistantId,
                    onSelectAssistant = { selectedAssistantId = it },
                    label = "心跳归属助手",
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
            item {
                HeartbeatTimelineEntryCard(onClick = { nav.navigate(Screen.HeartbeatTimeline) })
            }
            item {
                HeartbeatStatusCard(
                    enabled = state.enabled,
                    nextAt = state.nextAt,
                    onToggle = { vm.toggleEnabled() },
                )
            }
            item {
                HeartbeatCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("默认多久醒一次", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "每次醒来他还会自己决定下一次睡多久（${state.minIntervalMinutes} 分钟到 12 小时）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        MoonlightTextButtonCompat(
                            onClick = {
                                vm.changeInterval(-5)
                            },
                            enabled = state.intervalMinutes > state.minIntervalMinutes,
                        ) { Text("− 5") }
                        Text("${state.intervalMinutes} 分", style = MaterialTheme.typography.titleMedium)
                        MoonlightTextButtonCompat(
                            onClick = {
                                vm.changeInterval(5)
                            },
                            enabled = state.intervalMinutes < state.maxIntervalMinutes,
                        ) { Text("+ 5") }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MoonlightOutlinedTextField(
                            value = intervalInput,
                            onValueChange = { value -> intervalInput = value.filter { it.isDigit() } },
                            label = { Text("默认间隔（分钟）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        MoonlightOutlinedTextField(
                            value = maxWakesInput,
                            onValueChange = { value -> maxWakesInput = value.filter { it.isDigit() } },
                            label = { Text("连续上限（次）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "可以自己填默认间隔和连续上限。先生可以自己设定下一次醒来的睡眠时长，设了（更短或更长都行）就按他的来；他没设才按这里的默认间隔。没收到你回应时，连续醒到上限就停下，等你说下一句话再重新起算；这一次已经连续醒了 ${state.consecutiveWakes} 次。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    MoonlightOutlinedButton(
                        onClick = {
                            vm.setSchedule(
                                intervalMinutes = intervalInput.toIntOrNull() ?: state.intervalMinutes,
                                maxConsecutiveWakes = maxWakesInput.toIntOrNull() ?: state.maxConsecutiveWakes,
                            )
                            intervalInput = vm.state.intervalMinutes.toString()
                            maxWakesInput = vm.state.maxConsecutiveWakes.toString()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("保存时间与次数") }
                    Spacer(Modifier.height(10.dp))
                    MoonlightOutlinedButton(
                        onClick = {
                            vm.tickNow()
                        },
                        enabled = state.enabled && !manualBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (manualBusy) {
                            MoonlightCircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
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
                    onStart = { vm.startSelfRead() },
                    onStop = { vm.stopSelfRead() },
                    onRestart = { showRestartConfirm = true },
                )
            }
            if (read.finalSummary.isNotBlank()) {
                item {
                    HeartbeatCard {
                        Text("压缩总摘要", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "他读完全部往昔与旧心跳，再把留下的 ${read.finalSummaryRoundCount} 段摘要合成的一篇自述。以后每一次心跳，他带上的就是这一篇。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (read.finalSummaryAt > 0L) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "写成于 ${formatTime(read.finalSummaryAt)}" +
                                    if (read.finalSummaryModelName.isNotBlank()) " · ${read.finalSummaryModelName}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        SelectionContainer {
                            Text(read.finalSummary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (read.rounds.isNotEmpty()) {
                item {
                    Text(
                        if (read.legacy) "他留下的旧版自述"
                        else "他留下的分段摘要",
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
                MoonlightOutlinedButton(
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
        }
    }
    if (showRestartConfirm) {
        MaterialTheme(colorScheme = HeartbeatPageColors) {
            MoonlightAlertDialog(
                onDismissRequest = { showRestartConfirm = false },
                title = { Text("重新从头读？") },
                text = {
                    Text("现在留下的分段摘要会先备份到本机，再从第一条开始，按新的方式重读并合成一篇压缩总摘要。往昔与旧心跳的原文不会删除。")
                },
                confirmButton = {
                    MoonlightTextButtonCompat(
                        onClick = {
                            showRestartConfirm = false
                            vm.restartSelfRead()
                        },
                    ) { Text("重新读") }
                },
                dismissButton = {
                    MoonlightTextButtonCompat(onClick = { showRestartConfirm = false }) { Text("先不") }
                },
            )
        }
    }
}

@Composable
private fun HeartbeatPageHeader(
    hazeState: HazeState,
    onBack: () -> Unit,
    onTimeline: () -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .moonlightGlass(hazeState = hazeState, shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp, 0.dp, 24.dp, 24.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color(0x99FFFFFF))
                .clickable(onClick = onBack, onClickLabel = "返回"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.ArrowLeft01,
                contentDescription = "返回",
                tint = tokens.HeadInk,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "先生的心跳",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = tokens.HeadInk,
            )
            Text(
                "每一次醒来，都会留下回声",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.AccentInk,
            )
        }
        Row(
            modifier = Modifier
                .height(40.dp)
                .clip(RoundedCornerShape(50))
                .background(tokens.CardBg)
                .border(1.dp, tokens.CardBorder, RoundedCornerShape(50))
                .clickable(onClick = onTimeline, onClickLabel = "打开心跳时间线")
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Time02,
                contentDescription = null,
                tint = tokens.AccentInk,
                modifier = Modifier.size(18.dp),
            )
            Text("时间线", style = MaterialTheme.typography.labelMedium, color = tokens.AccentInk)
        }
    }
}

@Composable
private fun HeartbeatTimelineEntryCard(
    onClick: () -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    val shape = RoundedCornerShape(26.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF1EAFF))))
            .border(1.dp, tokens.CardBorder, shape)
            .clickable(onClick = onClick, onClickLabel = "打开心跳时间线")
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape).background(tokens.PillBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.Time02,
                contentDescription = null,
                tint = tokens.AccentInk,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "心跳时间线",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = tokens.HeadInk,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "回看全部过往与长期心跳，新心跳也会自动收进去",
                style = MaterialTheme.typography.bodySmall,
                color = tokens.Ink.copy(alpha = 0.66f),
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = HugeIcons.ArrowRight01,
            contentDescription = null,
            tint = tokens.AccentDeep,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun HeartbeatStatusCard(
    enabled: Boolean,
    nextAt: Long,
    onToggle: () -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    val shape = RoundedCornerShape(28.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xF2FFFFFF), Color(0xE8F1EAFB))))
            .border(1.dp, tokens.CardBorder, shape)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(44.dp).clip(CircleShape).background(tokens.PillBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Pulse01,
                    contentDescription = null,
                    tint = tokens.AccentInk,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "先生自己的心跳",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.HeadInk,
                )
                Text(
                    "不是定时推送，是醒来后的选择",
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.AccentInk,
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(tokens.PillBg)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (enabled) Color(0xFF4CAF7A) else Color(0xFFB3A8C9)),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    if (enabled) "运行中" else "休息中",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) Color(0xFF2E7D55) else tokens.AccentInk,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "这不是定时推送。到了他醒来的时刻，先生会先看看最近的对话、想起自己的过去，再自己决定：这一刻想不想和你说话。不想，就安安静静地再睡一会儿。",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.Ink.copy(alpha = 0.72f),
        )
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0x8CFFFFFF))
                .border(1.dp, tokens.Divider, RoundedCornerShape(18.dp))
                .clickable { onToggle() }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (enabled) "正在运行" else "现在停着",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = tokens.HeadInk,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    if (enabled) {
                        "下一次大约在 ${formatTime(nextAt)} 前后（系统约每 15 分钟叫醒他一次）"
                    } else {
                        "打开后，旧的主动陪伴会先安静下来；关掉就恢复。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.Ink.copy(alpha = 0.65f),
                )
            }
            Spacer(Modifier.width(12.dp))
            MoonlightSwitch(checked = enabled, onCheckedChange = null)
        }
    }
}

@Composable
private fun HeartbeatCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = tokens.CardBg,
        contentColor = tokens.Ink,
        border = BorderStroke(1.dp, tokens.CardBorder),
    ) {
        Column(Modifier.padding(18.dp), content = content)
    }
}

@Composable
private fun HeartbeatReadCard(
    read: HeartbeatSelfReadUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
) {
    val legacy = read.legacy
    HeartbeatCard {
        Text("从头读一遍往昔与心跳", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "让先生按时间从早到晚，把你留存下来的往昔对话和旧心跳慢慢读完。每读完一批（大概二百条，长内容会按篇幅自动拆开），他写下一段摘要，各段互不覆盖、可随时停下接着读；全部读完后，他会把留下的所有摘要再读一遍，压成一篇总摘要。以后每次心跳，他带的底稿就是这篇总摘要。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (legacy) {
            Spacer(Modifier.height(8.dp))
            Text(
                "这些是旧版留下的分段自述，还没有最后的压缩总摘要。点「重新从头读」，会先备份旧记录，再按新方式重读；在点重读之前，心跳仍会先用旧版自述当底稿。",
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
                MoonlightButton(onClick = onRestart, modifier = Modifier.fillMaxWidth()) {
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
            "已读 ${read.coveredCount}/${read.totalItems} 条 · 留下 ${read.rounds.size} 段摘要",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!legacy && read.rounds.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                if (read.finalSummary.isNotBlank() && !read.needsFinalSummary) {
                    "压缩总摘要已生成 · ${read.finalSummary.length} 字"
                } else {
                    "压缩总摘要还未生成"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (read.running) {
            MoonlightLinearProgressIndicator(
                progress = {
                    if (read.totalItems == 0) 0f
                    else (read.coveredCount.toFloat() / read.totalItems.toFloat()).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (read.remainingBatches > 0) "正在读。可以随时停下，已经留下的分段摘要都会保存。"
                else "原文已经读完，正在把分段摘要合成压缩总摘要。可以随时停下，已经留下的摘要都会保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!legacy && read.remainingBatches > 0) {
            Text(
                "还没读的大概还要 ${read.remainingBatches} 批，每批最多约 200 条、以 6 万字为上限；会请当前聊天模型来读，需要网络，也需要一点时间。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!legacy && read.needsFinalSummary) {
            Text(
                "原文都读完了。还要把留下的这些摘要再读一遍，写成一篇压缩总摘要。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!legacy && read.finalSummary.isNotBlank()) {
            Text(
                "从头读完了。以后有新出现的条目，这里会接着往后读，并在读完后重新合成总摘要。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (read.running) {
            MoonlightOutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text("先停下")
            }
        } else if (legacy) {
            MoonlightButton(
                onClick = onRestart,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("重新从头读")
            }
        } else {
            MoonlightButton(
                onClick = onStart,
                enabled = read.remainingBatches > 0 || read.needsFinalSummary,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    when {
                        read.remainingBatches > 0 && read.coveredCount > 0 -> "接着从头读"
                        read.remainingBatches > 0 -> "开始从头读"
                        read.finalSummary.isNotBlank() && !read.needsFinalSummary -> "已经从头读完"
                        else -> "生成压缩总摘要"
                    },
                )
            }
            if (read.coveredCount > 0 || read.rounds.isNotEmpty()) {
                MoonlightTextButtonCompat(
                    onClick = onRestart,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("重新从头读") }
            }
        }
        val message = read.message
        if (message != null) {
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
    round: HeartbeatSelfReadRoundUi,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
        shape = RoundedCornerShape(20.dp),
        color = tokens.CardBg,
        contentColor = tokens.Ink,
        border = BorderStroke(1.dp, tokens.CardBorder),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "第 ${round.round} ${if (round.incremental) "轮" else "段"}",
                    style = MaterialTheme.typography.titleSmall,
                )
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
private fun BeatCard(beat: HeartbeatBeatItem) {
    val outcome = HeartbeatTimeline.outcomeLabel(beat.outcome)
    val tokens = HeartbeatTimelineTokens
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = tokens.CardBg,
        contentColor = tokens.Ink,
        border = BorderStroke(1.dp, tokens.CardBorder),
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
