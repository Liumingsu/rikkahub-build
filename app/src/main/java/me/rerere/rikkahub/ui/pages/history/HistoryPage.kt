package me.rerere.rikkahub.ui.pages.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.core.MessageRole
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val MESSAGE_TIME_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryPage(vm: HistoryVM = koinViewModel()) {
    val navController = LocalNavController.current
    val history by vm.messageHistory.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedDateEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.refreshMessageHistory()
    }

    val selectedDate = selectedDateEpochDay?.let { LocalDate.ofEpochDay(it) }
    val today = LocalDate.now()
    val filtered = remember(history.items, query, selectedDate) {
        val keyword = query.trim()
        history.items.filter { item ->
            (selectedDate == null || item.time.toLocalDate() == selectedDate) &&
                (keyword.isEmpty() || item.text.contains(keyword, ignoreCase = true))
        }
    }
    val grouped = remember(filtered) {
        filtered.groupBy { it.time.toLocalDate() }
            .entries
            .sortedByDescending { it.key }
    }

    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = selectedDateEpochDay
                ?.let { LocalDate.ofEpochDay(it) }
                ?.atStartOfDay(ZoneOffset.UTC)
                ?.toInstant()
                ?.toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val picked = pickerState.selectedDateMillis
                        if (picked != null) {
                            selectedDateEpochDay = Instant.ofEpochMilli(picked)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .toEpochDay()
                        } else {
                            selectedDateEpochDay = null
                        }
                        showDatePicker = false
                    },
                ) { Text("就看这天") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("算了") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { BackButton() },
                title = { Text("聊天记录") },
                actions = {
                    IconButton(
                        onClick = { vm.refreshMessageHistory() },
                        enabled = !history.isLoading,
                    ) {
                        Icon(
                            HugeIcons.Refresh01,
                            contentDescription = "刷新聊天记录",
                        )
                    }
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(
                            HugeIcons.Calendar03,
                            contentDescription = "按消息日期筛选",
                            tint = if (selectedDate != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                LocalContentColor.current
                            },
                        )
                    }
                    TextButton(
                        onClick = { navController.navigate(Screen.HistoryConversations) },
                    ) {
                        Text("会话")
                    }
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("搜索聊天内容") },
                leadingIcon = {
                    Icon(HugeIcons.GlobalSearch, contentDescription = null)
                },
                shape = RoundedCornerShape(50),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )

            MessageDateFilterRow(
                dateFilter = selectedDate,
                onDateClick = { showDatePicker = true },
                onClear = { selectedDateEpochDay = null },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val assistantName = history.assistantName.ifBlank { "助手" }
                Text(
                    text = buildString {
                        append("与")
                        append(assistantName)
                        append(" · 共 ")
                        append(history.items.size)
                        append(" 条")
                        if (filtered.size != history.items.size) {
                            append("（当前 ")
                            append(filtered.size)
                            append(" 条）")
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (query.isNotBlank() || selectedDate != null) {
                    TextButton(
                        onClick = {
                            query = ""
                            selectedDateEpochDay = null
                        },
                    ) {
                        Text("清除筛选")
                    }
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                if (history.isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                when {
                    history.error != null && history.items.isEmpty() -> {
                        HistoryMessageEmptyState(
                            title = "读取聊天记录失败",
                            detail = history.error,
                            actionText = "重试",
                            onAction = { vm.refreshMessageHistory() },
                        )
                    }

                    filtered.isEmpty() && !history.isLoading -> {
                        HistoryMessageEmptyState(
                            title = if (query.isNotBlank() || selectedDate != null) {
                                "没有找到匹配的聊天记录"
                            } else {
                                "还没有聊天记录"
                            },
                            detail = null,
                            actionText = if (query.isNotBlank() || selectedDate != null) "清除筛选" else null,
                            onAction = {
                                query = ""
                                selectedDateEpochDay = null
                            },
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            grouped.forEach { (date, dateItems) ->
                                item(key = "history-message-date-$date") {
                                    Text(
                                        text = historyDateGroupTitle(date, today),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
                                    )
                                }
                                items(
                                    items = dateItems,
                                    key = { item ->
                                        "${item.conversationId}-${item.nodeId}-${item.messageId}"
                                    },
                                ) { item ->
                                    MessageHistoryCard(
                                        item = item,
                                        assistantName = history.assistantName,
                                        onClick = {
                                            navigateToChatPage(
                                                navController,
                                                chatId = item.conversationId,
                                                nodeId = item.nodeId,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageDateFilterRow(
    dateFilter: LocalDate?,
    onDateClick: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = onDateClick,
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(min = 48.dp),
            shape = RoundedCornerShape(50),
            color = if (dateFilter != null) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            contentColor = if (dateFilter != null) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    HugeIcons.Calendar03,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (dateFilter != null) {
                        "按消息日期筛选：$dateFilter"
                    } else {
                        "按消息日期筛选"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (dateFilter != null) {
            TextButton(onClick = onClear) {
                Text("清除")
            }
        }
    }
}

@Composable
private fun MessageHistoryCard(
    item: MessageHistoryItem,
    assistantName: String,
    onClick: () -> Unit,
) {
    val senderName = if (item.role == MessageRole.USER) {
        "你"
    } else {
        assistantName.ifBlank { "助手" }
    }
    val timeLabel = remember(item.time) { item.time.format(MESSAGE_TIME_FORMATTER) }
    val isUser = item.role == MessageRole.USER
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isUser) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (isUser) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                ) {
                    Text(
                        text = senderName,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (item.conversationTitle.isNotBlank()) {
                Text(
                    text = item.conversationTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HistoryMessageEmptyState(
    title: String,
    detail: String?,
    actionText: String?,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Calendar03,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionText != null) {
            TextButton(onClick = onAction) {
                Text(actionText)
            }
        }
    }
}
