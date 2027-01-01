package me.rerere.rikkahub.ui.pages.schedule

import android.Manifest
import android.content.Context
import kotlin.uuid.Uuid
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.calendar.CalendarResult
import me.rerere.rikkahub.data.calendar.CalendarSync
import me.rerere.rikkahub.data.schedule.AgreementExpiry
import me.rerere.rikkahub.data.schedule.AgreementOriginResolver
import me.rerere.rikkahub.data.schedule.AgreementRepeat
import me.rerere.rikkahub.data.schedule.AgreementRule
import me.rerere.rikkahub.data.schedule.AgreementRunStatus
import me.rerere.rikkahub.data.schedule.AgreementSchedule
import me.rerere.rikkahub.data.schedule.FutureInstruction
import me.rerere.rikkahub.data.schedule.FutureInstructionDelivery
import me.rerere.rikkahub.data.schedule.FutureInstructionStatus
import me.rerere.rikkahub.data.schedule.FutureInstructionStore
import me.rerere.rikkahub.data.schedule.FutureInstructionWorker
import me.rerere.ui.toast.ToastType

/** 「日程与未来的话」页的两个栏目。纯 UI 枚举，文案与顺序保持原样。 */
enum class ScheduleTab(val label: String) {
    Instructions("给未来的指令"),
    Calendar("系统日历"),
}

/** 写日程弹窗里正在挑的字段。纯 UI 枚举。 */
enum class EventPick {
    START_DATE,
    START_TIME,
    END_DATE,
    END_TIME,
}

/** 约定草稿的「触发时允许使用的工具」三选一。纯 UI 枚举。 */
enum class DraftToolMode(val label: String) {
    ALL("全部工具"),
    NONE("禁用全部"),
    LIST("仅白名单"),
}

/** 系统日历「重复」选项的展示包装：文案与 rrule 都取自 [CalendarSync.Repeat]，页面只读 [label]。 */
class EventRepeatOption internal constructor(
    val label: String,
    internal val repeat: CalendarSync.Repeat,
) {
    override fun equals(other: Any?): Boolean = other is EventRepeatOption && repeat == other.repeat

    override fun hashCode(): Int = repeat.hashCode()

    override fun toString(): String = "EventRepeatOption($label)"
}

/** VM 发给页面的一次性 UI 事件（Toast、请求日历权限）。 */
sealed interface FutureInstructionEvent {
    data class Toast(val message: String, val type: ToastType) : FutureInstructionEvent

    data object RequestCalendarPermission : FutureInstructionEvent
}

/**
 * 「日程与未来的话」页的状态持有者（同域，无 Koin 绑定；页面用应用 Context + Compose 工厂构造）。
 *
 * 页面只读这里的 Compose 状态、调用这里的动作；以下数据访问全部收口在本 VM：
 * - [FutureInstructionStore]：首屏/轮询/切栏读取，新建/编辑/取消/暂停/恢复约定，立即执行后的延时刷新；
 * - [FutureInstructionWorker]：`triggerNow` 入队；
 * - [AgreementOriginResolver]：新约定解析当前会话与原助手（失败按原文案提示）；
 * - [CalendarSync] / `CalendarResult`：权限检查、未来 30 天日程读取、写入系统日历、打开系统设置；
 * - `AgreementSchedule`：编辑时草稿回填、恢复资格判断。
 *
 * 并发约定：
 * - 所有指令写操作与「写后重读」走同一把 [instructionsLock]；Store 的读写本身也同步，锁保证内存里的
 *   `instructions` 不会被更早的读取结果覆盖。读/写均在 IO 线程，状态回写与 Toast 在主线程。
 * - 同一指令的按钮动作按 `id` 用 [busyInstructionIds] 防连点；`triggerInstructionNow` 一直占用到 1.5s 后
 *   的重读完成，避免重复入队。草稿/日程提交分别由 [submittingDraft] / [submittingEvent] 防重复并锁住弹窗关闭。
 * - 日历读取用 [calendarLoadToken] 标记最新一次请求，取消旧协程后旧结果不会回写；权限被撤/离开日历栏即停。
 * - 协程都挂在 [viewModelScope]；离开页面 VM 清理时全部取消。
 */
class FutureInstructionVM(appContext: Context) : ViewModel() {
    private val appContext: Context = appContext.applicationContext

