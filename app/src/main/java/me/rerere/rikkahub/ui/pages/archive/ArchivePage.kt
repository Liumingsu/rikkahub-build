package me.rerere.rikkahub.ui.pages.archive

import androidx.activity.compose.rememberLauncherForActivityResult
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.Add01

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveImporter
import me.rerere.rikkahub.data.archive.ArchiveManualImport
import me.rerere.rikkahub.data.archive.ArchiveSemanticSearch
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.archive.ArchiveVersion
import me.rerere.rikkahub.data.archive.ArchiveVersionStore
import me.rerere.rikkahub.data.archive.ArchiveVectorIndex
import me.rerere.rikkahub.data.archive.EmotionTagger
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.embedding.EmbeddingPackState
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

/** 往昔列表一次读盘的结果：总数、归档数、筛完的结果和可选类型。 */
private data class ArchiveListSnapshot(
    val totalAll: Int = 0,
    val activeCount: Int = 0,
    val archivedCount: Int = 0,
    val manualBatchCount: Int = 0,
    val matchedCount: Int = 0,
    val results: List<ArchiveEntry> = emptyList(),
    val kinds: List<String> = emptyList(),
)

/**
 * 往昔：旧的对话都在这。
 *
 * 顶上搜，右边日历按天筛；点一条看全文，在详情里可以引用给小机看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivePage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var showClearDialog by remember { mutableStateOf(false) }
    var showClearManualDialog by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showVectorDialog by remember { mutableStateOf(false) }
    var vectorMsg by remember { mutableStateOf<String?>(null) }
    var vectorCount by remember { mutableStateOf(ArchiveVectorIndex.count) }
    val vectorLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            // 17MB 左右，放到后台线程读，读完再回主线程更新提示
            scope.launch(Dispatchers.IO) {
                var errMsg: String? = null
                val n = runCatching {
                    ArchiveVectorIndex.load(context, uri)
                }.getOrElse { e ->
                    errMsg = e.message ?: ""
                    0
                }
                withContext(Dispatchers.Main) {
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
        }
    }
    val pickVectorLauncher = vectorLauncher
    // 离线语义（可选模型包）：状态都从独立运行时读，不阻塞首屏；未安装时这里什么网络也不发
    var showOfflineDialog by remember { mutableStateOf(false) }
    val offlinePack by ArchiveEmbeddingRuntime.packState.collectAsState()
    val offlineRuntime by ArchiveEmbeddingRuntime.state.collectAsState()
    val offlineIndex by ArchiveSemanticSearch.localIndexState.collectAsState()
    val modelImportLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            // 逐个导入 model_quantized.onnx / vocab.txt；按 SHA-256 自动认文件，不信任文件名
            ArchiveEmbeddingRuntime.startImport(context, uri)
        }
    }
    LaunchedEffect(Unit) {
        // 只检查本地文件并后台加载；模型不存在时停在 NotInstalled，不联网
        ArchiveEmbeddingRuntime.ensureStarted(context)
    }
    var importMsg by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    val importLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importing = true
            scope.launch(Dispatchers.IO) {
                val result = runCatching {
                    ArchiveImporter.importFrom(context, uri)
                }
                withContext(Dispatchers.Main) {
                    importing = false
                    importMsg = result.fold(
                        onSuccess = { r ->
                            // 导入成功后刷新列表与条数
                            reloadKey += 1
                            "导入完成：新增 ${r.addedEntries} 条，跳过重复 ${r.skipped} 条" +
                                if (r.failedLines > 0) "，失败 ${r.failedLines} 行" else ""
                        },
                        onFailure = { "导入失败：${it.message ?: "未知错误"}" }
                    )
                }
            }
        }
    }
    val pickImportLauncher = importLauncher

    var keyword by remember { mutableStateOf("") }
    var appliedKeyword by remember { mutableStateOf("") }
    var dayStart by remember { mutableStateOf<Long?>(null) }
    var snapshot by remember { mutableStateOf(ArchiveListSnapshot()) }
    var note by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<ArchiveEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<ArchiveEntry?>(null) }
    var kindFilter by remember { mutableStateOf<String?>(null) }
    var showArchived by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ArchiveEntry?>(null) }
    var versionEntry by remember { mutableStateOf<ArchiveEntry?>(null) }
    var versionReload by remember { mutableStateOf(0) }
    var versions by remember { mutableStateOf<List<ArchiveVersion>>(emptyList()) }
    var restoring by remember { mutableStateOf<ArchiveVersion?>(null) }

    val dayFmt = remember { SimpleDateFormat("yyyy年M月d日", Locale.getDefault()) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val fullFmt = remember { SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.getDefault()) }

    // 重开 App 后首次进入往昔时，把上次选过的向量索引从 filesDir 自动载入
    LaunchedEffect(Unit) {
        val n = withContext(Dispatchers.IO) {
            runCatching { ArchiveVectorIndex.ensureLoaded(context) }.getOrDefault(0)
        }
        vectorCount = n
        if (n > 0) vectorMsg = "已自动载入向量：$n 条"
    }

    // 搜索框 200ms 防抖：不敲字后 200ms 才全量过滤
    LaunchedEffect(keyword) {
        if (keyword != appliedKeyword) {
            if (keyword.isNotEmpty()) delay(200)
            appliedKeyword = keyword
        }
    }

    // 真正的读取/过滤放到 Default 线程，避免主线程卡顿
    LaunchedEffect(appliedKeyword, dayStart, reloadKey, kindFilter, showArchived) {
        val kw = appliedKeyword
        val day = dayStart
        val kind = kindFilter
        val archivedOnly = showArchived
        val next = withContext(Dispatchers.Default) {
            val state = ArchiveStore.load(context)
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
                context = context,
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
        snapshot = next
    }

    // 打开版本历史时读一次某条的旧版本；恢复后 versionReload 变化再读
    LaunchedEffect(versionEntry?.id, versionReload) {
        val id = versionEntry?.id ?: return@LaunchedEffect
        versions = withContext(Dispatchers.IO) {
            runCatching { ArchiveVersionStore.versions(context, id) }.getOrElse { emptyList() }
        }
    }

    fun quote(entry: ArchiveEntry) {
        val id = GamePrefs.lastConversationId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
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
        scope.launch {
            chatService.sendMessage(id, listOf(UIMessagePart.Text(text)))
            note = "把这条发给他了"
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("往昔") },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { pickImportLauncher.launch(arrayOf("*/*")) }) {
                        Icon(HugeIcons.FileImport, contentDescription = "导入往昔")
                    }
                    IconButton(onClick = { showVectorDialog = true }) {
                        Icon(HugeIcons.Refresh03, contentDescription = "向量检索设置")
                    }
                    IconButton(onClick = { showClearDialog = true }) {
                        Icon(HugeIcons.Delete02, contentDescription = "清空测试数据")
                    }
                    IconButton(onClick = { showPicker = true }) {
                        Icon(HugeIcons.Calendar03, contentDescription = "按日期筛")
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜一句话、一个名字") },
                    leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                )
            }

            item {
                val pack = offlinePack
                val runtime = offlineRuntime
                val index = offlineIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showOfflineDialog = true }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "离线语义检索",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            offlineStatusLine(pack, runtime, index),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        "设置",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (snapshot.manualBatchCount > 0) {
                        TextButton(onClick = { showClearManualDialog = true }) {
                            Text("清掉手动加的 ${snapshot.manualBatchCount} 条")
                        }
                    }
                    TextButton(onClick = { showManualDialog = true }) {
                        Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("手动加一段")
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = kindFilter == null,
                            onClick = { kindFilter = null },
                            label = { Text("全部") },
                        )
                        snapshot.kinds.forEach { k ->
                            FilterChip(
                                selected = kindFilter == k,
                                onClick = { kindFilter = if (kindFilter == k) null else k },
                                label = { Text(ArchiveStore.kindLabel(k)) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !showArchived,
                            onClick = { showArchived = false },
                            label = { Text("正常") },
                        )
                        FilterChip(
                            selected = showArchived,
                            onClick = { showArchived = true },
                            label = { Text("已归档 ${snapshot.archivedCount}") },
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val overLimitNote = if (snapshot.matchedCount > 300) "（显示最近 300 条）" else ""
                    Text(
                        when {
                            snapshot.totalAll == 0 -> "往昔还是空的，等搬家时把旧对话带过来"
                            showArchived -> "已归档 ${snapshot.archivedCount} 条 · 找到 ${snapshot.matchedCount} 条$overLimitNote"
                            dayStart != null -> "${dayFmt.format(Date(dayStart!!))} · 找到 ${snapshot.matchedCount} 条$overLimitNote"
                            else -> "一共 ${snapshot.activeCount} 条 · 找到 ${snapshot.matchedCount} 条$overLimitNote" +
                                if (snapshot.archivedCount > 0) "（另有 ${snapshot.archivedCount} 条已归档）" else ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (dayStart != null) {
                        TextButton(onClick = { dayStart = null }) { Text("看全部") }
                    }
                }
            }

            if (note.isNotBlank()) {
                item {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (snapshot.results.isEmpty() && snapshot.totalAll > 0) {
                item {
                    CardGroup {
                        item(headlineContent = {
                            Text(
                                when {
                                    keyword.isNotBlank() -> "没有找到相关记录"
                                    showArchived -> "还没有归档的记录"
                                    dayStart != null -> "这一天没有记录"
                                    kindFilter != null -> "这个类型下没有记录"
                                    snapshot.activeCount == 0 -> "记录都归档了，点上面的「已归档」可以找回"
                                    else -> "这段时间没有记录"
                                }
                            )
                        })
                    }
                }
            }

            // 按天分组，像一本翻过去的日记
            val grouped = snapshot.results.groupBy {
                val cal = Calendar.getInstance().apply { timeInMillis = it.at }
                "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH) + 1}-${cal.get(Calendar.DAY_OF_MONTH)}"
            }
            grouped.forEach { (day, entries) ->
                item {
                    Text(
                        day,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                    )
                }
                item {
                    CardGroup {
                        entries.forEach { entry ->
                            item(
                                onClick = { detail = entry },
                                headlineContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            when (entry.kind) {
                                                "user" -> "你"
                                                "assistant" -> "他"
                                                "thinking" -> "思考"
                                                "tool" -> "工具"
                                                else -> "他"
                                            },
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.padding(end = 6.dp),
                                        )
                                        Text(
                                            timeFmt.format(Date(entry.at)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (entry.pinned) {
                                            Text(
                                                "置顶",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(start = 6.dp),
                                            )
                                        }
                                        val tone = entry.toneLabel
                                        if (tone.isNotBlank() && tone != "未标注") {
                                            Text(
                                                tone,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(start = 6.dp),
                                            )
                                        }
                                        if (entry.archived) {
                                            Text(
                                                "已归档",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.padding(start = 6.dp),
                                            )
                                        }
                                    }
                                },
                                supportingContent = {
                                    Text(
                                        text = when (entry.kind) {
                                            "thinking" -> "Thinking：" + entry.text
                                            "tool" -> "调用工具：" + entry.tool
                                            else -> entry.text
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 12.sp,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            if (snapshot.totalAll > 0) {
                item {
                    CardGroup {
                        item(
                            headlineContent = { Text("点一条看全文") },
                            supportingContent = { Text("在详情里点「引用给他」，会带上日期发过去，他能看到原文") },
                        )
                    }
                }
            }
        }
    }

    // 条目详情：完整时间、角色、正文（可滚动）
    val detailEntry = detail
    if (detailEntry != null) {
        AlertDialog(
            onDismissRequest = { detail = null },
            title = {
                Text(
                    when (detailEntry.kind) {
                        "user" -> "你说的"
                        "assistant" -> "他说的"
                        "thinking" -> "他的思考"
                        "tool" -> "工具记录"
                        else -> "往昔"
                    }
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        fullFmt.format(Date(detailEntry.at)) + " · " + if (detailEntry.isMine) "你" else "他" +
                            if (detailEntry.archived) " · 已归档" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val originalTime = detailEntry.originalTime
                    if (originalTime > 0L && originalTime != detailEntry.at) {
                        Text(
                            "原话时间：" + fullFmt.format(Date(originalTime)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (detailEntry.toneLabel.isNotBlank() && detailEntry.toneLabel != "未标注") {
                        Text(
                            "语气：" + detailEntry.toneLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    if (detailEntry.kind == "tool" && detailEntry.tool.isNotBlank()) {
                        Text(
                            "调用工具：" + detailEntry.tool,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    val quoteText = detailEntry.quoteText
                    if (quoteText.isNotBlank() && quoteText != detailEntry.text.trim()) {
                        Text(
                            "原话：「" + quoteText + "」",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    if (detailEntry.evidenceSessionId.isNotBlank() || detailEntry.evidenceAt > 0L) {
                        val sourceTime = detailEntry.evidenceAt.takeIf { it > 0L } ?: detailEntry.at
                        val sessionPart = if (detailEntry.evidenceSessionId.isNotBlank()) {
                            "会话 " + detailEntry.evidenceSessionId.take(8) + " · "
                        } else {
                            ""
                        }
                        Text(
                            "来源：" + sessionPart + fullFmt.format(Date(sourceTime)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (detailEntry.valence != 0f || detailEntry.arousal != 0f) {
                        Text(
                            "情绪：愉悦 " + "%.2f".format(Locale.US, detailEntry.valence) +
                                " · 唤醒 " + "%.2f".format(Locale.US, detailEntry.arousal) +
                                "（" + EmotionTagger.label(detailEntry.valence, detailEntry.arousal) + "）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    if (detailEntry.text.isNotBlank()) {
                        Text(
                            detailEntry.text,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    CardGroup {
                        item(
                            onClick = { editing = detailEntry; detail = null },
                            headlineContent = { Text("修改这条") },
                            supportingContent = { Text("改完会自动留一版旧内容，可在版本历史里找回") },
                        )
                        item(
                            onClick = { versionEntry = detailEntry; detail = null },
                            headlineContent = { Text("版本历史") },
                            supportingContent = { Text("看看这条以前长什么样，可以回到任意一版") },
                        )
                        item(
                            onClick = { deleteTarget = detailEntry; detail = null },
                            headlineContent = { Text("删除这条") },
                            supportingContent = { Text("真的删掉，不留版本历史；误删只能从备份找回") },
                        )
                        item(
                            onClick = {
                                when (val result = ArchiveStore.setArchived(context, detailEntry.id, !detailEntry.archived)) {
                                    is ArchiveStore.EntryResult.Success -> {
                                        detail = result.entry
                                        reloadKey += 1
                                        note = if (result.entry.archived) "已归档，可在「已归档」里找回" else "已从归档里找回"
                                    }
                                    is ArchiveStore.EntryResult.Rejected -> {
                                        note = result.message
                                        detail = null
                                    }
                                }
                            },
                            headlineContent = { Text(if (detailEntry.archived) "取消归档" else "归档") },
                            supportingContent = {
                                Text(
                                    if (detailEntry.archived) "放回正常列表，也会重新参与召回"
                                    else "从正常列表里收起来，不删内容，随时能找回"
                                )
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    detail = null
                    quote(detailEntry)
                }) { Text("引用给他") }
            },
            dismissButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        when (val result = ArchiveStore.setPinned(context, detailEntry.id, !detailEntry.pinned)) {
                            is ArchiveStore.PinResult.Success -> {
                                detail = detailEntry.copy(pinned = result.pinned)
                                reloadKey += 1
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
                    }) { Text(if (detailEntry.pinned) "取消置顶" else "置顶") }
                    TextButton(onClick = { detail = null }) { Text("关闭") }
                }
            },
        )
    }

    // 删除单条确认
    deleteTarget?.let { delEntry ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除这条往昔？") },
            text = {
                val isManual = delEntry.batch == ArchiveManualImport.BATCH
                Text(
                    "会真的删掉（不留版本历史）。" + if (isManual) {
                        "这是「手动加一段」加进来的；如果整批都加错了，关掉这个框后点上面「清掉手动加的 N 条」一次清干净。"
                    } else {
                        "删掉后不能恢复，误删只能从备份找回。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    when (val result = ArchiveStore.deleteEntry(context, delEntry.id)) {
                        is ArchiveStore.EntryResult.Success -> {
                            reloadKey += 1
                            note = "已删除这条"
                        }
                        is ArchiveStore.EntryResult.Rejected -> note = result.message
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("算了") }
            },
        )
    }

    if (showPicker) {
        val pickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    // DatePicker 返回的是所选日期的 UTC 毫秒；先按 UTC 取年月日，
                    // 再算成设备本地时区的当天 00:00，避免在中国时区错开 8 小时
                    pickerState.selectedDateMillis?.let { utcMillis ->
                        val localDate = Instant.ofEpochMilli(utcMillis)
                            .atZone(ZoneOffset.UTC)
                            .toLocalDate()
                        dayStart = localDate
                            .atStartOfDay(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli()
                    }
                    showPicker = false
                }) { Text("就看这天") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("算了") } },
        ) {
            DatePicker(state = pickerState)
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空测试数据") },
            text = {
                Text(
                    "会删掉这一批导进来的全部往昔记录（${ArchiveImporter.countBatch(context)} 条），不影响别的。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val removed = ArchiveImporter.clearBatch(context)
                    showClearDialog = false
                    importMsg = "已清空 $removed 条测试数据"
                    // 清空后刷新列表与条数
                    reloadKey += 1
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }

    if (showClearManualDialog) {
        AlertDialog(
            onDismissRequest = { showClearManualDialog = false },
            title = { Text("清掉手动加的往昔？") },
            text = {
                Text(
                    "会删掉你用「手动加一段」加进去的全部 ${snapshot.manualBatchCount} 条（不留版本），别的往昔不动。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val removed = ArchiveStore.deleteBatch(context, ArchiveManualImport.BATCH)
                    showClearManualDialog = false
                    note = "已清掉手动加的 $removed 条"
                    reloadKey += 1
                }) { Text("清掉") }
            },
            dismissButton = {
                TextButton(onClick = { showClearManualDialog = false }) { Text("算了") }
            },
        )
    }

    if (showManualDialog) {
        var manualText by remember { mutableStateOf("") }
        var manualTime by remember {
            mutableStateOf(ArchiveManualImport.formatMinute(System.currentTimeMillis()))
        }
        var firstIsUser by remember { mutableStateOf(true) }
        var wholeAsOne by remember { mutableStateOf(false) }
        var manualErr by remember { mutableStateOf<String?>(null) }
        var manualBusy by remember { mutableStateOf(false) }
        val manualPreview = remember(manualText, firstIsUser, wholeAsOne) {
            if (manualText.isBlank()) null else ArchiveManualImport.parse(manualText, firstIsUser, wholeAsOne)
        }
        AlertDialog(
            onDismissRequest = { if (!manualBusy) showManualDialog = false },
            title = { Text("手动加一段对话") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "把对话粘进来。每句前写「我：」或「先生：」会按名字分清；都没写的话按空行分段交替。" +
                            "要是整段都是同一个人说的话（比如先生多段的一段回复），勾下面「整段算一条」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = manualText,
                        onValueChange = { manualText = it; manualErr = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("对话内容") },
                        placeholder = { Text("我：……\n先生：……") },
                        minLines = 5,
                        maxLines = 8,
                    )
                    OutlinedTextField(
                        value = manualTime,
                        onValueChange = { manualTime = it; manualErr = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("开始时间（精确到分）") },
                        supportingText = { Text("第一句记这个时间，后面每句往后顺延 1 分钟") },
                        singleLine = true,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = firstIsUser,
                            onClick = { firstIsUser = true },
                            label = { Text(if (wholeAsOne) "整段是我" else "第一句是我") },
                        )
                        FilterChip(
                            selected = !firstIsUser,
                            onClick = { firstIsUser = false },
                            label = { Text(if (wholeAsOne) "整段是先生" else "第一句是先生") },
                        )
                        FilterChip(
                            selected = wholeAsOne,
                            onClick = { wholeAsOne = !wholeAsOne },
                            label = { Text("整段算一条") },
                        )
                        TextButton(
                            onClick = {
                                manualTime = ArchiveManualImport.formatMinute(System.currentTimeMillis())
                                manualErr = null
                            }
                        ) { Text("现在") }
                    }
                    manualPreview?.let { pv ->
                        val bs = pv.bubbles
                        if (bs.isNotEmpty()) {
                            Text(
                                "会识别成 ${bs.size} 条：" + bs.take(4).joinToString(" / ") {
                                    (if (it.kind == "user") "我" else "先生") + "｜" +
                                        it.text.replace('\n', ' ').take(14)
                                } + if (bs.size > 4) " / …" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    manualErr?.let { msg ->
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !manualBusy && manualText.isNotBlank(),
                    onClick = {
                        val startAt = ArchiveManualImport.parseMinute(manualTime)
                        if (startAt == null) {
                            manualErr = "开始时间要写成 2026-12-17 23:05 这样"
                        } else {
                            manualBusy = true
                            manualErr = null
                            scope.launch {
                                val result = runCatching {
                                    withContext(Dispatchers.IO) {
                                        ArchiveManualImport.importText(
                                            context, manualText, startAt, firstIsUser, wholeAsOne
                                        )
                                    }
                                }
                                manualBusy = false
                                result.onSuccess { r ->
                                    if (r.addedEntries > 0) {
                                        showManualDialog = false
                                        reloadKey += 1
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
                    },
                ) { Text(if (manualBusy) "保存中…" else "加入往昔") }
            },
            dismissButton = {
                TextButton(enabled = !manualBusy, onClick = { showManualDialog = false }) { Text("取消") }
            },
        )
    }

    if (importing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在导入") },
            text = { Text("数据有点多，可能要一两分钟，别退出。") },
            confirmButton = {},
        )
    }

    if (importMsg != null) {
        AlertDialog(
            onDismissRequest = { importMsg = null },
            title = { Text("往昔") },
            text = { Text(importMsg!!) },
            confirmButton = {
                TextButton(onClick = { importMsg = null }) { Text("好") }
            },
        )
    }


    if (showVectorDialog) {
        var urlInput by remember { mutableStateOf(ArchiveStore.load(context).embedUrl) }
        var tokenInput by remember { mutableStateOf(ArchiveStore.load(context).embedToken) }
        AlertDialog(
            onDismissRequest = { showVectorDialog = false },
            title = { Text("往昔语义检索") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        "填入换查询向量的服务，再选向量文件。选一次会记住，重启 App 后会自动载入。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        if (vectorCount > 0) "当前已载入向量：$vectorCount 条" else "当前未载入向量",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (vectorCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    vectorMsg?.let { msg ->
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        singleLine = true,
                        label = { Text("地址") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        singleLine = true,
                        label = { Text("Token") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = {
                            val st = ArchiveStore.load(context)
                            ArchiveStore.save(
                                context,
                                st.copy(embedUrl = urlInput.trim(), embedToken = tokenInput.trim())
                            )
                            vectorMsg = "已保存"
                        }
                    ) { Text("保存地址与 Token") }
                    TextButton(
                        onClick = { pickVectorLauncher.launch(arrayOf("*/*")) }
                    ) { Text("选择向量文件（archive-vectors.bin）") }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVectorDialog = false }) { Text("关闭") }
            },
        )
    }

    if (showOfflineDialog) {
        val pack = offlinePack
        val runtime = offlineRuntime
        val index = offlineIndex
        var offlineNotice by remember { mutableStateOf<String?>(null) }
        var confirmDeleteOffline by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showOfflineDialog = false },
            title = { Text("离线语义检索（可选）") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "下载一次模型包，本机就能离线理解「意思相近」的话，和中文关键词一起找往昔。" +
                            "不下载也不影响搜索；模型不可用时自动只用关键词，不会卡住页面；没装模型时不会联网。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "模型：bge-small-zh-v1.5（int8 量化 ONNX，512 维；查询加检索前缀，[CLS] 池化 + L2 归一化，CPU 单线程）。" +
                            "文件：model_quantized.onnx 约 ${offlineMb(ArchiveEmbeddingSpec.MODEL_BYTES)} MB、vocab.txt 约 ${"%.0f".format(Locale.US, ArchiveEmbeddingSpec.VOCAB_BYTES / 1024.0)} KB；下载源 Hugging Face / hf-mirror，逐个做 SHA-256 校验；只在本机编码，不上传内容。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "模型包：" + offlinePackLine(pack),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (pack is EmbeddingPackState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        offlineRuntimeLine(runtime),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (runtime is ArchiveEmbeddingRuntime.State.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "本地语义索引：" + when {
                            index.running -> "正在建 ${index.indexed}/${index.total} 条…"
                            index.message.isNotBlank() -> index.message
                            else -> "还没建。索引只存在内存里，重启 App 后要重建（模型文件不用重新下载）；没建到的条目只走关键词。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    offlineNotice?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    if (pack is EmbeddingPackState.Absent || pack is EmbeddingPackState.Partial || pack is EmbeddingPackState.Failed) {
                        TextButton(
                            onClick = {
                                offlineNotice = null
                                confirmDeleteOffline = false
                                ArchiveEmbeddingRuntime.startDownload(context)
                            },
                        ) { Text("下载模型（约 ${offlineMb(ArchiveEmbeddingSpec.SPEC.totalBytes)} MB）") }
                        TextButton(onClick = { modelImportLauncher.launch(arrayOf("*/*")) }) {
                            Text("从本地文件导入（model_quantized.onnx 或 vocab.txt）")
                        }
                        if (pack is EmbeddingPackState.Partial) {
                            Text(
                                "还缺：" + pack.missing.joinToString("、") + "。可以重新下载，或把缺的文件逐个导入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (runtime is ArchiveEmbeddingRuntime.State.Ready) {
                        Text(
                            "建索引是 CPU 单线程，可以关掉这里、退出页面让它慢慢跑；中途关掉 App 的话，下次要重建（索引不落盘）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            enabled = !index.running,
                            onClick = {
                                offlineNotice = null
                                scope.launch {
                                    val all = withContext(Dispatchers.IO) {
                                        ArchiveStore.load(context).entries.filter { !it.archived }.sortedByDescending { it.at }
                                    }
                                    val from = System.currentTimeMillis() - 120L * 24L * 60L * 60L * 1000L
                                    val recent = all.filter { it.at >= from }
                                    val targets = if (recent.isNotEmpty()) recent else all
                                    if (!ArchiveSemanticSearch.startLocalIndexing(context, targets)) {
                                        offlineNotice = "已有一个索引任务在跑，等它结束再看。"
                                    }
                                }
                            },
                        ) { Text("建本地语义索引 · 最近 120 天（较快）") }
                        TextButton(
                            enabled = !index.running,
                            onClick = {
                                offlineNotice = null
                                scope.launch {
                                    val all = withContext(Dispatchers.IO) {
                                        ArchiveStore.load(context).entries.filter { !it.archived }.sortedByDescending { it.at }
                                    }
                                    if (!ArchiveSemanticSearch.startLocalIndexing(context, all)) {
                                        offlineNotice = "已有一个索引任务在跑，等它结束再看。"
                                    }
                                }
                            },
                        ) { Text("建全部索引（条数多时较慢）") }
                    } else if (pack is EmbeddingPackState.Ready) {
                        Text(
                            "模型文件已校验，正在后台加载；加载完成后这里会出现「建本地语义索引」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (pack !is EmbeddingPackState.Absent && pack !is EmbeddingPackState.Downloading) {
                        if (!confirmDeleteOffline) {
                            TextButton(onClick = {
                                offlineNotice = null
                                confirmDeleteOffline = true
                            }) { Text("删除已下载的模型文件…") }
                        } else {
                            Text(
                                "删除会清掉模型文件和本地语义索引，离线语义退回只用关键词；之后想用要重新下载或导入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    confirmDeleteOffline = false
                                    ArchiveSemanticSearch.clearLocalIndex()
                                    ArchiveEmbeddingRuntime.startDelete(context)
                                    offlineNotice = "正在删除模型文件…"
                                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
                                TextButton(onClick = { confirmDeleteOffline = false }) { Text("取消") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOfflineDialog = false }) { Text("关闭") }
            },
        )
    }

    // 修改一条：改文字/原话前自动留一版旧内容（见 ArchiveStore.updateEntry）
    val editEntry = editing
    if (editEntry != null) {
        var textInput by remember(editEntry.id) { mutableStateOf(editEntry.text) }
        var quoteInput by remember(editEntry.id) {
            mutableStateOf(
                when {
                    editEntry.userQuote.isNotBlank() -> editEntry.userQuote
                    editEntry.kind == "user" -> editEntry.text
                    else -> ""
                }
            )
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("修改这条") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "改完可以直接回到旧版；原话是当时的原句，语气按文字重新判断。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("内容") },
                        minLines = 3,
                    )
                    OutlinedTextField(
                        value = quoteInput,
                        onValueChange = { quoteInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("当时原话（可留空）") },
                        singleLine = true,
                    )
                    Text(
                        "原话时间：" + fullFmt.format(Date(editEntry.originalTime)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "原语气：" + editEntry.toneLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    when (
                        val result = ArchiveStore.updateEntry(
                            context = context,
                            id = editEntry.id,
                            text = textInput,
                            userQuote = quoteInput,
                        )
                    ) {
                        is ArchiveStore.EntryResult.Success -> {
                            editing = null
                            detail = result.entry
                            reloadKey += 1
                            note = "已保存，旧内容可在版本历史里找回"
                        }
                        is ArchiveStore.EntryResult.Rejected -> {
                            note = result.message
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("取消") }
            },
        )
    }

    // 版本历史：列出旧版，点一版确认后可回到那一版
    val verEntry = versionEntry
    if (verEntry != null) {
        AlertDialog(
            onDismissRequest = { versionEntry = null },
            title = { Text("版本历史") },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "「" + verEntry.text.take(24) + (if (verEntry.text.length > 24) "…" else "") + "」",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (versions.isEmpty()) {
                        Text(
                            "这条还没有旧版本。改过一次之后，这里会留下改之前的样子。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        CardGroup {
                            versions.forEach { version ->
                                item(
                                    onClick = { restoring = version },
                                    headlineContent = {
                                        Text(fullFmt.format(Date(version.savedAt)) + " · " + version.reason)
                                    },
                                    supportingContent = {
                                        Text(
                                            version.entry.text.ifBlank { "（这条当时没有文字）" },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { versionEntry = null }) { Text("关闭") }
            },
        )
    }

    val restoreVersion = restoring
    val verTarget = verEntry
    if (restoreVersion != null && verTarget != null) {
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("回到这一版？") },
            text = {
                Text(
                    "会把这条改成 " + fullFmt.format(Date(restoreVersion.savedAt)) + " 保存的样子。" +
                        "现在的内容也会先存一版，之后还能再找回来。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    when (
                        val result = ArchiveStore.restoreVersion(
                            context = context,
                            entryId = verTarget.id,
                            versionId = restoreVersion.id,
                        )
                    ) {
                        is ArchiveStore.EntryResult.Success -> {
                            restoring = null
                            versionEntry = null
                            detail = result.entry
                            reloadKey += 1
                            versionReload += 1
                            note = "已回到那一版，改之前的内容也留了一版"
                        }
                        is ArchiveStore.EntryResult.Rejected -> {
                            restoring = null
                            note = result.message
                        }
                    }
                }) { Text("回到这一版") }
            },
            dismissButton = {
                TextButton(onClick = { restoring = null }) { Text("再想想") }
            },
        )
    }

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
