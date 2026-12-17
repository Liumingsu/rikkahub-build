package me.rerere.rikkahub.ui.pages.memory

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.ChartScatter
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.archive.EmotionTagger
import me.rerere.rikkahub.data.memory.ApproveResult
import me.rerere.rikkahub.data.memory.DecayConfig
import me.rerere.rikkahub.data.memory.MemoryLayer
import me.rerere.rikkahub.data.memory.MemoryLifecycle
import me.rerere.rikkahub.data.memory.MemoryTrack
import me.rerere.rikkahub.data.memory.PendingMemory
import me.rerere.rikkahub.data.memory.PromptMeta
import me.rerere.rikkahub.data.memory.SeedMemory
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.memoryTitleOf
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.extendColors
import me.rerere.ui.toast.ToastType
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.compose.koinInject

/** 记忆库网格一屏显示多少张卡；点「加载更多」再追加这么多，避免一次性铺满长记忆库。 */
private const val LIBRARY_PAGE_SIZE = 30

/** 取值为空字符串时表示不按目录筛选。 */
private const val ALL_DIRECTORIES = ""

/** 取值为空字符串时表示不按记忆轨道筛选。 */
private const val ALL_TRACKS = ""

/** 目录标签的展示顺序，与记忆库文件页的目录习惯保持一致。 */
private val LIBRARY_DIRECTORY_ORDER = listOf("/", "/topics", "/areas", "/people")

/**
 * 记忆库的卡片网格页：方形小卡、柔和配色、字数角标，点一张卡从底部滑出详情抽屉。
 *
 * 数据仍然来自 [MemoryRepository.getFilesFlow] 的实时列表，只做展示层的搜索、按目录筛选和分页；
 * 不改动任何文件，不新增或删除记忆。抽屉里的「打开全文」跳到原来的记忆文件页。
 */
