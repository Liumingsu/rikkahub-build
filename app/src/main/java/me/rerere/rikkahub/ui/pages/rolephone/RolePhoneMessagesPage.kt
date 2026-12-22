package me.rerere.rikkahub.ui.pages.rolephone

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.rolephone.RolePhoneContent
import me.rerere.rikkahub.data.rolephone.RolePhoneMessage
import me.rerere.rikkahub.data.rolephone.RolePhoneThread

/** 短信：会话列表 → 对话气泡，由先生通过 role_phone 工具更新；系统返回键逐级退回。 */
@Composable
fun RolePhoneMessagesPage(
    content: RolePhoneContent,
    onBack: () -> Unit,
) {
    var openThreadId by rememberSaveable { mutableStateOf<String?>(null) }
    val openThread = content.threads.firstOrNull { it.id == openThreadId }

    BackHandler(enabled = openThread != null) {
        openThreadId = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        if (openThread != null) {
            RolePhoneThreadView(
                thread = openThread,
                ownerName = content.ownerName,
                onBack = { openThreadId = null },
            )
        } else {
            RolePhoneThreadList(
                threads = content.threads,
                onBack = onBack,
                onOpen = { openThreadId = it.id },
            )
        }
    }
}

@Composable
private fun RolePhoneThreadList(
    threads: List<RolePhoneThread>,
    onBack: () -> Unit,
    onOpen: (RolePhoneThread) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        RolePhoneTopBar(title = "短信", onBack = onBack)
        if (threads.isEmpty()) {
            RolePhoneEmptyState("还没有短信")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Text(
                        text = "共 ${threads.size} 个会话 · 由先生更新",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                items(threads) { thread ->
                    RolePhoneThreadRow(
                        thread = thread,
                        onClick = { onOpen(thread) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RolePhoneThreadRow(
    thread: RolePhoneThread,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = thread.name.trim().take(1).ifBlank { "?" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = thread.name.ifBlank { "未知联系人" },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = thread.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = thread.preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${thread.messages.size} 条",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RolePhoneThreadView(
    thread: RolePhoneThread,
    ownerName: String,
    onBack: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        RolePhoneTopBar(title = thread.name.ifBlank { "短信" }, onBack = onBack)
        Text(
            text = "从${ownerName}的手机看到的短信 · 由先生更新",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
        )
        if (thread.messages.isEmpty()) {
            RolePhoneEmptyState("还没有消息")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(thread.messages) { message ->
                    RolePhoneBubble(message = message)
                }
            }
        }
    }
}

@Composable
private fun RolePhoneBubble(message: RolePhoneMessage) {
    val scheme = MaterialTheme.colorScheme
    val fromOwner = message.fromOwner
    val bubbleColor = if (fromOwner) scheme.primaryContainer else scheme.surfaceContainerHigh
    val textColor = if (fromOwner) scheme.onPrimaryContainer else scheme.onSurface
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (fromOwner) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = if (fromOwner) 20.dp else 6.dp,
                bottomEnd = if (fromOwner) 6.dp else 20.dp,
            ),
            color = bubbleColor,
            tonalElevation = 0.dp,
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = textColor,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = message.time,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
