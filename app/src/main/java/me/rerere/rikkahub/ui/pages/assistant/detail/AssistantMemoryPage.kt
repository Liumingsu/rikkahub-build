package me.rerere.rikkahub.ui.pages.assistant.detail

import android.content.ClipData
import android.text.format.DateUtils
import androidx.annotation.StringRes
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Settings03
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import me.rerere.rikkahub.data.memory.PreferenceNote
import me.rerere.rikkahub.data.memory.PreferenceNotes
import me.rerere.rikkahub.data.memory.MemoryConflict
import me.rerere.rikkahub.data.memory.TrashedMemory
import me.rerere.rikkahub.data.memory.UnresolvedItem
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.AutoRecallLog
import me.rerere.rikkahub.data.ai.AutoRecallMode
import me.rerere.rikkahub.data.ai.AutoRecallRecord
import me.rerere.rikkahub.data.ai.MemoryConsolidationStatus
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.groupByDirectory
import me.rerere.rikkahub.data.model.memoryTitleOf
import kotlinx.coroutines.launch
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.memory.resultText
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// 记忆文件放第一页：从侧边栏的整理入口进来时能直接看到整理状态
private enum class MemoryTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int? = null,
    private val hardLabel: String = "",
) : PagerTab {
    FILES(HugeIcons.Brain02, labelRes = R.string.assistant_page_manage_memory_title),
    UNRESOLVED(HugeIcons.Brain02, hardLabel = "未解决"),
    TRASH(HugeIcons.Delete01, hardLabel = "回收站"),
    SETTINGS(HugeIcons.Settings03, labelRes = R.string.settings);

    override val label: String
        @Composable get() = labelRes?.let { stringResource(it) } ?: hardLabel
}

@Composable
fun AssistantMemoryPage(id: String) {
    val vm: AssistantDetailVM = koinViewModel(
        parameters = {
            parametersOf(id)
        }
    )
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val memories by vm.memories.collectAsStateWithLifecycle()
    val consolidation by vm.memoryConsolidation.collectAsStateWithLifecycle()
    val trash by vm.trash.collectAsStateWithLifecycle()
    val unresolved by vm.unresolved.collectAsStateWithLifecycle()
    val conflicts by vm.conflicts.collectAsStateWithLifecycle()
    var showAddUnresolvedDialog by remember { mutableStateOf(false) }
    val navController = LocalNavController.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val pagerState = rememberPagerState { MemoryTab.entries.size }
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage, assistant.useGlobalMemory) {
        if (MemoryTab.entries[pagerState.currentPage] == MemoryTab.TRASH) {
            vm.refreshTrash()
        }
    }

    LaunchedEffect(memories) {
        vm.refreshConflicts()
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(stringResource(R.string.assistant_page_tab_memory))
                },
                navigationIcon = {
                    BackButton()
                },
                actions = {
                    when (MemoryTab.entries[pagerState.currentPage]) {
                        MemoryTab.FILES -> Row {
                            IconButton(onClick = { navController.navigate(Screen.MemoryLibrary(vm.memoryId)) }) {
                                Icon(HugeIcons.GridView, contentDescription = "记忆库卡片")
                            }
                            IconButton(onClick = { navController.navigate(Screen.MemoryFile(vm.memoryId, null)) }) {
                                Icon(HugeIcons.Add01, contentDescription = stringResource(R.string.add))
                            }
                        }

                        MemoryTab.UNRESOLVED -> IconButton(onClick = { showAddUnresolvedDialog = true }) {
                            Icon(HugeIcons.Add01, contentDescription = stringResource(R.string.add))
                        }

                        else -> {}
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            PagerTabs(
                pagerState = pagerState,
                tabs = MemoryTab.entries,
                modifier = Modifier.padding(bottom = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (MemoryTab.entries[page]) {
                    MemoryTab.FILES -> MemoryFilesTab(
                        memories = memories,
                        conflicts = conflicts,
                        onResolveConflict = { conflict, status -> vm.resolveConflict(conflict, status) },
                        consolidation = consolidation.takeIf { assistant.enableMemory },
                        onOrganizeMemory = { vm.organizeMemory() },
                        onOpenMemory = { path -> navController.navigate(Screen.MemoryFile(vm.memoryId, path)) },
                        onDeleteMemory = { vm.deleteMemory(it) },
                        onOpenSettings = {
                            scope.launch { pagerState.animateScrollToPage(MemoryTab.SETTINGS.ordinal) }
                        },
                    )

                    MemoryTab.UNRESOLVED -> UnresolvedTab(
                        items = unresolved,
                        onToggle = { vm.toggleUnresolved(it) },
                        onDelete = { vm.removeUnresolved(it) },
                    )

                    MemoryTab.TRASH -> TrashTab(
                        items = trash,
                        onRestore = { vm.restoreTrashed(it) },
                        onDelete = { vm.removeTrashed(it) },
                    )

                    MemoryTab.SETTINGS -> MemorySettingsTab(
                        assistant = assistant,
                        onUpdateAssistant = { vm.update(it) },
                    )
                }
            }
        }
    }

    if (showAddUnresolvedDialog) {
        AddUnresolvedDialog(
            onDismiss = { showAddUnresolvedDialog = false },
            onConfirm = { title, detail ->
                vm.addUnresolved(title, detail)
                showAddUnresolvedDialog = false
            },
        )
    }
}

