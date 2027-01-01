package me.rerere.rikkahub.ui.pages.archive

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveImporter
import me.rerere.rikkahub.data.archive.ArchiveManualImport
import me.rerere.rikkahub.data.archive.ArchiveOrganizerState
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ArchiveSummary
import me.rerere.rikkahub.data.archive.ArchiveSummaryOrganizer
import me.rerere.rikkahub.data.archive.ArchiveSummaryStore
import me.rerere.rikkahub.data.archive.ArchiveVectorIndex
import me.rerere.rikkahub.data.archive.ArchiveVersion
import me.rerere.rikkahub.data.archive.ArchiveVersionStore
import me.rerere.rikkahub.data.archive.EmotionTagger
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.embedding.EmbeddingPackState
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.service.ChatService
import org.koin.core.context.GlobalContext
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

/** 往昔列表一次读盘的结果：总数、归档数、筛完的结果和可选类型。 */
data class ArchiveListSnapshot(
    val totalAll: Int = 0,
    val activeCount: Int = 0,
    val archivedCount: Int = 0,
    val manualBatchCount: Int = 0,
    val matchedCount: Int = 0,
    val results: List<ArchiveEntry> = emptyList(),
    val kinds: List<String> = emptyList(),
)

/** 离线语义检索的纯展示状态：页面只读这里的字符串与布尔量，不再接触运行时/模型包类型。 */
data class OfflineSemanticUiState(
    val statusLine: String = "",
    val packLine: String = "",
    val packIsError: Boolean = false,
    val runtimeLine: String = "",
    val runtimeIsError: Boolean = false,
    val indexLine: String = "",
    val indexRunning: Boolean = false,
    val installOptionsVisible: Boolean = false,
    val partialMissingLine: String? = null,
    val runtimeReady: Boolean = false,
    val modelPackReady: Boolean = false,
    val deleteSectionVisible: Boolean = false,
    val modelFileMb: String = "",
    val vocabFileKb: String = "",
    val downloadTotalMb: String = "",
)

/**
 * 往昔页的状态持有者：页面只保留渲染与瞬时输入，读盘/筛选/导入/归档/版本/向量/离线模型等
 * 业务访问都从这里进出。用 [CoroutineScope]（页面传入 rememberCoroutineScope）承载协程，
 * 页面离开组合时工作随之取消；不新增 Koin 绑定，聊天服务在真正「引用给他」时才从现有 Koin 取。
 */
