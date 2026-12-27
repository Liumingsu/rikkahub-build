package me.rerere.rikkahub.ui.pages.localmemory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.localmemory.LocalMemoryEntry
import me.rerere.rikkahub.data.localmemory.LocalMemoryLimits
import me.rerere.rikkahub.data.localmemory.LocalMemoryStatus
import me.rerere.rikkahub.data.localmemory.LocalMemoryText
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.theme.CustomColors

/**
 * 「设置 → 本机记忆」管理页（独立于云端记忆库 `MemoryCloudPage` / `MemoryLocalStore`）：
 *
 * - 顶部按助手列出所有助手与各自条目数；选中助手后管理它名下的条目（跨助手不互通）；
 * - 开关：自动回忆（默认关）、语义候选（默认开）、「允许当前助手写入」（按助手、默认关）；
 * - 条目：列表、新建、编辑（正文/摘要/标签/置顶/重要/私密）、暂停/启用、软删、显示已删除、恢复、历史版本；
 * - 语义索引：显示待建向量数，手动「重建」（模型未装/离线只影响语义候选，不阻塞关键词）；
 * - 清空：二次确认后永久删除该助手的条目、历史与向量（不影响云端与其他助手）。
 *
 * 本页只保留展示与瞬时界面状态（选中助手、是否显示已删除、展开项、清空确认、Snackbar）；数据读取、
 * 开关读写、索引与错误文案全部由同域状态持有者 [LocalMemoryVM] 承担，页面只读取 VM 状态并调用 VM 动作。
 * 页面内所有写操作都由用户点击触发（source=user、actor=user），不经过模型工具、不受「写入开关」限制
 * （开关只约束模型工具）；VM 内 Store/Indexer 的数据读写与索引在 IO 线程，失败用 Snackbar 提示（编辑失败回显在对话框内）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalMemoryPage() {
    val appContext = LocalContext.current.applicationContext
    val vm: LocalMemoryVM = viewModel(factory = remember(appContext) { LocalMemoryVM.factory(appContext) })
    val settings by rememberUserSettingsState()
    val assistants = settings.assistants
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 选中助手与「显示已删除」仍是页面可保存的瞬时状态；数据归 VM，范围变化时通过 vm.load(...) 绑定。
    var selectedAssistantId by rememberSaveable { mutableStateOf("") }
    var includeDeleted by rememberSaveable { mutableStateOf(false) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    val selectedAssistant = assistants.firstOrNull { it.id.toString() == selectedAssistantId }
    val selectedName = selectedAssistant?.name?.takeIf { it.isNotBlank() } ?: "当前助手"

    // 助手列表异步加载：首次进入 / 当前选中助手被删时，自动落到第一个助手。
    LaunchedEffect(assistants.map { it.id.toString() }) {
        val ids = assistants.map { it.id.toString() }
        if (selectedAssistantId.isBlank() || selectedAssistantId !in ids) {
            selectedAssistantId = ids.firstOrNull().orEmpty()
        }
    }

    // 选中助手 / 是否含已删除 / 助手列表变化后，让 VM 重新读取列表、各助手计数与待建向量数；写操作后由 VM 内部重读。
    LaunchedEffect(selectedAssistantId, includeDeleted, assistants.size) {
        vm.load(
            assistantId = selectedAssistantId,
            assistantIds = assistants.map { it.id.toString() },
            includeDeleted = includeDeleted,
        )
    }

    // VM 的业务提示（保存 / 删除 / 恢复 / 重建索引 / 开关等）按顺序交给 Snackbar。
    LaunchedEffect(vm) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }

    // VM 状态快照：这些值都是 Compose 状态，变化时本页自动重组。
    val prefs = vm.prefs
    val counts = vm.counts
    val entries = vm.entries
    val pendingVectors = vm.pendingVectors
    val loading = vm.loading
    val busy = vm.busy
    val editor = vm.editor
    val history = vm.history
    val restoring = vm.restoring

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("本机记忆") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 助手选择 + 当前助手写入开关
            item {
                if (assistants.isEmpty()) {
                    CardGroup(title = { Text("助手") }) {
                        item(
                            headlineContent = { Text("还没有助手") },
                            supportingContent = { Text("先创建助手，再回来管理它的本机记忆。") },
                        )
                    }
                } else {
                    CardGroup(title = { Text("助手（本机记忆按助手隔离）") }) {
                        assistants.forEach { assistant ->
                            val id = assistant.id.toString()
                            val selected = id == selectedAssistantId
                            item(
                                onClick = {
                                    if (!busy && !selected) {
                                        selectedAssistantId = id
                                        expandedId = null
                                    }
                                },
                                leadingContent = {
                                    Icon(
                                        imageVector = if (selected) HugeIcons.AiBrain01 else HugeIcons.Brain02,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                headlineContent = { Text(assistant.name.ifBlank { "未命名助手" }) },
                                supportingContent = {
                                    val count = counts[id] ?: 0
                                    val write = prefs.canWrite(id)
                                    Text("$count 条记忆 · 写入${if (write) "已开启" else "未开启"}")
                                },
                                trailingContent = {
                                    if (selected) {
                                        Icon(
                                            imageVector = HugeIcons.Tick01,
                                            contentDescription = "已选择",
                                            modifier = Modifier.size(20.dp),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                },
                            )
                        }
                        switchItem(
                            checked = prefs.canWrite(selectedAssistantId),
                            onCheckedChange = { vm.setWriteEnabled(selectedAssistantId, selectedName, it) },
                            enabled = selectedAssistantId.isNotBlank() && !busy,
                            headlineContent = { Text("允许「$selectedName」写入本机记忆") },
                            supportingContent = {
                                Text("默认关闭。开启后该助手才能在聊天里用 local_memory 新建/修改/删除；不影响读取与自动回忆。")
                            },
                        )
                    }
                }
            }

            // 2. 全局开关：自动回忆 + 语义候选
            item {
                CardGroup(title = { Text("开关") }) {
                    switchItem(
                        checked = prefs.recallEnabled,
                        onCheckedChange = { vm.setRecallEnabled(it) },
                        headlineContent = { Text("自动回忆本机记忆") },
                        supportingContent = {
                            Text("默认关闭。开启后聊天按当前输入检索本助手相关旧记忆，并标注「本机历史资料；可能不完整或已过时」；置顶条目固定注入。私密会话不注入。")
                        },
                    )
                    switchItem(
                        checked = prefs.semanticEnabled,
                        onCheckedChange = { vm.setSemanticEnabled(it) },
                        headlineContent = { Text("语义候选（bge-small 本机向量）") },
                        supportingContent = {
                            Text("复用「往昔」的本机嵌入模型；未安装、离线或超时时自动回退关键词，不联网下载、不阻塞聊天。")
                        },
                    )
                }
            }

            // 3. 语义索引状态 + 手动补建
            item {
                CardGroup(title = { Text("语义索引") }) {
                    item(
                        headlineContent = {
                            Text(
                                when {
                                    selectedAssistantId.isBlank() -> "选择助手后显示索引状态"
                                    pendingVectors > 0 -> "有 $pendingVectors 条待建立语义向量"
                                    else -> "语义向量已就绪"
                                },
                            )
                        },
                        supportingContent = {
                            Text("新写入/修改的条目会自动尝试建向量；模型未安装或离线时暂不建立，仍可关键词召回。可在此补建。")
                        },
                        trailingContent = {
                            FilledTonalButton(
                                onClick = { vm.rebuildIndex() },
                                enabled = !busy && selectedAssistantId.isNotBlank(),
                            ) { Text(if (busy) "处理中…" else "重建索引") }
                        },
                    )
                }
            }

            // 4. 条目标题 + 新建
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("条目", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "「$selectedName」· 共 ${entries.size} 条" + if (includeDeleted) "（含已删除）" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = { vm.openCreate() },
                        enabled = !busy && selectedAssistantId.isNotBlank(),
                    ) {
                        Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("新建")
                    }
                }
            }

            // 5. 是否显示已删除
            item {
                if (selectedAssistantId.isNotBlank()) {
                    CardGroup {
                        switchItem(
                            checked = includeDeleted,
                            onCheckedChange = { includeDeleted = it },
                            headlineContent = { Text("显示已删除的条目") },
                            supportingContent = { Text("软删条目可查看历史并恢复到任一版本；只有「清空」才会永久删除。") },
                        )
                    }
                }
            }

            // 6. 条目列表
            item {
                when {
                    selectedAssistantId.isBlank() -> Unit
                    loading -> CardGroup {
                        item(headlineContent = { Text("正在读取本机记忆…") })
                    }
                    entries.isEmpty() -> CardGroup {
                        item(
                            headlineContent = { Text(if (includeDeleted) "没有条目（含已删除）" else "还没有本机记忆") },
                            supportingContent = {
                                Text("在聊天里让助手「记住…」（需开启写入并让工具可用），或点上方「新建」手动添加。")
                            },
                        )
                    }
                    else -> CardGroup {
                        entries.forEach { entry ->
                            val isExpanded = expandedId == entry.id
                            val longContent = LocalMemoryText.codepointLength(entry.content) > 80
                            formItem {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            entry.summary.ifBlank { LocalMemoryText.deriveSummary(entry.content) },
                                            style = MaterialTheme.typography.titleSmallEmphasized,
                                            modifier = Modifier.weight(1f),
                                        )
                                        EntryBadges(entry)
                                    }
                                    Text(
                                        entry.content,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = if (isExpanded) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth().clickable { expandedId = if (isExpanded) null else entry.id },
                                    )
                                    Text(
                                        buildString {
                                            append("v${entry.version} · 命中 ${entry.hitCount} 次 · ${formatTime(entry.updatedAt)}")
                                            if (longContent) append(if (isExpanded) " · 点正文收起" else " · 点正文展开")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (entry.tags.isNotEmpty()) {
                                        Text(
                                            "标签：${entry.tags.joinToString("、")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (entry.status == LocalMemoryStatus.DELETED) {
                                            TextButton(
                                                onClick = { vm.restoreFromHistory(entry, null) },
                                                enabled = !busy && !restoring,
                                            ) { Text("恢复") }
                                        } else {
                                            TextButton(
                                                onClick = { vm.openEdit(entry) },
                                                enabled = !busy,
                                            ) { Text("编辑") }
                                            TextButton(
                                                onClick = { vm.togglePause(entry) },
                                                enabled = !busy,
                                            ) { Text(if (entry.status == LocalMemoryStatus.ACTIVE) "暂停" else "启用") }
                                            TextButton(
                                                onClick = { vm.deleteEntry(entry) },
                                                enabled = !busy,
                                            ) { Text("删除") }
                                        }
                                        TextButton(
                                            onClick = { vm.openHistory(entry) },
                                            enabled = !busy && !restoring,
                                        ) { Text("历史") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 7. 清空（仅当前选中助手；二次确认）
            item {
                if (selectedAssistantId.isNotBlank()) {
                    CardGroup(title = { Text("清空") }) {
                        item(
                            onClick = { if (!busy) confirmClear = true },
                            headlineContent = { Text("清空「$selectedName」的全部本机记忆") },
                            supportingContent = {
                                Text("永久删除该助手的条目、历史版本与语义向量，不可恢复；不影响云端记忆库与其他助手。")
                            },
                            trailingContent = {
                                Icon(
                                    imageVector = HugeIcons.Delete02,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }

            // 8. 说明
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "说明",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "本机记忆只保存在这台手机（独立于云端「记忆库」快照，不跟随账号同步，也不会和云端记忆混在一起）。助手只能读写自己名下的条目。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "聊天里由 local_memory 工具写入，或在上面手动新建。模型写入默认关闭，须按助手开启。自动回忆默认关闭；开启后置顶固定全文优先，普通条目给摘要，只有重要/命中多次/短原文才带原文，总预算 ${LocalMemoryLimits.TOTAL_BUDGET_CODEPOINTS} 字，并始终标注「本机历史资料；可能不完整或已过时」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "local_memory 工具需在聊天输入框的工具列表里勾选后才可用。删除的条目可打开「显示已删除」找回，并从历史恢复任一版本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    // 编辑 / 新建对话框
    editor?.let { state ->
        LocalMemoryEditorDialog(
            entry = state.entry,
            saving = state.saving,
            submitError = state.error,
            onDismiss = { vm.dismissEditor() },
            onSubmit = { values -> vm.submitEditor(values) },
        )
    }

    // 历史对话框
    history?.let { state ->
        LocalMemoryHistoryDialog(
            entry = state.entry,
            revisions = state.revisions,
            loading = state.loading,
            restoring = restoring,
            onDismiss = { vm.dismissHistory() },
            onRestore = { version -> vm.restoreFromHistory(state.entry, version) },
        )
    }

    // 清空二次确认
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmClear = false },
            title = { Text("清空「$selectedName」的全部本机记忆？") },
            text = {
                Text("将永久删除该助手名下的所有条目、历史版本与语义向量，不可恢复。其他助手与云端记忆库不受影响。")
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirmClear = false
                        vm.clearCurrentAssistant()
                    },
                ) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun EntryBadges(entry: LocalMemoryEntry) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (entry.status) {
            LocalMemoryStatus.ACTIVE -> Unit
            LocalMemoryStatus.PAUSED -> MemoryBadge(
                text = "已暂停",
                container = MaterialTheme.colorScheme.tertiaryContainer,
                content = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            LocalMemoryStatus.DELETED -> MemoryBadge(
                text = "已删除",
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
        if (entry.pinned) {
            MemoryBadge(
                text = "置顶",
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        if (entry.important) {
            MemoryBadge(
                text = "重要",
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        if (entry.isPrivate) {
            MemoryBadge(
                text = "私密",
                container = MaterialTheme.colorScheme.surfaceContainerHighest,
                content = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MemoryBadge(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
) {
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(6.dp)) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