@Composable
private fun MemorySettingsTab(
    assistant: Assistant,
    onUpdateAssistant: (Assistant) -> Unit,
) {
    var showTimeReminderIntervalDialog by remember(assistant.id) { mutableStateOf(false) }
    var timeReminderIntervalInput by remember(assistant.id) { mutableStateOf("") }
    var showAutoRecallLogDialog by remember { mutableStateOf(false) }
    var autoRecallRecords by remember {
        mutableStateOf<List<AutoRecallRecord>>(AutoRecallLog.recent())
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        autoRecallRecords = AutoRecallLog.load()
    }

    if (showTimeReminderIntervalDialog) {
        val interval = timeReminderIntervalInput.toIntOrNull()?.takeIf { it > 0 }
        AlertDialog(
            onDismissRequest = { showTimeReminderIntervalDialog = false },
            title = { Text(stringResource(R.string.assistant_page_time_reminder_interval)) },
            text = {
                TextField(
                    value = timeReminderIntervalInput,
                    onValueChange = { timeReminderIntervalInput = it },
                    label = { Text(stringResource(R.string.assistant_page_time_reminder_interval_label)) },
                    supportingText = { Text(stringResource(R.string.assistant_page_time_reminder_interval_hint)) },
                    isError = interval == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = interval != null,
                    onClick = {
                        interval?.let {
                            onUpdateAssistant(assistant.copy(timeReminderIntervalMinutes = it))
                        }
                        showTimeReminderIntervalDialog = false
                    },
                ) {
                    Text(stringResource(R.string.assistant_page_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimeReminderIntervalDialog = false }) {
                    Text(stringResource(R.string.assistant_page_cancel))
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CardGroup {
            switchItem(
                checked = assistant.enableMemory,
                onCheckedChange = {
                    onUpdateAssistant(
                        assistant.copy(
                            enableMemory = it
                        )
                    )
                },
                supportingContent = { Text(stringResource(R.string.assistant_page_memory_desc)) },
                headlineContent = { Text(stringResource(R.string.assistant_page_memory)) },
            )
            switchItem(
                checked = assistant.useGlobalMemory,
                onCheckedChange = {
                    onUpdateAssistant(
                        assistant.copy(
                            useGlobalMemory = it
                        )
                    )
                },
                enabled = assistant.enableMemory,
                supportingContent = { Text(stringResource(R.string.assistant_page_global_memory_desc)) },
                headlineContent = { Text(stringResource(R.string.assistant_page_global_memory)) },
            )
            switchItem(
                checked = assistant.autoConsolidateMemory,
                onCheckedChange = {
                    onUpdateAssistant(
                        assistant.copy(
                            autoConsolidateMemory = it
                        )
                    )
                },
                enabled = assistant.enableMemory,
                supportingContent = { Text(stringResource(R.string.assistant_page_memory_auto_dream_desc)) },
                headlineContent = { Text(stringResource(R.string.assistant_page_memory_auto_dream)) },
            )
            switchItem(
                checked = assistant.enableRecentChatsReference,
                onCheckedChange = {
                    onUpdateAssistant(
                        assistant.copy(
                            enableRecentChatsReference = it
                        )
                    )
                },
                supportingContent = { Text(stringResource(R.string.assistant_page_recent_chats_desc)) },
                headlineContent = { Text(stringResource(R.string.assistant_page_recent_chats)) },
            )
            switchItem(
                checked = assistant.enableNowCard,
                onCheckedChange = { onUpdateAssistant(assistant.copy(enableNowCard = it)) },
                enabled = assistant.enableMemory,
                supportingContent = { Text("每轮开头放「今天 / 最近状态 / 最近几条原话」；新开对话自动带上次原话") },
                headlineContent = { Text("现在状态卡片") },
            )
            switchItem(
                checked = assistant.enableNowCardClosing,
                onCheckedChange = { onUpdateAssistant(assistant.copy(enableNowCardClosing = it)) },
                enabled = assistant.enableMemory && assistant.enableNowCard,
                supportingContent = { Text("记忆提示词最后再提醒一次：以现在状态收尾，旧摘要过时不要当现状") },
                headlineContent = { Text("以现在状态收尾") },
            )
            // 自动召回：每轮发消息前后自动查记忆，不靠模型自己想起来调工具
            item(
                onClick = {
                    val next = when (assistant.autoRecallMode) {
                        AutoRecallMode.OFF -> AutoRecallMode.SHADOW
                        AutoRecallMode.SHADOW -> AutoRecallMode.ON
                        AutoRecallMode.ON -> AutoRecallMode.OFF
                    }
                    onUpdateAssistant(assistant.copy(autoRecallMode = next))
                },
                headlineContent = { Text("自动召回") },
                supportingContent = {
                    Text(
                        when (assistant.autoRecallMode) {
                            AutoRecallMode.OFF -> "关：每轮不自动查记忆"
                            AutoRecallMode.SHADOW -> "影子：每轮查一遍只记日志，不放进对话"
                            AutoRecallMode.ON -> "开：每轮自动把查到的记忆放进对话"
                        }
                    )
                },
                trailingContent = {
                    Text(
                        when (assistant.autoRecallMode) {
                            AutoRecallMode.OFF -> "关"
                            AutoRecallMode.SHADOW -> "影子"
                            AutoRecallMode.ON -> "开"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
            )
            // 每轮召回节律：条数 / 冷却 / 寒暄不翻库
            item(
                onClick = {
                    val current = assistant.autoRecallMaxEntries.coerceIn(1, 3)
                    onUpdateAssistant(assistant.copy(autoRecallMaxEntries = if (current >= 3) 1 else current + 1))
                },
                headlineContent = { Text("每轮最多召回几条") },
                supportingContent = { Text("默认 3 条，可在 1–3 之间切换；每轮只注入这么多，避免一次塞太多") },
                trailingContent = {
                    Text(
                        "${assistant.autoRecallMaxEntries.coerceIn(1, 3)} 条",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
            )
            item(
                onClick = {
                    val cycles = listOf(0, 1, 3, 6, 12, 24)
                    val index = cycles.indexOf(assistant.autoRecallCooldownHours.coerceAtLeast(0))
                    val next = if (index < 0) 0 else cycles[(index + 1) % cycles.size]
                    onUpdateAssistant(assistant.copy(autoRecallCooldownHours = next))
                },
                headlineContent = { Text("同一条记忆冷却") },
                supportingContent = { Text("同一条在几小时内不再重复召回；0 = 不冷却") },
                trailingContent = {
                    Text(
                        if (assistant.autoRecallCooldownHours <= 0) "不冷却" else "${assistant.autoRecallCooldownHours} 小时",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
            )
            switchItem(
                checked = assistant.autoRecallSkipGreeting,
                onCheckedChange = { onUpdateAssistant(assistant.copy(autoRecallSkipGreeting = it)) },
                supportingContent = { Text("「早安」「在吗」这类短句这轮不翻记忆库，省一次查询") },
                headlineContent = { Text("寒暄/短句不翻库") },
            )
            // 应用内查看自动召回记录（点开可滚动、可复制）
            item(
                onClick = {
                    showAutoRecallLogDialog = true
                    scope.launch { autoRecallRecords = AutoRecallLog.load() }
                },
                headlineContent = { Text("自动召回记录（最近 ${autoRecallRecords.size} 条）") },
                supportingContent = { Text("看每轮自动召回查了什么、有没有放进对话") },
            )
        }

        CardGroup {
            switchItem(
                checked = assistant.enableTimeReminder,
                onCheckedChange = {
                    onUpdateAssistant(
                        assistant.copy(
                            enableTimeReminder = it
                        )
                    )
                },
                supportingContent = { Text(stringResource(R.string.assistant_page_time_reminder_desc)) },
                headlineContent = { Text(stringResource(R.string.assistant_page_time_reminder)) },
            )
            if (assistant.enableTimeReminder) {
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_page_time_reminder_interval)) },
                    supportingContent = { Text(stringResource(R.string.assistant_page_time_reminder_interval_desc)) },
                    trailingContent = {
                        Text(
                            text = stringResource(
                                R.string.assistant_page_time_reminder_interval_value,
                                assistant.timeReminderIntervalMinutes
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    onClick = {
                        timeReminderIntervalInput = assistant.timeReminderIntervalMinutes.toString()
                        showTimeReminderIntervalDialog = true
                    },
                )
            }
        }
    }

    if (showAutoRecallLogDialog) {
        AlertDialog(
            onDismissRequest = { showAutoRecallLogDialog = false },
            title = { Text("自动召回记录（最近 ${autoRecallRecords.size} 条）") },
            text = {
                if (autoRecallRecords.isEmpty()) {
                    Text("还没有记录")
                } else {
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = autoRecallLogText(autoRecallRecords),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (autoRecallRecords.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            val text = autoRecallLogText(autoRecallRecords)
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("自动召回记录", text))
                                )
                            }
                        }
                    ) {
                        Text("复制全部")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showAutoRecallLogDialog = false }) {
                    Text("关闭")
                }
            },
        )
    }
}

@Composable
private fun PreferenceNotesCard(notes: List<PreferenceNote>) {
    CardGroup(title = { Text("喜好便签（来自她的原话）") }) {
        formItem {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val likes = notes.filterNot { it.avoid }
                val avoids = notes.filter { it.avoid }
                if (likes.isNotEmpty()) {
                    Text("喜欢：${likes.joinToString("、") { it.keyword }}")
                }
                if (avoids.isNotEmpty()) {
                    Text("雷区：${avoids.joinToString("、") { it.keyword }}")
                }
            }
        }
    }
}

/** 记忆冲突：把旧说法和新说法摆在一起，让用户挑一个或者两条都留。 */
@Composable
private fun MemoryConflictsCard(
    conflicts: List<MemoryConflict>,
    onResolve: (MemoryConflict, String) -> Unit,
) {
    val open = conflicts.filter { it.isOpen }
    val resolved = conflicts.filterNot { it.isOpen }
    CardGroup(title = { Text("记忆冲突（待确认 ${open.size} 条）") }) {
        open.forEach { conflict ->
            item(
                headlineContent = {
                    Text("这条记忆和之前说的有出入", maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "旧（${conflict.olderPath}）：${conflict.olderStatement}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "新（${conflict.newerPath}）：${conflict.newerStatement}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (conflict.reason.isNotBlank()) {
                            Text(
                                conflict.reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { onResolve(conflict, MemoryConflict.STATUS_NEWER) }) {
                                Text("以新的为准")
                            }
                            TextButton(onClick = { onResolve(conflict, MemoryConflict.STATUS_OLDER) }) {
                                Text("以旧的为准")
                            }
                            TextButton(onClick = { onResolve(conflict, MemoryConflict.STATUS_BOTH) }) {
                                Text("两条都留")
                            }
                        }
                    }
                },
            )
        }
        resolved.forEach { conflict ->
            item(
                headlineContent = { Text("已处理：${conflictResolutionLabel(conflict.status)}") },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "旧：${conflict.olderStatement}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "新：${conflict.newerStatement}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
            )
        }
    }
}

private fun conflictResolutionLabel(status: String): String = when (status) {
    MemoryConflict.STATUS_NEWER -> "以新的为准"
    MemoryConflict.STATUS_OLDER -> "以旧的为准"
    MemoryConflict.STATUS_BOTH -> "两条都留"
    else -> "还没确认"
}

@Composable
private fun AddUnresolvedDialog(
    onDismiss: () -> Unit,
    onConfirm: (title: String, detail: String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记一件还没结束的事") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    singleLine = true,
                    label = { Text("什么事（一句话）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = detail,
                    onValueChange = { detail = it },
                    label = { Text("细节（可选）") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = { onConfirm(title, detail) }) {
                Text("记下")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun UnresolvedTab(
    items: List<UnresolvedItem>,
    onToggle: (UnresolvedItem) -> Unit,
    onDelete: (UnresolvedItem) -> Unit,
) {
    if (items.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("还没有记下未解决的事", style = MaterialTheme.typography.titleMedium)
            Text(
                "点右上角 + 加一条：还没聊完的话题、约好的事、等着的答复",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val unresolvedCount = items.count { !it.resolved }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CardGroup(title = { Text("未解决（$unresolvedCount 件）") }) {
            items.forEach { entry ->
                item(
                    headlineContent = {
                        Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (entry.detail.isNotBlank()) {
                                Text(entry.detail, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            Text(
                                if (entry.resolved) "已解决" else "还没结束",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                    },
                    leadingContent = {
                        Checkbox(checked = entry.resolved, onCheckedChange = { onToggle(entry) })
                    },
                    trailingContent = {
                        IconButton(onClick = { onDelete(entry) }) {
                            Icon(HugeIcons.Delete01, contentDescription = stringResource(R.string.delete))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TrashTab(
    items: List<TrashedMemory>,
    onRestore: (TrashedMemory) -> Unit,
    onDelete: (TrashedMemory) -> Unit,
) {
    if (items.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("回收站是空的", style = MaterialTheme.typography.titleMedium)
            Text(
                "删掉的记忆会先放在这里，可以找回",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CardGroup(title = { Text("已删除的记忆（${items.size} 条）") }) {
            items.forEach { entry ->
                item(
                    headlineContent = {
                        Text(
                            memoryTitleOf(entry.path.substringAfterLast('/').removeSuffix(".md")).ifEmpty { entry.path },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(entry.path, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "删除于 ${relativeTimeOf(entry.deletedAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                            )
                        }
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { onRestore(entry) }) {
                                Text("找回")
                            }
                            IconButton(onClick = { onDelete(entry) }) {
                                Icon(HugeIcons.Delete01, contentDescription = "彻底删除")
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun MemoryFilesTab(
    memories: List<MemoryFile>,
    conflicts: List<MemoryConflict>,
    onResolveConflict: (MemoryConflict, String) -> Unit,
    // 为 null 时不显示整理入口
    consolidation: MemoryConsolidationStatus?,
    onOrganizeMemory: () -> Unit,
    onOpenMemory: (path: String) -> Unit,
    onDeleteMemory: (MemoryFile) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var pendingDeleteMemory by remember { mutableStateOf<MemoryFile?>(null) }
    val memoryGroups = remember(memories) { memories.groupByDirectory() }
    val preferenceNotes = remember(memories) { PreferenceNotes.extract(memories) }
    val openConflictPaths = remember(conflicts) {
        conflicts.filter { it.isOpen }.flatMap { listOf(it.olderPath, it.newerPath) }.toSet()
    }

    // 空列表不滚动，占位才能在剩余空间里居中
    if (memoryGroups.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (consolidation != null) {
                MemoryConsolidationSection(
                    status = consolidation,
                    onOrganize = onOrganizeMemory,
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                ExtensionEmptyState(
                    message = stringResource(R.string.assistant_page_memory_empty),
                    description = stringResource(
                        if (consolidation != null) {
                            R.string.assistant_page_memory_empty_hint
                        } else {
                            R.string.assistant_page_memory_empty_disabled_hint
                        }
                    ),
                    buttonText = stringResource(R.string.settings).takeIf { consolidation == null },
                    onAction = onOpenSettings,
                    icon = HugeIcons.Brain02,
                )
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (consolidation != null) {
            MemoryConsolidationSection(
                status = consolidation,
                onOrganize = onOrganizeMemory,
            )
        }

        if (preferenceNotes.isNotEmpty()) {
            PreferenceNotesCard(notes = preferenceNotes)
        }

        if (conflicts.isNotEmpty()) {
            MemoryConflictsCard(conflicts = conflicts, onResolve = onResolveConflict)
        }

        memoryGroups.fastForEach { (directory, files) ->
            CardGroup(
                title = { Text(memorySectionTitle(directory)) },
            ) {
                files.fastForEach { memory ->
                    item(
                        onClick = { onOpenMemory(memory.path) },
                        trailingContent = {
                            ItemActionMenu(
                                actions = listOf(
                                    ItemAction(
                                        text = stringResource(R.string.delete),
                                        icon = HugeIcons.Delete01,
                                        destructive = true,
                                        onClick = { pendingDeleteMemory = memory },
                                    ),
                                )
                            )
                        },
                        headlineContent = {
                            Text(
                                text = memory.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (memory.description.isNotEmpty()) {
                                    Text(
                                        text = memory.description,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        R.string.assistant_page_memory_updated_at,
                                        relativeTimeOf(memory.updatedAt),
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                                if (memory.path in openConflictPaths) {
                                    Text(
                                        text = "有冲突，待确认",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    RikkaConfirmDialog(
        show = pendingDeleteMemory != null,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.confirm),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            pendingDeleteMemory?.let(onDeleteMemory)
            pendingDeleteMemory = null
        },
        onDismiss = { pendingDeleteMemory = null },
        text = {
            Text(
                text = pendingDeleteMemory?.path.orEmpty(),
                maxLines = 8,
                overflow = TextOverflow.Ellipsis
            )
        }
    )
}

/** 后台整理的状态和手动入口 */
@Composable
private fun MemoryConsolidationSection(
    status: MemoryConsolidationStatus,
    onOrganize: () -> Unit,
) {
    val lastRun = status.lastRun
    CardGroup {
        item(
            headlineContent = { Text(stringResource(R.string.memory_dream_title)) },
            supportingContent = { Text(memoryConsolidationSummary(status)) },
            trailingContent = {
                if (status.running) {
                    ContainedLoadingIndicator(modifier = Modifier.size(32.dp))
                } else {
                    FilledTonalButton(onClick = onOrganize) {
                        Text(
                            stringResource(
                                if (lastRun?.error != null) {
                                    R.string.assistant_page_memory_dream_retry
                                } else {
                                    R.string.assistant_page_memory_dream_now
                                }
                            )
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun memoryConsolidationSummary(status: MemoryConsolidationStatus): String {
    val lastRun = status.lastRun
    return when {
        status.running -> stringResource(R.string.memory_dreaming)
        lastRun?.error != null -> lastRun.resultText()
        else -> listOfNotNull(
            status.pendingTurns.takeIf { it > 0 }?.let {
                stringResource(R.string.assistant_page_memory_dream_pending, it)
            },
            lastRun?.let { "${relativeTimeOf(it.finishedAt)}: ${it.resultText()} (${durationTextOf(it.duration)})" },
        ).joinToString("\n").ifEmpty { stringResource(R.string.assistant_page_memory_dream_hint) }
    }
}

// 按整秒显示成 "42s"、"1m 5s"
private fun durationTextOf(duration: Duration): String = duration.inWholeSeconds.coerceAtLeast(1).seconds.toString()

// 根目录下是 profile 和 preferences，都是关于用户本人的；记忆格式约定的几个目录有译名，其余的从目录名推
@Composable
private fun memorySectionTitle(directory: String): String = when (directory) {
    "/" -> stringResource(R.string.assistant_page_memory_section_you)
    "/topics" -> stringResource(R.string.assistant_page_memory_section_topics)
    "/areas" -> stringResource(R.string.assistant_page_memory_section_areas)
    "/people" -> stringResource(R.string.assistant_page_memory_section_people)
    else -> memoryTitleOf(directory.removePrefix("/"))
}

// 一周内显示"41 分钟前"这样的相对时间，更早的显示日期
private fun relativeTimeOf(time: Long): String = DateUtils.getRelativeTimeSpanString(
    time,
    System.currentTimeMillis(),
    DateUtils.MINUTE_IN_MILLIS,
    DateUtils.FORMAT_ABBREV_MONTH,
).toString()

/** 把自动召回记录拼成可复制的文本，按时间倒序。 */
private fun autoRecallLogText(records: List<AutoRecallRecord>): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    return records.sortedByDescending { it.time }.joinToString("\n\n") { record ->
        val time = formatter.format(Date(record.time))
        val modeLabel = when (record.mode) {
            AutoRecallMode.SHADOW.name -> "影子"
            AutoRecallMode.ON.name -> "开"
            else -> record.mode
        }
        val hits = if (record.hits.isEmpty()) {
            ""
        } else {
            "\n命中：" + record.hits.joinToString("\n") { hit ->
                val mark = if (hit.injected) "已注入" else "未注入"
                val why = if (hit.injected) "" else "（${hit.dropReason}）"
                "  $mark｜${hit.source}｜${hit.date}｜${hit.content}｜为什么：${hit.reason}$why"
            }
        }
        "时间：$time\n档位：$modeLabel\n查询：${record.query}\n结果：${record.block}$hits\n耗时：${record.ms} ms"
    }
}