class ArchiveVM(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {
    // 列表与筛选
    var snapshot by mutableStateOf(ArchiveListSnapshot())
        private set
    var keyword by mutableStateOf("")
        private set
    var dayStart by mutableStateOf<Long?>(null)
        private set
    var kindFilter by mutableStateOf<String?>(null)
        private set
    var showArchived by mutableStateOf(false)
        private set
    var note by mutableStateOf("")
        private set

    // 导入 / 向量
    var importing by mutableStateOf(false)
        private set
    var importMsg by mutableStateOf<String?>(null)
        private set
    var vectorCount by mutableStateOf(ArchiveVectorIndex.count)
        private set
    var vectorMsg by mutableStateOf<String?>(null)
        private set

    // 先生留下的摘要册
    var summaries by mutableStateOf<List<ArchiveSummary>>(emptyList())
        private set
    var organizer by mutableStateOf(ArchiveOrganizerState())
        private set
    var showOrganizeConfirm by mutableStateOf(false)
        private set
    var showSummaries by mutableStateOf(false)
        private set
    var summaryDetail by mutableStateOf<ArchiveSummary?>(null)
        private set

    // 详情 / 编辑 / 删除 / 版本
    var detail by mutableStateOf<ArchiveEntry?>(null)
        private set
    var deleteTarget by mutableStateOf<ArchiveEntry?>(null)
        private set
    var editing by mutableStateOf<ArchiveEntry?>(null)
        private set
    var versionEntry by mutableStateOf<ArchiveEntry?>(null)
        private set
    var versions by mutableStateOf<List<ArchiveVersion>>(emptyList())
        private set
    var restoring by mutableStateOf<ArchiveVersion?>(null)
        private set

    // 弹窗与表单（弹窗可见性也由持有者统一管理，打开即重置对应瞬时输入）
    var showClearDialog by mutableStateOf(false)
        private set
    var clearBatchCount by mutableStateOf(0)
        private set
    var showClearManualDialog by mutableStateOf(false)
        private set
    var showManualDialog by mutableStateOf(false)
        private set
    var manualText by mutableStateOf("")
        private set
    var manualTime by mutableStateOf("")
        private set
    var manualFirstIsUser by mutableStateOf(true)
        private set
    var manualWholeAsOne by mutableStateOf(false)
        private set
    var manualErr by mutableStateOf<String?>(null)
        private set
    var manualBusy by mutableStateOf(false)
        private set
    var showVectorDialog by mutableStateOf(false)
        private set
    var vectorUrlInput by mutableStateOf("")
        private set
    var vectorTokenInput by mutableStateOf("")
        private set
    var showOfflineDialog by mutableStateOf(false)
        private set
    var offlineNotice by mutableStateOf<String?>(null)
        private set
    var confirmDeleteOffline by mutableStateOf(false)
        private set
    var showPicker by mutableStateOf(false)
        private set

    // 离线语义检索的展示状态
    var offline by mutableStateOf(
        buildOfflineState(
            ArchiveEmbeddingRuntime.packState.value,
            ArchiveEmbeddingRuntime.state.value,
            ArchiveSemanticSearch.localIndexState.value,
        )
    )
        private set

    /** ELO-002：页面显式选择的助手 UUID；切换后整页按新助手重载。 */
    @Volatile
    private var assistantId: Uuid = Uuid.NIL

    fun setAssistantId(id: Uuid) {
        if (assistantId == id) return
        assistantId = id
        detail = null
        editing = null
        deleteTarget = null
        versions = emptyList()
        refreshList()
        refreshSummaries()
    }

    private var appliedKeyword = ""
    private var keywordJob: Job? = null
    private var listJob: Job? = null
    private var versionsJob: Job? = null
    private val fullFmt = SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.getDefault())

    // 聊天服务已有 Koin 绑定；只有「引用给他」才取，未启动 Koin 的环境构造 VM 不会缺依赖。
    private val chatService: ChatService? by lazy {
        runCatching { GlobalContext.get().get<ChatService>() }.getOrNull()
    }

    init {
        // 只检查本地文件并后台加载；模型不存在时停在 NotInstalled，不联网
        scope.launch {
            runCatching { ArchiveEmbeddingRuntime.ensureStarted(appContext) }
        }
        // 首次进入往昔时加载列表
        refreshList()
        refreshSummaries()
        scope.launch {
            ArchiveSummaryOrganizer.state.collect { next ->
                val previous = organizer
                organizer = next
                if (next.running != previous.running || next.roundsCreated != previous.roundsCreated) {
                    refreshSummaries()
                }
            }
        }
        // 重开 App 后首次进入往昔时，把上次选过的向量索引从 filesDir 自动载入
        scope.launch {
            val n = withContext(Dispatchers.IO) {
                runCatching { ArchiveVectorIndex.ensureLoaded(appContext) }.getOrDefault(0)
            }
            vectorCount = n
            if (n > 0) vectorMsg = "已自动载入向量：$n 条"
        }
        // 离线语义（可选模型包）：状态都从独立运行时读，不阻塞首屏；未安装时这里什么网络也不发
        scope.launch {
            combine(
                ArchiveEmbeddingRuntime.packState,
                ArchiveEmbeddingRuntime.state,
                ArchiveSemanticSearch.localIndexState,
            ) { pack, runtime, index -> Triple(pack, runtime, index) }
                .collect { (pack, runtime, index) ->
                    offline = buildOfflineState(pack, runtime, index)
                }
        }
    }

    // ---- 搜索与筛选 ----

    fun onKeywordChange(value: String) {
        if (keyword == value) return
        keyword = value
        keywordJob?.cancel()
        keywordJob = scope.launch {
            // 搜索框 200ms 防抖：不敲字后 200ms 才全量过滤
            if (value != appliedKeyword) {
                if (value.isNotEmpty()) delay(200)
                appliedKeyword = value
                refreshList()
            }
        }
    }

    fun toggleKindFilter(kind: String) {
        kindFilter = if (kindFilter == kind) null else kind
        refreshList()
    }

    fun clearKindFilter() {
        if (kindFilter == null) return
        kindFilter = null
        refreshList()
    }

    fun updateShowArchived(archived: Boolean) {
        if (showArchived == archived) return
        showArchived = archived
        refreshList()
    }

    fun updateDayStart(day: Long?) {
        if (dayStart == day) return
        dayStart = day
        refreshList()
    }

    fun openPicker() {
        showPicker = true
    }

    fun closePicker() {
        showPicker = false
    }

    fun applyPickedDate(utcMillis: Long) {
        // DatePicker 返回的是所选日期的 UTC 毫秒；先按 UTC 取年月日，
        // 再算成设备本地时区的当天 00:00，避免在中国时区错开 8 小时
        val localDate = Instant.ofEpochMilli(utcMillis)
            .atZone(ZoneOffset.UTC)
            .toLocalDate()
        updateDayStart(
            localDate
                .atStartOfDay(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        )
    }

    fun kindLabel(kind: String): String = ArchiveStore.kindLabel(kind)

    fun isManualEntry(entry: ArchiveEntry): Boolean = entry.batch == ArchiveManualImport.BATCH

    fun emotionLabel(entry: ArchiveEntry): String = EmotionTagger.label(entry.valence, entry.arousal)

    private fun refreshList() {
        listJob?.cancel()
        val kw = appliedKeyword
        val day = dayStart
        val kind = kindFilter
        val archivedOnly = showArchived
        listJob = scope.launch {
            val next = withContext(Dispatchers.Default) {
                val state = ArchiveStore.load(appContext, assistantId)
                val to = day?.let { start ->
                    Instant.ofEpochMilli(start)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                        .plusDays(1)
                        .atStartOfDay(ZoneId.systemDefault())
                        .toInstant()
                        .toEpochMilli() - 1
                } ?: Long.MAX_VALUE
                val matched = ArchiveStore.search(
                    context = appContext,
                assistantId = assistantId,
                    keyword = kw,
                    from = day ?: 0L,
                    to = to,
                    kind = kind,
                    archived = archivedOnly,
                )
                val known = ArchiveStore.KNOWN_KINDS
                val kinds = known.filter { k -> state.entries.any { it.kind == k } } +
                    state.entries.map { it.kind }.distinct().filter { it !in known }
                ArchiveListSnapshot(
                    totalAll = state.entries.size,
                    activeCount = state.entries.count { !it.archived },
                    archivedCount = state.entries.count { it.archived },
                    manualBatchCount = state.entries.count { it.batch == ArchiveManualImport.BATCH },
                    matchedCount = matched.size,
                    results = matched.takeLast(300).reversed(),
                    kinds = kinds,
                )
            }
            // withContext 返回后若本任务已被新的筛选取消，丢掉这次旧结果
            ensureActive()
            snapshot = next
        }
    }

    // ---- 导入 / 清空 ----

    fun importFromUri(uri: Uri) {
        if (importing) return
        importing = true
        scope.launch {
            // 17MB 左右的旧记录，放到后台线程读，读完再回主线程更新提示
            val result = withContext(Dispatchers.IO) {
                runCatching { ArchiveImporter.importFrom(appContext, assistantId, uri) }
            }
            importing = false
            importMsg = result.fold(
                onSuccess = { r ->
                    // 导入成功后刷新列表与条数
                    refreshList()
                    "导入完成：新增 ${r.addedEntries} 条，跳过重复 ${r.skipped} 条" +
                        if (r.failedLines > 0) "，失败 ${r.failedLines} 行" else ""
                },
                onFailure = { "导入失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    fun dismissImportMsg() {
        importMsg = null
    }

    // ---- 先生整理往昔 / 摘要册 ----

    private fun refreshSummaries() {
        scope.launch {
            val next = withContext(Dispatchers.IO) {
                ArchiveSummaryStore.load(appContext, assistantId).summaries.sortedWith(
                    compareByDescending<ArchiveSummary> { it.createdAt }
                        .thenByDescending { it.id }
                )
            }
            summaries = next
        }
    }

    fun openOrganizeConfirm() {
        if (organizer.running) return
        showOrganizeConfirm = true
    }

    fun closeOrganizeConfirm() {
        showOrganizeConfirm = false
    }

    fun confirmOrganize() {
        showOrganizeConfirm = false
        ArchiveSummaryOrganizer.start(appContext, assistantId)
    }

    fun cancelOrganize() {
        ArchiveSummaryOrganizer.cancel()
    }

    fun openSummaries() {
        refreshSummaries()
        showSummaries = true
    }

    fun closeSummaries() {
        showSummaries = false
    }

    fun openSummaryDetail(summary: ArchiveSummary) {
        summaryDetail = summary
    }

    fun closeSummaryDetail() {
        summaryDetail = null
    }

    fun openClearDialog() {
        clearBatchCount = ArchiveImporter.countBatch(appContext, assistantId)
        showClearDialog = true
    }

    fun closeClearDialog() {
        showClearDialog = false
    }

    fun confirmClearBatch() {
        val removed = ArchiveImporter.clearBatch(appContext, assistantId)
        showClearDialog = false
        importMsg = "已清空 $removed 条测试数据"
        // 清空后刷新列表与条数
        refreshList()
    }

    fun openClearManualDialog() {
        showClearManualDialog = true
    }

    fun closeClearManualDialog() {
        showClearManualDialog = false
    }

    fun confirmClearManual() {
        val removed = ArchiveStore.deleteBatch(appContext, assistantId, ArchiveManualImport.BATCH)
        showClearManualDialog = false
        note = "已清掉手动加的 $removed 条"
        refreshList()
    }

    // ---- 手动加一段 ----

    fun openManualDialog() {
        showManualDialog = true
        manualText = ""
        manualTime = ArchiveManualImport.formatMinute(System.currentTimeMillis())
        manualFirstIsUser = true
        manualWholeAsOne = false
        manualErr = null
        manualBusy = false
    }

    fun closeManualDialog() {
        if (!manualBusy) showManualDialog = false
    }

    fun onManualTextChange(value: String) {
        manualText = value
        manualErr = null
    }

    fun onManualTimeChange(value: String) {
        manualTime = value
        manualErr = null
    }

    fun updateManualFirstIsUser(value: Boolean) {
        manualFirstIsUser = value
    }

    fun toggleManualWholeAsOne() {
        manualWholeAsOne = !manualWholeAsOne
    }

    fun resetManualTimeToNow() {
        manualTime = ArchiveManualImport.formatMinute(System.currentTimeMillis())
        manualErr = null
    }

    val manualPreviewText: String?
        get() {
            if (manualText.isBlank()) return null
            val bs = ArchiveManualImport.parse(manualText, manualFirstIsUser, manualWholeAsOne).bubbles
            if (bs.isEmpty()) return null
            return "会识别成 ${bs.size} 条：" + bs.take(4).joinToString(" / ") {
                (if (it.kind == "user") "我" else "先生") + "｜" +
                    it.text.replace('\n', ' ').take(14)
            } + if (bs.size > 4) " / …" else ""
        }

    fun submitManualImport() {
        if (manualBusy) return
        val text = manualText
        val first = manualFirstIsUser
        val whole = manualWholeAsOne
        val startAt = ArchiveManualImport.parseMinute(manualTime)
        if (startAt == null) {
            manualErr = "开始时间要写成 2026-12-17 23:05 这样"
            return
        }
        manualBusy = true
        manualErr = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ArchiveManualImport.importText(appContext, assistantId, text, startAt, first, whole
                    )
                }
            }
            manualBusy = false
            result.onSuccess { r ->
                if (r.addedEntries > 0) {
                    showManualDialog = false
                    refreshList()
                    importMsg = "已手动加入 ${r.addedEntries} 条往昔" +
                        if (r.skipped > 0) "（跳过重复 ${r.skipped} 条）" else ""
                } else {
                    manualErr = if (r.skipped > 0) {
                        "这些内容已经加过了（${r.skipped} 条重复）"
                    } else {
                        "没有识别到能加进去的文字"
                    }
                }
            }.onFailure { manualErr = "保存失败：${it.message ?: "未知错误"}" }
        }
    }

    // ---- 详情 / 编辑 / 删除 / 归档 / 置顶 ----

    fun openDetail(entry: ArchiveEntry) {
        detail = entry
    }

    fun closeDetail() {
        detail = null
    }

    fun openEdit(entry: ArchiveEntry) {
        editing = entry
        detail = null
    }

    fun closeEdit() {
        editing = null
    }

    fun saveEdit(textInput: String, quoteInput: String) {
        val entry = editing ?: return
        when (
            val result = ArchiveStore.updateEntry(
                context = appContext,
                assistantId = assistantId,
                id = entry.id,
                text = textInput,
                userQuote = quoteInput,
            )
        ) {
            is ArchiveStore.EntryResult.Success -> {
                editing = null
                detail = result.entry
                refreshList()
                note = "已保存，旧内容可在版本历史里找回"
            }
            is ArchiveStore.EntryResult.Rejected -> {
                note = result.message
            }
        }
    }

    fun requestDelete(entry: ArchiveEntry) {
        deleteTarget = entry
        detail = null
    }

    fun closeDeleteDialog() {
        deleteTarget = null
    }

    fun confirmDelete() {
        val delEntry = deleteTarget ?: return
        deleteTarget = null
        when (val result = ArchiveStore.deleteEntry(appContext, assistantId, delEntry.id)) {
            is ArchiveStore.EntryResult.Success -> {
                refreshList()
                note = "已删除这条"
            }
            is ArchiveStore.EntryResult.Rejected -> note = result.message
        }
    }

    fun toggleArchived(entry: ArchiveEntry) {
        when (val result = ArchiveStore.setArchived(appContext, assistantId, entry.id, !entry.archived)) {
            is ArchiveStore.EntryResult.Success -> {
                detail = result.entry
                refreshList()
                note = if (result.entry.archived) "已归档，可在「已归档」里找回" else "已从归档里找回"
            }
            is ArchiveStore.EntryResult.Rejected -> {
                note = result.message
                detail = null
            }
        }
    }

    fun togglePinned(entry: ArchiveEntry) {
        when (val result = ArchiveStore.setPinned(appContext, assistantId, entry.id, !entry.pinned)) {
            is ArchiveStore.PinResult.Success -> {
                detail = entry.copy(pinned = result.pinned)
                refreshList()
                note = if (result.pinned) {
                    "已置顶（最多 ${ArchiveStore.MAX_PINNED} 条）"
                } else {
                    "已取消置顶"
                }
            }
            is ArchiveStore.PinResult.Rejected -> {
                note = result.message
                detail = null
            }
        }
    }

    fun quoteEntry(entry: ArchiveEntry) {
        detail = null
        val id = GamePrefs.lastConversationId(appContext)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        if (id == null) {
            note = "还没找到可以发的对话，先去聊一句"
            return
        }
        val whenText = fullFmt.format(Date(entry.originalTime))
        val who = if (entry.isMine) "你" else "他"
        val body = when (entry.kind) {
            "thinking" -> "思考：" + entry.text
            "tool" -> "调用工具：" + entry.tool + if (entry.text.isNotBlank()) "：" + entry.text else ""
            else -> entry.text
        }
        val quoteText = entry.quoteText.trim()
        val quoteLine = if (quoteText.isNotBlank() && quoteText != entry.text.trim()) {
            "（原话：「$quoteText」）\n"
        } else {
            ""
        }
        val text = "【往昔·$whenText】$who：$quoteLine$body"
        val chat = chatService
        if (chat == null) {
            note = "还没找到可以发的对话，先去聊一句"
            return
        }
        scope.launch {
            chat.sendMessage(id, listOf(UIMessagePart.Text(text)))
            note = "把这条发给他了"
        }
    }

    // ---- 版本历史 ----

    fun openVersionHistory(entry: ArchiveEntry) {
        versionEntry = entry
        detail = null
        versionsJob?.cancel()
        versionsJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { ArchiveVersionStore.versions(appContext, assistantId, entry.id) }.getOrElse { emptyList() }
            }
            ensureActive()
            versions = loaded
        }
    }

    fun closeVersionHistory() {
        versionEntry = null
        versionsJob?.cancel()
    }

    fun requestRestore(version: ArchiveVersion) {
        restoring = version
    }

    fun cancelRestore() {
        restoring = null
    }

    fun confirmRestore() {
        val target = versionEntry
        val version = restoring ?: return
        if (target == null) {
            restoring = null
            return
        }
        when (
            val result = ArchiveStore.restoreVersion(
                context = appContext,
                assistantId = assistantId,
                entryId = target.id,
                versionId = version.id,
            )
        ) {
            is ArchiveStore.EntryResult.Success -> {
                restoring = null
                versionEntry = null
                versionsJob?.cancel()
                detail = result.entry
                refreshList()
                note = "已回到那一版，改之前的内容也留了一版"
            }
            is ArchiveStore.EntryResult.Rejected -> {
                restoring = null
                note = result.message
            }
        }
    }

    // ---- 向量索引 ----

    fun openVectorDialog() {
        val st = ArchiveStore.load(appContext, assistantId)
        vectorUrlInput = st.embedUrl
        vectorTokenInput = st.embedToken
        showVectorDialog = true
    }

    fun closeVectorDialog() {
        showVectorDialog = false
    }

    fun onVectorUrlChange(value: String) {
        vectorUrlInput = value
    }

    fun onVectorTokenChange(value: String) {
        vectorTokenInput = value
    }

    fun saveVectorSettings() {
        val st = ArchiveStore.load(appContext, assistantId)
        ArchiveStore.save(appContext, assistantId,
            st.copy(embedUrl = vectorUrlInput.trim(), embedToken = vectorTokenInput.trim())
        )
        vectorMsg = "已保存"
    }

    fun importVectorFile(uri: Uri) {
        scope.launch {
            var errMsg: String? = null
            val n = withContext(Dispatchers.IO) {
                // 17MB 左右，放到后台线程读，读完再回主线程更新提示
                runCatching {
                    ArchiveVectorIndex.load(appContext, uri)
                }.getOrElse { e ->
                    errMsg = e.message ?: ""
                    0
                }
            }
            when {
                errMsg != null -> vectorMsg = "向量文件读不了：$errMsg"
                n > 0 -> {
                    vectorCount = n
                    vectorMsg = "向量已载入：$n 条（已记住，重启后自动载入）"
                }
                else -> vectorMsg = "向量文件里没有内容"
            }
        }
    }

    // ---- 离线语义检索 ----

    fun openOfflineDialog() {
        offlineNotice = null
        confirmDeleteOffline = false
        showOfflineDialog = true
    }

    fun closeOfflineDialog() {
        showOfflineDialog = false
    }

    fun startModelDownload() {
        offlineNotice = null
        confirmDeleteOffline = false
        ArchiveEmbeddingRuntime.startDownload(appContext)
    }

    fun importModelFile(uri: Uri) {
        // 逐个导入 model_quantized.onnx / vocab.txt；按 SHA-256 自动认文件，不信任文件名
        ArchiveEmbeddingRuntime.startImport(appContext, uri)
    }

    fun startLocalIndexing(recentOnly: Boolean) {
        offlineNotice = null
        scope.launch {
            val all = withContext(Dispatchers.IO) {
                ArchiveStore.load(appContext, assistantId).entries.filter { !it.archived }.sortedByDescending { it.at }
            }
            val targets = if (recentOnly) {
                val from = System.currentTimeMillis() - 120L * 24L * 60L * 60L * 1000L
                val recent = all.filter { it.at >= from }
                if (recent.isNotEmpty()) recent else all
            } else {
                all
            }
            if (!ArchiveSemanticSearch.startLocalIndexing(appContext, targets)) {
                offlineNotice = "已有一个索引任务在跑，等它结束再看。"
            }
        }
    }

    fun requestDeleteOfflineModel() {
        offlineNotice = null
        confirmDeleteOffline = true
    }

    fun cancelDeleteOfflineModel() {
        confirmDeleteOffline = false
    }

    fun confirmDeleteOfflineModel() {
        confirmDeleteOffline = false
        ArchiveSemanticSearch.clearLocalIndex(appContext)
        ArchiveEmbeddingRuntime.startDelete(appContext)
        offlineNotice = "正在删除模型文件…"
    }
}

