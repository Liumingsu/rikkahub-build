package me.rerere.rikkahub.ui.pages.heartbeat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.rememberHazeState
import me.rerere.rikkahub.ui.components.moonlight.moonlightGlass
import me.rerere.rikkahub.ui.components.moonlight.moonlightHazeBackground
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.heartbeat.HeartbeatSection
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimeline
import me.rerere.rikkahub.data.heartbeat.HeartbeatTimelineEntry
import me.rerere.rikkahub.data.heartbeat.TimelineSource
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.utils.getActivity

private val ExpandedIdsSaver = listSaver<Set<String>, String>(
    save = { it.toList() },
    restore = { it.toSet() },
)

private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")

/**
 * 心跳时间线：白色 + 月光紫，固定调色板，不随系统深浅主题切换。
 * 只读：无导入、无编辑、无删除入口；不画贯穿全页的竖线，不插独立日期标题。
 */
@Composable
fun HeartbeatTimelinePage() {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by rememberUserSettingsState()
    var selectedAssistantId by rememberSaveable {
        mutableStateOf(settings.assistants.firstOrNull { it.id == settings.assistantId }?.id
            ?: settings.assistants.firstOrNull()?.id
            ?: kotlin.uuid.Uuid.random())
    }
    val vm = remember(context, scope, selectedAssistantId) {
        HeartbeatTimelineVM(context.applicationContext, scope, selectedAssistantId)
    }
    val assistant = settings.assistants.firstOrNull { it.id == selectedAssistantId }
        ?: settings.assistants.firstOrNull() ?: me.rerere.rikkahub.data.model.Assistant()
    val assistantName = assistant.name.ifBlank { "助手" }
    val assistantAvatar = assistant.avatar
    val tokens = HeartbeatTimelineTokens

    var expandedIds by rememberSaveable(stateSaver = ExpandedIdsSaver) { mutableStateOf(emptySet<String>()) }
    val pageState = HeartbeatTimelinePresentation.pageState(vm.loading, vm.entries, vm.loadError)

    fun toggleId(id: String) {
        expandedIds = if (id in expandedIds) expandedIds - id else expandedIds + id
    }

    TimelineSystemBars()

    LaunchedEffect(selectedAssistantId) {
        vm.reload()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.reload()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hazeState = rememberHazeState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .moonlightHazeBackground(hazeState)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            me.rerere.rikkahub.ui.components.ai.AssistantScopeBar(
                settings = settings,
                selectedAssistantId = selectedAssistantId,
                onSelectAssistant = { selectedAssistantId = it },
                label = "时间线归属助手",
            )
            TimelineHeader(
                hazeState = hazeState,
                assistantName = assistantName,
                assistantAvatar = assistantAvatar,
                total = vm.entries.size,
                onBack = { nav.popBackStack() },
                onSettings = { nav.navigate(Screen.HeartbeatLoop) },
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (vm.partialCorrupt) {
                    item(key = "partial-corrupt") {
                        TimelineNotice("有部分记录未能读出")
                    }
                }
                if (vm.loadError != null && vm.entries.isNotEmpty()) {
                    item(key = "load-error-banner") {
                        TimelineNotice(vm.loadError ?: "心跳时间线读取失败")
                    }
                }
                when (pageState) {
                    HeartbeatTimelinePresentation.PageState.LOADING -> {
                        item(key = "loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = tokens.Accent, strokeWidth = 2.dp)
                            }
                        }
                    }
                    HeartbeatTimelinePresentation.PageState.ERROR -> {
                        item(key = "load-error") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = vm.loadError ?: "心跳时间线读取失败",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.Ink,
                                )
                                OutlinedButton(
                                    onClick = { vm.reload() },
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.AccentInk),
                                    border = BorderStroke(1.dp, tokens.PillBorder),
                                ) { Text("再看一次") }
                            }
                        }
                    }
                    HeartbeatTimelinePresentation.PageState.EMPTY -> {
                        item(key = "empty") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(
                                    text = "这里还没有心跳。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.Ink,
                                )
                                OutlinedButton(
                                    onClick = { nav.navigate(Screen.HeartbeatLog) },
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.AccentInk),
                                    border = BorderStroke(1.dp, tokens.PillBorder),
                                ) { Text("去旧心跳页") }
                            }
                        }
                    }
                    HeartbeatTimelinePresentation.PageState.CONTENT -> {
                        items(items = vm.entries, key = { it.stableId }) { entry ->
                            TimelineEntryCard(
                                entry = entry,
                                expanded = entry.stableId in expandedIds,
                                expandedSectionKeys = expandedIds,
                                onToggleCard = { toggleId(entry.stableId) },
                                onToggleSection = { key -> toggleId(key) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 心跳浅底页面（时间线 / 心跳设置）让状态栏与导航栏图标保持深色；离开时恢复 App 原主题设置。 */
@Composable
internal fun TimelineSystemBars() {
    val view = LocalView.current
    val activity = view.context.getActivity()
    if (view.isInEditMode || activity == null) return
    DisposableEffect(view, activity) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val previousStatus = controller.isAppearanceLightStatusBars
        val previousNavigation = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = true
        controller.isAppearanceLightNavigationBars = true
        onDispose {
            controller.isAppearanceLightStatusBars = previousStatus
            controller.isAppearanceLightNavigationBars = previousNavigation
        }
    }
}

@Composable
private fun TimelineNotice(text: String) {
    val tokens = HeartbeatTimelineTokens
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tokens.AccentInk,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.PillBg)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

@Composable
private fun TimelineHeader(
    hazeState: HazeState,
    assistantName: String,
    assistantAvatar: Avatar,
    total: Int,
    onBack: () -> Unit,
    onSettings: () -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .moonlightGlass(hazeState = hazeState, shape = androidx.compose.foundation.shape.RoundedCornerShape(0.dp, 0.dp, 24.dp, 24.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(tokens.Accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                UIAvatar(
                    name = assistantName,
                    value = assistantAvatar,
                    modifier = Modifier.size(56.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = assistantName,
                style = MaterialTheme.typography.titleMedium,
                color = tokens.HeadInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$total 条",
                style = MaterialTheme.typography.labelSmall,
                color = tokens.AccentInk,
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(48.dp)
                .clip(CircleShape)
                .background(Color(0x99FFFFFF))
                .clickable(onClick = onSettings, onClickLabel = "心跳设置"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.Settings02,
                contentDescription = "心跳设置",
                tint = tokens.HeadInk,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun TimelineEntryCard(
    entry: HeartbeatTimelineEntry,
    expanded: Boolean,
    expandedSectionKeys: Set<String>,
    onToggleCard: () -> Unit,
    onToggleSection: (String) -> Unit,
) {
    val tokens = HeartbeatTimelineTokens
    val isLegacy = entry.source == TimelineSource.LEGACY
    // Continuity 式行内流：没有整张卡片的边框和底色，只用细线把一次次心跳隔开。
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = if (expanded) "收起这条心跳" else "展开这条心跳", onClick = onToggleCard)
                .padding(horizontal = 4.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(tokens.Accent),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = entry.dateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.HeadInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                SourcePill(isLegacy = isLegacy)
                entry.outcome?.let {
                    Spacer(Modifier.width(6.dp))
                    OutcomePill(outcome = it)
                }
            }
            if (!expanded) {
                Spacer(Modifier.height(8.dp))
                HeartbeatTimelinePresentation.summaryRows(entry).take(4).forEach { row ->
                    Text(
                        text = buildAnnotatedString {
                            append("›")
                            row.label?.let { label ->
                                append(" ")
                                withStyle(
                                    SpanStyle(
                                        color = tokens.AccentInk,
                                        fontWeight = FontWeight.Medium,
                                    )
                                ) {
                                    append(label)
                                }
                            }
                            if (row.preview.isNotBlank()) {
                                append(" ")
                                withStyle(SpanStyle(color = tokens.Ink)) {
                                    append(row.preview)
                                }
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().height(36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowDown01,
                        contentDescription = "展开",
                        tint = tokens.ArrowInk,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isLegacy) {
                    LegacySections(entry, expandedSectionKeys, onToggleSection)
                } else {
                    LoopSections(entry)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(onClickLabel = "收起这条心跳", onClick = onToggleCard),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text("收起", style = MaterialTheme.typography.labelSmall, color = tokens.AccentInk)
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = HugeIcons.ArrowUp01,
                        contentDescription = "收起",
                        tint = tokens.ArrowInk,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .height(1.dp)
                .background(tokens.Divider),
        )
    }
}

/** 旧心跳分段按 Continuity 式行内流排版：主题色标签 + 默认色预览/正文，不再给每个 section 铺圆角底色。 */
@Composable
private fun LegacySections(
    entry: HeartbeatTimelineEntry,
    expandedSectionKeys: Set<String>,
    onToggleSection: (String) -> Unit,
) {
    // Continuity 式密集行：Thinking/工具行之间不再额外留 6dp；每个可点行只保留 28dp 高。
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        entry.sections.forEachIndexed { index, section ->
            when (section) {
                is HeartbeatSection.Thought -> {
                    val key = HeartbeatTimelinePresentation.sectionKey(entry, "thought", index)
                    val open = key in expandedSectionKeys
                    SectionToggleRow(
                        label = "Thinking",
                        preview = section.text.lines().firstOrNull { it.isNotBlank() }.orEmpty().trim(),
                        expanded = open,
                        onClick = { onToggleSection(key) },
                    )
                    if (open) {
                        SectionBody {
                            SelectionContainer { TimelineParagraph(section.text) }
                        }
                    }
                }
                is HeartbeatSection.Plain -> TimelineParagraph(section.text)
                is HeartbeatSection.Tool -> {
                    val key = HeartbeatTimelinePresentation.sectionKey(entry, "tool", index)
                    val open = key in expandedSectionKeys
                    SectionToggleRow(
                        label = section.name.ifBlank { "工具" },
                        preview = toolPreview(section.input, section.output),
                        expanded = open,
                        onClick = { onToggleSection(key) },
                        monospaceLabel = true,
                    )
                    if (open) {
                        SectionBody {
                            if (section.input.isNotBlank()) {
                                Text("输入", style = MaterialTheme.typography.labelSmall, color = HeartbeatTimelineTokens.AccentInk)
                                SelectionContainer { TimelineMonospace(section.input) }
                            }
                            if (section.output.isNotBlank()) {
                                Text("输出", style = MaterialTheme.typography.labelSmall, color = HeartbeatTimelineTokens.AccentInk)
                                SelectionContainer { TimelineMonospace(section.output) }
                            }
                        }
                    }
                }
                is HeartbeatSection.Sleep -> TimelineSleepRow(HeartbeatTimelinePresentation.sleepSummary(section))
            }
        }
    }
}

/** 新心跳：outcome 胶囊在卡片头部，正文展示剥离 sleep 标记后的 message / note 与间隔胶囊。 */
@Composable
private fun LoopSections(entry: HeartbeatTimelineEntry) {
    val tokens = HeartbeatTimelineTokens
    val cleanMessage = HeartbeatTimelinePresentation.loopCleanMessage(entry)
    val note = entry.note.trim()
    val bodyParts = buildList {
        if (cleanMessage.isNotBlank()) add(cleanMessage)
        if (note.isNotBlank() && note != cleanMessage) add(note)
    }.distinct()

    HeartbeatTimelinePresentation.intervalLabel(entry)?.let { label ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.LoopDotBg)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Moon02,
                contentDescription = null,
                tint = tokens.AccentInk,
                modifier = Modifier.size(16.dp),
            )
            Text(label, style = MaterialTheme.typography.labelSmall, color = tokens.AccentInk)
        }
    }
    if (bodyParts.isEmpty()) {
        Text(
            text = "这次没有留下文字",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.Ink,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    } else {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                bodyParts.forEach { TimelineParagraph(it) }
            }
        }
    }
    val model = entry.modelName.trim()
    if (model.isNotBlank()) {
        Text(
            text = "当时的模型 · $model",
            style = MaterialTheme.typography.labelSmall,
            color = tokens.AccentInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionToggleRow(
    label: String,
    preview: String,
    expanded: Boolean,
    onClick: () -> Unit,
    monospaceLabel: Boolean = false,
) {
    val tokens = HeartbeatTimelineTokens
    val labelStyle = if (monospaceLabel) {
        MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
        )
    } else {
        MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 28.dp)
            .clickable(onClickLabel = if (expanded) "收起$label" else "展开$label", onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (expanded) HugeIcons.ArrowDown01 else HugeIcons.ArrowRight01,
            contentDescription = null,
            tint = tokens.ArrowInk,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = labelStyle,
            color = tokens.AccentInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!expanded && preview.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = preview,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Continuity 式展开正文：只留一根细导线 + 向右缩进，不铺底色；Thinking 正文与工具输入输出共用。 */
@Composable
private fun SectionBody(content: @Composable () -> Unit) {
    val tokens = HeartbeatTimelineTokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 7.dp, bottom = 4.dp)
            .drawBehind {
                val x = 0.5.dp.toPx()
                drawLine(
                    color = tokens.Divider,
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
            }
            .padding(start = 15.dp, end = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

/** 工具折叠预览：输入优先、没有输入时退回输出；多行压成一行，交给单行省略处理。 */
private fun toolPreview(input: String, output: String): String {
    fun flatten(text: String): String = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .take(160)
    return flatten(input).ifBlank { flatten(output) }
}

@Composable
private fun TimelineSleepRow(label: String) {
    val tokens = HeartbeatTimelineTokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.LoopDotBg)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Moon02,
            contentDescription = null,
            tint = tokens.AccentInk,
            modifier = Modifier.size(16.dp),
        )
        Text(label, style = MaterialTheme.typography.labelSmall, color = tokens.AccentInk)
    }
}

@Composable
private fun TimelineParagraph(text: String) {
    val tokens = HeartbeatTimelineTokens
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        text.split(PARAGRAPH_BREAK)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { paragraph ->
                Text(
                    text = paragraph,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 25.sp),
                    color = tokens.Ink,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
    }
}

@Composable
private fun TimelineMonospace(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, lineHeight = 19.sp),
        color = HeartbeatTimelineTokens.Ink,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}

@Composable
private fun SourcePill(isLegacy: Boolean) {
    val tokens = HeartbeatTimelineTokens
    Text(
        text = if (isLegacy) "旧心跳" else "新心跳",
        style = MaterialTheme.typography.labelSmall,
        color = if (isLegacy) tokens.LegacyDotInk else tokens.AccentInk,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (isLegacy) tokens.LegacyDotBg else tokens.PillBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun OutcomePill(outcome: String) {
    val tokens = HeartbeatTimelineTokens
    Text(
        text = HeartbeatTimeline.outcomeLabel(outcome),
        style = MaterialTheme.typography.labelSmall,
        color = tokens.AccentInk,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.PillBg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}
