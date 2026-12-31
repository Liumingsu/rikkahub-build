package me.rerere.rikkahub.ui.pages.imggen

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.AlertCircle
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageAdd01
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationParameter
import me.rerere.rikkahub.data.mediagen.MediaWorkshop
import me.rerere.rikkahub.data.mediagen.ReferenceSlot
import me.rerere.rikkahub.data.mediagen.WorkshopAvailability
import me.rerere.rikkahub.data.mediagen.WorkshopEnqueueResult
import me.rerere.rikkahub.data.mediagen.WorkshopModelOption
import me.rerere.rikkahub.data.mediagen.WorkshopOutput
import me.rerere.rikkahub.data.mediagen.WorkshopPlanInput
import me.rerere.rikkahub.data.mediagen.WorkshopRetryResult
import me.rerere.rikkahub.data.mediagen.WorkshopSettingsState
import me.rerere.rikkahub.data.mediagen.WorkshopTask
import me.rerere.rikkahub.data.mediagen.WorkshopTaskState
import me.rerere.rikkahub.data.mediagen.stateLabel
import me.rerere.rikkahub.data.mediagen.workshopAvailability
import me.rerere.rikkahub.data.mediagen.workshopModelOptions
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.mediacreation.MediaThumbnail
import me.rerere.rikkahub.ui.pages.mediacreation.saveMediaToGallery
import me.rerere.rikkahub.ui.pages.mediacreation.shareMedia
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import java.io.File
import java.util.Locale

