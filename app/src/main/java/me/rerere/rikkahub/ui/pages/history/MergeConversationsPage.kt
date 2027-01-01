package me.rerere.rikkahub.ui.pages.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationMergePlan
import me.rerere.rikkahub.data.model.ConversationMergePlanner
import me.rerere.rikkahub.data.repository.ConversationMergeResult
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toLocalDateTime
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

/**
 * 把来源助手的多段对话按“目标对话当天没有真实记录”的空白自然日，合并成目标助手名下的一段新对话。
 * 目标对话和来源对话都不会被改动；冲突日整天不迁，并在确认前列明。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeConversationsPage() {
    val navController = LocalNavController.current
    val settingsStore = koinInject<SettingsStore>()
    val repository = koinInject<ConversationRepository>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val activeAssistants = remember(settings.assistants) {
        settings.assistants.filter { it.archivedAt == null }
    }
    val allAssistants = settings.assistants

    var targetAssistantId by rememberSaveable { mutableStateOf(settings.assistantId.toString()) }
    var sourceAssistantId by rememberSaveable { mutableStateOf("") }
    var targetConversationId by rememberSaveable { mutableStateOf("") }
    var selectedSourceIds by remember { mutableStateOf(emptyList<Uuid>()) }
    var loadedSources by remember { mutableStateOf(emptyMap<Uuid, Conversation>()) }
    var loadingSources by remember { mutableStateOf(false) }
    var targetConversation by remember { mutableStateOf<Conversation?>(null) }
    var showConfirm by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var mergeResult by remember { mutableStateOf<ConversationMergeResult?>(null) }

    LaunchedEffect(activeAssistants) {
        if (activeAssistants.none { it.id.toString() == targetAssistantId }) {
            targetAssistantId = activeAssistants.firstOrNull()?.id?.toString().orEmpty()
        }
    }
    LaunchedEffect(allAssistants, targetAssistantId) {
        if (allAssistants.none { it.id.toString() == sourceAssistantId } || sourceAssistantId == targetAssistantId) {
            sourceAssistantId = allAssistants.firstOrNull { it.id.toString() != targetAssistantId }
                ?.id?.toString().orEmpty()
        }
    }

    val targetAssistantsUuid = remember(targetAssistantId) {
        runCatching { Uuid.parse(targetAssistantId) }.getOrNull()
    }
    val targetConversationsFlow = remember(targetAssistantsUuid) {
        targetAssistantsUuid?.let { repository.getConversationsOfAssistant(it) }
            ?: flowOf(emptyList<Conversation>())
    }
    val targetConversations by targetConversationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    val sourceAssistantUuid = remember(sourceAssistantId) {
        runCatching { Uuid.parse(sourceAssistantId) }.getOrNull()
    }
    val sourceConversationsFlow = remember(sourceAssistantUuid) {
        sourceAssistantUuid?.let { repository.getConversationsOfAssistant(it) }
            ?: flowOf(emptyList<Conversation>())
    }
    val sourceConversations by sourceConversationsFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(targetConversations, targetAssistantId) {
        if (targetConversations.none { it.id.toString() == targetConversationId }) {
            targetConversationId = targetConversations.firstOrNull()?.id?.toString().orEmpty()
        }
    }
    LaunchedEffect(sourceAssistantId) {
        selectedSourceIds = emptyList()
        loadedSources = emptyMap()
    }
    LaunchedEffect(selectedSourceIds) {
        val missing = selectedSourceIds.filter { it !in loadedSources }
        if (missing.isNotEmpty() && !loadingSources) {
            loadingSources = true
            try {
                val loaded = missing.mapNotNull { repository.getConversationById(it) }
                loadedSources = loadedSources + loaded.associateBy { it.id }
            } finally {
                loadingSources = false
            }
        }
    }

    val targetUuid = remember(targetConversationId) {
        runCatching { Uuid.parse(targetConversationId) }.getOrNull()
    }
    LaunchedEffect(targetUuid) {
        targetConversation = targetUuid?.let { repository.getConversationById(it) }
        error = null
    }

    val selectedSources = selectedSourceIds.mapNotNull { loadedSources[it] }
    val plan: ConversationMergePlan? = remember(targetConversation, selectedSources, selectedSourceIds) {
        val target = targetConversation
        if (
            target == null ||
            selectedSourceIds.isEmpty() ||
            selectedSources.size != selectedSourceIds.size
        ) {
            null
        } else {
            ConversationMergePlanner.plan(target, selectedSources)
        }
    }
    val assistantName = { id: String ->
        settings.assistants.firstOrNull { it.id.toString() == id }?.name ?: "助手"
    }

    fun toggleSource(id: Uuid) {
        selectedSourceIds = if (id in selectedSourceIds) {
            selectedSourceIds - id
        } else {
            selectedSourceIds + id
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("合并对话") },
                navigationIcon = { BackButton() },
            )
        },
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "merge-intro") {
                Text(
                    text = "只会把来源对话天里、目标对话当天没有真实消息的日期整天迁入。" +
                        "合并会新建一段对话，目标与来源原对话都保留；每天按北京时间的消息日期判断。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item(key = "target-assistant-title") {
                Text("目标助手", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            item(key = "target-assistant-picker") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(activeAssistants, key = { "target-assistant-${it.id}" }) { assistant ->
                        FilterChip(
                            selected = assistant.id.toString() == targetAssistantId,
                            onClick = {
                                targetAssistantId = assistant.id.toString()
                                error = null
                            },
                            label = { Text(assistant.name) },
                        )
                    }
                }
            }

            item(key = "target-conversation-title") {
                Text(
                    "目标对话（${assistantName(targetAssistantId)}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (targetConversations.isEmpty()) {
                item(key = "no-target-conversations") {
                    Text("这个助手还没有对话。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                items(targetConversations, key = { "target-conversation-${it.id}" }) { conversation ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { targetConversationId = conversation.id.toString() }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = conversation.id.toString() == targetConversationId,
                            onClick = { targetConversationId = conversation.id.toString() },
                        )
                        Column(modifier = Modifier.padding(start = 4.dp)) {
                            Text(
                                conversation.title.ifBlank { "未命名对话" },
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "更新于 ${conversation.updateAt.toLocalDateTime()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "source-assistant-title") {
                Text(
                    "来源助手（可多选它的对话）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            item(key = "source-assistant-picker") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(allAssistants, key = { "source-assistant-${it.id}" }) { assistant ->
                        FilterChip(
                            selected = assistant.id.toString() == sourceAssistantId,
                            onClick = {
                                sourceAssistantId = assistant.id.toString()
                                error = null
                            },
                            label = { Text(assistant.name) },
                        )
                    }
                }
            }

            if (sourceConversations.isEmpty()) {
                item(key = "no-source-conversations") {
                    Text("这个助手还没有对话。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                items(sourceConversations, key = { "source-conversation-${it.id}" }) { conversation ->
                    val checked = conversation.id in selectedSourceIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { toggleSource(conversation.id) }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { toggleSource(conversation.id) },
                        )
                        Column(modifier = Modifier.padding(start = 4.dp)) {
                            Text(
                                conversation.title.ifBlank { "未命名对话" },
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "更新于 ${conversation.updateAt.toLocalDateTime()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "merge-preview") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("合并预览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    when {
                        targetConversation == null -> Text(
                            "请先选择目标对话。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        selectedSourceIds.isEmpty() -> Text(
                            "请从来源助手里勾选要合并的对话。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        plan == null -> Text(
                            "正在读取选中的来源对话…",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        else -> {
                            if (plan.eligibleDays.isEmpty()) {
                                Text(
                                    "当前选中的来源对话没有可迁入的空白日。",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    "可迁入 ${plan.eligibleDays.size} 天，共 ${plan.eligibleMessageCount} 条消息",
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "迁入日期：${plan.eligibleDates.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (plan.targetConflictDays.isNotEmpty()) {
                                Text(
                                    "目标当天已有记录，整天不迁：${plan.targetConflictDays.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (plan.sourceConflictDays.isNotEmpty()) {
                                Text(
                                    "选中的多段来源同一天都有记录，整天不迁：${plan.sourceConflictDays.joinToString("、")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    if (error != null) {
                        Text(
                            error.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = plan?.eligibleDays?.isNotEmpty() == true && !merging,
                        onClick = { showConfirm = true },
                    ) {
                        Text(
                            if (plan != null && plan.eligibleDays.isNotEmpty()) {
                                "合并 ${plan.eligibleDays.size} 天，新建对话"
                            } else {
                                "没有可合并的日期"
                            }
                        )
                    }
                }
            }
        }
    }

    if (showConfirm && plan != null && targetConversation != null) {
        val selectedPlan = plan
        AlertDialog(
            onDismissRequest = { if (!merging) showConfirm = false },
            title = { Text("确认合并") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("会新建一段合并对话，不会改动目标或来源的原对话。")
                    Text("迁入 ${selectedPlan.eligibleDays.size} 天，共 ${selectedPlan.eligibleMessageCount} 条消息。")
                    if (selectedPlan.targetConflictDays.isNotEmpty()) {
                        Text("目标当天已有记录、不迁入：${selectedPlan.targetConflictDays.joinToString("、")}")
                    }
                    if (selectedPlan.sourceConflictDays.isNotEmpty()) {
                        Text("多段来源同一天都有记录、不迁入：${selectedPlan.sourceConflictDays.joinToString("、")}")
                    }
                    Text("旧上下文压缩摘要不会复制进新对话。")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !merging,
                    onClick = {
                        showConfirm = false
                        if (targetUuid != null) {
                            scope.launch {
                                merging = true
                                error = null
                                try {
                                    val result = repository.mergeConversations(
                                        targetConversationId = targetUuid,
                                        sourceConversationIds = selectedSourceIds,
                                    )
                                    if (result == null) {
                                        error = "目标或来源对话已经不存在，请重新选择。"
                                    } else {
                                        mergeResult = result
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: "合并失败，请稍后再试。"
                                } finally {
                                    merging = false
                                }
                            }
                        }
                    },
                ) {
                    Text(if (merging) "合并中…" else "开始合并")
                }
            },
            dismissButton = {
                TextButton(enabled = !merging, onClick = { showConfirm = false }) {
                    Text("再看看")
                }
            },
        )
    }

    mergeResult?.let { result ->
        val newConversation = result.conversation
        val plan = result.plan
        AlertDialog(
            onDismissRequest = { mergeResult = null },
            title = { Text(if (newConversation != null) "合并完成" else "没有可迁入的空白日") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (newConversation != null) {
                        Text("已新建一段合并对话，目标和来源原对话都还在。")
                        Text("迁入 ${plan.eligibleDays.size} 天，共 ${plan.eligibleMessageCount} 条消息。")
                    } else {
                        Text("刚刚重新核对后发现没有可迁入的空白日，没有创建新对话。")
                    }
                    if (plan.targetConflictDays.isNotEmpty()) {
                        Text("目标已有记录、未迁入：${plan.targetConflictDays.joinToString("、")}")
                    }
                    if (plan.sourceConflictDays.isNotEmpty()) {
                        Text("多段来源同一天都有记录、未迁入：${plan.sourceConflictDays.joinToString("、")}")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        mergeResult = null
                        if (newConversation != null) {
                            navigateToChatPage(navController, newConversation.id)
                        }
                    },
                ) {
                    Text(if (newConversation != null) "打开新对话" else "知道了")
                }
            },
            dismissButton = {
                if (newConversation != null) {
                    TextButton(onClick = { mergeResult = null }) {
                        Text("留在此页")
                    }
                }
            },
        )
    }
}
