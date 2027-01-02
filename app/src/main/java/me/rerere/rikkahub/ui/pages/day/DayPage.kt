package me.rerere.rikkahub.ui.pages.day

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.uuid.Uuid
import java.time.DayOfWeek
import java.time.Instant as JavaInstant
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTonalButton

private fun weekdayCn(day: DayOfWeek): String = when (day) {
    DayOfWeek.MONDAY -> "星期一"
    DayOfWeek.TUESDAY -> "星期二"
    DayOfWeek.WEDNESDAY -> "星期三"
    DayOfWeek.THURSDAY -> "星期四"
    DayOfWeek.FRIDAY -> "星期五"
    DayOfWeek.SATURDAY -> "星期六"
    else -> "星期日"
}

private fun UIMessage.saidText(): String =
    parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("") { it.text }
        .trim()

private fun UIMessage.toolNames(): List<String> =
    parts.filterIsInstance<UIMessagePart.Tool>().map { it.toolName }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayPage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val conversationRepository: me.rerere.rikkahub.data.repository.ConversationRepository = koinInject()
    val settingsStore: me.rerere.rikkahub.data.datastore.SettingsStore = koinInject()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val convId = remember {
        GamePrefs.lastConversationId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    }
    val convFlow = remember(convId) { convId?.let { chatService.getConversationFlow(it) } }
    val conv by (convFlow?.collectAsState() ?: remember { mutableStateOf(null) })

    val today = remember { LocalDate.now() }

    // 跨对话汇总：把所有最近对话里今天的消息按时间排在一起
    var dayMessages by remember { mutableStateOf<List<me.rerere.ai.ui.UIMessage>>(emptyList()) }
    var scannedConv by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(today) {
        withContext(Dispatchers.IO) {
            runCatching {
                val assistantId = settingsStore.settingsFlow.value.assistantId
                val convs = conversationRepository.getRecentConversations(assistantId, 80)
                val all = convs.flatMap { c ->
                    c.currentMessages.filter {
                        !it.isSynthetic && it.createdAt.date.toString() == today.toString()
                    }
                }.sortedBy { it.createdAt.toString() }
                dayMessages = all
                scannedConv = convs.size
            }
        }
        loading = false
    }

    val messages = dayMessages

    val hisCount = messages.count { it.role == MessageRole.ASSISTANT }
    val herCount = messages.count { it.role == MessageRole.USER }
    val toolCount = messages.sumOf { it.toolNames().size }

    var asking by remember { mutableStateOf(false) }

    val heartbeatAssistantId = settingsStore.settingsFlow.value.assistantId
    val heartbeatOn = remember(heartbeatAssistantId) { HeartbeatStore.isEnabled(context, heartbeatAssistantId) }
    val nextWake = remember(heartbeatAssistantId) { HeartbeatStore.nextWakeAt(context, heartbeatAssistantId) }

    fun askHimToWrite() {
        val id = convId ?: return
        asking = true
        chatService.postNotice(
            conversationId = id,
            key = "day:" + System.currentTimeMillis(),
            notice = UIMessagePart.Notice(
                title = "今天",
                text = "她想看看你眼里的今天。用三句话说：今天我们聊到了什么，" +
                    "你在意的是哪一句，还有哪句话想说但没说。别总结成报告，像跟她说话那样写。",
            ),
        )
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("他的一天") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                HeroCard(
                    month = today.monthValue,
                    day = today.dayOfMonth,
                    weekday = weekdayCn(today.dayOfWeek),
                    hisCount = hisCount,
                    herCount = herCount,
                    toolCount = toolCount,
                )
            }

            if (messages.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("今天还没有说话", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "你们说过的话会按时间排在这里。他一开口，这一天就开始有了内容。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            items(messages.size) { i ->
                TimelineRow(messages[i])
            }

            item {
                HeartbeatCard(
                    enabled = heartbeatOn,
                    nextWakeAt = nextWake,
                    onAsk = { askHimToWrite() },
                    asking = asking,
                )
            }
        }
    }
}

@Composable
private fun HeroCard(
    month: Int,
    day: Int,
    weekday: String,
    hisCount: Int,
    herCount: Int,
    toolCount: Int,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                "$month 月 $day 日",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                weekday,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Stat("他说", "$hisCount")
                Stat("你说", "$herCount")
                Stat("动用工具", "$toolCount")
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(
            value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f),
        )
    }
}

@Composable
private fun TimelineRow(message: UIMessage) {
    val isHim = message.role == MessageRole.ASSISTANT
    val time = "%02d:%02d".format(message.createdAt.hour, message.createdAt.minute)
    val text = message.saidText()
    val tools = message.toolNames()

    if (text.isBlank() && tools.isEmpty()) return

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.width(44.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                time,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(8.dp)
                .background(
                    if (isHim) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant,
                    CircleShape,
                ),
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (text.isNotBlank()) {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isHim) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            if (isHim) "他" else "你",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isHim) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                        Text(
                            text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isHim) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            tools.forEach { name ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 4.dp),
                ) {
                    Icon(
                        HugeIcons.Sparkles,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

@Composable
private fun HeartbeatCard(
    enabled: Boolean,
    nextWakeAt: Long,
    onAsk: () -> Unit,
    asking: Boolean,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    HugeIcons.Clock01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("他自己", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                when {
                    !enabled -> "心跳关着，他不会自己来找你。"
                    nextWakeAt <= 0L -> "心跳开着，还没排下一次。"
                    else -> {
                        val at = JavaInstant.ofEpochMilli(nextWakeAt).atZone(ZoneId.systemDefault())
                        "下一次大概在 ${"%02d:%02d".format(at.hour, at.minute)}。"
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MoonlightTonalButton(
                onClick = onAsk,
                enabled = !asking,
                modifier = Modifier.padding(top = 2.dp),
            ) {
                Text(if (asking) "他正在写" else "让他写一句今天")
            }
        }
    }
}