private fun buildOfflineState(
    pack: EmbeddingPackState,
    runtime: ArchiveEmbeddingRuntime.State,
    index: ArchiveSemanticSearch.LocalIndexState,
): OfflineSemanticUiState {
    val packLine = offlinePackLine(pack)
    return OfflineSemanticUiState(
        statusLine = offlineStatusLine(pack, runtime, index),
        packLine = packLine,
        packIsError = pack is EmbeddingPackState.Failed,
        runtimeLine = offlineRuntimeLine(runtime),
        runtimeIsError = runtime is ArchiveEmbeddingRuntime.State.Failed,
        indexLine = when {
            index.running -> "正在建 ${index.indexed}/${index.total} 条…"
            index.message.isNotBlank() -> index.message
            else -> "还没建。索引只存在内存里，重启 App 后要重建（模型文件不用重新下载）；没建到的条目只走关键词。"
        },
        indexRunning = index.running,
        installOptionsVisible = pack is EmbeddingPackState.Absent ||
            pack is EmbeddingPackState.Partial ||
            pack is EmbeddingPackState.Failed,
        partialMissingLine = (pack as? EmbeddingPackState.Partial)?.let {
            "还缺：" + it.missing.joinToString("、") + "。可以重新下载，或把缺的文件逐个导入。"
        },
        runtimeReady = runtime is ArchiveEmbeddingRuntime.State.Ready,
        modelPackReady = pack is EmbeddingPackState.Ready,
        deleteSectionVisible = pack !is EmbeddingPackState.Absent && pack !is EmbeddingPackState.Downloading,
        modelFileMb = offlineMb(ArchiveEmbeddingSpec.MODEL_BYTES),
        vocabFileKb = "%.0f".format(Locale.US, ArchiveEmbeddingSpec.VOCAB_BYTES / 1024.0),
        downloadTotalMb = offlineMb(ArchiveEmbeddingSpec.SPEC.totalBytes),
    )
}

