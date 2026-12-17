package me.rerere.rikkahub.ui.pages.todo

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.NotificationOff01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.rikkahub.data.todo.ReminderScheduler
import me.rerere.rikkahub.data.todo.TodoItem
import me.rerere.rikkahub.data.todo.TodoStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors

private fun formatDue(at: Long): String {
    val dt = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val today = LocalDate.now()
    val day = dt.toLocalDate()
    val dayText = when {
        day == today -> "今天"
        day == today.plusDays(1) -> "明天"
        else -> "%d 月 %d 日".format(dt.monthValue, dt.dayOfMonth)
    }
    return "$dayText %02d:%02d".format(dt.hour, dt.minute)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodoPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    remember { TodoStore.load(context); ReminderScheduler.ensureScheduled(context); true }
    val items by TodoStore.items.collectAsState()

    var tab by remember { mutableStateOf(0) }   // 0 待办, 1 提醒
    var adding by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var draftAt by remember { mutableStateOf<Long?>(null) }

    val todos = items.filter { !it.isReminder }
    val reminders = items.filter { it.isReminder }
    val shown = if (tab == 0) todos else reminders

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("待办") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = {
                draft = ""
                draftAt = null
                adding = true
            }) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" 加一条", modifier = Modifier.padding(start = 6.dp))
            }
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                listOf("待办 ${todos.count { !it.done }}", "提醒 ${reminders.count { !it.done }}")
                    .forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = tab == index,
                            onClick = { tab = index },
                            shape = SegmentedButtonDefaults.itemShape(index, 2),
                        ) { Text(label) }
                    }
            }

            if (shown.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (tab == 0) "没有待办。想让它提醒你什么，直接跟它说。"
                        else "没有提醒。加一条时选个时间就有。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shown.size) { i ->
                        TodoRow(
                            item = shown[i],
                            onToggle = { TodoStore.toggleDone(context, shown[i].id) },
                            onMute = {
                                TodoStore.setMuted(context, shown[i].id, !shown[i].muted)
                            },
                            onDelete = { TodoStore.remove(context, shown[i].id) },
                        )
                    }
                }
            }
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("加一条") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("要做什么") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                    )
                    Card(
                        onClick = { pickingTime = true },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                if (draftAt == null) HugeIcons.NotificationOff01 else HugeIcons.Notification01,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                draftAt?.let { "提醒：${formatDue(it)}" } ?: "不提醒，只是记一下",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val t = draft.trim()
                        if (t.isNotEmpty()) {
                            TodoStore.add(context, title = t, dueAt = draftAt, createdBy = "her")
                        }
                        adding = false
                    },
                    enabled = draft.isNotBlank(),
                ) { Text("加上") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("算了") } },
        )
    }

    if (pickingTime) {
        val dateState = rememberDatePickerState()
        val timeState = rememberTimePickerState(initialHour = 9, initialMinute = 0, is24Hour = true)
        var step by remember { mutableStateOf(0) }

        if (step == 0) {
            DatePickerDialog(
                onDismissRequest = { pickingTime = false },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            draftAt = null
                            pickingTime = false
                        }) { Text("不提醒") }
                        TextButton(onClick = { step = 1 }) { Text("下一步") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pickingTime = false }) { Text("算了") }
                },
            ) {
                DatePicker(state = dateState)
            }
        } else {
            AlertDialog(
                onDismissRequest = { pickingTime = false },
                title = { Text("几点") },
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        TimePicker(state = timeState)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val picked = dateState.selectedDateMillis ?: System.currentTimeMillis()
                        val date = Instant.ofEpochMilli(picked)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                        val at = LocalDateTime.of(
                            date,
                            LocalTime.of(timeState.hour, timeState.minute),
                        ).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        draftAt = at
                        step = 0
                        pickingTime = false
                    }) { Text("就这个时间") }
                },
                dismissButton = {
                    TextButton(onClick = { step = 0 }) { Text("回去选日期") }
                },
            )
        }
    }
}

@Composable
private fun TodoRow(
    item: TodoItem,
    onToggle: () -> Unit,
    onMute: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (item.done) {
                MaterialTheme.colorScheme.surfaceContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = item.done, onCheckedChange = { onToggle() })
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (item.dueAt != null) {
                        Text(
                            formatDue(item.dueAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.muted) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (item.fromHim) {
                        Text(
                            "他加的",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
            if (item.isReminder) {
                Icon(
                    if (item.muted) HugeIcons.NotificationOff01 else HugeIcons.Notification01,
                    contentDescription = if (item.muted) "打开提醒" else "静音",
                    modifier = Modifier
                        .padding(6.dp)
                        .size(20.dp)
                        .clickable { onMute() },
                    tint = if (item.muted) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.primary,
                )
            }
            Icon(
                HugeIcons.Delete01,
                contentDescription = "删掉",
                modifier = Modifier
                    .padding(6.dp)
                    .size(18.dp)
                    .clickable { onDelete() },
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }
    }
}