@Composable
fun MemoryLibraryPage(memoryId: String) {
    val repository: MemoryRepository = koinInject()
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val memories by remember(memoryId) { repository.getFilesFlow(memoryId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var keyword by rememberSaveable { mutableStateOf("") }
    var directory by rememberSaveable { mutableStateOf(ALL_DIRECTORIES) }
    var trackFilter by rememberSaveable { mutableStateOf(ALL_TRACKS) }
    var emotionFilter by rememberSaveable { mutableStateOf(ALL_EMOTIONS) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var visibleCount by rememberSaveable { mutableStateOf(LIBRARY_PAGE_SIZE) }
    var opened by remember { mutableStateOf<MemoryFile?>(null) }
    var sortByImportance by rememberSaveable { mutableStateOf(false) }
    var lifecycleTick by remember { mutableStateOf(0) }
    var showPendingSheet by remember { mutableStateOf(false) }
    var showDecayConfig by remember { mutableStateOf(false) }
    var editingPending by remember { mutableStateOf<PendingMemory?>(null) }
    var pendingDraft by remember { mutableStateOf("") }
    var conflictPending by remember { mutableStateOf<PendingMemory?>(null) }

    // 生命周期状态是普通 JSON 文件，不是 Flow：记忆列表每次变化或本页操作后手动刷新一次。
    // 每次列表变化先扫一遍遗忘曲线（补齐旧记忆 meta、按分数归档/解除归档），再让 UI 重读状态。
    LaunchedEffect(memories) {
        if (memories.isNotEmpty()) {
            withContext(Dispatchers.IO) { MemoryLifecycle.refreshDecay(memoryId, memories) }
        }
        lifecycleTick++
    }
    val metaById = remember(memories, lifecycleTick) {
        MemoryLifecycle.promptMetas(memories, memoryId = memoryId)
    }
    val pending = remember(memoryId, lifecycleTick) { MemoryLifecycle.listPending(memoryId) }
    val seeds = remember(memoryId, lifecycleTick) { MemoryLifecycle.listSeeds(memoryId) }

    val directories = remember(memories) {
        memories.map { it.directory }.distinct().sortedWith(compareBy { libraryDirectoryOrderOf(it) })
    }
    val counts = remember(memories) { memories.groupingBy { it.directory }.eachCount() }
    val trackCounts = remember(memories, metaById) {
        memories.groupingBy { (metaById[it.path]?.track ?: MemoryTrack.FACT).id }.eachCount()
    }
    val emotionCounts = remember(memories, metaById) {
        memories.mapNotNull { emotionBandOf(metaById[it.path]) }.groupingBy { it }.eachCount()
    }
    // 情绪档位只在「情绪轨」下才有意义；其他轨道/全部轨道时忽略残留的档位条件。
    val activeEmotionFilter = if (trackFilter == MemoryTrack.EMOTION.id) emotionFilter else ALL_EMOTIONS
    val showEmotionChips = trackFilter == MemoryTrack.EMOTION.id && emotionCounts.isNotEmpty()
    val filtered = remember(memories, keyword, directory, trackFilter, activeEmotionFilter, sortByImportance, metaById) {
        val kw = keyword.trim()
        val order = if (sortByImportance) {
            compareByDescending<MemoryFile> { metaById[it.path]?.score ?: 0.0 }.thenByDescending { it.updatedAt }
        } else {
            compareByDescending<MemoryFile> { it.updatedAt }
        }
        memories.asSequence()
            .filter { trackFilter.isEmpty() || (metaById[it.path]?.track ?: MemoryTrack.FACT).id == trackFilter }
            .filter { directory == ALL_DIRECTORIES || it.directory == directory }
            .filter { activeEmotionFilter.isEmpty() || emotionBandOf(metaById[it.path]) == activeEmotionFilter }
            .mapNotNull { memory -> memory.searchScore(kw)?.let { score -> memory to score } }
            // 搜索命中程度优先，其次才是用户选定的排序方式；分数相同再按路径稳定兜底。
            .sortedWith(
                Comparator<Pair<MemoryFile, Int>> { a, b ->
                    val byScore = b.second.compareTo(a.second)
                    if (byScore != 0) {
                        byScore
                    } else {
                        val byOrder = order.compare(a.first, b.first)
                        if (byOrder != 0) byOrder else a.first.path.compareTo(b.first.path)
                    }
                },
            )
            .map { it.first }
            .toList()
    }
    // 被遗忘曲线归档的记忆默认收进「沉睡记忆」折叠区，主网格只展示仍参与注入的一页。
    val active = remember(filtered, metaById) { filtered.filter { metaById[it.path]?.archived != true } }
    val archived = remember(filtered, metaById) { filtered.filter { metaById[it.path]?.archived == true } }
    LaunchedEffect(trackFilter) {
        if (trackFilter != MemoryTrack.EMOTION.id) emotionFilter = ALL_EMOTIONS
    }
    LaunchedEffect(keyword, directory, trackFilter, emotionFilter) { visibleCount = LIBRARY_PAGE_SIZE }
    // 记忆被删到比当前显示数量还少时，把可见数量收回来，避免底部一直挂着「加载更多」
    LaunchedEffect(active.size) {
        if (visibleCount > active.size) visibleCount = maxOf(LIBRARY_PAGE_SIZE, active.size)
    }

    fun approvePendingItem(item: PendingMemory, content: String?, force: Boolean) {
        scope.launch {
            when (val result = MemoryLifecycle.approvePending(memoryId, item.id, content, force, repository)) {
                is ApproveResult.Approved -> {
                    lifecycleTick++
                    editingPending = null
                    toaster.show(message = "已通过并写入记忆库", type = ToastType.Success)
                }

                is ApproveResult.Conflict -> {
                    editingPending = null
                    conflictPending = item
                }

                is ApproveResult.Missing -> {
                    lifecycleTick++
                    editingPending = null
                    toaster.show(message = result.reason, type = ToastType.Warning)
                }

                is ApproveResult.Rejected -> {
                    toaster.show(message = result.reason, type = ToastType.Error)
                }
            }
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text("记忆库")
                },
                subtitle = {
                    Text(
                        when {
                            filtered.isEmpty() -> "还没有可看的卡片"
                            active.isEmpty() -> "已沉睡 ${archived.size} 条"
                            archived.isEmpty() -> "共 ${active.size} 条"
                            else -> "共 ${active.size} 条 · 已沉睡 ${archived.size} 条"
                        },
                    )
                },
                navigationIcon = {
                    BackButton()
                },
                actions = {
                    IconButton(onClick = { navController.navigate(Screen.MemoryStarMap(memoryId)) }) {
                        Icon(HugeIcons.ChartScatter, contentDescription = "记忆星图")
                    }
                    IconButton(onClick = { navController.navigate(Screen.MemoryFile(memoryId, null)) }) {
                        Icon(HugeIcons.Add01, contentDescription = "新建记忆文件")
                    }
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LibrarySearchBar(keyword = keyword, onKeywordChange = { keyword = it })
            if (directories.size > 1) {
                DirectoryChips(
                    directories = directories,
                    selected = directory,
                    total = memories.size,
                    counts = counts,
                    onSelect = { directory = it },
                )
            }
            TrackChips(
                selected = trackFilter,
                total = memories.size,
                counts = trackCounts,
                onSelect = { trackFilter = it },
            )
            if (showEmotionChips) {
                EmotionFilterChips(
                    selected = activeEmotionFilter,
                    counts = emotionCounts,
                    onSelect = { emotionFilter = it },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = !sortByImportance,
                    onClick = { sortByImportance = false },
                    label = { Text("最近更新") },
                )
                FilterChip(
                    selected = sortByImportance,
                    onClick = { sortByImportance = true },
                    label = { Text("按重要度") },
                )
                FilterChip(
                    selected = showPendingSheet,
                    onClick = { showPendingSheet = true },
                    label = { Text("待审 ${pending.size} 条") },
                )
                FilterChip(
                    selected = showDecayConfig,
                    onClick = { showDecayConfig = true },
                    label = { Text("衰减与归档") },
                )
            }
            val page = active.take(visibleCount)
            val hasFilter = keyword.isNotBlank() ||
                directory != ALL_DIRECTORIES ||
                trackFilter != ALL_TRACKS ||
                activeEmotionFilter.isNotEmpty()
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (memories.isEmpty()) {
                        ExtensionEmptyState(
                            message = "记忆库还是空的",
                            description = "和 TA 多聊几句，或者点右上角的 + 新建一条",
                            buttonText = "新建记忆",
                            onAction = { navController.navigate(Screen.MemoryFile(memoryId, null)) },
                            icon = HugeIcons.Brain02,
                        )
                    } else {
                        ExtensionEmptyState(
                            message = "没有匹配的记忆",
                            description = when {
                                keyword.isNotBlank() -> "换个关键词，或者切到「全部」目录"
                                hasFilter -> "换个目录、轨道或情绪档位，或者清空筛选"
                                else -> "这个目录下还没有记忆"
                            },
                            buttonText = if (hasFilter) {
                                "清空筛选"
                            } else {
                                null
                            },
                            onAction = if (hasFilter) {
                                {
                                    keyword = ""
                                    directory = ALL_DIRECTORIES
                                    trackFilter = ALL_TRACKS
                                    emotionFilter = ALL_EMOTIONS
                                }
                            } else {
                                null
                            },
                            icon = HugeIcons.Brain02,
                        )
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(page, key = { it.path }) { memory ->
                        MemoryCard(memory = memory, meta = metaById[memory.path], onClick = { opened = memory })
                    }
                    if (visibleCount < active.size) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                FilledTonalButton(onClick = { visibleCount += LIBRARY_PAGE_SIZE }) {
                                    Text("加载更多（还剩 ${active.size - visibleCount} 条）")
                                }
                            }
                        }
                    }
                    if (archived.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "archived-header") {
                            ArchivedSectionHeader(
                                count = archived.size,
                                expanded = showArchived,
                                onToggle = { showArchived = !showArchived },
                            )
                        }
                        if (showArchived) {
                            items(archived, key = { "archived-${it.path}" }) { memory ->
                                ArchivedMemoryRow(
                                    memory = memory,
                                    onClick = { opened = memory },
                                    onRevive = {
                                        scope.launch {
                                            val revived = withContext(Dispatchers.IO) {
                                                MemoryLifecycle.revive(memoryId, memory.path)
                                            }
                                            if (revived) {
                                                lifecycleTick++
                                                toaster.show(
                                                    message = "已恢复：这条记忆会重新注入提示词",
                                                    type = ToastType.Success,
                                                )
                                            } else {
                                                toaster.show(
                                                    message = "没找到这条记忆的归档记录，暂时无法恢复",
                                                    type = ToastType.Warning,
                                                )
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }

    opened?.let { memory ->
        MemoryDetailSheet(
            memory = memory,
            meta = metaById[memory.path],
            onDismiss = { opened = null },
            onRevive = {
                MemoryLifecycle.revive(memoryId, memory.path)
                lifecycleTick++
            },
            onOpenFullText = {
                opened = null
                navController.navigate(Screen.MemoryFile(memoryId, memory.path))
            },
        )
    }

    if (showPendingSheet) {
        PendingReviewSheet(
            pending = pending,
            seeds = seeds,
            onDismiss = { showPendingSheet = false },
            onApprove = { item -> approvePendingItem(item, null, false) },
            onReject = { item ->
                MemoryLifecycle.rejectPending(memoryId, item.id)
                lifecycleTick++
                toaster.show(message = "已驳回", type = ToastType.Info)
            },
            onEdit = { item ->
                showPendingSheet = false
                editingPending = item
                pendingDraft = item.content
            },
        )
    }

    editingPending?.let { item ->
        AlertDialog(
            onDismissRequest = { editingPending = null },
            title = { Text("修改后通过") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${item.path} · ${MemoryTrack.parse(item.track).label} · " +
                            MemoryLayer.parse(item.layer).label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = pendingDraft,
                        onValueChange = { pendingDraft = it },
                        minLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        approvePendingItem(
                            item,
                            pendingDraft.takeIf { it != item.content },
                            false,
                        )
                    },
                ) {
                    Text("通过并写入")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingPending = null }) { Text("取消") }
            },
        )
    }

    conflictPending?.let { item ->
        RikkaConfirmDialog(
            show = true,
            title = "目标文件已存在",
            confirmText = "覆盖",
            dismissText = "取消",
            onConfirm = {
                conflictPending = null
                approvePendingItem(item, null, true)
            },
            onDismiss = { conflictPending = null },
            text = { Text("「${item.path}」已经有正式记忆，要用待审版本覆盖它吗？") },
        )
    }

    if (showDecayConfig) {
        DecayConfigDialog(
            current = remember { MemoryLifecycle.config() },
            onDismiss = { showDecayConfig = false },
            onSave = { config ->
                MemoryLifecycle.updateConfig(config)
                showDecayConfig = false
                lifecycleTick++
            },
        )
    }
}

@Composable
private fun LibrarySearchBar(keyword: String, onKeywordChange: (String) -> Unit) {
    OutlinedTextField(
        value = keyword,
        onValueChange = onKeywordChange,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        placeholder = { Text("搜标题、正文或路径") },
        leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
        trailingIcon = {
            if (keyword.isNotEmpty()) {
                IconButton(onClick = { onKeywordChange("") }) {
                    Icon(HugeIcons.Cancel01, contentDescription = "清空搜索")
                }
            }
        },
        singleLine = true,
        shape = CircleShape,
    )
}

@Composable
private fun DirectoryChips(
    directories: List<String>,
    selected: String,
    total: Int,
    counts: Map<String, Int>,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selected == ALL_DIRECTORIES,
            onClick = { onSelect(ALL_DIRECTORIES) },
            label = { Text("全部 $total") },
        )
        directories.forEach { dir ->
            FilterChip(
                selected = selected == dir,
                onClick = { onSelect(dir) },
                label = { Text("${memoryDirectoryLabel(dir)} ${counts[dir] ?: 0}") },
            )
        }
    }
}

@Composable
private fun TrackChips(
    selected: String,
    total: Int,
    counts: Map<String, Int>,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selected == ALL_TRACKS,
            onClick = { onSelect(ALL_TRACKS) },
            label = { Text("全部轨 $total") },
        )
        MemoryTrack.ALL.forEach { track ->
            FilterChip(
                selected = selected == track.id,
                onClick = { onSelect(track.id) },
                label = { Text("${track.label} ${counts[track.id] ?: 0}") },
            )
        }
    }
}

@Composable
private fun ArchivedSectionHeader(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Card(
        onClick = onToggle,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = HugeIcons.ViewOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "沉睡记忆 $count 条",
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "已归档，不再自动注入提示词；展开可查看或恢复",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = if (expanded) "收起沉睡记忆" else "展开沉睡记忆",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ArchivedMemoryRow(
    memory: MemoryFile,
    onClick: () -> Unit,
    onRevive: () -> Unit,
) {
    val accent = memoryAccent(memory.directory)
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(accent.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.ViewOff,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = memory.title.ifEmpty { memory.name },
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${memoryDirectoryLabel(memory.directory)} · " +
                        memoryRelativeTime(memory.updatedAt).ifEmpty { "时间未知" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onRevive) {
                Text("恢复")
            }
        }
    }
}

@Composable
private fun MemoryCard(memory: MemoryFile, meta: PromptMeta?, onClick: () -> Unit) {
    val accent = memoryAccent(memory.directory)
    val dark = LocalDarkMode.current
    val summary = memorySummary(memory)

    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = accent.copy(alpha = if (dark) 0.18f else 0.12f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.86f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(accent, CircleShape),
                    )
                    Text(
                        text = memoryDirectoryLabel(memory.directory),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (meta != null && meta.track == MemoryTrack.EMOTION) {
                        EmotionFace(valence = meta.valence, arousal = meta.arousal, faceSize = 14.dp)
                        EmotionCoordinateBar(valence = meta.valence, barWidth = 28.dp)
                    }
                }
                Text(
                    text = memory.title.ifEmpty { memory.name },
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotEmpty()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = memoryRelativeTime(memory.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                )
                if (meta != null) {
                    Text(
                        text = "${meta.track.label} · ${meta.layer.label} · 重要度 ${String.format(Locale.US, "%.2f", meta.score)}" +
                            if (meta.archived) " · 已归档" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            MemoryPill(
                text = memoryCharCount(memory),
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }
    }
}

/**
 * 记忆详情的底部抽屉：标题、路径、目录/字数角标、描述、别名、正文预览。
 * 底部「打开全文」跳到 [Screen.MemoryFile]。只读展示，不改动文件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoryDetailSheet(
    memory: MemoryFile,
    onDismiss: () -> Unit,
    onOpenFullText: () -> Unit,
    meta: PromptMeta? = null,
    onRevive: (() -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = memoryAccent(memory.directory)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = memory.title.ifEmpty { memory.name },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = memory.path,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetbrainsMono),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MemoryPill(
                    text = memoryCharCount(memory),
                    modifier = Modifier.padding(start = 8.dp),
                    container = accent.copy(alpha = 0.18f),
                    content = accent,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MemoryPill(text = memoryDirectoryLabel(memory.directory))
                Text(
                    text = memoryRelativeTime(memory.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            if (meta != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MemoryPill(text = meta.track.label)
                    MemoryPill(text = "${meta.layer.label}（权威 ${meta.layer.authority}）")
                    MemoryPill(
                        text = "重要度 ${String.format(Locale.US, "%.2f", meta.score)}",
                        container = if (meta.archived) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f)
                        },
                        content = if (meta.archived) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (meta.archived) {
                        MemoryPill(text = "已归档（不注入提示词）")
                    }
                }
                if (meta.track == MemoryTrack.EMOTION) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EmotionFace(valence = meta.valence, arousal = meta.arousal, faceSize = 22.dp)
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "情绪：${EmotionTagger.label(meta.valence, meta.arousal)}" +
                                    "（愉悦 ${String.format(Locale.US, "%.2f", meta.valence)} / " +
                                    "唤醒 ${String.format(Locale.US, "%.2f", meta.arousal)}）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            EmotionCoordinateBar(valence = meta.valence, barWidth = 120.dp)
                        }
                    }
                }
                Text(
                    text = "证据：${meta.evidence}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (memory.description.isNotBlank()) {
                Text(
                    text = memory.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (memory.aliases.isNotEmpty()) {
                Text(
                    text = "别名：" + memory.aliases.joinToString(" / "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                ) {
                    SelectableContent {
                        MarkdownBlock(
                            content = memory.displayBody.ifBlank { "（这条记忆只有头部信息，没有正文）" },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onOpenFullText,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("打开全文")
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
            if (meta?.archived == true && onRevive != null) {
                TextButton(onClick = onRevive, modifier = Modifier.fillMaxWidth()) {
                    Text("恢复：重新注入提示词（不删除归档记录）")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PendingReviewSheet(
    pending: List<PendingMemory>,
    seeds: List<SeedMemory>,
    onDismiss: () -> Unit,
    onApprove: (PendingMemory) -> Unit,
    onReject: (PendingMemory) -> Unit,
    onEdit: (PendingMemory) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = "待审的新记忆", style = MaterialTheme.typography.titleLarge)
            if (pending.isEmpty()) {
                Text(
                    text = "没有待审的新记忆。助手新写入的记忆会先出现在这里，点整行可以修改后通过。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            pending.forEach { item ->
                PendingReviewCard(
                    item = item,
                    onApprove = { onApprove(item) },
                    onReject = { onReject(item) },
                    onEdit = { onEdit(item) },
                )
            }
            if (seeds.isNotEmpty()) {
                Text(
                    text = "成长中的线索（满 ${MemoryLifecycle.SEED_MIN_SIGHTINGS} 次且跨 " +
                        "${MemoryLifecycle.SEED_MIN_DAYS} 天进待审）",
                    style = MaterialTheme.typography.titleMedium,
                )
                seeds.forEach { seed -> SeedRow(seed) }
            }
        }
    }
}

@Composable
private fun PendingReviewCard(
    item: PendingMemory,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onEdit: () -> Unit,
) {
    val accent = memoryAccent(item.path.substringBeforeLast('/', "/").ifEmpty { "/" })
    Card(
        onClick = onEdit,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.10f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.path,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetbrainsMono),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MemoryPill(text = MemoryTrack.parse(item.track).label)
                MemoryPill(text = MemoryLayer.parse(item.layer).label)
            }
            if (MemoryTrack.parse(item.track) == MemoryTrack.EMOTION) {
                Text(
                    text = "情绪：${EmotionTagger.label(item.valence, item.arousal)}" +
                        "（愉悦 ${String.format(Locale.US, "%.2f", item.valence)} / " +
                        "唤醒 ${String.format(Locale.US, "%.2f", item.arousal)}）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (item.evidence.isNotBlank()) {
                Text(
                    text = "证据：${item.evidence}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = item.content.trim(),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (item.mode == MemoryLifecycle.MODE_APPEND) "追加到已有文件" else "新文件",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onReject) { Text("驳回") }
                TextButton(onClick = onEdit) { Text("修改后通过") }
                Button(onClick = onApprove) { Text("通过") }
            }
        }
    }
}

@Composable
private fun SeedRow(seed: SeedMemory) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = seed.path,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MemoryPill(text = "${seed.count}/${MemoryLifecycle.SEED_MIN_SIGHTINGS} 次")
                MemoryPill(text = "${seed.seenDays.size}/${MemoryLifecycle.SEED_MIN_DAYS} 天")
                MemoryPill(text = MemoryTrack.parse(seed.track).label)
            }
            Text(
                text = seed.content.trim(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (seed.evidence.isNotBlank()) {
                Text(
                    text = "证据：${seed.evidence}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

@Composable
private fun DecayConfigDialog(
    current: DecayConfig,
    onDismiss: () -> Unit,
    onSave: (DecayConfig) -> Unit,
) {
    var halfLife by remember { mutableStateOf(current.halfLifeDays.toFloat()) }
    var emotionWeight by remember { mutableStateOf(current.emotionWeight.toFloat()) }
    var threshold by remember { mutableStateOf(current.archiveThreshold.toFloat()) }
    var enabled by remember { mutableStateOf(current.archiveEnabled) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("遗忘曲线与归档") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "半衰期：${halfLife.toInt()} 天（无情绪时每过这么久，重要度减半）",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = halfLife,
                    onValueChange = { halfLife = it },
                    valueRange = 7f..365f,
                )
                Text(
                    text = "情绪加权：+${String.format(Locale.US, "%.1f", emotionWeight)}×（情绪越强，衰减越慢）",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = emotionWeight,
                    onValueChange = { emotionWeight = it },
                    valueRange = 0f..2f,
                )
                Text(
                    text = "归档阈值：低于 ${String.format(Locale.US, "%.2f", threshold)} 只归档不删除",
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = threshold,
                    onValueChange = { threshold = it },
                    valueRange = 0.01f..0.5f,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "自动归档低分记忆", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "只从提示词里隐藏，不删除；可在记忆详情里恢复",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        DecayConfig(
                            halfLifeDays = halfLife.toDouble(),
                            emotionWeight = emotionWeight.toDouble(),
                            archiveThreshold = threshold.toDouble(),
                            archiveEnabled = enabled,
                        )
                    )
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 药丸形小标签（字数角标 / 目录角标）：小、圆、柔和，带等宽数字。 */
@Composable
internal fun MemoryPill(
    text: String,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f),
    content: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = container,
        contentColor = content,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
    }
}

/**
 * 目录对应的柔和主色，取自主题扩展色（浅色/深色两套自动切换）。
 * 只拿它做低透明度卡片底、小圆点和星点，保证同目录的记忆颜色一致。
 */
@Composable
internal fun memoryAccent(directory: String): Color {
    val extend = MaterialTheme.extendColors
    return when (directory) {
        "/" -> extend.orange7
        "/topics" -> extend.blue7
        "/areas" -> extend.green7
        "/people" -> extend.red7
        else -> extend.gray7
    }
}

/** 目录的小标签：根目录叫「你」，其余用中文目录名，未知目录直接用路径里的名字。 */
internal fun memoryDirectoryLabel(directory: String): String = when (directory) {
    "/" -> "你"
    "/topics" -> "主题"
    "/areas" -> "领域"
    "/people" -> "人物"
    else -> memoryTitleOf(directory.trim('/')).ifEmpty { "记忆" }
}

/** 目录排序：认识的目录按固定顺序排，未知目录排在后面。 */
internal fun libraryDirectoryOrderOf(directory: String): Int =
    LIBRARY_DIRECTORY_ORDER.indexOf(directory).let { if (it < 0) Int.MAX_VALUE else it }

/** 一屏记忆的总字数（不算空白），过千折成「1.2k 字」。 */
internal fun memoryCharCount(memory: MemoryFile): String {
    val count = memory.displayBody.count { !it.isWhitespace() }
    return if (count >= 1000) String.format(Locale.US, "%.1fk 字", count / 1000f) else "$count 字"
}

/** 相对时间（刚刚 / 3 分钟前 / 昨天……），用系统自带格式化，不引第三方库。 */
internal fun memoryRelativeTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    return DateUtils.getRelativeTimeSpanString(
        epochMillis,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_MONTH,
    ).toString()
}

/** 卡片上的一句摘要：有 description 用它，否则取正文第一行非空内容（去掉 markdown 记号）。 */
internal fun memorySummary(memory: MemoryFile): String {
    if (memory.description.isNotBlank()) return memory.description
    return memory.displayBody.lineSequence()
        .map { it.trim().trimStart('#', '-', '*', '>', ' ').trim() }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
}

/**
 * 搜索匹配分：越大越靠前；null 表示不匹配。空关键词等于全部命中（0 分）。
 * 排序思路借鉴自 dashboard 的本地桶搜索：先比命中的字段重要程度（标题 > 描述/别名 > 路径 > 正文），
 * 标题/文件名/别名再给「按顺序出现」的模糊子序列一次机会（至少两个字符，避免单字乱命中）。
 */
internal fun MemoryFile.searchScore(keyword: String): Int? {
    val kw = keyword.trim()
    if (kw.isEmpty()) return 0
    fun hit(text: String) = text.contains(kw, ignoreCase = true)
    if (hit(title) || hit(name)) return 4
    if (hit(description) || aliases.any { hit(it) }) return 3
    if (hit(path)) return 2
    if (hit(displayBody)) return 1
    if (kw.length >= 2 &&
        (fuzzySubsequence(title, kw) || fuzzySubsequence(name, kw) || aliases.any { fuzzySubsequence(it, kw) })
    ) {
        return 1
    }
    return null
}

/** 逐字符按顺序匹配，允许中间跳过字符；大小写不敏感。 */
private fun fuzzySubsequence(text: String, query: String): Boolean {
    if (text.isEmpty()) return false
    var i = 0
    for (ch in text) {
        if (i < query.length && ch.equals(query[i], ignoreCase = true)) i++
    }
    return i == query.length
}

/** 标题/描述/别名/路径/正文里任一命中就算匹配，大小写不敏感。 */
internal fun MemoryFile.matchesQuery(keyword: String): Boolean = searchScore(keyword) != null