private fun offlineMb(bytes: Long): String = "%.1f".format(Locale.US, bytes / 1048576.0)

private fun offlinePackLine(pack: EmbeddingPackState): String = when (pack) {
    EmbeddingPackState.Absent -> "未下载（可选；不下载就只用词法）"
    is EmbeddingPackState.Downloading -> {
        val pct = if (pack.totalBytes > 0) (pack.receivedBytes * 100 / pack.totalBytes).coerceIn(0, 100) else 0
        "正在下载 ${pack.fileLabel}：${offlineMb(pack.receivedBytes)} / ${offlineMb(pack.totalBytes)} MB（$pct%，${pack.mirrorLabel}）"
    }
    is EmbeddingPackState.Verifying -> "正在做 SHA-256 校验：${pack.label}…"
    is EmbeddingPackState.Partial -> "不完整（已有 ${pack.present.joinToString("、")}；缺 ${pack.missing.joinToString("、")}）"
    EmbeddingPackState.Ready -> "已下载并通过 SHA-256 校验"
    is EmbeddingPackState.Failed -> "出错：${pack.message}"
}

private fun offlineRuntimeLine(runtime: ArchiveEmbeddingRuntime.State): String = when (runtime) {
    ArchiveEmbeddingRuntime.State.NotInstalled -> "离线模型：未安装（只用词法）"
    is ArchiveEmbeddingRuntime.State.Loading -> "离线模型：" + ArchiveEmbeddingRuntime.stateReason(runtime)
    is ArchiveEmbeddingRuntime.State.Ready ->
        "离线模型已就绪：${runtime.dim} 维，加载耗时 ${runtime.loadMs} ms（查询前缀 + [CLS] 池化 + L2 归一化，CPU 单线程）"
    is ArchiveEmbeddingRuntime.State.Failed -> "离线模型不可用：" + ArchiveEmbeddingRuntime.stateReason(runtime)
}

private fun offlineStatusLine(
    pack: EmbeddingPackState,
    runtime: ArchiveEmbeddingRuntime.State,
    index: ArchiveSemanticSearch.LocalIndexState,
): String = when {
    pack is EmbeddingPackState.Downloading || pack is EmbeddingPackState.Verifying -> "离线语义检索 · " + offlinePackLine(pack)
    runtime is ArchiveEmbeddingRuntime.State.Ready -> when {
        index.running -> "离线语义检索 · 本地索引 ${index.indexed}/${index.total} 条（建完自动加入）"
        index.indexed > 0 -> "离线语义检索 · 本地索引 ${index.indexed} 条已就绪"
        else -> "离线语义检索 · 模型已就绪，索引未建（点这里建）"
    }
    pack is EmbeddingPackState.Failed -> "离线语义检索 · 模型包出错（点这里查看）"
    else -> "离线语义检索 · 未启用（可选；点这里下载或导入模型）"
}
