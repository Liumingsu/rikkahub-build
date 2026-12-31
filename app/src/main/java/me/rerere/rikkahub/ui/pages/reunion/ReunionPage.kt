package me.rerere.rikkahub.ui.pages.reunion

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.contextCheckpointMessage
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.reunion.ReunionArchive
import me.rerere.rikkahub.data.reunion.ReunionImportException
import me.rerere.rikkahub.data.reunion.ReunionMessage
import me.rerere.rikkahub.data.reunion.ReunionStore
import me.rerere.rikkahub.data.reunion.ReunionSummary
import me.rerere.rikkahub.data.reunion.ReunionVectorState
import me.rerere.rikkahub.data.reunion.ReunionWorker
import me.rerere.rikkahub.data.reunion.ReunionWorkerState
import me.rerere.rikkahub.data.reunion.parseReunionTimestamp
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.ui.context.LocalNavController
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.uuid.Uuid

private const val MSG_PAGE = 60

/**
 * 重逢：导入一份旧对话 → 原文只读 → 本地索引 → 按真实上下文用量滚动写第一人称记忆 → 打开绑定的重逢对话。
 * MVP 明确只作用于当前 assistant；不碰往昔 archive、continuity 表或聊天原文。
 */
@Composable
fun ReunionPage(assistantId: String) {
    val context = LocalContext.current
    val nav = LocalNavController.current
    val repo: ConversationRepository = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val workerStates by ReunionWorker.states.collectAsState()
    val vectorStates by ReunionWorker.vectorStates.collectAsState()

    var archives by remember { mutableStateOf<List<ReunionArchive>>(emptyList()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<ReunionArchive?>(null) }
    var messages by remember { mutableStateOf<List<ReunionMessage>>(emptyList()) }
    var messageOffset by remember { mutableIntStateOf(0) }
    var hasMore by remember { mutableStateOf(false) }
    var msgLoading by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<ReunionMessage>?>(null) }
    var searchLoading by remember { mutableStateOf(false) }
    var selectedSummaries by remember { mutableStateOf<List<ReunionSummary>>(emptyList()) }
    val selected = archives.firstOrNull { it.id == selectedId }

    suspend fun reloadArchives(): List<ReunionArchive> {
        val list = withContext(Dispatchers.IO) { ReunionStore.listArchives(context, assistantId) }
        archives = list
        if (selectedId != null && list.none { it.id == selectedId }) {
            selectedId = list.firstOrNull()?.id
        }
        return list
    }

    LaunchedEffect(assistantId) {
        reloadArchives()
    }

    LaunchedEffect(selectedId) {
        searchText = ""
        searchResults = null
        messageOffset = 0
        messages = emptyList()
        hasMore = false
        if (selectedId != null) {
            msgLoading = true
            val page = withContext(Dispatchers.IO) { ReunionStore.messagesPage(context, selectedId!!, 0, MSG_PAGE) }
            messages = page
            messageOffset = page.size
            hasMore = withContext(Dispatchers.IO) { ReunionStore.countMessages(context, selectedId!!) > page.size }
            msgLoading = false
        }
    }

    // 每写完一份滚动记忆，Worker 会更新 archive.statusMessage，这里跟着刷新摘要计数。
    LaunchedEffect(selectedId, selected?.statusMessage, selected?.stage) {
        val id = selectedId
        selectedSummaries = if (id == null) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                ReunionStore.listSummaries(context, id, ReunionSummary.KIND_ROLLING)
            }
        }
    }

    // 有档案在整理时，页面自动刷新进度；整理本身在 ReunionWorker 的后台协程里继续。
    val anyActive = archives.any { workerStates[it.id]?.running == true || ReunionWorker.isRunning(it.id) }
    LaunchedEffect(anyActive, selectedId) {
        if (!anyActive) return@LaunchedEffect
        while (isActive) {
            delay(1200)
            reloadArchives()
        }
    }
    // Worker 结束的瞬间可能比最后一次轮询更早，这里补一次收尾刷新，避免界面还停在旧的「待整理」。
    val selectedActive = selectedId?.let { workerStates[it]?.running == true || ReunionWorker.isRunning(it) } == true
    LaunchedEffect(selectedId, selectedActive) {
        if (selectedId != null && !selectedActive) reloadArchives()
    }
    // 已就绪的档案自动在后台补齐缺失的语义向量；暂停状态会保留，等用户主动继续。
    LaunchedEffect(archives) {
        ReunionWorker.ensureVectorBackfill(context, archives)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        error = null
        scope.launch {
            try {
                val assistant = settingsStore.settingsFlow.value.assistants.firstOrNull { it.id.toString() == assistantId }
                val character = assistant?.name?.takeIf { it.isNotBlank() } ?: "先生"
                val archive = withContext(Dispatchers.IO) {
                    ReunionStore.importContinuity(context, uri, assistantId, character, "重逢档案")
                }
                selectedId = archive.id
                reloadArchives()
                messages = emptyList()
                searchResults = null
                notice = "已导入 ${archive.messageCount} 条旧对话，正在整理；进度会显示在本页。"
                ReunionWorker.resetVectorState(context, archive.id)
                ReunionWorker.start(context, archive.id)
            } catch (e: ReunionImportException) {
                error = e.message ?: "导入失败"
            } catch (e: Exception) {
                error = "导入失败：${e.message ?: "读取文件时出错"}"
            } finally {
                importing = false
            }
        }
    }

    suspend fun buildReunionSeed(archive: ReunionArchive): List<MessageNode> = withContext(Dispatchers.IO) {
        val rolling = ReunionStore.latestRollingSummary(context, archive.id)
        val finalMemory = archive.finalMemory.trim()
        val hasLegacyFinal = rolling == null &&
            ReunionStore.listSummaries(context, archive.id, ReunionSummary.KIND_FINAL).isNotEmpty()
        val summary = rolling?.content?.trim()?.takeIf { it.isNotEmpty() }
            ?: finalMemory.takeIf { it.isNotEmpty() && hasLegacyFinal }
        val cutoff = when {
            rolling != null -> ReunionStore.orderIndexAtSeq(context, archive.id, rolling.seqEnd)
            hasLegacyFinal || finalMemory.isNotEmpty() -> null
            else -> 0
        }
        val tail = when {
            rolling != null -> ReunionStore.messagesAfterOrderIndex(context, archive.id, cutoff ?: 0)
            hasLegacyFinal || finalMemory.isNotEmpty() -> emptyList()
            else -> ReunionStore.allMessages(context, archive.id)
        }
        buildList {
            // 最新一份滚动记忆是先生自己的第一人称 assistant 消息，不是系统层。
            summary?.let { add(contextCheckpointMessage(it).toMessageNode()) }
            // 最后一次压缩之后还没被压缩的原文跟着进入重逢对话，保持 user/assistant 原角色与原时间。
            for (m in tail) {
                if (m.content.isBlank()) continue
                val created = parseReunionTimestamp(m.timestamp)
                    ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
                val message = if (m.isUser) UIMessage.user(m.content) else UIMessage.assistant(m.content)
                add(message.copy(createdAt = created).toMessageNode())
            }
        }
    }

    fun openReunionChat(archive: ReunionArchive) {
        if (archive.conversationId.isNullOrBlank() && archive.messageCount <= 0) {
            notice = "这份档案里还没有可用的旧对话。"
            return
        }
        if (archive.conversationId.isNullOrBlank() && archive.stage != ReunionStore.STAGE_READY) {
            notice = "等这份重逢档案整理完后再打开；整理中或中断的档案可以点“继续整理”。"
            return
        }
        scope.launch {
            try {
                // 同一个档案重复点“打开”时回到已绑定的重逢对话，不再制造重复新会话。
                val boundChatId = archive.conversationId?.trim()?.takeIf { it.isNotBlank() }?.let {
                    runCatching { Uuid.parse(it) }.getOrNull()
                }
                if (boundChatId != null) {
                    val existing = repo.getConversationById(boundChatId)
                    if (existing != null) {
                        val seed = buildReunionSeed(archive)
                        val hasCheckpoint = existing.messageNodes.any { it.currentMessage.isContextCheckpoint }
                        val memoryNode = seed.firstOrNull()
                        val seeded = if (existing.messageNodes.isEmpty() && seed.isNotEmpty()) {
                            existing.copy(messageNodes = seed)
                        } else if (!hasCheckpoint && memoryNode != null) {
                            // 兼容旧版从空记录开始的重逢窗：把第一人称记忆补到最前面，不重复补尾巴。
                            existing.copy(
                                messageNodes = listOf(memoryNode) + existing.messageNodes,
                            )
                        } else {
                            existing
                        }
                        if (seeded !== existing) repo.updateConversation(seeded)
                        nav.navigate(Screen.Chat(id = boundChatId.toString()))
                        return@launch
                    }
                }
                val chatId = Uuid.random()
                val aid = Uuid.parse(archive.assistantId)
                val settings = settingsStore.settingsFlow.value
                // 重逢窗 = 最新一份滚动记忆（先生本人第一人称 assistant 检查点）
                // + 尚未压缩的尾段原文；更早的原文在窗口顶部向上翻回看，需要回忆时由共享记忆库自动浮现或工具检索。
                val seedNodes = buildReunionSeed(archive)
                if (seedNodes.isEmpty()) {
                    notice = "这份档案里还没有可用的旧对话。"
                    return@launch
                }
                val conversation = Conversation.ofId(chatId, aid, seedNodes, newConversation = false)
                    .bindConfig(settings)
                    .copy(title = "重逢 · ${archive.title}")
                repo.insertConversation(conversation)
                withContext(Dispatchers.IO) { ReunionStore.setConversationId(context, archive.id, chatId.toString()) }
                reloadArchives()
                nav.navigate(Screen.Chat(id = chatId.toString()))
            } catch (e: Exception) {
                error = "打开重逢对话失败：${e.message ?: "创建会话时出错"}"
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = { if (selectedId != null) selectedId = null else nav.popBackStack() }) {
                Text(if (selectedId != null) "档案列表" else "返回")
            }
            Text(
                text = if (selected != null) "重逢 · ${selected.title}" else "重逢",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                enabled = !importing,
                onClick = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            ) { Text(if (importing) "导入中…" else "导入旧对话") }
        }

        error?.let { msg ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                    TextButton(onClick = { error = null }) { Text("知道了") }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        notice?.let { msg ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.weight(1f))
                    TextButton(onClick = { notice = null }) { Text("知道了") }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (selected == null) {
            ArchiveList(
                archives = archives,
                states = workerStates,
                vectorStates = vectorStates,
                onSelect = { selectedId = it.id },
                onImport = { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                previewMemory = { it.finalMemory.take(240) },
            )
        } else {
            val state = workerStates[selected.id]
            ArchiveDetail(
                archive = selected,
                workerState = state,
                vectorState = vectorStates[selected.id],
                messages = messages,
                hasMore = hasMore,
                msgLoading = msgLoading,
                searchText = searchText,
                searchResults = searchResults,
                searchLoading = searchLoading,
                summaries = selectedSummaries,
                onStart = {
                    notice = null
                    ReunionWorker.start(context, selected.id)
                },
                onPauseVector = { ReunionWorker.pauseVectorBackfill(context, selected.id) },
                onResumeVector = { ReunionWorker.resumeVectorBackfill(context, selected.id) },
                onOpenChat = { openReunionChat(selected) },
                onToggleEnabled = {
                    scope.launch {
                        withContext(Dispatchers.IO) { ReunionStore.setEnabled(context, selected.id, !selected.enabled) }
                        reloadArchives()
                    }
                },
                onDelete = { pendingDelete = selected },
                onLoadMore = {
                    if (!msgLoading && hasMore) {
                        scope.launch {
                            msgLoading = true
                            val older = withContext(Dispatchers.IO) { ReunionStore.messagesPage(context, selected.id, messageOffset, MSG_PAGE) }
                            messages = older + messages
                            messageOffset += older.size
                            hasMore = withContext(Dispatchers.IO) { ReunionStore.countMessages(context, selected.id) > messageOffset }
                            msgLoading = false
                        }
                    }
                },
                onSearch = {
                    val q = searchText.trim()
                    if (q.isEmpty()) searchResults = null else {
                        searchLoading = true
                        scope.launch {
                            searchResults = withContext(Dispatchers.IO) { ReunionStore.searchMessages(context, selected.id, q, 60) }
                            searchLoading = false
                        }
                    }
                },
                onClearSearch = { searchText = ""; searchResults = null },
                onSearchText = { searchText = it; if (it.isBlank()) searchResults = null },
            )
        }
    }

    pendingDelete?.let { archive ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除重逢档案？") },
            text = { Text("《${archive.title}》的旧对话原文、索引和滚动记忆都会从本机删除。已有的重逢对话不会被删除，但会失去档案检索来源。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        ReunionWorker.resetVectorState(context, archive.id)
                        withContext(Dispatchers.IO) { ReunionStore.deleteArchive(context, archive.id) }
                        selectedId = null
                        reloadArchives()
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ArchiveList(
    archives: List<ReunionArchive>,
    states: Map<String, ReunionWorkerState>,
    vectorStates: Map<String, ReunionVectorState>,
    onSelect: (ReunionArchive) -> Unit,
    onImport: () -> Unit,
    previewMemory: (ReunionArchive) -> String,
) {
    if (archives.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("还没有重逢档案", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "导入一份 Continuity 的完整对话 JSON。旧对话只会保存在本机，按当前助手隔离，不写回往昔，也不上传云端。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onImport) { Text("导入旧对话") }
        }
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Text(
                "导入 Continuity JSON 后先生会自己整理记忆；原文保持只读，可以搜索回看。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        items(archives, key = { it.id }) { archive ->
            val state = states[archive.id]
            val vector = vectorStates[archive.id]
            Card(onClick = { onSelect(archive) }) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(archive.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(stageLabel(archive, state), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        "${archive.messageCount} 轮旧对话 · 导入于 ${formatTime(archive.importedAt)}" +
                            if (archive.exportedAt.isNotBlank()) " · 导出于 ${archive.exportedAt.take(16).replace('T', ' ')}" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val active = state?.running == true || ReunionWorker.isRunning(archive.id)
                    if (active) {
                        val st = state ?: ReunionWorkerState(archiveId = archive.id)
                        if (st.progressTotal > 0) {
                            LinearProgressIndicator(progress = { (st.progress.toFloat() / st.progressTotal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(state?.message ?: archive.statusMessage, style = MaterialTheme.typography.bodySmall)
                    } else if (archive.finalMemory.isNotBlank()) {
                        Text(previewMemory(archive), style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    } else if (archive.statusMessage.isNotBlank()) {
                        Text(archive.statusMessage, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (!active && vector != null && (vector.running || vector.paused || vector.isError || vector.progressTotal > 0)) {
                        if (vector.running && vector.progressTotal > 0) {
                            LinearProgressIndicator(
                                progress = { (vector.progress.toFloat() / vector.progressTotal).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            vector.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (vector.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveDetail(
    archive: ReunionArchive,
    workerState: ReunionWorkerState?,
    vectorState: ReunionVectorState?,
    messages: List<ReunionMessage>,
    hasMore: Boolean,
    msgLoading: Boolean,
    searchText: String,
    searchResults: List<ReunionMessage>?,
    searchLoading: Boolean,
    summaries: List<ReunionSummary>,
    onStart: () -> Unit,
    onPauseVector: () -> Unit,
    onResumeVector: () -> Unit,
    onOpenChat: () -> Unit,
    onToggleEnabled: () -> Unit,
    onDelete: () -> Unit,
    onLoadMore: () -> Unit,
    onSearch: () -> Unit,
    onSearchText: (String) -> Unit,
    onClearSearch: () -> Unit,
) {
    val running = workerState?.running == true || ReunionWorker.isRunning(archive.id)
    val interrupted = !running && archive.isBusy
    val canOpen = !running && (
        archive.conversationId?.isNotBlank() == true || archive.isReady
        )
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stageLabel(archive, workerState), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            "${archive.messageCount} 轮" + if (archive.exportedAt.isNotBlank()) " · ${archive.exportedAt.take(10)}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (running) {
                        val st = workerState
                        if (st != null && st.progressTotal > 0) {
                            LinearProgressIndicator(progress = { (st.progress.toFloat() / st.progressTotal).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            Text("${st.progress} / ${st.progressTotal} 条 · ${st.message}", style = MaterialTheme.typography.bodySmall)
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(workerState?.message ?: archive.statusMessage, style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (workerState?.message?.isNotBlank() == true) {
                        Text(
                            workerState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (workerState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (archive.statusMessage.isNotBlank()) {
                        Text(archive.statusMessage, style = MaterialTheme.typography.bodySmall, color = if (archive.stage == ReunionStore.STAGE_ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (summaries.isNotEmpty()) {
                        val latest = summaries.lastOrNull()
                        Text(
                            "已滚动压缩 ${summaries.size} 次 · 最新记忆覆盖到 #${latest?.seqEnd ?: 0}" +
                                if (latest?.modelName?.isNotBlank() == true) " · ${latest.modelName}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (vectorState != null && (vectorState.running || vectorState.paused || vectorState.isError || vectorState.progressTotal > 0)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("语义索引补齐", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            if (vectorState.running) {
                                if (vectorState.progressTotal > 0) {
                                    LinearProgressIndicator(
                                        progress = { (vectorState.progress.toFloat() / vectorState.progressTotal).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                            if (vectorState.message.isNotBlank()) {
                                Text(
                                    vectorState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (vectorState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (vectorState.running) {
                                TextButton(onClick = onPauseVector) { Text("暂停补索引") }
                            } else if (vectorState.paused || vectorState.isError) {
                                TextButton(onClick = onResumeVector) { Text(if (vectorState.isError) "重新补索引" else "继续补索引") }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onStart, enabled = !running) {
                            Text(
                                when {
                                    running -> "整理中…"
                                    archive.stage == ReunionStore.STAGE_ERROR || interrupted -> "继续整理"
                                    archive.stage == ReunionStore.STAGE_READY -> "重新整理"
                                    else -> "开始整理"
                                }
                            )
                        }
                        Button(onClick = onOpenChat, enabled = canOpen) { Text("打开重逢对话") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onToggleEnabled) { Text(if (archive.enabled) "停用档案检索" else "启用档案检索") }
                        TextButton(onClick = onDelete) { Text("删除档案", color = MaterialTheme.colorScheme.error) }
                    }
                    Text(
                        "整理时每达到真实上下文用量的 60%–80% 就滚动写一份第一人称记忆；最新记忆和尚未压缩的尾段原文进入重逢对话，更早的原文在聊天窗口顶部向上翻看，不再暴露任何 reunion_search 原文工具。大档案整理完成后会在后台补齐语义索引（可暂停/继续），整理与聊天优先；旧 Elowen 对话不会被带入，旧事自动从共享记忆库浮现。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (archive.finalMemory.isNotBlank()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "最新一份滚动记忆" + if (summaries.isNotEmpty()) "（共 ${summaries.size} 份）" else "",
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(archive.finalMemory, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        if (archive.finalModel.isNotBlank()) {
                            Text("由 ${archive.finalModel} 整理", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                }
            }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchText,
                    onValueChange = onSearchText,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("搜索旧对话原文") },
                )
                TextButton(onClick = onSearch, enabled = !searchLoading && searchText.isNotBlank()) { Text(if (searchLoading) "找…" else "搜索") }
                if (searchResults != null) TextButton(onClick = onClearSearch) { Text("清除") }
            }
        }
        val shown = searchResults ?: messages
        item {
            Text(
                if (searchResults != null) "搜索结果 ${shown.size} 条" else "旧对话原文（最新在前，按时间正序显示本页）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!msgLoading && hasMore && searchResults == null) {
            item { TextButton(onClick = onLoadMore) { Text("加载更早的 ${MSG_PAGE} 条") } }
        }
        if (searchResults != null && shown.isEmpty() && !searchLoading) {
            item { Text("没有找到包含「${searchText.trim()}」的原文。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(shown, key = { "${it.id}-${it.orderIndex}" }) { message ->
            MessageCard(message)
        }
        if (msgLoading) item {
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
        }
    }
}

@Composable
private fun MessageCard(message: ReunionMessage) {
    val mine = message.isUser
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (mine) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message.roleLabel, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    "#${message.seq}" + if (message.timestamp.isNotBlank()) " · ${message.timestamp.take(16).replace('T', ' ')}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(message.content.ifBlank { "（空消息）" }, style = MaterialTheme.typography.bodyMedium)
            if (message.thinking.isNotBlank()) {
                Text("思考：${message.thinking.take(300)}${if (message.thinking.length > 300) "…" else ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (message.toolCalls.isNotBlank()) {
                Text("含工具调用", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private fun stageLabel(archive: ReunionArchive, state: ReunionWorkerState?): String {
    if (state?.running == true) {
        return when (state.stage) {
            ReunionStore.STAGE_CHUNKING -> "分块中…"
            ReunionStore.STAGE_INDEXING -> "建索引中…"
            ReunionStore.STAGE_SUMMARIZING -> "整理记忆中…"
            else -> "整理中…"
        }
    }
    if (archive.isBusy && !ReunionWorker.isRunning(archive.id)) return "上次整理中断"
    return when (archive.stage) {
        ReunionStore.STAGE_PARSED -> "待整理"
        ReunionStore.STAGE_CHUNKING -> "分块"
        ReunionStore.STAGE_INDEXING -> "建索引"
        ReunionStore.STAGE_SUMMARIZING -> "整理记忆"
        ReunionStore.STAGE_READY -> "已就绪"
        ReunionStore.STAGE_ERROR -> "需要继续"
        else -> "重逢"
    }
}

private fun formatTime(ms: Long): String {
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
    return fmt.format(java.util.Date(ms))
}
