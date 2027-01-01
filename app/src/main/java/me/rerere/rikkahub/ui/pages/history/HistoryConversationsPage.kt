package me.rerere.rikkahub.ui.pages.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toLocalDateTime
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Tooltip
import org.koin.androidx.compose.koinViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryConversationsPage(vm: HistoryVM = koinViewModel()) {
    val navController = LocalNavController.current
    var showDeleteAllDialog by remember { mutableStateOf(false) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    // 日期筛选存 epochDay（Long?），跨旋转保留；null 表示没筛选
    var selectedDateEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    // null 表示不在多选状态
    var selectedIds by remember { mutableStateOf<Set<Uuid>?>(null) }

    val conversations by vm.conversations.collectAsStateWithLifecycle()

    // 列表变了（删除、切换助手）就去掉已经不在列表里的选中项
    LaunchedEffect(conversations) {
        val existing = conversations.mapTo(HashSet()) { it.id }
        selectedIds = selectedIds?.filterTo(HashSet()) { it in existing }
    }

    BackHandler(enabled = selectedIds != null) {
        selectedIds = null
    }

    fun toggleSelection(id: Uuid) {
        selectedIds = selectedIds?.let { if (id in it) it - id else it + id }
    }

    val selectedDate = selectedDateEpochDay?.let { LocalDate.ofEpochDay(it) }
    val today = LocalDate.now()
    // 没筛选时按期分组；筛选时改成平铺当天会话（清空筛选即回到分组列表）
    val dateGroups = remember(conversations, selectedDate, today) {
        if (selectedDate == null) groupHistoryConversations(conversations, today) else emptyList()
    }
    val filteredConversations = remember(conversations, selectedDate) {
        if (selectedDate == null) emptyList() else filterHistoryConversationsByDate(conversations, selectedDate)
    }

    fun handleConversationClick(conversation: Conversation) {
        val selected = selectedIds
        if (selected != null) {
            toggleSelection(conversation.id)
        } else {
            navigateToChatPage(navController, conversation.id)
        }
    }

    fun handleConversationLongClick(conversation: Conversation) {
        val selected = selectedIds
        if (selected != null) {
            toggleSelection(conversation.id)
        } else {
            selectedIds = setOf(conversation.id)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val selected = selectedIds
                    if (selected != null) {
                        Text(stringResource(R.string.history_page_selected_count, selected.size))
                    } else {
                        Text("会话管理")
                    }
                },
                navigationIcon = {
                    BackButton()
                },
                actions = {
                    if (selectedIds == null) {
                        TextButton(
                            onClick = {
                                navController.navigate(Screen.HistoryMergeConversations)
                            }
                        ) {
                            Text("合并")
                        }
                        IconButton(
                            onClick = {
                                navController.navigate(Screen.MessageSearch)
                            }
                        ) {
                            Icon(
                                HugeIcons.GlobalSearch,
                                contentDescription = stringResource(R.string.history_page_search_messages)
                            )
                        }
                        val filterLabel = "按日期筛选"
                        Tooltip(tooltip = { Text(filterLabel) }) {
                            IconButton(onClick = { showDatePicker = true }) {
                                Icon(
                                    imageVector = HugeIcons.Calendar03,
                                    contentDescription = filterLabel,
                                    tint = if (selectedDate != null) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        LocalContentColor.current
                                    },
                                )
                            }
                        }
                        if (conversations.isNotEmpty()) {
                            val selectLabel = stringResource(R.string.history_page_select)
                            Tooltip(tooltip = { Text(selectLabel) }) {
                                IconButton(onClick = { selectedIds = emptySet() }) {
                                    Icon(HugeIcons.CheckList, contentDescription = selectLabel)
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                showDeleteAllDialog = true
                            }
                        ) {
                            Icon(
                                HugeIcons.Delete01,
                                contentDescription = stringResource(R.string.history_page_delete_all)
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            val selected = selectedIds
            if (selected != null) {
                HistorySelectionBar(
                    selectedCount = selected.size,
                    onExit = { selectedIds = null },
                    onDelete = { showDeleteSelectedDialog = true },
                )
            }
        }
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            if (selectedDate != null) {
                HistoryDateFilterBar(
                    date = selectedDate,
                    onClear = {
                        selectedDateEpochDay = null
                        selectedIds = null
                    },
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selectedDate != null) {
                    if (filteredConversations.isEmpty()) {
                        item(key = "history-empty-filtered") {
                            HistoryEmptyState(onClearFilter = {
                                selectedDateEpochDay = null
                                selectedIds = null
                            })
                        }
                    } else {
                        historyConversationItems(
                            conversations = filteredConversations,
                            selectedIds = selectedIds,
                            onConversationClick = { handleConversationClick(it) },
                            onConversationLongClick = { handleConversationLongClick(it) },
                            onTogglePin = { vm.togglePinStatus(it.id) },
                        )
                    }
                } else {
                    dateGroups.forEach { group ->
                        item(key = "history-group-${group.key}") {
                            HistoryGroupHeader(title = group.title)
                        }
                        historyConversationItems(
                            conversations = group.conversations,
                            selectedIds = selectedIds,
                            onConversationClick = { handleConversationClick(it) },
                            onConversationLongClick = { handleConversationLongClick(it) },
                            onTogglePin = { vm.togglePinStatus(it.id) },
                        )
                    }
                }
            }
        }
    }

    RikkaConfirmDialog(
        show = showDeleteSelectedDialog,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showDeleteSelectedDialog = false
            selectedIds?.let { vm.deleteConversations(it) }
            selectedIds = null
        },
        onDismiss = { showDeleteSelectedDialog = false },
    ) {
        Text(stringResource(R.string.history_page_delete_selected_text, selectedIds?.size ?: 0))
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            title = { Text(stringResource(R.string.history_page_delete_all_conversations)) },
            text = { Text(stringResource(R.string.history_page_delete_all_confirmation)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteAllConversations()
                        showDeleteAllDialog = false
                    }
                ) {
                    Text(stringResource(R.string.history_page_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteAllDialog = false }
                ) {
                    Text(stringResource(R.string.history_page_cancel))
                }
            }
        )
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
                        pickerState.selectedDateMillis?.let { picked ->
                            // DatePicker 返回的是所选日期在 UTC 零点的毫秒；按 UTC 取年月日，
                            // 存成本地日历日期（epochDay），筛选和分组再用本地时区去比，避免差一天
                            selectedDateEpochDay = Instant.ofEpochMilli(picked)
                                .atZone(ZoneOffset.UTC)
                                .toLocalDate()
                                .toEpochDay()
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
}

/** 日期筛选条：显示当前筛选的本地日期，可清除回到分组列表。 */
@Composable
private fun HistoryDateFilterBar(
    date: LocalDate,
    onClear: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Calendar03,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "当前筛选：$date",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClear) {
                Text("清除")
            }
        }
    }
}