    @Volatile
    private var assistantId: Uuid = Uuid.NIL

    fun setAssistantId(id: Uuid) {
        if (assistantId == id) return
        assistantId = id
        instructions = emptyList()
        viewModelScope.launch { instructionsLock.withLock { readInstructionsLocked() } }
    }

    // ---- 栏目与给未来的指令 ----

    var tab by mutableStateOf(ScheduleTab.Instructions)
        private set

    var instructions by mutableStateOf<List<FutureInstruction>>(emptyList())
        private set

    var addingInstruction by mutableStateOf(false)
        private set

    var draftInstruction by mutableStateOf("")
    var draftTitle by mutableStateOf("")
    var draftDate by mutableStateOf(LocalDate.now())
    var draftTime by mutableStateOf(LocalTime.of(9, 0))
    var draftError by mutableStateOf("")
    var pickingInstructionDate by mutableStateOf(false)
    var pickingInstructionTime by mutableStateOf(false)

    /** 编辑已有约定时的 id；为 null 表示新建（或正在新建一次性指令）。 */
    var editingId by mutableStateOf<String?>(null)
        private set
    var draftMode by mutableStateOf("once")
    var draftIntervalHours by mutableStateOf("2")
    var draftEndDate by mutableStateOf("")
    var draftMaxExecutions by mutableStateOf("")
    var draftQuietStart by mutableStateOf("")
    var draftQuietEnd by mutableStateOf("")
    var draftExpiry by mutableStateOf(AgreementExpiry.PAUSE)
    var draftToolMode by mutableStateOf(DraftToolMode.ALL)
    var draftAllowedTools by mutableStateOf("")

    var submittingDraft by mutableStateOf(false)
        private set

    /** 正在执行按钮动作（或立即执行后的重读等待）的指令 id；对应卡片的操作按钮暂时禁用。 */
    var busyInstructionIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 「接下来」：待触发或被暂停的，暂停的排在后面，其余按下次触发时间升序。 */
    val pending by derivedStateOf {
        instructions
            .filter { it.status == FutureInstructionStatus.PENDING || it.status == FutureInstructionStatus.PAUSED }
            .sortedWith(
                compareBy(
                    { it.status == FutureInstructionStatus.PAUSED },
                    { it.nextTriggerAt ?: it.triggerAt },
                )
            )
    }

    /** 「已经结束」：已触发或已取消，按最近一次结果时间倒序。 */
    val history by derivedStateOf {
        instructions
            .filter { it.status == FutureInstructionStatus.FIRED || it.status == FutureInstructionStatus.CANCELLED }
            .sortedByDescending { it.lastRunAt ?: it.firedAt ?: it.cancelledAt ?: it.createdAt }
    }

    // ---- 系统日历 ----

    var hasRead by mutableStateOf(false)
        private set
    var hasWrite by mutableStateOf(false)
        private set
    var permissionAsked by mutableStateOf(false)
        private set
    var calendarEvents by mutableStateOf<List<me.rerere.rikkahub.data.calendar.CalendarEvent>>(emptyList())
        private set
    var eventsError by mutableStateOf("")
        private set
    var loadingCalendar by mutableStateOf(false)
        private set

    var addingEvent by mutableStateOf(false)
        private set
    var eventTitle by mutableStateOf("")
    var eventLocation by mutableStateOf("")
    var eventDescription by mutableStateOf("")
    var eventAllDay by mutableStateOf(false)
    var eventStartDate by mutableStateOf(LocalDate.now())
    var eventEndDate by mutableStateOf(LocalDate.now())
    var eventStartTime by mutableStateOf(LocalTime.of(9, 0))
    var eventEndTime by mutableStateOf(LocalTime.of(10, 0))
    var eventError by mutableStateOf("")
    var pickingEvent by mutableStateOf<EventPick?>(null)

    /** 系统日历「重复」选项，顺序/文案/rrule 均来自 [CalendarSync.Repeat.entries]。 */
    val eventRepeatOptions: List<EventRepeatOption> =
        CalendarSync.Repeat.entries.map { EventRepeatOption(it.label, it) }
    var eventRepeat by mutableStateOf(eventRepeatOptions.first())

    var submittingEvent by mutableStateOf(false)
        private set

    // ---- 内部协程/事件设施 ----

    private val instructionsLock = Mutex()

