package me.rerere.rikkahub.ui.pages.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val archivedDateFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

private fun Long.toArchivedDate(): String = Instant.ofEpochMilli(this).let(archivedDateFormat::format)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedAssistantPage(id: String) {
    val settings = LocalSettings.current
    val repo: ConversationRepository = koinInject()
    val assistantVm: AssistantVM = koinViewModel()
    val assistant = remember(settings.assistants, id) { settings.assistants.firstOrNull { it.id.toString() == id } }
    val navController = LocalNavController.current

    if (assistant == null) {
        Scaffold(topBar = { TopAppBar(title = { Text("已归档助手") }, navigationIcon = { BackButton() }) }) { padding ->
            Text("找不到这个助手", modifier = Modifier.padding(padding).padding(16.dp))
        }
        return
    }

    val conversations by remember(assistant.id) { repo.getConversationsOfAssistant(assistant.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("已归档助手") },
                navigationIcon = { BackButton() },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        UIAvatar(
                            name = assistant.name.ifBlank { "未命名助手" },
                            value = assistant.avatar,
                            modifier = Modifier.size(96.dp),
                        )
                        Text(
                            text = assistant.name.ifBlank { "未命名助手" },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text(
                                text = assistant.archivedAt?.let { "归档于 ${it.toArchivedDate()} · 只读" } ?: "活跃 · 可恢复",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        if (assistant.systemPrompt.isNotBlank()) {
                            Text(
                                text = assistant.systemPrompt,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (assistant.archivedAt != null) {
                            Button(onClick = { assistantVm.restoreAssistant(assistant) }) {
                                Text("恢复助手")
                            }
                        }
                    }
                }
            }
            item {
                Text(
                    text = "归档助手已停止心跳、自动消息和后台任务。下面的历史对话只读保存，不会发送给模型。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            item {
                Text(
                    text = "历史对话（${conversations.size}）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (conversations.isEmpty()) {
                item {
                    Text(
                        text = "没有保存下来的对话。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            items(conversations, key = { it.id.toString() }) { conversation ->
                ArchivedConversationCard(
                    conversation = conversation,
                    onClick = { navController.navigate(Screen.ArchivedConversation(conversation.id.toString())) },
                )
            }
        }
    }
}

@Composable
private fun ArchivedConversationCard(conversation: Conversation, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = conversation.title.ifBlank { "未命名对话" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${conversation.updateAt.toEpochMilliseconds().toArchivedDate()} · 只读查看",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedConversationPage(id: String) {
    val repo: ConversationRepository = koinInject()
    var conversation by remember { mutableStateOf<Conversation?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(id) {
        val uuid = runCatching { kotlin.uuid.Uuid.parse(id) }.getOrNull()
        conversation = uuid?.let { repo.getConversationById(it) }
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = conversation?.title?.ifBlank { "只读对话" } ?: "只读对话",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
            )
        }
    ) { padding ->
        val current = conversation
        if (loading || current == null) {
            Text(
                text = if (loading) "正在读取…" else "找不到这个对话",
                modifier = Modifier.padding(padding).padding(16.dp),
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "只读 · 归档对话不会发送或继续生成",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(current.currentMessages, key = { it.id.toString() }) { message ->
                val text = archivedMessageText(message)
                if (text.isNotBlank()) {
                    val isUser = message.role == MessageRole.USER
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(0.9f),
                            shape = RoundedCornerShape(16.dp),
                            color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = if (isUser) "诉诉" else "助手",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(text = text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun archivedMessageText(message: UIMessage): String {
    val texts = message.parts.mapNotNull { part ->
        when (part) {
            is UIMessagePart.Text -> part.text.takeIf { it.isNotBlank() }
            is UIMessagePart.Image -> "[图片]"
            is UIMessagePart.Document -> "[文件]"
            else -> null
        }
    }
    return texts.joinToString("\n").ifBlank { if (message.isContextCheckpoint) "（上下文摘要）" else "" }
}
