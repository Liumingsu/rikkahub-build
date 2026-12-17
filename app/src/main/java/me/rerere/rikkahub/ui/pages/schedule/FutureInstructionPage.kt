package me.rerere.rikkahub.ui.pages.schedule

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.rikkahub.data.calendar.CalendarEvent
import me.rerere.rikkahub.data.calendar.CalendarResult
import me.rerere.rikkahub.data.calendar.CalendarSync
import me.rerere.rikkahub.data.schedule.FutureInstruction
import me.rerere.rikkahub.data.schedule.FutureInstructionStatus
import me.rerere.rikkahub.data.schedule.FutureInstructionStore
import me.rerere.rikkahub.data.schedule.FutureInstructionWorker
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType

private enum class ScheduleTab(val label: String) {
    Instructions("给未来的指令"),
    Calendar("系统日历"),
}

private enum class EventPick {
    START_DATE,
    START_TIME,
    END_DATE,
    END_TIME,
}

/**
 * 日程页：两件事合在一页，互不影响。
 *
 * 1. 「给未来的指令」：到点把一句话交给助手（写进对话，写不进去就弹通知），可查看、试一次、取消。
 *    数据在本机 filesDir/future_instruction/state.json，定时交给 WorkManager。
 * 2. 「系统日历」：读系统日历未来 30 天的日程（重复事件由系统展开），也可以写一条日程进系统日历。
 *    没给日历权限时只显示说明和「允许访问日历」按钮，不崩。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FutureInstructionPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var tab by remember { mutableStateOf(ScheduleTab.Instructions) }

    // ---- 给未来的指令 ----
    var instructions by remember(context) { mutableStateOf(FutureInstructionStore.all(context)) }
    var addingInstruction by remember { mutableStateOf(false) }
    var draftInstruction by remember { mutableStateOf("") }
    var draftTitle by remember { mutableStateOf("") }
    var draftDate by remember { mutableStateOf(LocalDate.now()) }
    var draftTime by remember { mutableStateOf(LocalTime.of(9, 0)) }
    var draftError by remember { mutableStateOf("") }
    var pickingInstructionDate by remember { mutableStateOf(false) }
    var pickingInstructionTime by remember { mutableStateOf(false) }

    val pending = remember(instructions) {
        instructions
            .filter { it.status == FutureInstructionStatus.PENDING }
            .sortedBy { it.triggerAt }
    }
    val history = remember(instructions) {
        instructions
            .filter { it.status != FutureInstructionStatus.PENDING }
            .sortedByDescending { it.firedAt ?: it.createdAt }
    }

    fun openAddInstruction() {
        val now = LocalDateTime.now()
        val defaultTime = LocalTime.of(9, 0)
        val defaultDate = if (now.toLocalTime().isBefore(defaultTime)) now.toLocalDate() else now.toLocalDate().plusDays(1)
        draftInstruction = ""
        draftTitle = ""
        draftDate = defaultDate
        draftTime = defaultTime
        draftError = ""
        pickingInstructionDate = false
        pickingInstructionTime = false
        addingInstruction = true
    }

    // ---- 系统日历 ----
    var hasRead by remember { mutableStateOf(CalendarSync.hasReadPermission(context)) }
    var hasWrite by remember { mutableStateOf(CalendarSync.hasWritePermission(context)) }
    var permissionAsked by remember { mutableStateOf(false) }
    var calendarVersion by remember { mutableStateOf(0) }
    var events by remember { mutableStateOf<List<CalendarEvent>>(emptyList()) }
    var eventsError by remember { mutableStateOf("") }

    var addingEvent by remember { mutableStateOf(false) }
    var eventTitle by remember { mutableStateOf("") }
    var eventLocation by remember { mutableStateOf("") }
    var eventDescription by remember { mutableStateOf("") }
    var eventAllDay by remember { mutableStateOf(false) }
    var eventStartDate by remember { mutableStateOf(LocalDate.now()) }
    var eventEndDate by remember { mutableStateOf(LocalDate.now()) }
    var eventStartTime by remember { mutableStateOf(LocalTime.of(9, 0)) }
    var eventEndTime by remember { mutableStateOf(LocalTime.of(10, 0)) }
    var eventRepeat by remember { mutableStateOf(CalendarSync.Repeat.NONE) }
    var eventError by remember { mutableStateOf("") }
    var pickingEvent by remember { mutableStateOf<EventPick?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasRead = CalendarSync.hasReadPermission(context)
        hasWrite = CalendarSync.hasWritePermission(context)
        permissionAsked = true
        calendarVersion++
        if (!hasRead) {
            toaster.show("没有拿到日历权限，系统日程暂时看不到。", type = ToastType.Info)
        }
    }
    val requestCalendarPermission: () -> Unit = {
        permissionLauncher.launch(
            arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        )
    }
    val openAppSettings: () -> Unit = {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }
        Unit
    }

    fun openAddEvent() {
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        val start = now.plusHours(1).withMinute(0)
        val end = start.plusHours(1)
        eventTitle = ""
        eventLocation = ""
        eventDescription = ""
        eventAllDay = false
        eventStartDate = start.toLocalDate()
        eventStartTime = start.toLocalTime()
        eventEndDate = end.toLocalDate()
        eventEndTime = end.toLocalTime()
        eventRepeat = CalendarSync.Repeat.NONE
        eventError = ""
        pickingEvent = null
        addingEvent = true
    }

    // 切到「系统日历」或者权限/版本变化时，重新读一次系统日程
    LaunchedEffect(tab, hasRead, calendarVersion) {
        if (tab != ScheduleTab.Calendar || !hasRead) return@LaunchedEffect
        eventsError = ""
        val zone = ZoneId.systemDefault()
        val from = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        val to = from + 30L * 24 * 60 * 60 * 1000
        when (val result = withContext(Dispatchers.IO) { CalendarSync.readUpcoming(context, from, to) }) {
            is CalendarResult.Success -> events = result.value
            is CalendarResult.Failure -> {
                events = emptyList()
                eventsError = result.message
            }
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("日程与未来的话") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    if (tab == ScheduleTab.Instructions) {
                        openAddInstruction()
                    } else if (!hasWrite) {
                        requestCalendarPermission()
                        toaster.show("先允许日历权限，再添加日程。", type = ToastType.Info)
                    } else {
                        openAddEvent()
                    }
                },
            ) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    if (tab == ScheduleTab.Instructions) "定一条" else "添加日程",
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                ScheduleTab.entries.forEachIndexed { index, item ->
                    SegmentedButton(
                        selected = tab == item,
                        onClick = {
                            tab = item
                            if (item == ScheduleTab.Calendar) {
                                hasRead = CalendarSync.hasReadPermission(context)
                                hasWrite = CalendarSync.hasWritePermission(context)
                            } else {
                                instructions = FutureInstructionStore.all(context)
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, ScheduleTab.entries.size),
                    ) {
                        Text(item.label)
                    }
                }
            }
            when (tab) {
                ScheduleTab.Instructions -> InstructionsTabContent(
                    pending = pending,
                    history = history,
                    onCancel = { id ->
                        if (FutureInstructionStore.cancel(context, id)) {
                            instructions = FutureInstructionStore.all(context)
                            toaster.show("已取消", type = ToastType.Info)
                        }
                    },
                    onTryNow = { id ->
                        FutureInstructionWorker.triggerNow(context, id)
                        toaster.show("已经立刻试一次，稍后看对话或通知。", type = ToastType.Info)
                        scope.launch {
                            delay(1500)
                            instructions = FutureInstructionStore.all(context)
                        }
                    },
                    modifier = Modifier.weight(1f),
                )

                ScheduleTab.Calendar -> CalendarTabContent(
                    hasRead = hasRead,
                    hasWrite = hasWrite,
                    permissionAsked = permissionAsked,
                    events = events,
                    error = eventsError,
                    onRequestPermission = requestCalendarPermission,
                    onOpenSettings = openAppSettings,
                    onRefresh = {
                        hasRead = CalendarSync.hasReadPermission(context)
                        hasWrite = CalendarSync.hasWritePermission(context)
                        calendarVersion++
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // ---------- 定一条给未来的指令：弹窗 ----------
    if (addingInstruction) {
        AlertDialog(
            onDismissRequest = { addingInstruction = false },
            title = { Text("定一条给未来的指令") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = draftInstruction,
                        onValueChange = { draftInstruction = it.take(FutureInstructionStore.MAX_INSTRUCTION_LENGTH) },
                        label = { Text("到时要对自己说的话") },
                        placeholder = { Text("比如：问问她今天面试怎么样") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draftTitle,
                        onValueChange = { draftTitle = it.take(FutureInstructionStore.MAX_TITLE_LENGTH) },
                        label = { Text("标题（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PickerField(
                            label = "日期",
                            value = formatDay(draftDate),
                            onClick = { pickingInstructionDate = true },
                            modifier = Modifier.weight(1f),
                        )
                        PickerField(
                            label = "触发时间",
                            value = draftTime.format(DateTimeFormatter.ofPattern("HH:mm")),
                            onClick = { pickingInstructionTime = true },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (draftError.isNotBlank()) {
                        Text(
                            draftError,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val triggerAt = LocalDateTime.of(draftDate, draftTime)
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli()
                    val problem = FutureInstructionStore.validate(draftInstruction, triggerAt)
                    if (problem != null) {
                        draftError = problem
                    } else {
                        val item = FutureInstructionStore.create(
                            context = context,
                            instruction = draftInstruction,
                            triggerAt = triggerAt,
                            title = draftTitle,
                        )
                        if (item == null) {
                            draftError = "没能记下这条指令，请再试一次。"
                        } else {
                            addingInstruction = false
                            instructions = FutureInstructionStore.all(context)
                            toaster.show(
                                "定好了：${FutureInstructionStore.formatTrigger(triggerAt)}",
                                type = ToastType.Success,
                            )
                        }
                    }
                }) { Text("定下") }
            },
            dismissButton = { TextButton(onClick = { addingInstruction = false }) { Text("算了") } },
        )
    }

    if (pickingInstructionDate) {
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = draftDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickingInstructionDate = false },
            confirmButton = {
                TextButton(onClick = {
                    dateState.selectedDateMillis?.let { millis ->
                        draftDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    pickingInstructionDate = false
                }) { Text("选好了") }
            },
            dismissButton = { TextButton(onClick = { pickingInstructionDate = false }) { Text("算了") } },
        ) {
            DatePicker(state = dateState)
        }
    }

    if (pickingInstructionTime) {
        val timeState = rememberTimePickerState(
            initialHour = draftTime.hour,
            initialMinute = draftTime.minute,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { pickingInstructionTime = false },
            title = { Text("几点触发") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    draftTime = LocalTime.of(timeState.hour, timeState.minute)
                    pickingInstructionTime = false
                }) { Text("选好了") }
            },
            dismissButton = { TextButton(onClick = { pickingInstructionTime = false }) { Text("算了") } },
        )
    }

    // ---------- 写一条日程进系统日历：弹窗 ----------
    if (addingEvent) {
        AlertDialog(
            onDismissRequest = { addingEvent = false },
            title = { Text("写进系统日历") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = eventTitle,
                        onValueChange = { eventTitle = it.take(80) },
                        label = { Text("标题") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("全天", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(
                            checked = eventAllDay,
                            onCheckedChange = { checked ->
                                eventAllDay = checked
                                if (checked) {
                                    if (!eventEndDate.isAfter(eventStartDate)) {
                                        eventEndDate = eventStartDate.plusDays(1)
                                    }
                                } else {
                                    val startLdt = LocalDateTime.of(eventStartDate, eventStartTime)
                                    val endLdt = startLdt.plusHours(1)
                                    eventEndDate = endLdt.toLocalDate()
                                    eventEndTime = endLdt.toLocalTime()
                                }
                            },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PickerField(
                            label = "开始日期",
                            value = formatDay(eventStartDate),
                            onClick = { pickingEvent = EventPick.START_DATE },
                            modifier = Modifier.weight(1f),
                        )
                        if (!eventAllDay) {
                            PickerField(
                                label = "开始时间",
                                value = eventStartTime.format(DateTimeFormatter.ofPattern("HH:mm")),
                                onClick = { pickingEvent = EventPick.START_TIME },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PickerField(
                            label = "结束日期",
                            value = formatDay(eventEndDate),
                            onClick = { pickingEvent = EventPick.END_DATE },
                            modifier = Modifier.weight(1f),
                        )
                        if (!eventAllDay) {
                            PickerField(
                                label = "结束时间",
                                value = eventEndTime.format(DateTimeFormatter.ofPattern("HH:mm")),
                                onClick = { pickingEvent = EventPick.END_TIME },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        "重复",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CalendarSync.Repeat.entries.forEach { repeat ->
                            FilterChip(
                                selected = eventRepeat == repeat,
                                onClick = { eventRepeat = repeat },
                                label = { Text(repeat.label) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = eventLocation,
                        onValueChange = { eventLocation = it.take(120) },
                        label = { Text("地点（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = eventDescription,
                        onValueChange = { eventDescription = it.take(500) },
                        label = { Text("备注（可选）") },
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (eventError.isNotBlank()) {
                        Text(
                            eventError,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val zone = ZoneId.systemDefault()
                    val startMs: Long
                    val endMs: Long
                    val problem: String?
                    if (eventAllDay) {
                        startMs = eventStartDate.atStartOfDay(zone).toInstant().toEpochMilli()
                        endMs = eventEndDate.atStartOfDay(zone).toInstant().toEpochMilli()
                        problem = if (!eventEndDate.isAfter(eventStartDate)) {
                            "全天日程的结束日期要晚于开始日期。"
                        } else {
                            null
                        }
                    } else {
                        startMs = LocalDateTime.of(eventStartDate, eventStartTime)
                            .atZone(zone).toInstant().toEpochMilli()
                        endMs = LocalDateTime.of(eventEndDate, eventEndTime)
                            .atZone(zone).toInstant().toEpochMilli()
                        problem = if (endMs <= startMs) "结束时间要晚于开始时间。" else null
                    }
                    if (problem != null) {
                        eventError = problem
                    } else if (eventTitle.isBlank()) {
                        eventError = "标题不能为空。"
                    } else {
                        when (val result = CalendarSync.addEvent(
                            context = context,
                            title = eventTitle,
                            startMs = startMs,
                            endMs = endMs,
                            allDay = eventAllDay,
                            location = eventLocation,
                            description = eventDescription,
                            rrule = eventRepeat.rrule,
                        )) {
                            is CalendarResult.Success -> {
                                addingEvent = false
                                hasRead = CalendarSync.hasReadPermission(context)
                                hasWrite = CalendarSync.hasWritePermission(context)
                                calendarVersion++
                                toaster.show("已写进系统日历", type = ToastType.Success)
                            }
                            is CalendarResult.Failure -> eventError = result.message
                        }
                    }
                }) { Text("写进系统日历") }
            },
            dismissButton = { TextButton(onClick = { addingEvent = false }) { Text("算了") } },
        )
    }

    val picking = pickingEvent
    if (picking != null) {
        when (picking) {
            EventPick.START_DATE -> {
                val dateState = rememberDatePickerState(
                    initialSelectedDateMillis = eventStartDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                )
                DatePickerDialog(
                    onDismissRequest = { pickingEvent = null },
                    confirmButton = {
                        TextButton(onClick = {
                            dateState.selectedDateMillis?.let { millis ->
                                eventStartDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            }
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { TextButton(onClick = { pickingEvent = null }) { Text("算了") } },
                ) {
                    DatePicker(state = dateState)
                }
            }

            EventPick.END_DATE -> {
                val dateState = rememberDatePickerState(
                    initialSelectedDateMillis = eventEndDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                )
                DatePickerDialog(
                    onDismissRequest = { pickingEvent = null },
                    confirmButton = {
                        TextButton(onClick = {
                            dateState.selectedDateMillis?.let { millis ->
                                eventEndDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            }
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { TextButton(onClick = { pickingEvent = null }) { Text("算了") } },
                ) {
                    DatePicker(state = dateState)
                }
            }

            EventPick.START_TIME -> {
                val timeState = rememberTimePickerState(
                    initialHour = eventStartTime.hour,
                    initialMinute = eventStartTime.minute,
                    is24Hour = true,
                )
                AlertDialog(
                    onDismissRequest = { pickingEvent = null },
                    title = { Text("开始时间") },
                    text = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TimePicker(state = timeState)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            eventStartTime = LocalTime.of(timeState.hour, timeState.minute)
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { TextButton(onClick = { pickingEvent = null }) { Text("算了") } },
                )
            }

            EventPick.END_TIME -> {
                val timeState = rememberTimePickerState(
                    initialHour = eventEndTime.hour,
                    initialMinute = eventEndTime.minute,
                    is24Hour = true,
                )
                AlertDialog(
                    onDismissRequest = { pickingEvent = null },
                    title = { Text("结束时间") },
                    text = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TimePicker(state = timeState)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            eventEndTime = LocalTime.of(timeState.hour, timeState.minute)
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { TextButton(onClick = { pickingEvent = null }) { Text("算了") } },
                )
            }
        }
    }
}

@Composable
private fun InstructionsTabContent(
    pending: List<FutureInstruction>,
    history: List<FutureInstruction>,
    onCancel: (String) -> Unit,
    onTryNow: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pending.isEmpty() && history.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "还没有定下给未来的指令。\n点右下角的「定一条」，告诉未来的自己一句话。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (pending.isNotEmpty()) {
            item { SectionTitle("接下来") }
            items(pending, key = { it.id }) { item ->
                PendingInstructionCard(
                    item = item,
                    onCancel = { onCancel(item.id) },
                    onTryNow = { onTryNow(item.id) },
                )
            }
        }
        if (history.isNotEmpty()) {
            item { SectionTitle("已经结束") }
            items(history, key = { it.id }) { item ->
                HistoryInstructionCard(item)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

@Composable
private fun PendingInstructionCard(
    item: FutureInstruction,
    onCancel: () -> Unit,
    onTryNow: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    HugeIcons.Clock01,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    item.title.ifBlank { "给未来的指令" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(item.instruction, style = MaterialTheme.typography.bodyMedium)
            Text(
                formatInstructionTime(item.triggerAt),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onTryNow) { Text("现在试一下") }
                TextButton(onClick = onCancel) {
                    Icon(HugeIcons.Delete01, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("取消", modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun HistoryInstructionCard(item: FutureInstruction) {
    val cancelled = item.status == FutureInstructionStatus.CANCELLED
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    item.title.ifBlank { "给未来的指令" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    FutureInstructionStore.statusLabel(item.status),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                item.instruction,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (cancelled) {
                    "原定 ${FutureInstructionStore.formatTrigger(item.triggerAt)}"
                } else {
                    "触发于 ${FutureInstructionStore.formatTrigger(item.firedAt ?: item.triggerAt)} · " +
                        FutureInstructionStore.deliveryLabel(item.delivery)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarTabContent(
    hasRead: Boolean,
    hasWrite: Boolean,
    permissionAsked: Boolean,
    events: List<CalendarEvent>,
    error: String,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasRead) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                HugeIcons.Calendar03,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "系统日历还没打开",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (permissionAsked) {
                    "没有日历权限，系统日程看不到，也不能帮你写进系统日历。可以再点一次允许；如果系统不再弹窗，就到系统设置里给 Elowen 打开日历权限。"
                } else {
                    "允许访问日历后，这里会列出系统日历里最近的日程；你也可以把日程写进系统日历。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRequestPermission) { Text("允许访问日历") }
            if (permissionAsked) {
                TextButton(onClick = onOpenSettings) { Text("去系统设置") }
            }
        }
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!hasWrite) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "现在只有读取权限，还不能往系统日历里写。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        TextButton(onClick = onRequestPermission) { Text("允许写入日历") }
                    }
                }
            }
        }
        if (error.isNotBlank()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Text(
                        error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "未来 30 天",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 4.dp),
                )
                IconButton(onClick = onRefresh) {
                    Icon(HugeIcons.Refresh, contentDescription = "刷新", modifier = Modifier.size(20.dp))
                }
            }
        }
        if (events.isEmpty() && error.isBlank()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "未来 30 天系统日历里没有日程。\n点右下角「添加日程」，可以直接写进系统日历。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            items(events, key = { "${it.eventId}_${it.startMs}" }) { event ->
                CalendarEventCard(event)
            }
        }
    }
}

@Composable
private fun CalendarEventCard(event: CalendarEvent) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    event.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (event.recurring) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            "重复",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Text(
                formatEventTime(event),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!event.location.isNullOrBlank()) {
                Text(
                    "地点：${event.location}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!event.calendarName.isNullOrBlank()) {
                Text(
                    event.calendarName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerField(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun formatDay(date: LocalDate): String =
    if (date.year == LocalDate.now().year) {
        "${date.monthValue}月${date.dayOfMonth}日"
    } else {
        "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }

private fun formatInstructionTime(triggerAt: Long): String {
    val zone = ZoneId.systemDefault()
    val target = Instant.ofEpochMilli(triggerAt).atZone(zone)
    val today = LocalDate.now(zone)
    val date = target.toLocalDate()
    val time = target.format(DateTimeFormatter.ofPattern("HH:mm"))
    val dayLabel = when (date) {
        today -> "今天"
        today.plusDays(1) -> "明天"
        today.minusDays(1) -> "昨天"
        else -> formatDay(date)
    }
    val remaining = triggerAt - System.currentTimeMillis()
    val remainText = when {
        remaining <= 0L -> "已到时间"
        remaining < 60 * 60 * 1000L -> "还有 ${(remaining + 59_999L) / 60_000L} 分钟"
        remaining < 48 * 60 * 60 * 1000L -> "还有 ${remaining / (60 * 60 * 1000L)} 小时"
        else -> "还有 ${remaining / (24 * 60 * 60 * 1000L)} 天"
    }
    return "$dayLabel $time · $remainText"
}

private fun formatEventTime(event: CalendarEvent): String {
    if (event.allDay) {
        val startDate = Instant.ofEpochMilli(event.startMs).atZone(ZoneOffset.UTC).toLocalDate()
        val endDate = Instant.ofEpochMilli(event.endMs).atZone(ZoneOffset.UTC).toLocalDate()
        val lastDay = if (endDate.isAfter(startDate)) endDate.minusDays(1) else startDate
        return if (lastDay.isAfter(startDate)) {
            "${formatDay(startDate)} – ${formatDay(lastDay)} · 全天"
        } else {
            "${formatDay(startDate)} · 全天"
        }
    }
    val zone = ZoneId.systemDefault()
    val start = Instant.ofEpochMilli(event.startMs).atZone(zone)
    val end = Instant.ofEpochMilli(event.endMs).atZone(zone)
    val startText = "${formatDay(start.toLocalDate())} ${start.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    if (event.endMs <= event.startMs) return startText
    val endText = if (start.toLocalDate() == end.toLocalDate()) {
        end.format(DateTimeFormatter.ofPattern("HH:mm"))
    } else {
        "${formatDay(end.toLocalDate())} ${end.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }
    return "$startText – $endText"
}