    private val _events = Channel<FutureInstructionEvent>(Channel.BUFFERED)
    val events: Flow<FutureInstructionEvent> = _events.receiveAsFlow()

    private var pollJob: Job? = null
    private var calendarLoadJob: Job? = null
    private var calendarLoadToken = 0

    init {
        // 首屏：与原页面一样同步取一次本地状态；系统日历等到权限状态与栏目需要时再读。
        instructions = FutureInstructionStore.all(appContext, assistantId)
        hasRead = CalendarSync.hasReadPermission(appContext)
        hasWrite = CalendarSync.hasWritePermission(appContext)
        startInstructionPolling()
    }

    private fun emit(event: FutureInstructionEvent) {
        _events.trySend(event)
    }

    private fun toast(message: String, type: ToastType) {
        emit(FutureInstructionEvent.Toast(message, type))
    }

    // ---- 指令读取 / 轮询 ----

    /** 调用方必须已持有 [instructionsLock]。IO 读取，主线程回写。 */
    private suspend fun readInstructionsLocked() {
        val loaded = withContext(Dispatchers.IO) { FutureInstructionStore.all(appContext, assistantId) }
        instructions = loaded
    }

    /** 持锁重读一次并回写；不会与写操作或更早的读取交错。 */
    private suspend fun refreshInstructionsNow() {
        instructionsLock.withLock { readInstructionsLocked() }
    }

    private fun refreshInstructions() {
        viewModelScope.launch { refreshInstructionsNow() }
    }

