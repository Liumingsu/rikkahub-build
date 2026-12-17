package me.rerere.rikkahub.ui.pages.privacy

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenStore
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.privacy.PrivacyState
import me.rerere.rikkahub.data.privacy.PrivacyStore
import me.rerere.rikkahub.data.privacy.ProbeItem
import me.rerere.rikkahub.data.privacy.ProbeLevel
import me.rerere.rikkahub.data.privacy.SettingChanges
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

private fun formatTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

// ============================================================================
// 隐私室：拒绝的权利（功能 56）
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPage() {
    val context = LocalContext.current
    val settingsStore: SettingsStore = koinInject()
    val memoryRepository: MemoryRepository = koinInject()
    val conversationDao: ConversationDAO = koinInject()

    val settings by settingsStore.settingsFlow.collectAsState()

    var state by remember(context) { mutableStateOf(PrivacyStore.load(context)) }
    val persist: ((PrivacyState) -> PrivacyState) -> Unit = { transform ->
        state = PrivacyStore.update(context, transform)
    }

    var noteDialog by remember { mutableStateOf(false) }
    var noteDraft by remember { mutableStateOf(state.boundaryNote) }

    var chats by remember { mutableStateOf<List<ConversationEntity>>(emptyList()) }
    var chatsLoading by remember { mutableStateOf(true) }
    var chatLimit by remember { mutableStateOf(30) }

    var memoryFiles by remember { mutableStateOf<List<MemoryFile>>(emptyList()) }
    var memoryLoading by remember { mutableStateOf(true) }

    var gardenEntries by remember { mutableStateOf<List<GardenEntry>>(emptyList()) }

    val currentAssistant = remember(settings.assistants, settings.assistantId) {
        settings.assistants.find { it.id == settings.assistantId } ?: settings.assistants.firstOrNull()
    }
    val currentMemoryId: String? = currentAssistant?.memoryId
    val currentAssistantName = currentAssistant?.name?.ifBlank { "未命名助手" } ?: "未选助手"

    LaunchedEffect(Unit) {
        chats = runCatching { conversationDao.getAll().first() }
            .getOrElse { emptyList() }
            .sortedByDescending { it.updateAt }
        chatsLoading = false
        gardenEntries = runCatching { GardenStore.all(context) }.getOrElse { emptyList() }
    }

    LaunchedEffect(currentMemoryId) {
        val id = currentMemoryId
        if (id == null) {
            memoryFiles = emptyList()
            memoryLoading = false
        } else {
            memoryLoading = true
            memoryFiles = runCatching { memoryRepository.getFiles(id) }.getOrElse { emptyList() }
            memoryLoading = false
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("隐私室") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { paddingValues ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = paddingValues.calculateTopPadding() + 8.dp,
                bottom = paddingValues.calculateBottomPadding() + 120.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "这里只有本机能看见。勾上的内容不会交给助手，也不会上传。有些事不同意就不说，这是你的权利。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 边界与拒绝的权利
            item {
                CardGroup(title = { Text("边界与拒绝的权利") }) {
                    switchItem(
                        checked = state.boundaryEnabled,
                        onCheckedChange = { checked -> persist { it.copy(boundaryEnabled = checked) } },
                        headlineContent = { Text("把「我有权不说」告诉助手") },
                        supportingContent = { Text("打开后，助手每次对话都会看到这段边界说明。") },
                    )
                    item(
                        onClick = {
                            noteDraft = state.boundaryNote
                            noteDialog = true
                        },
                        headlineContent = { Text("边界说明") },
                        supportingContent = { Text(state.boundaryNote, maxLines = 3) },
                    )
                }
            }

            // 私密聊天
            item {
                Text(
                    text = "私密聊天：勾上的聊天，助手在「最近聊天」等参考里看不到它。",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                )
            }
            item {
                CardGroup {
                    when {
                        chatsLoading -> item(headlineContent = { Text("正在读取本机聊天…") })
                        chats.isEmpty() -> item(headlineContent = { Text("还没有聊天记录。") })
                        else -> {
                            chats.take(chatLimit).forEach { chat ->
                                switchItem(
                                    checked = PrivacyStore.isPrivateChat(state, chat.id),
                                    onCheckedChange = { checked ->
                                        persist { s ->
                                            s.copy(
                                                privateChatIds = if (checked) s.privateChatIds + chat.id
                                                else s.privateChatIds - chat.id
                                            )
                                        }
                                    },
                                    headlineContent = {
                                        Text(chat.title.ifBlank { "未命名聊天" }, maxLines = 1)
                                    },
                                    supportingContent = { Text("最近更新：${formatTime(chat.updateAt)}") },
                                )
                            }
                            if (chats.size > chatLimit) {
                                item(
                                    onClick = { chatLimit += 50 },
                                    headlineContent = {
                                        Text("显示更多（还有 ${chats.size - chatLimit} 个）")
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 私密记忆
            item {
                Text(
                    text = "私密记忆：勾上的记忆文件不会交给助手（当前助手：$currentAssistantName）。",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                )
            }
            item {
                CardGroup {
                    when {
                        memoryLoading -> item(headlineContent = { Text("正在读取记忆文件…") })
                        currentAssistant == null -> item(
                            headlineContent = { Text("还没有选助手，所以这里没有记忆文件。") },
                        )
                        memoryFiles.isEmpty() -> item(headlineContent = { Text("这个助手的记忆库还是空的。") })
                        else -> {
                            memoryFiles.forEach { file ->
                                switchItem(
                                    checked = PrivacyStore.isPrivateMemory(state, currentMemoryId.orEmpty(), file.path),
                                    onCheckedChange = { checked ->
                                        val memoryId = currentMemoryId
                                        if (memoryId != null) {
                                            val key = PrivacyStore.memoryKey(memoryId, file.path)
                                            persist { s ->
                                                s.copy(
                                                    privateMemoryKeys = if (checked) s.privateMemoryKeys + key
                                                    else s.privateMemoryKeys - key
                                                )
                                            }
                                        }
                                    },
                                    headlineContent = { Text(file.title, maxLines = 1) },
                                    supportingContent = { Text(file.path) },
                                )
                            }
                        }
                    }
                }
            }

            // 私密后花园
            item {
                Text(
                    text = "私密后花园：勾上的日记、心愿等，助手查后花园时看不到它。",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                )
            }
            item {
                CardGroup {
                    if (gardenEntries.isEmpty()) {
                        item(headlineContent = { Text("后花园里还没有内容。") })
                    } else {
                        gardenEntries.forEach { entry ->
                            switchItem(
                                checked = PrivacyStore.isPrivateGarden(state, entry.id),
                                onCheckedChange = { checked ->
                                    persist { s ->
                                        s.copy(
                                            privateGardenIds = if (checked) s.privateGardenIds + entry.id
                                            else s.privateGardenIds - entry.id
                                        )
                                    }
                                },
                                headlineContent = { Text(entry.title.ifBlank { "未命名" }, maxLines = 1) },
                                supportingContent = { Text(entry.kind.label) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (noteDialog) {
        AlertDialog(
            onDismissRequest = { noteDialog = false },
            title = { Text("边界说明") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("这段话会原样放进助手每次对话的开头。用平常的话写就行。")
                    OutlinedTextField(
                        value = noteDraft,
                        onValueChange = { noteDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        shape = RoundedCornerShape(16.dp),
                    )
                    TextButton(onClick = { noteDraft = PrivacyStore.DEFAULT_BOUNDARY_NOTE }) {
                        Text("恢复默认句子")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    persist { it.copy(boundaryNote = noteDraft) }
                    noteDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { noteDialog = false }) { Text("取消") }
            },
        )
    }
}

// ============================================================================
// 设置改动记录 / 自检探针（功能 55）
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingChangesPage() {
    val context = LocalContext.current
    val settingsStore: SettingsStore = koinInject()
    val memoryRepository: MemoryRepository = koinInject()
    val settings by settingsStore.settingsFlow.collectAsState()
    val scope = rememberCoroutineScope()

    var log by remember(context) { mutableStateOf(SettingChanges.load(context)) }
    var undoingId by remember { mutableStateOf<String?>(null) }
    var probeNonce by remember { mutableStateOf(0) }

    val probes = remember(settings, probeNonce) { SettingChanges.probe(settings) }
    val entryLines = remember(log) {
        log.entries.associate { it.id to SettingChanges.describeEntry(it) }
    }

    val undo: (String) -> Unit = { entryId ->
        if (undoingId == null) {
            undoingId = entryId
            scope.launch {
                val result = SettingChanges.undo(
                    context = context,
                    entryId = entryId,
                    settingsStore = settingsStore,
                    memoryRepository = memoryRepository,
                )
                log = SettingChanges.load(context)
                undoingId = null
                Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("设置小助手") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { paddingValues ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = paddingValues.calculateTopPadding() + 8.dp,
                bottom = paddingValues.calculateBottomPadding() + 120.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "小助手替你改的设置会记在这里，改错了可以一键改回去。自检只检查、不改任何东西。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 自检探针
            item {
                CardGroup(title = { Text("自检探针") }) {
                    item(
                        headlineContent = { Text("看看哪里可能让助手不干活") },
                        supportingContent = { Text("只检查，不会改任何东西。") },
                        trailingContent = {
                            OutlinedButton(onClick = { probeNonce += 1 }) { Text("重新自检") }
                        },
                    )
                    probes.forEach { probe ->
                        item(
                            headlineContent = { Text(probe.text) },
                            leadingContent = {
                                Text(
                                    text = probeLevelLabel(probe.level),
                                    color = probeLevelColor(probe.level),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            },
                        )
                    }
                }
            }

            // 修改记录
            item {
                CardGroup(title = { Text("修改记录（可撤销）") }) {
                    if (log.entries.isEmpty()) {
                        item(
                            headlineContent = {
                                Text("还没有可撤销的修改。设置小助手或记忆助手改完之后，这里会出现一条记录。")
                            },
                        )
                    } else {
                        log.entries.forEach { entry ->
                            val lines = entryLines[entry.id].orEmpty()
                            item(
                                headlineContent = { Text(entry.title.ifBlank { "改设置" }) },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "${formatTime(entry.createdAt)} · " +
                                                if (entry.undone) "已撤销" else "可撤销",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                        lines.forEach { line ->
                                            Text(line, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                },
                                trailingContent = if (entry.undone) null else {
                                    {
                                        OutlinedButton(
                                            onClick = { undo(entry.id) },
                                            enabled = undoingId == null,
                                        ) {
                                            Text(if (undoingId == entry.id) "正在撤销…" else "撤销")
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun probeLevelLabel(level: ProbeLevel): String = when (level) {
    ProbeLevel.OK -> "正常"
    ProbeLevel.INFO -> "提示"
    ProbeLevel.WARN -> "注意"
}

@Composable
private fun probeLevelColor(level: ProbeLevel): Color = when (level) {
    ProbeLevel.OK -> MaterialTheme.colorScheme.primary
    ProbeLevel.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    ProbeLevel.WARN -> MaterialTheme.colorScheme.error
}
