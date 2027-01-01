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
import androidx.compose.material3.HorizontalDivider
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
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.archive.ArchiveSummary
import me.rerere.rikkahub.data.archive.ArchiveVersion
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings

/**
 * 往昔：旧的对话都在这。
 *
 * 顶上搜，右边日历按天筛；点一条看全文，在详情里可以引用给小机看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivePage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm = remember(context, scope) { ArchiveVM(context.applicationContext, scope) }
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    LaunchedEffect(assistantId) { vm.setAssistantId(assistantId) }

    // 文件选择器只负责拿 URI；读取、导入、报错都交给 ArchiveVM
    val vectorLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importVectorFile(uri)
    }
    val modelImportLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importModelFile(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importFromUri(uri)
    }

    val dayFmt = remember { SimpleDateFormat("yyyy年M月d日", Locale.getDefault()) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val fullFmt = remember { SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.getDefault()) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看往昔",
            )
            LargeFlexibleTopAppBar(
                title = { Text("往昔") },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
                        Icon(HugeIcons.FileImport, contentDescription = "导入往昔")
                    }
                    IconButton(onClick = { vm.openVectorDialog() }) {
                        Icon(HugeIcons.Refresh03, contentDescription = "向量检索设置")
                    }
                    IconButton(onClick = { vm.openClearDialog() }) {
                        Icon(HugeIcons.Delete02, contentDescription = "清空测试数据")
                    }
                    IconButton(onClick = { vm.openPicker() }) {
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
            val snapshot = vm.snapshot
            val keyword = vm.keyword
            val showArchived = vm.showArchived
            val dayStart = vm.dayStart
            val kindFilter = vm.kindFilter
            val note = vm.note
            item {
                OutlinedTextField(
                    value = vm.keyword,
                    onValueChange = vm::onKeywordChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜一句话、一个名字") },
                    leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                )
            }

            item {
                val organizer = vm.organizer
                val running = organizer.running
                CardGroup {
                    item(
                        onClick = { vm.openSummaries() },
                        headlineContent = { Text("先生留下的摘要") },
                        supportingContent = {
                            Text(
                                if (vm.summaries.isEmpty()) {
                                    "还没有摘要。让先生整理往昔后，每一轮都会留在这里。"
                                } else {
                                    "共 ${vm.summaries.size} 轮 · 最近：" +
                                        vm.summaries.first().summary.replace('\n', ' ').take(46) +
                                        if (vm.summaries.first().summary.length > 46) "…" else ""
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            if (vm.summaries.isNotEmpty()) {
                                Text(
                                    "回看",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )
                    item(
                        onClick = {
                            if (running) vm.cancelOrganize() else vm.openOrganizeConfirm()
                        },
                        headlineContent = {
                            Text(if (running) "先生正在整理往昔…" else "让先生整理全部往昔")
                        },
                        supportingContent = {
                            Text(
                                when {
                                    running -> organizer.message.ifBlank { "一段一段慢慢来" } +
                                        "（点这里可以先停下）"
                                    organizer.message.isNotBlank() -> organizer.message
                                    else -> "原文一条都不动，先生自己决定留下什么，每一轮摘要都会收好。"
                                },
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            if (running) {
                                Text(
                                    "先停下",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        },
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.openOfflineDialog() }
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
                            vm.offline.statusLine,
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
                    if (vm.snapshot.manualBatchCount > 0) {
                        TextButton(onClick = { vm.openClearManualDialog() }) {
                            Text("清掉手动加的 ${vm.snapshot.manualBatchCount} 条")
                        }
                    }
                    TextButton(onClick = { vm.openManualDialog() }) {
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
                            selected = vm.kindFilter == null,
                            onClick = { vm.clearKindFilter() },
                            label = { Text("全部") },
                        )
                        vm.snapshot.kinds.forEach { k ->
                            FilterChip(
                                selected = vm.kindFilter == k,
                                onClick = { vm.toggleKindFilter(k) },
                                label = { Text(vm.kindLabel(k)) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !vm.showArchived,
                onClick = { vm.updateShowArchived(false) },
                            label = { Text("正常") },
                        )
                        FilterChip(
                            selected = vm.showArchived,
                onClick = { vm.updateShowArchived(true) },
                            label = { Text("已归档 ${vm.snapshot.archivedCount}") },
                        )
                    }
                }
            }

            item {
                val snapshot = vm.snapshot
                val showArchived = vm.showArchived
                val dayStart = vm.dayStart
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
                TextButton(onClick = { vm.updateDayStart(null) }) { Text("看全部") }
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
                                onClick = { vm.openDetail(entry) },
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
    val detailEntry: ArchiveEntry? = vm.detail
    if (detailEntry != null) {
        AlertDialog(
            onDismissRequest = { vm.closeDetail() },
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
                                "（" + vm.emotionLabel(detailEntry) + "）",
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
                            onClick = { vm.openEdit(detailEntry) },
                            headlineContent = { Text("修改这条") },
                            supportingContent = { Text("改完会自动留一版旧内容，可在版本历史里找回") },
                        )
                        item(
                            onClick = { vm.openVersionHistory(detailEntry) },
                            headlineContent = { Text("版本历史") },
                            supportingContent = { Text("看看这条以前长什么样，可以回到任意一版") },
                        )
                        item(
                            onClick = { vm.requestDelete(detailEntry) },
                            headlineContent = { Text("删除这条") },
                            supportingContent = { Text("真的删掉，不留版本历史；误删只能从备份找回") },
                        )
                        item(
                            onClick = { vm.toggleArchived(detailEntry) },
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
                TextButton(onClick = { vm.quoteEntry(detailEntry) }) { Text("引用给他") }
            },
            dismissButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.togglePinned(detailEntry) }) {
                        Text(if (detailEntry.pinned) "取消置顶" else "置顶")
                    }
                    TextButton(onClick = { vm.closeDetail() }) { Text("关闭") }
                }
            },
        )
    }

    // 删除单条确认
    vm.deleteTarget?.let { delEntry ->
        AlertDialog(
            onDismissRequest = { vm.closeDeleteDialog() },
            title = { Text("删除这条往昔？") },
            text = {
                val isManual = vm.isManualEntry(delEntry)
                Text(
                    "会真的删掉（不留版本历史）。" + if (isManual) {
                        "这是「手动加一段」加进来的；如果整批都加错了，关掉这个框后点上面「清掉手动加的 N 条」一次清干净。"
                    } else {
                        "删掉后不能恢复，误删只能从备份找回。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmDelete() }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { vm.closeDeleteDialog() }) { Text("算了") }
            },
        )
    }

    if (vm.showPicker) {
        val pickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { vm.closePicker() },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { utcMillis -> vm.applyPickedDate(utcMillis) }
                    vm.closePicker()
                }) { Text("就看这天") }
            },
            dismissButton = { TextButton(onClick = { vm.closePicker() }) { Text("算了") } },
        ) {
            DatePicker(state = pickerState)
        }
    }

    if (vm.showClearDialog) {
        AlertDialog(
            onDismissRequest = { vm.closeClearDialog() },
            title = { Text("清空测试数据") },
            text = {
                Text(
                    "会删掉这一批导进来的全部往昔记录（${vm.clearBatchCount} 条），不影响别的。"
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmClearBatch() }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { vm.closeClearDialog() }) { Text("取消") }
            },
        )
    }

    if (vm.showClearManualDialog) {
        AlertDialog(
            onDismissRequest = { vm.closeClearManualDialog() },
            title = { Text("清掉手动加的往昔？") },
            text = {
                Text(
                    "会删掉你用「手动加一段」加进去的全部 ${vm.snapshot.manualBatchCount} 条（不留版本），别的往昔不动。"
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmClearManual() }) { Text("清掉") }
            },
            dismissButton = {
                TextButton(onClick = { vm.closeClearManualDialog() }) { Text("算了") }
            },
        )
    }

    if (vm.showManualDialog) {
        AlertDialog(
            onDismissRequest = { vm.closeManualDialog() },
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
                        value = vm.manualText,
                        onValueChange = vm::onManualTextChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("对话内容") },
                        placeholder = { Text("我：……\n先生：……") },
                        minLines = 5,
                        maxLines = 8,
                    )
                    OutlinedTextField(
                        value = vm.manualTime,
                        onValueChange = vm::onManualTimeChange,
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
                            selected = vm.manualFirstIsUser,
                    onClick = { vm.updateManualFirstIsUser(true) },
                            label = { Text(if (vm.manualWholeAsOne) "整段是我" else "第一句是我") },
                        )
                        FilterChip(
                            selected = !vm.manualFirstIsUser,
                    onClick = { vm.updateManualFirstIsUser(false) },
                            label = { Text(if (vm.manualWholeAsOne) "整段是先生" else "第一句是先生") },
                        )
                        FilterChip(
                            selected = vm.manualWholeAsOne,
                            onClick = { vm.toggleManualWholeAsOne() },
                            label = { Text("整段算一条") },
                        )
                        TextButton(
                            onClick = { vm.resetManualTimeToNow() }
                        ) { Text("现在") }
                    }
                    vm.manualPreviewText?.let { preview ->
                        Text(
                            preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    vm.manualErr?.let { msg ->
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
                    enabled = !vm.manualBusy && vm.manualText.isNotBlank(),
                    onClick = { vm.submitManualImport() },
                ) { Text(if (vm.manualBusy) "保存中…" else "加入往昔") }
            },
            dismissButton = {
                TextButton(enabled = !vm.manualBusy, onClick = { vm.closeManualDialog() }) { Text("取消") }
            },
        )
    }

    if (vm.importing) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在导入") },
            text = { Text("数据有点多，可能要一两分钟，别退出。") },
            confirmButton = {},
        )
    }

    if (vm.importMsg != null) {
        AlertDialog(
            onDismissRequest = { vm.dismissImportMsg() },
            title = { Text("往昔") },
            text = { Text(vm.importMsg!!) },
            confirmButton = {
                TextButton(onClick = { vm.dismissImportMsg() }) { Text("好") }
            },
        )
    }

    if (vm.showVectorDialog) {
        AlertDialog(
            onDismissRequest = { vm.closeVectorDialog() },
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
                        if (vm.vectorCount > 0) "当前已载入向量：${vm.vectorCount} 条" else "当前未载入向量",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (vm.vectorCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    vm.vectorMsg?.let { msg ->
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    OutlinedTextField(
                        value = vm.vectorUrlInput,
                        onValueChange = vm::onVectorUrlChange,
                        singleLine = true,
                        label = { Text("地址") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = vm.vectorTokenInput,
                        onValueChange = vm::onVectorTokenChange,
                        singleLine = true,
                        label = { Text("Token") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = { vm.saveVectorSettings() }
                    ) { Text("保存地址与 Token") }
                    TextButton(
                        onClick = { vectorLauncher.launch(arrayOf("*/*")) }
                    ) { Text("选择向量文件（archive-vectors.bin）") }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.closeVectorDialog() }) { Text("关闭") }
            },
        )
    }

    if (vm.showOfflineDialog) {
        val offline = vm.offline
        AlertDialog(
            onDismissRequest = { vm.closeOfflineDialog() },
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
                            "文件：model_quantized.onnx 约 ${offline.modelFileMb} MB、vocab.txt 约 ${offline.vocabFileKb} KB；下载源 Hugging Face / hf-mirror，逐个做 SHA-256 校验；只在本机编码，不上传内容。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "模型包：" + offline.packLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (offline.packIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        offline.runtimeLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (offline.runtimeIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "本地语义索引：" + offline.indexLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    vm.offlineNotice?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    if (offline.installOptionsVisible) {
                        TextButton(
                            onClick = { vm.startModelDownload() },
                        ) { Text("下载模型（约 ${offline.downloadTotalMb} MB）") }
                        TextButton(onClick = { modelImportLauncher.launch(arrayOf("*/*")) }) {
                            Text("从本地文件导入（model_quantized.onnx 或 vocab.txt）")
                        }
                        offline.partialMissingLine?.let { missing ->
                            Text(
                                missing,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (offline.runtimeReady) {
                        Text(
                            "建索引是 CPU 单线程，可以关掉这里、退出页面让它慢慢跑；中途关掉 App 的话，下次要重建（索引不落盘）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            enabled = !offline.indexRunning,
                            onClick = { vm.startLocalIndexing(recentOnly = true) },
                        ) { Text("建本地语义索引 · 最近 120 天（较快）") }
                        TextButton(
                            enabled = !offline.indexRunning,
                            onClick = { vm.startLocalIndexing(recentOnly = false) },
                        ) { Text("建全部索引（条数多时较慢）") }
                    } else if (offline.modelPackReady) {
                        Text(
                            "模型文件已校验，正在后台加载；加载完成后这里会出现「建本地语义索引」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (offline.deleteSectionVisible) {
                        if (!vm.confirmDeleteOffline) {
                            TextButton(onClick = { vm.requestDeleteOfflineModel() }) {
                                Text("删除已下载的模型文件…")
                            }
                        } else {
                            Text(
                                "删除会清掉模型文件和本地语义索引，离线语义退回只用关键词；之后想用要重新下载或导入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { vm.confirmDeleteOfflineModel() }) {
                                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                                }
                                TextButton(onClick = { vm.cancelDeleteOfflineModel() }) { Text("取消") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.closeOfflineDialog() }) { Text("关闭") }
            },
        )
    }

    // 修改一条：改文字/原话前由 ArchiveVM 自动留一版旧内容
    val editEntry = vm.editing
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
            onDismissRequest = { vm.closeEdit() },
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
                TextButton(onClick = { vm.saveEdit(textInput, quoteInput) }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { vm.closeEdit() }) { Text("取消") }
            },
        )
    }

    // 版本历史：列出旧版，点一版确认后可回到那一版
    val verEntry: ArchiveEntry? = vm.versionEntry
    if (verEntry != null) {
        AlertDialog(
            onDismissRequest = { vm.closeVersionHistory() },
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
                    if (vm.versions.isEmpty()) {
                        Text(
                            "这条还没有旧版本。改过一次之后，这里会留下改之前的样子。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        CardGroup {
                            vm.versions.forEach { version ->
                                item(
                                    onClick = { vm.requestRestore(version) },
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
                TextButton(onClick = { vm.closeVersionHistory() }) { Text("关闭") }
            },
        )
    }

    val restoreVersion: ArchiveVersion? = vm.restoring
    val verTarget = vm.versionEntry
    if (restoreVersion != null && verTarget != null) {
        AlertDialog(
            onDismissRequest = { vm.cancelRestore() },
            title = { Text("回到这一版？") },
            text = {
                Text(
                    "会把这条改成 " + fullFmt.format(Date(restoreVersion.savedAt)) + " 保存的样子。" +
                        "现在的内容也会先存一版，之后还能再找回来。"
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmRestore() }) { Text("回到这一版") }
            },
            dismissButton = {
                TextButton(onClick = { vm.cancelRestore() }) { Text("再想想") }
            },
        )
    }

    if (vm.showOrganizeConfirm) {
        AlertDialog(
            onDismissRequest = { vm.closeOrganizeConfirm() },
            title = { Text("让先生整理全部往昔？") },
            text = {
                Text(
                    "先生会一段一段重新读过往，在后台把每段对话整理成摘要，一轮一轮接着往下写。" +
                        "原来的对话一条都不会删；整理好的每一轮都会收进「先生留下的摘要」，你随时可以翻看。\n\n" +
                        "整理时会用你现在用的聊天模型，第一次可能要多等一会儿。中途停下也没关系，已经留好的摘要会保留。"
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.confirmOrganize() }) { Text("开始整理") }
            },
            dismissButton = {
                TextButton(onClick = { vm.closeOrganizeConfirm() }) { Text("先不用") }
            },
        )
    }

    if (vm.showSummaries) {
        AlertDialog(
            onDismissRequest = { vm.closeSummaries() },
            title = { Text("先生留下的摘要") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (vm.summaries.isEmpty()) {
                        Text(
                            "还没有摘要。让先生整理往昔，或者触发一次上下文压缩后，这里会留下他亲手写的每一轮。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        vm.summaries.forEachIndexed { index, summary ->
                            Column(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { vm.openSummaryDetail(summary) }
                                    .padding(vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    summary.sessionTitle.ifBlank { "未命名往昔" } +
                                        " · 第 ${summary.round} 轮",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    summary.sourceLabel + " · " +
                                        fullFmt.format(Date(summary.createdAt)) +
                                        if (summary.coveredCount > 0) " · 覆盖 ${summary.coveredCount} 条" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    summary.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (index < vm.summaries.lastIndex) HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.closeSummaries() }) { Text("关闭") }
            },
        )
    }

    val summaryDetail: ArchiveSummary? = vm.summaryDetail
    if (summaryDetail != null) {
        AlertDialog(
            onDismissRequest = { vm.closeSummaryDetail() },
            title = {
                Text(
                    summaryDetail.sessionTitle.ifBlank { "未命名往昔" } +
                        " · 第 ${summaryDetail.round} 轮摘要"
                )
            },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        summaryDetail.sourceLabel + " · " +
                            fullFmt.format(Date(summaryDetail.createdAt)) +
                            if (summaryDetail.coveredCount > 0) " · 覆盖 ${summaryDetail.coveredCount} 条" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        summaryDetail.summary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.closeSummaryDetail() }) { Text("收起") }
            },
        )
    }

}