    private fun startInstructionPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch {
            // 约定/指令由后台 Worker 结算，停在「给未来的指令」栏时每几秒从本地状态重读一次。
            while (true) {
                delay(4_000)
                refreshInstructionsNow()
            }
        }
    }

    private fun stopInstructionPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /**
     * 页面进入组合时调用（页面 `DisposableEffect`）：按当前栏目恢复轮询或日历读取，重复调用幂等。
     * 不依赖 VM 的 init 永久轮询：导航离开后 ViewModel 可能仍留在返回栈，但页面协程应停下。
     */
    fun onPageForeground() {
        refreshCalendarPermissions()
        when (tab) {
            ScheduleTab.Instructions -> startInstructionPolling()
            ScheduleTab.Calendar -> if (calendarLoadJob?.isActive != true) reloadCalendarEvents()
        }
    }

    /**
     * 页面离开组合（导航离开、配置重建）时调用：停止轮询并取消在途日历读取。
     * 写操作仍归 viewModelScope；若返回栈条目被弹出，onCleared 会一并取消。
     */
    fun onPageBackground() {
        stopInstructionPolling()
        cancelCalendarReload()
    }

    // ---- 栏目切换 / 权限 / 刷新 ----

    fun selectTab(selected: ScheduleTab) {
        val previous = tab
        tab = selected
        if (selected == ScheduleTab.Calendar) {
            stopInstructionPolling()
            val wasRead = hasRead
            refreshCalendarPermissions()
            // 原 LaunchedEffect(tab, hasRead, calendarVersion)：首次切到日历、或重选当前栏时读权限有变化才重读。
            if (previous != ScheduleTab.Calendar || wasRead != hasRead) {
                reloadCalendarEvents()
            }
        } else {
            cancelCalendarReload()
            refreshInstructions()
            if (previous != ScheduleTab.Instructions) {
                startInstructionPolling()
            }
        }
    }

    private fun refreshCalendarPermissions() {
        hasRead = CalendarSync.hasReadPermission(appContext)
        hasWrite = CalendarSync.hasWritePermission(appContext)
    }

    /** 权限回调：重算权限、记录已询问、按新权限重读日程；仍没拿到读取权限按原文案提示。 */
    fun onCalendarPermissionResult() {
        refreshCalendarPermissions()
        permissionAsked = true
        reloadCalendarEvents()
        if (!hasRead) {
            toast("没有拿到日历权限，系统日程暂时看不到。", ToastType.Info)
        }
    }

    /** 日历栏的刷新按钮：重算权限并重读未来 30 天。 */
    fun refreshCalendar() {
        refreshCalendarPermissions()
        reloadCalendarEvents()
    }

    private fun cancelCalendarReload() {
        calendarLoadToken++
        calendarLoadJob?.cancel()
        calendarLoadJob = null
        loadingCalendar = false
    }

    /** 只在「系统日历」栏且有读取权限时真的读；旧请求取消后 token 失效，不会回写旧结果。 */
    private fun reloadCalendarEvents() {
        val token = ++calendarLoadToken
        calendarLoadJob?.cancel()
        calendarLoadJob = null
        if (tab != ScheduleTab.Calendar || !hasRead) {
            loadingCalendar = false
            return
        }
        eventsError = ""
        loadingCalendar = true
        calendarLoadJob = viewModelScope.launch {
            try {
                val zone = ZoneId.systemDefault()
                val from = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
                val to = from + 30L * 24 * 60 * 60 * 1000
                when (val result = withContext(Dispatchers.IO) { CalendarSync.readUpcoming(appContext, from, to) }) {
                is CalendarResult.Success -> if (token == calendarLoadToken) calendarEvents = result.value
                    is CalendarResult.Failure -> if (token == calendarLoadToken) {
                calendarEvents = emptyList()
                        eventsError = result.message
                    }
                }
            } finally {
                if (token == calendarLoadToken) {
                    loadingCalendar = false
                    calendarLoadJob = null
                }
            }
        }
    }

    /** 打开本应用系统设置页（原页面逻辑搬入；用应用 Context + NEW_TASK，失败静默与原行为一致）。 */
    fun openAppSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(intent)
        }
        Unit
    }

    // ---- 右下角 FAB ----

    fun onAddClicked() {
        when {
            tab == ScheduleTab.Instructions -> openAddInstruction()
            !hasWrite -> {
                emit(FutureInstructionEvent.RequestCalendarPermission)
                toast("先允许日历权限，再添加日程。", ToastType.Info)
            }
            else -> openAddEvent()
        }
    }

    // ---- 给未来的指令：弹窗打开 / 关闭 ----

    fun openAddInstruction() {
        val now = LocalDateTime.now()
        val defaultTime = LocalTime.of(9, 0)
        val defaultDate = if (now.toLocalTime().isBefore(defaultTime)) now.toLocalDate() else now.toLocalDate().plusDays(1)
        editingId = null
        draftMode = "once"
        draftInstruction = ""
        draftTitle = ""
        draftDate = defaultDate
        draftTime = defaultTime
        draftIntervalHours = "2"
        draftEndDate = ""
        draftMaxExecutions = ""
        draftQuietStart = ""
        draftQuietEnd = ""
        draftExpiry = AgreementExpiry.PAUSE
        draftToolMode = DraftToolMode.ALL
        draftAllowedTools = ""
        draftError = ""
        pickingInstructionDate = false
        pickingInstructionTime = false
        addingInstruction = true
    }

    fun openEditAgreement(item: FutureInstruction) {
        val rule = item.agreement ?: return
        editingId = item.id
        draftMode = if (rule.repeat == AgreementRepeat.DAILY) "daily" else "interval"
        draftInstruction = item.instruction
        draftTitle = item.title
        draftDate = AgreementSchedule.parseDate(rule.startDate) ?: LocalDate.now()
        val minute = rule.timeOfDayMinutes.coerceIn(0, 23 * 60 + 59)
        draftTime = LocalTime.of(minute / 60, minute % 60)
        draftIntervalHours = FutureInstructionStore.minutesToHoursText(rule.intervalMinutes)
        draftEndDate = rule.endDate.orEmpty()
        draftMaxExecutions = rule.maxExecutions?.toString().orEmpty()
        draftQuietStart = rule.quietStart
        draftQuietEnd = rule.quietEnd
        draftExpiry = rule.expiryAction
        draftToolMode = when {
            rule.allowedTools == null -> DraftToolMode.ALL
            rule.allowedTools.isEmpty() -> DraftToolMode.NONE
            else -> DraftToolMode.LIST
        }
        draftAllowedTools = rule.allowedTools?.joinToString(", ").orEmpty()
        draftError = ""
        pickingInstructionDate = false
        pickingInstructionTime = false
        addingInstruction = true
    }

    /** 关闭指令/约定弹窗；提交进行中忽略关闭，避免保存结果落进已关掉的弹窗。 */
    fun dismissInstructionDialog() {
        if (!submittingDraft) addingInstruction = false
    }

    /** 卡片「编辑」：按 id 取当前快照后回填草稿（一次性指令不可编辑，不显示按钮）。 */
    fun editInstruction(id: String) {
        instructions.firstOrNull { it.id == id }?.let { openEditAgreement(it) }
    }

    // ---- 给未来的指令：草稿提交（新建一次性 / 新建或编辑约定） ----

    fun submitDraft() {
        if (submittingDraft) return
        val instruction = draftInstruction.trim()
        val title = draftTitle.trim()
        if (draftMode == "once") {
            val triggerAt = LocalDateTime.of(draftDate, draftTime)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
            val problem = FutureInstructionStore.validate(instruction, triggerAt)
            if (problem != null) {
                draftError = problem
                return
            }
            submittingDraft = true
            viewModelScope.launch {
                try {
                    val item = instructionsLock.withLock {
                        val created = withContext(Dispatchers.IO) {
                            FutureInstructionStore.create(
                                context = appContext,
                                assistantId = assistantId.toString(),
                                instruction = instruction,
                                triggerAt = triggerAt,
                                title = title,
                            )
                        }
                        if (created != null) {
                            addingInstruction = false
                            readInstructionsLocked()
                        }
                        created
                    }
                    if (item == null) {
                        draftError = "没能记下这条指令，请再试一次。"
                    } else {
                        toast(
                            "定好了：${FutureInstructionStore.formatTrigger(triggerAt)}",
                            ToastType.Success,
                        )
                    }
                } finally {
                    submittingDraft = false
                }
            }
            return
        }

        val editing = editingId?.let { id -> instructions.firstOrNull { it.id == id } }
        if (editingId != null && (editing == null || editing.agreement == null)) {
            draftError = "这条约定已经找不到了，请关掉重开。"
            return
        }
        val repeat = if (draftMode == "daily") AgreementRepeat.DAILY else AgreementRepeat.INTERVAL
        val intervalMinutes = if (repeat == AgreementRepeat.DAILY) {
            AgreementSchedule.DAY_MINUTES
        } else {
            FutureInstructionStore.hoursToMinutes(draftIntervalHours) ?: run {
                draftError = "间隔请填小时数（如 2 或 0.5），范围 1 分钟到 7 天。"
                return
            }
        }
        val maxRaw = draftMaxExecutions.trim()
        val maxExecutions = if (maxRaw.isEmpty()) null else (maxRaw.toIntOrNull() ?: run {
            draftError = "最多执行次数要填整数（或者留空表示不限）。"
            return
        })
        val endDate = draftEndDate.trim()
        if (endDate.isNotEmpty() && AgreementSchedule.parseDate(endDate) == null) {
            draftError = "结束日期格式不对，请用 yyyy-MM-dd（例如 2027-01-31），或者留空。"
            return
        }
        val allowedTools: List<String>? = when (draftToolMode) {
            DraftToolMode.ALL -> null
            DraftToolMode.NONE -> emptyList()
            DraftToolMode.LIST -> {
                val names = draftAllowedTools.split(',', '，', ';', '；', '\n', ' ')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                if (names.isEmpty()) {
                    draftError = "「仅白名单」至少要填一个工具名；想一个工具都不给，请选「禁用全部」。"
                    return
                }
                names
            }
        }
        val rule = AgreementRule(
            repeat = repeat,
            startDate = draftDate.toString(),
            timeOfDayMinutes = draftTime.hour * 60 + draftTime.minute,
            intervalMinutes = intervalMinutes,
            endDate = endDate.ifEmpty { null },
            maxExecutions = maxExecutions,
            quietStart = draftQuietStart.trim(),
            quietEnd = draftQuietEnd.trim(),
            expiryAction = draftExpiry,
            allowedTools = allowedTools,
        )
        val problem = FutureInstructionStore.validateAgreement(
            instruction = instruction,
            title = title,
            rule = rule,
            executions = editing?.executions ?: 0,
        )
        if (problem != null) {
            draftError = problem
            return
        }
        if (editing != null) {
            val editingItem = editing
            submittingDraft = true
            viewModelScope.launch {
                try {
                    val updated = instructionsLock.withLock {
                        val saved = withContext(Dispatchers.IO) {
                            FutureInstructionStore.updateAgreement(
                                assistantId = assistantId,
                                context = appContext,
                                id = editingItem.id,
                                instruction = instruction,
                                title = title,
                                rule = rule,
                            )
                        }
                        if (saved != null) {
                            addingInstruction = false
                            readInstructionsLocked()
                        }
                        saved
                    }
                    if (updated == null) {
                        draftError = "没能保存这条约定，请检查后重试。"
                    } else {
                        toast("约定已更新", ToastType.Success)
                    }
                } finally {
                    submittingDraft = false
                }
            }
            return
        }
        // 新约定必须绑定当前会话与原助手：解析失败就明确报错，不乱绑别的会话。
        submittingDraft = true
        viewModelScope.launch {
            try {
                val origin = runCatching { AgreementOriginResolver.resolve(appContext, assistantId = assistantId) }.getOrNull()
                if (origin == null) {
                    draftError = "现在找不到当前会话，没法把约定绑到原会话和原助手。先去和一个助手聊一句，再回来定约定。"
                    return@launch
                }
                val item = instructionsLock.withLock {
                    val created = withContext(Dispatchers.IO) {
                        FutureInstructionStore.createAgreement(
                            context = appContext,
                            instruction = instruction,
                            title = title,
                            rule = rule,
                            origin = origin,
                        )
                    }
                    if (created != null) {
                        addingInstruction = false
                        readInstructionsLocked()
                    }
                    created
                }
                if (item == null) {
                    draftError = "没能记下这条约定，请再试一次。"
                } else {
                    toast(
                        "约定定好了：${FutureInstructionStore.formatTrigger(item.nextTriggerAt ?: item.triggerAt)} 开始",
                        ToastType.Success,
                    )
                }
            } finally {
                submittingDraft = false
            }
        }
    }

    // ---- 给未来的指令：卡片动作 ----

    private fun beginInstructionAction(id: String): Boolean {
        if (id in busyInstructionIds) return false
        busyInstructionIds = busyInstructionIds + id
        return true
    }

    private fun endInstructionAction(id: String) {
        busyInstructionIds = busyInstructionIds - id
    }

    /** 取消一条指令/约定；成功后重读列表并提示「已取消」，失败保持原行为（不刷新、不提示）。 */
    fun cancelInstruction(id: String) {
        if (!beginInstructionAction(id)) return
        viewModelScope.launch {
            try {
                val cancelled = instructionsLock.withLock {
                    val ok = withContext(Dispatchers.IO) { FutureInstructionStore.cancel(appContext, assistantId, id) }
                    if (ok) readInstructionsLocked()
                    ok
                }
                if (cancelled) {
                    toast("已取消", ToastType.Info)
                }
            } finally {
                endInstructionAction(id)
            }
        }
    }

    /**
     * 立即试一次：一次性/到点的约定入队；成功后提示并延时 1.5s 再重读，期间该卡片按钮保持 busy。
     * 失败文案与原页面一致。
     */
    fun triggerInstructionNow(id: String) {
        if (!beginInstructionAction(id)) return
        viewModelScope.launch {
            try {
                val triggered = instructionsLock.withLock {
                    withContext(Dispatchers.IO) { FutureInstructionWorker.triggerNow(appContext, assistantId, id) }
                }
                if (triggered) {
                    toast("已经立刻试一次，稍后看对话或通知。", ToastType.Info)
                    delay(1500)
                    refreshInstructionsNow()
                } else {
                    toast("这条现在不能立即执行：已暂停的约定请先恢复，一次性指令触发过就不能再试。", ToastType.Info)
                }
            } finally {
                endInstructionAction(id)
            }
        }
    }

    /** 暂停当前待触发的约定；成功后重读并提示，失败保持原行为。 */
    fun pauseInstruction(id: String) {
        if (!beginInstructionAction(id)) return
        viewModelScope.launch {
            try {
                val paused = instructionsLock.withLock {
                    val ok = withContext(Dispatchers.IO) { FutureInstructionStore.pause(appContext, assistantId, id) }
                    if (ok) readInstructionsLocked()
                    ok
                }
                if (paused) {
                    toast("已暂停，不再自动触发；恢复时会从当时重新算下一次。", ToastType.Info)
                }
            } finally {
                endInstructionAction(id)
            }
        }
    }

    /** 恢复已暂停的约定；无论是否恢复成功都重读列表（与原页面一致），再按结果显示提示。 */
    fun resumeInstruction(id: String) {
        if (!beginInstructionAction(id)) return
        viewModelScope.launch {
            try {
                val resumed = instructionsLock.withLock {
                    val restored = withContext(Dispatchers.IO) { FutureInstructionStore.resume(appContext, assistantId, id) }
                    readInstructionsLocked()
                    restored
                }
                if (resumed != null) {
                    toast(
                        "已恢复：下次 ${FutureInstructionStore.formatTrigger(resumed.nextTriggerAt ?: resumed.triggerAt)}",
                        ToastType.Success,
                    )
                } else {
                    toast("已经到期或用完次数，不能直接恢复；点「编辑」改结束日期或次数，或者取消。", ToastType.Info)
                }
            } finally {
                endInstructionAction(id)
            }
        }
    }

    // ---- 系统日历：添加日程弹窗 ----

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
        eventRepeat = eventRepeatOptions.first()
        eventError = ""
        pickingEvent = null
        addingEvent = true
    }

    /** 关闭添加日程弹窗；写入进行中忽略关闭，避免结果落进已关掉的弹窗。 */
    fun dismissEventDialog() {
        if (!submittingEvent) addingEvent = false
    }

    fun submitEvent() {
        if (submittingEvent) return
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
            return
        }
        if (eventTitle.isBlank()) {
            eventError = "标题不能为空。"
            return
        }
        // 提交期间弹窗字段仍可编辑：先快照本次要写入的值，避免半途改输入影响已在进行的写入。
        val title = eventTitle
        val location = eventLocation
        val description = eventDescription
        val allDay = eventAllDay
        val repeat = eventRepeat
        submittingEvent = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    CalendarSync.addEvent(
                        context = appContext,
                        title = title,
                        startMs = startMs,
                        endMs = endMs,
                        allDay = allDay,
                        location = location,
                        description = description,
                        rrule = repeat.repeat.rrule,
                    )
                }
                when (result) {
                    is CalendarResult.Success -> {
                        addingEvent = false
                        refreshCalendarPermissions()
                        reloadCalendarEvents()
                        toast("已写进系统日历", ToastType.Success)
                    }
                    is CalendarResult.Failure -> eventError = result.message
                }
            } finally {
                submittingEvent = false
            }
        }
    }

    // ---- 供页面卡片使用的纯展示映射（数据层格式化调用收口在此） ----

    fun titleOf(item: FutureInstruction): String = FutureInstructionStore.titleOf(item)

    fun ruleSummary(rule: AgreementRule): String = FutureInstructionStore.ruleSummary(rule)

    fun statusLabel(item: FutureInstruction): String = FutureInstructionStore.statusLabel(item)

    fun formatTrigger(triggerAt: Long): String = FutureInstructionStore.formatTrigger(triggerAt)

    fun deliveryLabel(delivery: FutureInstructionDelivery): String = FutureInstructionStore.deliveryLabel(delivery)

    fun runStatusLabel(status: AgreementRunStatus?): String = FutureInstructionStore.runStatusLabel(status)

    /** 暂停的约定是否还能直接恢复；原卡片的 `agreement != null && paused && AgreementSchedule.canResume(...)` 等价判断。 */
    fun canResume(item: FutureInstruction): Boolean {
        val agreement = item.agreement ?: return false
        return item.status == FutureInstructionStatus.PAUSED &&
            AgreementSchedule.canResume(agreement, item.executions, System.currentTimeMillis())
    }

    companion object {
        /** 申请系统日历读写权限时使用的权限数组（原先内联在页面里）。 */
        val CALENDAR_PERMISSIONS: Array<String> = arrayOf(
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        )

        const val MAX_INSTRUCTION_LENGTH = FutureInstructionStore.MAX_INSTRUCTION_LENGTH
        const val MAX_TITLE_LENGTH = FutureInstructionStore.MAX_TITLE_LENGTH

        /**
         * 无需新增 Koin 绑定：VM 只需要应用 Context；页面用 `viewModel(factory = remember(appContext) { factory(appContext) })`
         * 取得由当前页面（NavBackStackEntry）托管的实例，离开页面时随 ViewModelStore 清理、`viewModelScope` 取消。
         */
        fun factory(context: Context): ViewModelProvider.Factory = viewModelFactory {
            initializer { FutureInstructionVM(context.applicationContext) }
        }
    }
}
