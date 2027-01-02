package me.rerere.rikkahub.ui.pages.schedule

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.collect
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.rikkahub.data.calendar.CalendarEvent
import me.rerere.rikkahub.data.schedule.AgreementExpiry
import me.rerere.rikkahub.data.schedule.FutureInstruction
import me.rerere.rikkahub.data.schedule.FutureInstructionStatus
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSegmentedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSwitch
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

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
    val appContext = LocalContext.current.applicationContext
    // 无需新增 DI/Koin 绑定：VM 只需要应用 Context，由当前页面的 ViewModelStore 托管；离开页面时随 viewModelScope 取消。
    val vm: FutureInstructionVM = viewModel(
        factory = remember(appContext) { FutureInstructionVM.factory(appContext) },
    )
    val appSettings = me.rerere.rikkahub.ui.context.LocalSettings.current
    val scopeState = me.rerere.rikkahub.ui.components.ai.rememberAssistantScope()
    val assistantId = scopeState.value
    LaunchedEffect(assistantId) { vm.setAssistantId(assistantId) }
    val toaster = LocalToaster.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        vm.onCalendarPermissionResult()
    }
    val requestCalendarPermission: () -> Unit = {
        permissionLauncher.launch(FutureInstructionVM.CALENDAR_PERMISSIONS)
    }

    // 轮询/在途日历读取跟随页面组合生命周期：离开本页或配置重建时停，回来时由 VM 按当前栏目恢复。
    DisposableEffect(vm) {
        vm.onPageForeground()
        onDispose { vm.onPageBackground() }
    }

    // VM 的业务提示（Toast）与权限请求按顺序在组合内消费；一次性事件用 Channel，不留状态到重组。
    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is FutureInstructionEvent.Toast -> toaster.show(event.message, type = event.type)
                FutureInstructionEvent.RequestCalendarPermission -> requestCalendarPermission()
            }
        }
    }

    // 以下主体内的 tab / 列表 / 草稿字段 / 动作全部来自 vm（状态由 VM 持有，界面随状态自动重组）。
    with(vm) {
    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("日程与未来的话") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
        floatingActionButton = {
            MoonlightExtendedFAB(
                onClick = { onAddClicked() },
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
            me.rerere.rikkahub.ui.components.ai.AssistantScopeBar(
                settings = appSettings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                ScheduleTab.entries.forEachIndexed { index, item ->
                    MoonlightSegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index, ScheduleTab.entries.size),
                        selected = tab == item,
                        onClick = { selectTab(item) },
                    ) {
                        Text(item.label)
                    }
                }
            }
            when (tab) {
                ScheduleTab.Instructions -> InstructionsTabContent(
                    vm = vm,
                    pending = pending,
                    history = history,
                    onCancel = { id -> cancelInstruction(id) },
                    onTryNow = { id -> triggerInstructionNow(id) },
                    onPause = { id -> pauseInstruction(id) },
                    onResume = { id -> resumeInstruction(id) },
                    onEdit = { id -> editInstruction(id) },
                    modifier = Modifier.weight(1f),
                )

                ScheduleTab.Calendar -> CalendarTabContent(
                    hasRead = hasRead,
                    hasWrite = hasWrite,
                    permissionAsked = permissionAsked,
                    events = calendarEvents,
                    error = eventsError,
                    loading = loadingCalendar,
                    onRequestPermission = requestCalendarPermission,
                    onOpenSettings = { openAppSettings() },
                    onRefresh = { refreshCalendar() },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // ---------- 定一条给未来的指令 / 约定：弹窗（新建或编辑） ----------
    if (addingInstruction) {
        val draftModes = listOf("once" to "一次", "daily" to "每天", "interval" to "间隔")
        MoonlightAlertDialog(
            onDismissRequest = { dismissInstructionDialog() },
            title = {
                Text(
                    when {
                        editingId != null -> "编辑约定"
                        draftMode == "once" -> "定一条给未来的指令"
                        else -> "定一条约定"
                    }
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        draftModes.forEachIndexed { index, pair ->
                            MoonlightSegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index, draftModes.size),
                                selected = draftMode == pair.first,
                                onClick = {
                                    if (editingId == null || pair.first != "once") draftMode = pair.first
                                    draftError = ""
                                },
                                enabled = editingId == null || pair.first != "once",
                            ) { Text(pair.second) }
                        }
                    }
                    MoonlightOutlinedTextField(
                        value = draftInstruction,
                        onValueChange = { draftInstruction = it.take(FutureInstructionVM.MAX_INSTRUCTION_LENGTH) },
                        label = { Text("到时要对自己说的话") },
                        placeholder = { Text("比如：问问她今天面试怎么样") },
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MoonlightOutlinedTextField(
                        value = draftTitle,
                        onValueChange = { draftTitle = it.take(FutureInstructionVM.MAX_TITLE_LENGTH) },
                        label = { Text("标题（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PickerField(
                            label = if (draftMode == "once") "日期" else "开始日期",
                            value = formatDay(draftDate),
                            onClick = { pickingInstructionDate = true },
                            modifier = Modifier.weight(1f),
                        )
                        PickerField(
                            label = if (draftMode == "once") "触发时间" else "触发时刻",
                            value = draftTime.format(DateTimeFormatter.ofPattern("HH:mm")),
                            onClick = { pickingInstructionTime = true },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (draftMode != "once") {
                        Text(
                            "约定到点会回到你创建它时的那个会话，由原助手来说；时间都按手机本地时区。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (draftMode == "interval") {
                            MoonlightOutlinedTextField(
                                value = draftIntervalHours,
                                onValueChange = { input ->
                                    draftIntervalHours = input.filter { it.isDigit() || it == '.' }.take(6)
                                },
                                label = { Text("每隔多少小时（可填小数，如 0.5）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "每 N 小时从「开始日期 + 触发时刻」起算；整个周期最长 7 天（168 小时）。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MoonlightOutlinedTextField(
                            value = draftEndDate,
                            onValueChange = { draftEndDate = it.take(10) },
                            label = { Text("结束日期（可选，含当天，yyyy-MM-dd）") },
                            placeholder = { Text("比如 2027-01-31；不填就一直重复") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        MoonlightOutlinedTextField(
                            value = draftMaxExecutions,
                            onValueChange = { input -> draftMaxExecutions = input.filter { it.isDigit() }.take(5) },
                            label = { Text("最多执行次数（可选）") },
                            placeholder = { Text("不填 = 不限；跳过不计次，成功或失败计一次") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MoonlightOutlinedTextField(
                                value = draftQuietStart,
                                onValueChange = { input -> draftQuietStart = input.filter { it.isDigit() || it == ':' }.take(5) },
                                label = { Text("静默开始 HH:mm") },
                                placeholder = { Text("如 23:00") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            MoonlightOutlinedTextField(
                                value = draftQuietEnd,
                                onValueChange = { input -> draftQuietEnd = input.filter { it.isDigit() || it == ':' }.take(5) },
                                label = { Text("静默结束 HH:mm") },
                                placeholder = { Text("如 07:00") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(
                            "这条约定额外的静默时段（跨午夜也可以，如 23:00 到 07:00）；留空只跟全局设置走。静默期间触发的那次记为跳过、不消耗次数，也不会补发。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("到期（到结束日期或次数用完）后", style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MoonlightFilterChip(
                                selected = draftExpiry == AgreementExpiry.PAUSE,
                                onClick = { draftExpiry = AgreementExpiry.PAUSE },
                                label = { Text("停用（保留，可恢复）") },
                            )
                            MoonlightFilterChip(
                                selected = draftExpiry == AgreementExpiry.CANCEL,
                                onClick = { draftExpiry = AgreementExpiry.CANCEL },
                                label = { Text("直接取消") },
                            )
                        }
                        Text("触发时允许使用的工具", style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DraftToolMode.entries.forEach { mode ->
                                MoonlightFilterChip(
                                    selected = draftToolMode == mode,
                                    onClick = { draftToolMode = mode },
                                    label = { Text(mode.label) },
                                )
                            }
                        }
                        if (draftToolMode == DraftToolMode.LIST) {
                            MoonlightOutlinedTextField(
                                value = draftAllowedTools,
                                onValueChange = { draftAllowedTools = it.take(500) },
                                label = { Text("工具名（逗号或空格分隔）") },
                                placeholder = { Text("如 future_instruction_list, calendar_query, todo_list") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            "白名单在装配请求时过滤：没列出来的工具不会进入这次请求；写操作原有的审批照旧要你点同意。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                MoonlightTextButtonCompat(onClick = { submitDraft() }, enabled = !submittingDraft) {
                    Text(if (editingId != null) "保存" else "定下")
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { dismissInstructionDialog() }, enabled = !submittingDraft) { Text("算了") }
            },
        )
    }

    if (pickingInstructionDate) {
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = draftDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickingInstructionDate = false },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    dateState.selectedDateMillis?.let { millis ->
                        draftDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    }
                    pickingInstructionDate = false
                }) { Text("选好了") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { pickingInstructionDate = false }) { Text("算了") } },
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
        MoonlightAlertDialog(
            onDismissRequest = { pickingInstructionTime = false },
            title = { Text("几点触发") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TimePicker(state = timeState)
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    draftTime = LocalTime.of(timeState.hour, timeState.minute)
                    pickingInstructionTime = false
                }) { Text("选好了") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { pickingInstructionTime = false }) { Text("算了") } },
        )
    }

    // ---------- 写一条日程进系统日历：弹窗 ----------
    if (addingEvent) {
        MoonlightAlertDialog(
            onDismissRequest = { dismissEventDialog() },
            title = { Text("写进系统日历") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MoonlightOutlinedTextField(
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
                        MoonlightSwitch(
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
                        eventRepeatOptions.forEach { repeat ->
                            MoonlightFilterChip(
                                selected = eventRepeat == repeat,
                                onClick = { eventRepeat = repeat },
                                label = { Text(repeat.label) },
                            )
                        }
                    }
                    MoonlightOutlinedTextField(
                        value = eventLocation,
                        onValueChange = { eventLocation = it.take(120) },
                        label = { Text("地点（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MoonlightOutlinedTextField(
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
                MoonlightTextButtonCompat(onClick = { submitEvent() }, enabled = !submittingEvent) {
                    Text("写进系统日历")
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { dismissEventDialog() }, enabled = !submittingEvent) { Text("算了") }
            },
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
                        MoonlightTextButtonCompat(onClick = {
                            dateState.selectedDateMillis?.let { millis ->
                                eventStartDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            }
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { MoonlightTextButtonCompat(onClick = { pickingEvent = null }) { Text("算了") } },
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
                        MoonlightTextButtonCompat(onClick = {
                            dateState.selectedDateMillis?.let { millis ->
                                eventEndDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            }
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { MoonlightTextButtonCompat(onClick = { pickingEvent = null }) { Text("算了") } },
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
                MoonlightAlertDialog(
                    onDismissRequest = { pickingEvent = null },
                    title = { Text("开始时间") },
                    text = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TimePicker(state = timeState)
                        }
                    },
                    confirmButton = {
                        MoonlightTextButtonCompat(onClick = {
                            eventStartTime = LocalTime.of(timeState.hour, timeState.minute)
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { MoonlightTextButtonCompat(onClick = { pickingEvent = null }) { Text("算了") } },
                )
            }

            EventPick.END_TIME -> {
                val timeState = rememberTimePickerState(
                    initialHour = eventEndTime.hour,
                    initialMinute = eventEndTime.minute,
                    is24Hour = true,
                )
                MoonlightAlertDialog(
                    onDismissRequest = { pickingEvent = null },
                    title = { Text("结束时间") },
                    text = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TimePicker(state = timeState)
                        }
                    },
                    confirmButton = {
                        MoonlightTextButtonCompat(onClick = {
                            eventEndTime = LocalTime.of(timeState.hour, timeState.minute)
                            pickingEvent = null
                        }) { Text("选好了") }
                    },
                    dismissButton = { MoonlightTextButtonCompat(onClick = { pickingEvent = null }) { Text("算了") } },
                )
            }
        }
    }
    }
}

@Composable
private fun InstructionsTabContent(
    vm: FutureInstructionVM,
    pending: List<FutureInstruction>,
    history: List<FutureInstruction>,
    onCancel: (String) -> Unit,
    onTryNow: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onEdit: (String) -> Unit,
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
                text = "还没有定下给未来的指令或约定。\n点右下角的「定一条」，可以告诉未来的自己一句话，也可以定一条每天 / 每隔几小时的约定。",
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
                    vm = vm,
                    item = item,
                    onCancel = { onCancel(item.id) },
                    onTryNow = { onTryNow(item.id) },
                    onPause = { onPause(item.id) },
                    onResume = { onResume(item.id) },
                    onEdit = { onEdit(item.id) },
                )
            }
        }
        if (history.isNotEmpty()) {
            item { SectionTitle("已经结束") }
            items(history, key = { it.id }) { item ->
                HistoryInstructionCard(vm = vm, item = item)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PendingInstructionCard(
    vm: FutureInstructionVM,
    item: FutureInstruction,
    onCancel: () -> Unit,
    onTryNow: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onEdit: () -> Unit,
) {
    val agreement = item.agreement
    val paused = item.status == FutureInstructionStatus.PAUSED
    // 该卡片正有一次动作（或立即执行后的重读等待）在跑时禁用按钮，防连点/重复入队；状态在 VM 里。
    val busy = item.id in vm.busyInstructionIds
    val canResume = vm.canResume(item)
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
                    vm.titleOf(item),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (paused) {
                    Text(
                        if (item.isPausedByUser) "已暂停" else "已停用",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(item.instruction, style = MaterialTheme.typography.bodyMedium)
            if (agreement != null) {
                Text(
                    vm.ruleSummary(agreement),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (paused) {
                    if (canResume) {
                        Text(
                            "已暂停，不会自动触发；恢复时会从当时重新算下一次（不补发）。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Text(
                        "下次触发：${formatInstructionTime(item.nextTriggerAt ?: item.triggerAt)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    buildString {
                        append("已执行 ${item.executions} 次（成功 ${item.successCount} · 跳过 ${item.skippedCount} · 失败 ${item.failureCount}）")
                        agreement.maxExecutions?.let { append(" · 最多 $it 次") }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "工具：" + when (val tools = agreement.allowedTools) {
                        null -> "全部可用"
                        else -> if (tools.isEmpty()) "全部禁用" else tools.joinToString("、")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.lastRunStatus?.let { status ->
                    Text(
                        buildString {
                            append("上次：${vm.runStatusLabel(status)}")
                            item.lastRunAt?.let { append(" · ${formatInstructionTime(it)}") }
                            item.lastRunReason?.takeIf { it.isNotBlank() }?.let { append("（$it）") }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (paused && !canResume) {
                    Text(
                        "已到期或用完次数：点「编辑」改结束日期或次数后可以恢复，也可以直接取消。",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                Text(
                    formatInstructionTime(item.triggerAt),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!paused) {
                    MoonlightTextButtonCompat(onClick = onTryNow, enabled = !busy) {
                        Text(if (agreement != null) "立即执行" else "现在试一下")
                    }
                }
                if (agreement != null) {
                    if (paused) {
                        MoonlightTextButtonCompat(onClick = onResume, enabled = canResume && !busy) { Text("恢复") }
                    } else {
                        MoonlightTextButtonCompat(onClick = onPause, enabled = !busy) { Text("暂停") }
                    }
                    MoonlightTextButtonCompat(onClick = onEdit, enabled = !busy) { Text("编辑") }
                }
                MoonlightTextButtonCompat(onClick = onCancel, enabled = !busy) {
                    Icon(HugeIcons.Delete01, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(if (agreement != null) "取消约定" else "取消", modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun HistoryInstructionCard(vm: FutureInstructionVM, item: FutureInstruction) {
    val cancelled = item.status == FutureInstructionStatus.CANCELLED
    val agreement = item.agreement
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
                    vm.titleOf(item),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    vm.statusLabel(item),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                item.instruction,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (agreement != null) {
                Text(
                    vm.ruleSummary(agreement),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "已执行 ${item.executions} 次（成功 ${item.successCount} · 跳过 ${item.skippedCount} · 失败 ${item.failureCount}）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                item.lastRunStatus?.let { status ->
                    Text(
                        buildString {
                            append("上次：${vm.runStatusLabel(status)}")
                            item.lastRunAt?.let { append(" · ${formatInstructionTime(it)}") }
                            item.lastRunReason?.takeIf { it.isNotBlank() }?.let { append("（$it）") }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (cancelled) {
                    Text(
                        "取消于 ${vm.formatTrigger(item.cancelledAt ?: item.createdAt)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = if (cancelled) {
                        "原定 ${vm.formatTrigger(item.triggerAt)}"
                    } else {
                        "触发于 ${vm.formatTrigger(item.firedAt ?: item.triggerAt)} · " +
                            vm.deliveryLabel(item.delivery)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
    loading: Boolean,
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
            MoonlightButton(onClick = onRequestPermission) { Text("允许访问日历") }
            if (permissionAsked) {
                MoonlightTextButtonCompat(onClick = onOpenSettings) { Text("去系统设置") }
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
                        MoonlightTextButtonCompat(onClick = onRequestPermission) { Text("允许写入日历") }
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
                MoonlightIconButtonCompat(onClick = onRefresh, enabled = !loading) {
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