/**
 * 图像创作工坊（P0 #136）。
 *
 * 设计要点（与 [MediaWorkshop] 的数据契约一一对应）：
 * - 付费边界：付费生成总开关默认关闭；关闭时 AI 看不到 generate_image / generate_video，工坊也不接收新申请。
 * - 确认前不扣费：AI 或手动申请都只落成「待确认」草稿；用户在本页核对供应商 / 模型 / 数量 / 预估费用并确认后才入队。
 * - 费用未知显示为「未知（……）」，绝不显示为 0。
 * - 任务带编号、单队列串行、WorkManager 调度；支持进度、取消、显式重试与重启恢复；完成结果自动回传到发起会话。
 * - 参考图只存应用私有目录；本页可设置 / 查看 / 清空槽位，超出应用目录的路径一律拒绝。
 *
 * 页面以「全屏内容」形式从 [me.rerere.rikkahub.ui.pages.mediacreation.MediaCreationSessionsPage] 打开，不新增导航路由，
 * 因此不需要改共享的 Screen / NavHost。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaWorkshopPage(onClose: () -> Unit) {
    val context = LocalContext.current
    val workshop = remember { MediaWorkshop.get(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val tasks by workshop.tasks.collectAsStateWithLifecycle()
    val switch by workshop.settingsState.state.collectAsStateWithLifecycle()
    val appSettings by workshop.settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val availability = remember(appSettings, switch) { appSettings.workshopAvailability(switch) }
    val modelOptions = remember(appSettings) { appSettings.workshopModelOptions() }
    val pending = remember(tasks) { tasks.filter { it.state == WorkshopTaskState.AWAITING_CONFIRMATION } }
    val active = remember(tasks) { tasks.filter { it.state.isActive } }
    val failed = remember(tasks) { tasks.filter { it.state == WorkshopTaskState.FAILED } }
    val cancelled = remember(tasks) { tasks.filter { it.state == WorkshopTaskState.CANCELLED } }
    val succeeded = remember(tasks) { tasks.filter { it.state == WorkshopTaskState.SUCCEEDED } }

    var slots by remember { mutableStateOf<List<ReferenceSlot>>(emptyList()) }
    var newSlotName by rememberSaveable { mutableStateOf("") }
    var clearAllAsk by remember { mutableStateOf(false) }
    var confirmTaskId by remember { mutableStateOf<String?>(null) }
    var cancelAskId by remember { mutableStateOf<String?>(null) }

    // 手动新建任务（草稿）表单
    var composerKindName by rememberSaveable { mutableStateOf(MediaKind.IMAGE.name) }
    var composerPrompt by rememberSaveable { mutableStateOf("") }
    var composerModelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var composerCount by rememberSaveable { mutableStateOf(1) }
    var composerRef by rememberSaveable { mutableStateOf<String?>(null) }
    var composerBusy by remember { mutableStateOf(false) }

    val reloadSlots: () -> Unit = {
        scope.launch {
            slots = runCatching { withContext(Dispatchers.IO) { workshop.listSlots() } }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(Unit) {
        reloadSlots()
        runCatching { workshop.recover() }
        runCatching { workshop.deliverPending() }
    }

    BackHandler(enabled = true) { onClose() }

    // 相册参考图选择器：选完直接写入槽位（覆盖同名槽位）；只落在应用私有目录。
    val slotPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(8),
    ) { uris ->
        val target = newSlotName.trim()
        when {
            uris.isEmpty() -> Unit
            target.isEmpty() -> toaster.show(
                "请先填写槽位名（例如 style、人像参考），再选择图片。",
                type = ToastType.Warning,
            )

            else -> scope.launch {
                workshop.importSlotFromUris(target, uris, append = false)
                    .onSuccess { slot ->
                        slots = runCatching { withContext(Dispatchers.IO) { workshop.listSlots() } }.getOrDefault(slots)
                        newSlotName = ""
                        toaster.show(
                            "已保存槽位「${slot.name}」，共 ${slot.files.size} 张参考图（只存应用私有目录）。",
                            type = ToastType.Success,
                        )
                    }
                    .onFailure { e ->
                        toaster.show(
                            "保存参考图失败：${e.message ?: "无法读取所选图片（支持 PNG / JPEG / WebP / GIF，单张 ≤ 20MB）"}",
                            type = ToastType.Error,
                        )
                    }
            }
        }
    }

    val doConfirm: (WorkshopTask) -> Unit = { task ->
        scope.launch {
            val result = runCatching { workshop.confirm(task.id) }.getOrElse { e ->
                WorkshopEnqueueResult.Rejected("internal_error", "确认失败：${e.message ?: "未知错误"}")
            }
            when (result) {
                is WorkshopEnqueueResult.Created -> toaster.show(
                    if (result.deduplicated) "任务 ${result.task.id} 已在队列中。"
                    else "已确认：任务 ${result.task.id} 已入队，可在「队列与进行中」查看进度。",
                    type = ToastType.Success,
                )

                is WorkshopEnqueueResult.Rejected -> toaster.show(result.message, type = ToastType.Warning)
            }
        }
    }

    val doCancel: (WorkshopTask) -> Unit = { task ->
        scope.launch {
            val ok = runCatching { workshop.cancel(task.id) }.getOrDefault(false)
            toaster.show(
                if (ok) "已请求取消任务 ${task.id}。若供应商已受理，可能仍会计费，请到供应商后台核对。"
                else "任务 ${task.id} 状态已变化，未能取消，请刷新后重试。",
                type = if (ok) ToastType.Info else ToastType.Warning,
            )
        }
    }

    val requestCancel: (WorkshopTask) -> Unit = { task ->
        when (task.state) {
            WorkshopTaskState.RUNNING,
            WorkshopTaskState.SUBMITTING,
            WorkshopTaskState.DOWNLOADING,
            -> cancelAskId = task.id

            else -> doCancel(task)
        }
    }

    val doRetry: (WorkshopTask) -> Unit = { task ->
        scope.launch {
            val result = runCatching { workshop.retry(task.id) }.getOrElse { e ->
                WorkshopRetryResult.Rejected("重试失败：${e.message ?: "未知错误"}")
            }
            when (result) {
                is WorkshopRetryResult.Resumed -> toaster.show(
                    "已重试任务 ${task.id}：继续原任务，不会重复提交或再次扣费。",
                    type = ToastType.Success,
                )

                is WorkshopRetryResult.NeedsConfirmation -> toaster.show(
                    "任务 ${task.id} 已退回「待确认」：重新提交可能再次扣费，请核对费用后再次确认。",
                    type = ToastType.Warning,
                )

                is WorkshopRetryResult.Rejected -> toaster.show(result.message, type = ToastType.Warning)
            }
        }
    }

    val doRemove: (WorkshopTask) -> Unit = { task ->
        scope.launch {
            val ok = runCatching { workshop.remove(task.id) }.getOrDefault(false)
            toaster.show(
                if (ok) "已移除任务 ${task.id} 的记录（本地产物文件保留）。" else "任务 ${task.id} 当前不可移除。",
                type = if (ok) ToastType.Info else ToastType.Warning,
            )
        }
    }

    val doSave: (WorkshopOutput) -> Unit = { output ->
        scope.launch {
            val file = outputFile(workshop, output)
            if (file == null) {
                toaster.show("产物文件不存在（可能已被清理），无法保存。", type = ToastType.Error)
            } else {
                runCatching { withContext(Dispatchers.IO) { saveMediaToGallery(context, file, output.mimeType) } }
                    .onSuccess { toaster.show("已保存到相册。", type = ToastType.Success) }
                    .onFailure { e -> toaster.show("保存到相册失败：${e.message ?: "无法写入相册"}", type = ToastType.Error) }
            }
        }
    }

    val doShare: (WorkshopOutput) -> Unit = { output ->
        val file = outputFile(workshop, output)
        if (file == null) {
            toaster.show("产物文件不存在（可能已被清理），无法分享。", type = ToastType.Error)
        } else {
            runCatching { shareMedia(context, file, output.mimeType) }
                .onFailure { e -> toaster.show("分享失败：${e.message ?: "无法打开分享面板"}", type = ToastType.Error) }
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("图像创作工坊") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(HugeIcons.ArrowLeft01, contentDescription = "返回媒体创作")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                runCatching { workshop.ensureLoaded() }
                                runCatching { workshop.recover() }
                                runCatching { workshop.deliverPending() }
                                reloadSlots()
                                toaster.show("已刷新队列与参考图槽位。", type = ToastType.Info)
                            }
                        },
                    ) {
                        Icon(HugeIcons.Refresh, contentDescription = "刷新队列与参考图槽位")
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = 16.dp,
                top = innerPadding.calculateTopPadding() + 4.dp,
                end = 16.dp,
                bottom = 40.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ------------------------------------------------------------ 付费边界 / AI 可用工具
            item(key = "paid-boundary") {
                PaidBoundaryCard(
                    availability = availability,
                    settings = switch,
                    videoOptions = modelOptions.filter { it.kind == MediaKind.VIDEO },
                    onTogglePaid = { enabled ->
                        workshop.settingsState.setPaidToolsEnabled(enabled)
                        toaster.show(
                            if (enabled) "付费生成总开关已开启：AI 只能创建待确认草稿，确认前不会扣费。"
                            else "付费生成总开关已关闭：AI 不会调用付费生成；已入队的任务不受影响。",
                            type = ToastType.Info,
                        )
                    },
                    onSelectVideo = { key ->
                        workshop.settingsState.setVideoModelKey(key)
                        toaster.show(
                            if (key == null) "已清除 AI 视频模型选择。" else "已选择 AI 视频模型；AI 仍只会创建待确认草稿。",
                            type = ToastType.Info,
                        )
                    },
                )
            }

            // ------------------------------------------------------------ 待确认
            if (pending.isNotEmpty()) {
                item(key = "pending-title") {
                    SectionTitle("待确认（${pending.size}）· 确认前不扣费")
                }
                items(pending, key = { "pending-${it.id}" }) { task ->
                    TaskCard {
                        TaskHeader(task)
                        TaskMeta(task)
                        PromptPreview(task.prompt)
                        Text(
                            if (task.origin == "ai") "由 AI 发起（完成后回传发起会话）。当前只是草稿：尚未提交给供应商，不会扣费。"
                            else "由你在工坊创建。当前只是草稿：尚未提交给供应商，不会扣费。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TaskAssetSummary(task)
                        Text(
                            "预估费用：${task.estimate.display()}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TaskNote(task.note)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { confirmTaskId = task.id }) {
                                Icon(HugeIcons.Tick02, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("核对并确认生成")
                            }
                            OutlinedButton(onClick = { doRemove(task) }) {
                                Text("移除草稿")
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 队列与进行中
            if (active.isNotEmpty()) {
                item(key = "active-title") {
                    SectionTitle("队列与进行中（${active.size}）· 串行执行")
                }
                items(active, key = { "active-${it.id}" }) { task ->
                    TaskCard {
                        TaskHeader(task)
                        TaskMeta(task)
                        PromptPreview(task.prompt)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        val stage = when (task.state) {
                            WorkshopTaskState.QUEUED -> "已入队，等待前面的任务完成；尚未向供应商提交请求，现在取消不会产生费用。"
                            WorkshopTaskState.PREPARING -> "正在准备输入素材（必要时上传到远程存储）；尚未向供应商提交请求。"
                            WorkshopTaskState.SUBMITTING -> "已向供应商发出提交请求，正在等待受理；此时取消或应用中断，都不会自动重新提交。"
                            WorkshopTaskState.RUNNING -> "供应商任务号：${task.remoteTaskId ?: "等待返回"}。取消只会停止本地轮询，供应商可能已受理并计费。"
                            WorkshopTaskState.DOWNLOADING -> "供应商已返回结果，正在下载并保存到应用私有目录；取消不会重复提交，但结果可能已计费。"
                            else -> ""
                        }
                        Text(stage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        task.progress?.let { progress ->
                            Text("供应商进度：${progress.coerceIn(0, 100)}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("预估费用：${task.estimate.display()}", style = MaterialTheme.typography.bodySmall)
                        TaskNote(task.note)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { requestCancel(task) }) {
                                Icon(HugeIcons.Cancel01, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("取消任务")
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 失败
            if (failed.isNotEmpty()) {
                item(key = "failed-title") {
                    SectionTitle("失败（${failed.size}）· 显式重试")
                }
                items(failed, key = { "failed-${it.id}" }) { task ->
                    TaskCard {
                        TaskHeader(task)
                        TaskMeta(task)
                        PromptPreview(task.prompt)
                        Text(
                            task.error ?: "生成失败（供应商未返回错误说明）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TaskNote(task.note)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (task.canRetry) {
                                Button(onClick = { doRetry(task) }) {
                                    Icon(HugeIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (task.retryNeedsPaidConfirmation) "重试（需重新确认费用）"
                                        else "重试（继续原任务，不重复提交）",
                                    )
                                }
                            }
                            OutlinedButton(onClick = { doRemove(task) }) {
                                Text("移除记录")
                            }
                        }
                        if (!task.canRetry) {
                            Text(
                                "该失败不支持重试；可移除记录后重新创建任务。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 已完成
            if (succeeded.isNotEmpty()) {
                item(key = "done-title") {
                    SectionTitle("已完成（${succeeded.size}）· 产出已保存到应用私有目录")
                }
                items(succeeded, key = { "done-${it.id}" }) { task ->
                    TaskCard {
                        TaskHeader(task)
                        TaskMeta(task)
                        PromptPreview(task.prompt)
                        Text("预估费用：${task.estimate.display()}", style = MaterialTheme.typography.bodySmall)
                        TaskNote(task.note)
                        if (task.origin == "ai") {
                            Text(
                                if (task.delivered) "已回传到发起会话。"
                                else "结果待回传到发起会话（打开工坊或重启应用后会自动补发）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val resolved = task.outputs.mapNotNull { output -> outputFile(workshop, output)?.let { output to it } }
                        if (resolved.isEmpty()) {
                            Text(
                                "没有找到落盘的产物文件（可能已被清理）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            resolved.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    pair.forEach { (output, file) ->
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            val poster = output.posterPath?.let { path ->
                                                runCatching { workshop.slotStore.resolvePrivateFile(path) }
                                                    .getOrNull()?.takeIf { it.isFile }
                                            }
                                            MediaThumbnail(
                                                file = file,
                                                isVideo = output.isVideo,
                                                poster = poster,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(if (output.isVideo) 16f / 9f else 1f)
                                                    .clip(MaterialTheme.shapes.medium),
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                                TextButton(
                                                    onClick = { doSave(output) },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                ) {
                                                    Text("保存到相册", style = MaterialTheme.typography.labelMedium)
                                                }
                                                TextButton(
                                                    onClick = { doShare(output) },
                                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                                ) {
                                                    Text("分享", style = MaterialTheme.typography.labelMedium)
                                                }
                                            }
                                        }
                                    }
                                    if (pair.size == 1) {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "任务编号 ${task.id}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { doRemove(task) }) { Text("移除记录") }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 已取消
            if (cancelled.isNotEmpty()) {
                item(key = "cancelled-title") {
                    SectionTitle("已取消（${cancelled.size}）")
                }
                items(cancelled, key = { "cancelled-${it.id}" }) { task ->
                    TaskCard {
                        TaskHeader(task)
                        TaskMeta(task)
                        TaskNote(task.note)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { doRemove(task) }) { Text("移除记录") }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 参考图槽位
            item(key = "slots-title") {
                SectionTitle("参考图槽位（${slots.size}）· 只存应用私有目录")
            }
            item(key = "slots-body") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "参考图只保存在应用私有目录（不写入相册、不暴露给其他应用）。每个槽位最多 8 张、单张 ≤ 20MB，" +
                            "支持 PNG / JPEG / WebP / GIF。AI 或你在新建任务时按槽位名引用；改图时请在提示词里写清要改哪里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (slots.isEmpty()) {
                        Text(
                            "还没有参考图槽位。在下方填写槽位名，然后从相册选择图片。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    slots.forEach { slot ->
                        SlotCard(
                            slot = slot,
                            dir = runCatching { workshop.slotStore.slotDir(slot.name) }.getOrElse { File(workshop.filesDir, "reference_images/${slot.name}") },
                            onUse = {
                                composerRef = slot.name
                                toaster.show("已选择槽位「${slot.name}」作为新建任务的参考图；在下方填写提示词后创建草稿。", type = ToastType.Info)
                            },
                            onClear = {
                                scope.launch {
                                    val removed = runCatching { workshop.clearSlot(slot.name) }.getOrDefault(0)
                                    if (composerRef == slot.name) composerRef = null
                                    reloadSlots()
                                    toaster.show("已清空槽位「${slot.name}」(${removed} 张参考图)。", type = ToastType.Info)
                                }
                            },
                        )
                    }
                    OutlinedTextField(
                        value = newSlotName,
                        onValueChange = { newSlotName = it.take(24) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("槽位名（如 style、人像参考）") },
                        supportingText = {
                            Text("字母 / 数字 / 中文 / _ - 空格，最多 24 字符；同名槽位会被覆盖")
                        },
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                if (newSlotName.trim().isEmpty()) {
                                    toaster.show("请先填写槽位名，再选择图片。", type = ToastType.Warning)
                                } else {
                                    slotPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                }
                            },
                        ) {
                            Icon(HugeIcons.ImageAdd01, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("从相册选择并保存槽位")
                        }
                        if (slots.isNotEmpty()) {
                            TextButton(onClick = { clearAllAsk = true }) {
                                Text("清空全部槽位")
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------------------ 新建任务（手动草稿）
            item(key = "composer-title") {
                SectionTitle("新建任务 · 只创建待确认草稿，不扣费")
            }
            item(key = "composer-body") {
                val kind = runCatching { MediaKind.valueOf(composerKindName) }.getOrDefault(MediaKind.IMAGE)
                val kindLabel = if (kind == MediaKind.IMAGE) "图片" else "视频"
                val kindOptions = modelOptions.filter { it.kind == kind }
                val selectedOption = kindOptions.firstOrNull { it.key == composerModelKey } ?: kindOptions.firstOrNull()
                val count = if (kind == MediaKind.IMAGE) composerCount.coerceIn(1, 4) else 1
                val estimate = selectedOption?.let { option ->
                    workshop.estimateFor(kind, option.providerId, option.modelId, count, null)
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            "在这里创建的是「待确认」草稿：不会提交给供应商、不会扣费；只有当你在上方「待确认」里再次确认后才会入队并可能产生费用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(MediaKind.IMAGE, MediaKind.VIDEO).forEach { item ->
                                FilterChip(
                                    selected = kind == item,
                                    onClick = { composerKindName = item.name },
                                    label = { Text(if (item == MediaKind.IMAGE) "图片" else "视频") },
                                )
                            }
                        }
                        if (kindOptions.isEmpty()) {
                            Text(
                                "当前没有可用的${kindLabel}模型。请先在「媒体创作」的模型设置里配置支持${kindLabel}生成的供应商 / 模型。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Text("模型（供应商 / 模型）", style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                kindOptions.forEach { option ->
                                    FilterChip(
                                        selected = selectedOption?.key == option.key,
                                        onClick = { composerModelKey = option.key },
                                        label = { Text(option.label) },
                                    )
                                }
                            }
                            selectedOption?.let { option ->
                                Text(
                                    "能力：${capabilitySummary(option)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        OutlinedTextField(
                            value = composerPrompt,
                            onValueChange = { composerPrompt = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("提示词（描述画面；改图时写清要改哪里）") },
                            minLines = 3,
                            maxLines = 6,
                        )
                        if (kind == MediaKind.IMAGE) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("数量", style = MaterialTheme.typography.labelLarge)
                                listOf(1, 2, 3, 4).forEach { n ->
                                    FilterChip(
                                        selected = composerCount == n,
                                        onClick = { composerCount = n },
                                        label = { Text("$n 张") },
                                    )
                                }
                            }
                        }
                        Text("参考图槽位（可选）", style = MaterialTheme.typography.labelLarge)
                        if (slots.isEmpty()) {
                            Text(
                                "暂无槽位；可在上方添加后回来选择。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilterChip(
                                    selected = composerRef == null,
                                    onClick = { composerRef = null },
                                    label = { Text("不用参考图") },
                                )
                                slots.forEach { slot ->
                                    FilterChip(
                                        selected = composerRef == slot.name,
                                        onClick = { composerRef = if (composerRef == slot.name) null else slot.name },
                                        label = { Text("槽位 ${slot.name}（${slot.files.size} 张）") },
                                    )
                                }
                            }
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("提交前核对（仅预估）", style = MaterialTheme.typography.labelLarge)
                                if (selectedOption != null) {
                                    Text("供应商：${selectedOption.providerName}", style = MaterialTheme.typography.bodySmall)
                                    Text("模型：${selectedOption.modelName}", style = MaterialTheme.typography.bodySmall)
                                }
                                Text("数量：${if (kind == MediaKind.IMAGE) "${count} 张" else "1 条视频"}", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "预估费用：${estimate?.display() ?: "未知（创建草稿前请先选择模型）"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (estimate != null && !estimate.isKnown) {
                                    Text(
                                        "费用未知时不会显示为 0；以供应商实际扣费为准。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (!availability.paidToolsEnabled) {
                            Text(
                                "付费生成总开关当前关闭：打开后才能创建草稿。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Button(
                            onClick = {
                                val option = selectedOption
                                if (option == null) {
                                    toaster.show("请先选择模型。", type = ToastType.Warning)
                                } else if (composerPrompt.isBlank()) {
                                    toaster.show("请填写提示词。", type = ToastType.Warning)
                                } else if (composerBusy) {
                                    // 防重复点击
                                } else {
                                    composerBusy = true
                                    scope.launch {
                                        try {
                                            val input = WorkshopPlanInput(
                                                prompt = composerPrompt,
                                                count = count,
                                                references = listOfNotNull(composerRef),
                                            )
                                            when (val result = runCatching { workshop.requestFromUi(option.key, input) }.getOrElse { e ->
                                                    WorkshopEnqueueResult.Rejected("internal_error", "创建草稿失败：${e.message ?: "未知错误"}")
                                                }) {
                                                is WorkshopEnqueueResult.Created -> {
                                                    composerPrompt = ""
                                                    toaster.show(
                                                        if (result.deduplicated) "相同请求已在「待确认」中（${result.task.id}），未重复创建。"
                                                        else "已创建待确认草稿 ${result.task.id}：尚未提交、不会扣费。请在上方「待确认」核对后确认生成。",
                                                        type = ToastType.Success,
                                                    )
                                                    runCatching { listState.animateScrollToItem(0) }
                                                }

                                                is WorkshopEnqueueResult.Rejected -> toaster.show(result.message, type = ToastType.Warning)
                                            }
                                        } finally {
                                            composerBusy = false
                                        }
                                    }
                                }
                            },
                            enabled = availability.paidToolsEnabled && selectedOption != null && !composerBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("创建待确认草稿（不扣费）")
                        }
                        Text(
                            "草稿创建后，需要到上方「待确认」点「核对并确认生成」才会真正提交给供应商并可能扣费。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "footer") {
                Text(
                    "任务队列串行执行（一次一个任务），由 WorkManager 调度，需要联网；应用重启后会自动恢复未完成任务。" +
                        "结果只保存在应用私有目录，可逐个保存到相册或分享。历史任务过多时，最旧的已结束记录会自动清理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }

    // ------------------------------------------------------------ 确认提交对话框：供应商 / 模型 / 数量 / 预估费用
    val pendingConfirm = confirmTaskId?.let { id -> tasks.firstOrNull { it.id == id && it.state == WorkshopTaskState.AWAITING_CONFIRMATION } }
    if (pendingConfirm != null) {
        ConfirmSubmitDialog(
            task = pendingConfirm,
            onDismiss = { confirmTaskId = null },
            onConfirm = {
                confirmTaskId = null
                doConfirm(pendingConfirm)
            },
        )
    }

    // ------------------------------------------------------------ 取消进行中任务前的提示
    val cancelAsk = cancelAskId?.let { id -> tasks.firstOrNull { it.id == id } }
    if (cancelAsk != null) {
        AlertDialog(
            onDismissRequest = { cancelAskId = null },
            icon = { Icon(HugeIcons.AlertCircle, contentDescription = null) },
            title = { Text("取消正在进行的任务？") },
            text = {
                Text(
                    "任务 ${cancelAsk.id} 当前为「${stateLabel(cancelAsk.state)}」。取消只会停止本地轮询 / 下载；" +
                        "供应商可能已经受理并计费，请到供应商后台核对。取消不会自动重新提交。",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        cancelAskId = null
                        doCancel(cancelAsk)
                    },
                ) { Text("仍要取消") }
            },
            dismissButton = { TextButton(onClick = { cancelAskId = null }) { Text("继续等待") } },
        )
    }

    // ------------------------------------------------------------ 清空全部槽位确认
    if (clearAllAsk) {
        AlertDialog(
            onDismissRequest = { clearAllAsk = false },
            icon = { Icon(HugeIcons.AlertCircle, contentDescription = null) },
            title = { Text("清空全部参考图槽位？") },
            text = { Text("将删除 ${slots.size} 个槽位及其参考图文件。待确认草稿若引用了这些槽位，清空后需要重新设置参考图才能确认（确认时会提示参考图不存在，不会扣费）；已入队或已完成的任务不受影响。此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearAllAsk = false
                        scope.launch {
                            val removed = runCatching { workshop.clearAllSlots() }.getOrDefault(0)
                            composerRef = null
                            reloadSlots()
                            toaster.show("已清空全部参考图槽位（$removed 张）。", type = ToastType.Info)
                        }
                    },
                ) { Text("清空全部") }
            },
            dismissButton = { TextButton(onClick = { clearAllAsk = false }) { Text("取消") } },
        )
    }
}

// ---------------------------------------------------------------------------- 组件

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 6.dp),
    )
}

@Composable
private fun TaskCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun TaskHeader(task: WorkshopTask) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = when {
                task.state == WorkshopTaskState.SUCCEEDED -> HugeIcons.Tick02
                task.state == WorkshopTaskState.FAILED -> HugeIcons.AlertCircle
                task.state == WorkshopTaskState.AWAITING_CONFIRMATION -> HugeIcons.Clock01
                task.kind == MediaKind.VIDEO -> HugeIcons.ImageAdd01
                else -> HugeIcons.PaintBoard
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = "任务 ${task.id}",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        StateBadge(task.state)
    }
}

@Composable
private fun StateBadge(state: WorkshopTaskState) {
    val container = when {
        state == WorkshopTaskState.FAILED -> MaterialTheme.colorScheme.errorContainer
        state == WorkshopTaskState.SUCCEEDED -> MaterialTheme.colorScheme.secondaryContainer
        state == WorkshopTaskState.AWAITING_CONFIRMATION -> MaterialTheme.colorScheme.tertiaryContainer
        state == WorkshopTaskState.CANCELLED -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val content = when {
        state == WorkshopTaskState.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        state == WorkshopTaskState.SUCCEEDED -> MaterialTheme.colorScheme.onSecondaryContainer
        state == WorkshopTaskState.AWAITING_CONFIRMATION -> MaterialTheme.colorScheme.onTertiaryContainer
        state == WorkshopTaskState.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(shape = RoundedCornerShape(8.dp), color = container) {
        Text(
            text = stateLabel(state),
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun TaskMeta(task: WorkshopTask) {
    val kindText = if (task.kind == MediaKind.IMAGE) "图片" else "视频"
    val quantity = if (task.kind == MediaKind.IMAGE) "${task.count} 张" else "1 条"
    val provider = task.providerName.ifBlank { "未知供应商" }
    val model = task.modelName.ifBlank { task.modelId.ifBlank { "未知模型" } }
    val duration = task.durationSeconds?.let { " · ${it} 秒" }.orEmpty()
    Text(
        text = "$kindText · $quantity$duration · $provider / $model",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PromptPreview(prompt: String) {
    Text(
        text = if (prompt.isBlank()) "（无提示词）" else prompt,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun TaskAssetSummary(task: WorkshopTask) {
    when {
        task.assets.isEmpty() -> Text(
            "参考图：无（文生${if (task.kind == MediaKind.IMAGE) "图" else "视频"}）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        else -> {
            val roles = task.assets.groupingBy { it.role }.eachCount()
            val parts = buildList {
                roles[ImageRole.REFERENCE]?.let { add("参考图 $it 张") }
                roles[ImageRole.FIRST_FRAME]?.let { add("首帧 $it 张") }
                roles[ImageRole.LAST_FRAME]?.let { add("尾帧 $it 张") }
            }
            val slot = task.referenceSlot?.takeIf(String::isNotBlank)?.let { " · 槽位「$it」" }.orEmpty()
            Text(
                "输入图：${parts.joinToString("、").ifBlank { "${task.assets.size} 张" }}$slot（已快照到应用私有目录）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TaskNote(note: String?) {
    if (!note.isNullOrBlank()) {
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PaidBoundaryCard(
    availability: WorkshopAvailability,
    settings: WorkshopSettingsState,
    videoOptions: List<WorkshopModelOption>,
    onTogglePaid: (Boolean) -> Unit,
    onSelectVideo: (String?) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("付费生成总开关（AI 与工坊手动申请）", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (settings.paidToolsEnabled) "已开启：AI 可以申请，但只能创建「待确认」草稿，仍需你确认后才会提交扣费。"
                        else "已关闭（默认）：AI 看不到 generate_image / generate_video，工坊也不接收新申请。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = settings.paidToolsEnabled, onCheckedChange = onTogglePaid)
            }
            Text(
                "开启后也不会自动扣费：AI 只能把请求落成「待确认」草稿；必须由你核对供应商、模型、数量与预估费用并点确认后才会入队提交。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            InfoRow(
                label = "AI 图像模型",
                value = availability.image?.label ?: "不可用：${availability.imageUnavailableReason ?: "未选择图像生成模型"}",
            )
            InfoRow(
                label = "AI 视频模型",
                value = availability.video?.label ?: "不可用：${availability.videoUnavailableReason ?: "未选择视频模型"}",
            )
            Text(
                "图像模型沿用「媒体创作 / 图像生成」里的图像模型设置；视频模型可在下方选择。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (videoOptions.isEmpty()) {
                Text(
                    "未发现支持视频生成的模型：请在「媒体创作」的模型设置里配置支持视频的供应商 / 模型。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = settings.videoModelKey == null,
                        onClick = { onSelectVideo(null) },
                        label = { Text("视频模型：未选择") },
                    )
                    videoOptions.forEach { option ->
                        FilterChip(
                            selected = settings.videoModelKey == option.key,
                            onClick = { onSelectVideo(option.key) },
                            label = { Text(option.label) },
                        )
                    }
                }
            }
            HorizontalDivider()
            InfoRow(
                label = "AI 当前可见工具",
                value = availability.exposedTools.joinToString("、").ifBlank { "无" },
            )
            Text(
                if (settings.paidToolsEnabled) {
                    "set_reference_image / media_task 始终可用（设置参考图、查询、取消、重试）；" +
                        "generate_image / generate_video 仅在总开关开启且对应模型可用时暴露给 AI。"
                } else {
                    "总开关关闭时只暴露 set_reference_image 与 media_task（查状态 / 取消 / 重试 / 清理）；generate_image 与 generate_video 不会暴露给 AI。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SlotCard(
    slot: ReferenceSlot,
    dir: File,
    onUse: () -> Unit,
    onClear: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Image02,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "槽位「${slot.name}」",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${slot.files.size} 张 · ${formatBytes(slot.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                slot.files.take(4).forEach { name ->
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        MediaThumbnail(
                            file = File(dir, name),
                            isVideo = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (slot.files.size > 4) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+${slot.files.size - 4}", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onUse,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("用于新建任务")
                }
                TextButton(onClick = onClear) { Text("清空槽位") }
            }
        }
    }
}

@Composable
private fun ConfirmSubmitDialog(
    task: WorkshopTask,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(HugeIcons.AlertCircle, contentDescription = null) },
        title = { Text("确认提交付费生成？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("任务编号：${task.id}", style = MaterialTheme.typography.bodySmall)
                Text("供应商：${task.providerName.ifBlank { "—" }}", style = MaterialTheme.typography.bodyMedium)
                Text("模型：${task.modelName.ifBlank { task.modelId.ifBlank { "—" } }}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "数量：${if (task.kind == MediaKind.IMAGE) "${task.count} 张图片" else "1 条视频"}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                task.durationSeconds?.let { Text("时长：$it 秒", style = MaterialTheme.typography.bodyMedium) }
                if (task.assets.isNotEmpty()) {
                    Text("参考图：${task.assets.size} 张", style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "预估费用：${task.estimate.display()}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "确认后会立即提交给供应商并可能产生费用；提交后即使取消，供应商也可能已计费。" +
                        "费用未知时以供应商实际扣费为准，这里不会显示为 0。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text("确认生成（可能扣费）") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("再想想") }
        },
    )
}

// ---------------------------------------------------------------------------- 小工具

private fun outputFile(workshop: MediaWorkshop, output: WorkshopOutput): File? =
    runCatching { workshop.slotStore.resolvePrivateFile(output.path) }.getOrNull()?.takeIf { it.isFile }

private fun capabilitySummary(option: WorkshopModelOption): String {
    val caps = option.capabilities
    val parts = ArrayList<String>()
    parts += if (MediaGenerationParameter.COUNT in caps.parameters) "可多张（1–4）" else "单张"
    parts += if (ImageRole.REFERENCE in caps.imageRoles) "参考图 / 改图" else "不支持参考图"
    if (option.kind == MediaKind.VIDEO) {
        parts += if (MediaGenerationParameter.DURATION in caps.parameters) "可选时长" else "时长由模型决定"
        if (ImageRole.FIRST_FRAME in caps.imageRoles) parts += "首帧"
        if (ImageRole.LAST_FRAME in caps.imageRoles) parts += "尾帧"
    }
    if (caps.requiresPrompt) parts += "提示词必填"
    if (caps.requiresRemoteInputs) parts += "参考图需已配置远程存储"
    return parts.joinToString(" · ")
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