/** 筛选当天没有匹配会话时的空态：一句提示 + 清空筛选；不筛选且没有会话时保持原来的空列表。 */
@Composable
private fun HistoryEmptyState(onClearFilter: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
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
            text = "这一天没有聊天记录",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onClearFilter) {
            Text("清除筛选，看看全部")
        }
    }
}

/** 分组头（普通 item，不吸顶，保持原来 LazyColumn 的简洁风格）。 */
@Composable
private fun HistoryGroupHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
    )
}

/** 把一组会话铺进 LazyColumn；分组列表和日期筛选结果共用，行内交互保持不变。 */
private fun LazyListScope.historyConversationItems(
    conversations: List<Conversation>,
    selectedIds: Set<Uuid>?,
    onConversationClick: (Conversation) -> Unit,
    onConversationLongClick: (Conversation) -> Unit,
    onTogglePin: (Conversation) -> Unit,
) {
    items(conversations, key = { it.id }) { conversation ->
        ConversationItem(
            conversation = conversation,
            selected = selectedIds?.let { conversation.id in it },
            onClick = { onConversationClick(conversation) },
            onLongClick = { onConversationLongClick(conversation) },
            onTogglePin = { onTogglePin(conversation) },
            modifier = Modifier
                .fillMaxWidth()
                .animateItem()
        )
    }
}

/** 多选时的底部操作栏：退出多选，删除选中的对话。 */
@Composable
private fun HistorySelectionBar(
    selectedCount: Int,
    onExit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = 8.dp)
            .padding(bottom = 8.dp)
            .fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.largeIncreased,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val exitLabel = stringResource(R.string.history_page_exit_selection)
            Tooltip(tooltip = { Text(exitLabel) }) {
                IconButton(onClick = onExit) {
                    Icon(HugeIcons.Cancel01, contentDescription = exitLabel)
                }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onDelete,
                enabled = selectedCount > 0,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            ) {
                Icon(HugeIcons.Delete01, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.delete))
            }
        }
    }
}

/**
 * [selected] 为 null 表示不在多选状态，此时右侧是置顶按钮；多选时换成勾选框，点整行切换选中。
 */
@Composable
private fun ConversationItem(
    conversation: Conversation,
    selected: Boolean?,
    modifier: Modifier = Modifier,
    onTogglePin: () -> Unit = {},
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    val shape = RoundedCornerShape(25)
    Surface(
        tonalElevation = 2.dp,
        color = if (selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = shape,
        modifier = modifier
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.history_page_select),
            )
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (conversation.isPinned) {
                        Icon(
                            imageVector = HugeIcons.Pin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = conversation.title.ifBlank { stringResource(R.string.history_page_new_conversation) }
                            .trim(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            },
            supportingContent = {
                // 显示最近一条消息的时间；旧数据没写过 updateAt 时才退回创建时间
                Text(conversation.lastActiveInstant().toLocalDateTime())
            },
            trailingContent = {
                if (selected != null) {
                    Checkbox(checked = selected, onCheckedChange = null)
                } else {
                    IconButton(
                        onClick = onTogglePin
                    ) {
                        Icon(
                            if (conversation.isPinned) HugeIcons.PinOff else HugeIcons.Pin,
                            contentDescription = if (conversation.isPinned) {
                                stringResource(R.string.history_page_unpin)
                            } else {
                                stringResource(R.string.history_page_pin)
                            }
                        )
                    }
                }
            }
        )
    }
}
