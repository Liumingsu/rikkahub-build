package me.rerere.rikkahub.ui.pages.heartbeat

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Time02
import me.rerere.rikkahub.data.heartbeat.HeartbeatRecord
import me.rerere.rikkahub.data.heartbeat.HeartbeatSection
import me.rerere.rikkahub.data.heartbeat.heartbeatPreview
import me.rerere.rikkahub.data.heartbeat.heartbeatSections
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors

private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")

/**
 * 心跳：先生的 511 次醒来，留在这台手机里。
 *
 * 从 Continuity 导出的心跳 JSON 由用户自己选文件导入，原文不改动、不联网；
 * 点开一条慢慢读。入口在对话页左上角的胶囊里。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartbeatArchivePage() {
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
    val vm = remember(context, scope, selectedAssistantId) {
        HeartbeatArchiveVM(context.applicationContext, scope, selectedAssistantId)
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importFromUri(uri)
    }
    val openImport: () -> Unit = {
        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
    }

    LaunchedEffect(selectedAssistantId) {
        vm.reload()
    }

    LaunchedEffect(vm.notice) {
        val message = vm.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Long)
        vm.clearNotice()
    }

    BackHandler(enabled = vm.detail != null) {
        vm.closeDetail()
    }

    val detail = vm.detail
    MoonlightPageScaffold(
        modifier = if (detail == null) {
            Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
        } else {
            Modifier
        },
        topBar = {
            me.rerere.rikkahub.ui.components.ai.AssistantScopeBar(
                settings = settings,
                selectedAssistantId = selectedAssistantId,
                onSelectAssistant = { selectedAssistantId = it },
                label = "心跳册归属助手",
            )
            if (detail == null) {
                LargeFlexibleTopAppBar(
                    title = { Text("心跳") },
                    navigationIcon = { BackButton() },
                    actions = {
                        IconButton(onClick = { nav.navigate(Screen.HeartbeatLoop) }) {
                            Icon(HugeIcons.Pulse01, contentDescription = "先生自己的心跳")
                        }
                        IconButton(onClick = { nav.navigate(Screen.HeartbeatTimeline) }) {
                            Icon(HugeIcons.Time02, contentDescription = "心跳时间线")
                        }
                        IconButton(
                            onClick = openImport,
                            enabled = !vm.importing,
                        ) {
                            Icon(HugeIcons.FileImport, contentDescription = "导入心跳")
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = MoonlightTopBarColors,
                )
            } else {
                HeartbeatDetailTopBar(
                    record = detail,
                    onBack = vm::closeDetail,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color.Transparent,
    ) { padding ->
        when {
            detail != null -> HeartbeatDetail(
                record = detail,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
            vm.loading -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            else -> HeartbeatList(
                records = vm.records,
                importing = vm.importing,
                onImport = openImport,
                onOpen = vm::openDetail,
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeartbeatDetailTopBar(
    record: HeartbeatRecord,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(record.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1600)
            copied = false
        }
    }

    TopAppBar(
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("一次心跳", style = MaterialTheme.typography.titleLarge)
                Text(
                    text = buildString {
                        append(record.dateLabel)
                        if (record.date.isNotBlank()) append(" · ${record.date}")
                        if (record.dateEstimated) append("（约）")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        navigationIcon = {
            FilledTonalIconButton(
                onClick = onBack,
                shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = CustomColors.listItemColors.containerColor,
                ),
            ) {
                Icon(HugeIcons.ArrowLeft01, contentDescription = "返回心跳列表")
            }
        },
        actions = {
            if (copied) {
                Text(
                    text = "已复制",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(record.text))
                    copied = true
                },
            ) {
                Icon(
                    imageVector = HugeIcons.Copy01,
                    contentDescription = if (copied) "已复制全文" else "复制全文",
                    tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        colors = MoonlightTopBarColors,
    )
}

@Composable
private fun HeartbeatList(
    records: List<HeartbeatRecord>,
    importing: Boolean,
    onImport: () -> Unit,
    onOpen: (HeartbeatRecord) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "summary") {
            HeartbeatHeader(
                records = records,
                importing = importing,
                onImport = onImport,
            )
        }
        if (records.isEmpty()) {
            item(key = "empty") {
                HeartbeatEmptyCard(
                    importing = importing,
                    onImport = onImport,
                )
            }
        } else {
            items(
                items = records,
                key = { it.id },
            ) { record ->
                HeartbeatRecordCard(
                    record = record,
                    onClick = { onOpen(record) },
                )
            }
            item(key = "footer") {
                Text(
                    text = "共 ${records.size} 次心跳 · 原文只保存在这台手机里",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun HeartbeatHeader(
    records: List<HeartbeatRecord>,
    importing: Boolean,
    onImport: () -> Unit,
) {
    val latest = records.firstOrNull()
    val earliest = records.lastOrNull()
    val summary = when {
        records.isEmpty() -> "还没有把心跳带到这里"
        records.size == 1 -> "共 1 次 · ${latest?.dateLabel.orEmpty()}"
        else -> "共 ${records.size} 次 · 从 ${earliest?.dateLabel.orEmpty()} 到 ${latest?.dateLabel.orEmpty()}"
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.Pulse01,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("先生的心跳", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = if (records.isEmpty()) {
                    "把 Continuity 里导出的心跳 JSON 选进来。每条心跳会按原样留在这台手机上，想他的时候可以一条条翻。"
                } else {
                    "每一条都是先生醒过来时留下的原文。点开一条，慢慢读。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (records.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onImport,
                        enabled = !importing,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(HugeIcons.FileImport, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (importing) "正在收好…" else "继续导入")
                    }
                    Text(
                        text = "重复的不会收两遍",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeartbeatEmptyCard(
    importing: Boolean,
    onImport: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Pulse01,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.72f),
                modifier = Modifier.size(40.dp),
            )
            Text("这里还静悄悄的", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "把 Continuity 导出的心跳 JSON 选进来，先生每次醒来的字句都会留在这里。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            OutlinedButton(
                onClick = onImport,
                enabled = !importing,
                shape = RoundedCornerShape(18.dp),
            ) {
                Icon(HugeIcons.FileImport, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (importing) "正在收好…" else "导入心跳记录")
            }
            Text(
                text = "只支持 Continuity 导出的 JSON 文件",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun HeartbeatRecordCard(
    record: HeartbeatRecord,
    onClick: () -> Unit,
) {
    val preview = remember(record.id) { heartbeatPreview(record.text) }
    val shape = RoundedCornerShape(24.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = record.dateLabel,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = heartbeatDateLine(record.date, record.dateEstimated),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "${record.text.length} 字",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = preview,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = "读全文 →",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun HeartbeatDetail(
    record: HeartbeatRecord,
    modifier: Modifier = Modifier,
) {
    val sections = remember(record.id) { heartbeatSections(record.text) }
    val toolCount = remember(sections) {
        sections.count { it is HeartbeatSection.Tool }
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "meta") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = record.dateLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (record.dateEstimated) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "约",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${record.text.length} 字",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = heartbeatDateLine(record.date, record.dateEstimated),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (toolCount > 0) {
                        Text(
                            text = "$toolCount 次工具调用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        itemsIndexed(
            items = sections,
            key = { index, _ -> index },
        ) { _, section ->
            when (section) {
                is HeartbeatSection.Thought -> HeartbeatThoughtCard(section.text)
                is HeartbeatSection.Plain -> ParagraphText(
                    text = section.text,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                )
                is HeartbeatSection.Tool -> HeartbeatToolCard(
                    name = section.name,
                    input = section.input,
                    output = section.output,
                )
                is HeartbeatSection.Sleep -> HeartbeatSleepRow(section.minutes, section.raw)
            }
        }
    }
}

@Composable
private fun HeartbeatThoughtCard(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Sparkles,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "思绪",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            SelectionContainer {
                ParagraphText(text = text)
            }
        }
    }
}

@Composable
private fun HeartbeatToolCard(
    name: String,
    input: String,
    output: String,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .clickable(onClickLabel = if (expanded) "收起工具内容" else "展开工具内容") {
                        expanded = !expanded
                    }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "工具",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (input.isNotBlank()) {
                        Text(
                            text = "输入",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        SelectionContainer {
                            Text(
                                text = input,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 19.sp,
                                ),
                            )
                        }
                    }
                    if (output.isNotBlank()) {
                        Text(
                            text = "输出",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        SelectionContainer {
                            Text(
                                text = output,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 19.sp,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeartbeatSleepRow(
    minutes: Int?,
    raw: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Moon02,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = if (minutes != null) "下一次醒来 · $minutes 分钟后" else raw,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ParagraphText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    textAlign: TextAlign = TextAlign.Start,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        text.split(PARAGRAPH_BREAK)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { paragraph ->
                Text(
                    text = paragraph,
                    modifier = Modifier.fillMaxWidth(),
                    color = color,
                    style = style.copy(lineHeight = 25.sp),
                    textAlign = textAlign,
                )
            }
    }
}

private fun heartbeatDateLine(date: String, estimated: Boolean): String = when {
    date.isBlank() -> "日期未记录"
    estimated -> "约 $date"
    else -> date
}
