package me.rerere.rikkahub.ui.pages.privateroom

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.privateroom.PrivateRoomAccessStatus
import me.rerere.rikkahub.data.privateroom.PrivateRoomAuditEvent
import me.rerere.rikkahub.data.privateroom.PrivateRoomRecord
import me.rerere.rikkahub.data.privateroom.PrivateRoomRecordSummary
import me.rerere.rikkahub.data.privateroom.PrivateRoomRequestInfo
import me.rerere.rikkahub.data.privateroom.PrivateRoomStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

/**
 * #217 私密室（沿用原入口升级）。
 *
 * - 笔记正文只存在于加密保险库（AES-256-GCM，密钥由 Android Keystore 包裹）；本页在解锁期间通过仓库读写，
 *   锁定/超时/退后台后仓库清零密钥并清空本页持有的正文与列表。
 * - 图案只负责解锁（v2 加盐不可逆校验；旧 v1 哈希在首次成功解锁后自动升级）。
 * - 旧版 state.json 明文先加密备份再迁移，最后才删旧文件；本页先提示不可逆再执行。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateRoomPage() {
    val context = LocalContext.current
    val state by PrivateRoomStore.state.collectAsState()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var refresh by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf(emptyList<Int>()) }
    var firstDraft by remember { mutableStateOf<List<Int>?>(null) }
    var showReset by remember { mutableStateOf(false) }
    var showMigrate by remember { mutableStateOf(false) }
    var showEditor by remember { mutableStateOf(false) }
    var editingRecord by remember { mutableStateOf<PrivateRoomRecord?>(null) }
    var titleDraft by remember { mutableStateOf("") }
    var bodyDraft by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<PrivateRoomRecordSummary?>(null) }
    var selectedAssistantId by remember { mutableStateOf("") }
    var purpose by remember { mutableStateOf("") }
    var ttlSeconds by remember { mutableStateOf(300) }
    var viewingDoc by remember { mutableStateOf<PrivateRoomRecord?>(null) }
    var grantedList by remember { mutableStateOf<List<PrivateRoomRecordSummary>?>(null) }
    var grantedRequestId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { PrivateRoomStore.ensureLoaded(context) }
    LaunchedEffect(settings.assistants) {
        if (selectedAssistantId.isBlank()) {
            selectedAssistantId = settings.assistants.firstOrNull()?.id?.toString().orEmpty()
        }
    }
    // 锁定后不再保留任何已查看正文/许可列表。
    LaunchedEffect(state.unlocked) {
        if (!state.unlocked) {
            // 锁定/退后台/超时/切换助手都会走到这里：清掉页面内所有明文草稿与已查看正文。
            viewingDoc = null
            grantedList = null
            grantedRequestId = null
            showEditor = false
            editingRecord = null
            titleDraft = ""
            bodyDraft = ""
            pendingDelete = null
            purpose = ""
            draft = emptyList()
            firstDraft = null
            refresh += 1
        } else {
            refresh += 1
        }
    }
    // 解锁期间 AI 的写入/删除/授权结果可能来自工具调用，不在本页操作里；
    // 每 2 秒从仓库重读一次摘要与审计（只读摘要，不把正文缓存进列表）。
    LaunchedEffect(state.enabled, state.unlocked) {
        if (state.enabled && state.unlocked) {
            while (true) {
                delay(2_000)
                refresh += 1
            }
        }
    }

    val notes: List<PrivateRoomRecordSummary> = remember(refresh, state.revision, state.unlocked) {
        if (state.enabled && state.unlocked) PrivateRoomStore.localRecords() else emptyList()
    }
    val selectedId = selectedAssistantId.ifBlank { settings.assistants.firstOrNull()?.id?.toString().orEmpty() }
    val requests: List<PrivateRoomRequestInfo> = remember(refresh, state.revision, state.unlocked, selectedId) {
        if (state.enabled && state.unlocked && selectedId.isNotBlank()) PrivateRoomStore.requestsFor(selectedId) else emptyList()
    }
    val audit: List<PrivateRoomAuditEvent> = remember(refresh, state.revision, state.unlocked) {
        if (state.enabled && state.unlocked) PrivateRoomStore.auditEvents().take(30) else emptyList()
    }

    fun setPatternOrSetup(pattern: List<Int>) {
        error = null
        notice = null
        val result = when {
            !state.enabled -> PrivateRoomStore.setup(pattern)
            !state.patternSet -> PrivateRoomStore.setPatternForMigratedRoom(pattern)
            else -> PrivateRoomStore.unlock(pattern)
        }
        draft = emptyList()
        if (result == null) {
            notice = when {
                !state.enabled -> "已开启私密室并加密保存。请记住图案：忘记图案无法恢复笔记。"
                !state.patternSet -> "已为迁移后的私密室设置图案。"
                else -> null
            }
            refresh += 1
        } else {
            error = privacyErrorText(result)
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("私密室") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
                actions = {
                    if (state.loaded && state.enabled && state.unlocked && state.patternSet) {
                        TextButton(onClick = {
                            PrivateRoomStore.lock("manual")
                            notice = "已锁定并清理内存中的解密内容。"
                            error = null
                        }) { Text("锁定") }
                    }
                },
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        if (!state.loaded) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) { Text("正在加载私密室…") }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            error?.let { msg ->
                item { NoticeCard("出错了：$msg", isError = true) }
            }
            notice?.let { msg ->
                item { NoticeCard(msg) }
            }

            val fatal = state.fatalError
            if (fatal != null) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("私密室数据异常", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("错误码：$fatal。${privacyErrorText(fatal)}")
                            Text("为避免误删，系统不会自动重置。可先退出重试；若仍失败，只能清空私密室后重建（不可恢复）。")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { refresh += 1 }) { Text("重试") }
                                TextButton(onClick = { showReset = true }) { Text("清空并重建…") }
                            }
                        }
                    }
                }
                return@LazyColumn
            }

            // ① 旧版明文迁移（先提示不可逆；迁移内部先加密备份、核对后再删明文）。
            if (state.legacy.present) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("发现旧版明文笔记", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            val info = state.legacy
                            Text(
                                buildString {
                                    append("旧 state.json 里还有")
                                    if (info.hasNote) append(" ${info.noteChars} 字的明文笔记") else append("旧设置")
                                    if (info.hasPattern) append("和图案校验值")
                                    append("。升级会把笔记加密迁入新保险库：迁移前先写一份加密备份 legacy-v1.enc 并读回校验，成功后才删除旧明文。")
                                }
                            )
                            Text("⚠️ 不可逆提示：迁移后旧版 App 读不到这些笔记；若忘记图案且没有可用备份，笔记无法恢复。", color = MaterialTheme.colorScheme.error)
                            Button(onClick = { showMigrate = true }) { Text("加密迁移旧笔记…") }
                        }
                    }
                }
            }
            if (state.legacyDeletePending) {
                item {
                    NoticeCard("笔记已加密迁移，但旧明文文件尚未删除成功。请重试清理；清理完成前旧文件仍残留。", isError = true)
                    Row { TextButton(onClick = {
                        val ok = PrivateRoomStore.cleanupMigratedLegacy()
                        notice = if (ok) "旧明文已清理。" else "仍未能清理旧文件，请重试或检查存储空间。"
                        error = if (ok) null else "legacy_delete_failed"
                        refresh += 1
                    }) { Text("重试清理旧明文") } }
                }
            }

            val needSetup = !state.enabled && !state.legacy.present
            val needPatternAfterMigration = state.enabled && !state.patternSet && state.unlocked
            when {
                needSetup -> {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("开启加密私密室", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("笔记正文用 AES-256-GCM 加密保存，密钥由 Android Keystore 包裹；图案只用于解锁，不保存明文图案或笔记。私密室内容不会进入云记忆、自动备份或普通导出。")
                                Text("⚠️ 忘记图案无法找回笔记；锁定、超时或退到后台后会自动清理内存里的解密内容。", color = MaterialTheme.colorScheme.error)
                                Text("设置解锁图案（至少 4 个点，按顺序点选）：")
                                PatternPad(draft) { draft = it }
                                PatternSummary(draft)
                                if (draft.size >= 4) {
                                    if (firstDraft == null) {
                                        Button(onClick = { firstDraft = draft; draft = emptyList(); error = null }) { Text("下一步：再画一次") }
                                    } else {
                                        Text("请按同样顺序再点一次确认")
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = {
                                                val first = firstDraft
                                                if (first != null && first == draft) setPatternOrSetup(first)
                                                else error = "两次图案不一致，请重新设置。"
                                                firstDraft = null
                                                draft = emptyList()
                                            }) { Text("确认并开启") }
                                            TextButton(onClick = { firstDraft = null; draft = emptyList() }) { Text("重新开始") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                needPatternAfterMigration -> {
                    item { PatternSetupCard(draft, onToggle = { draft = it }, onConfirm = { setPatternOrSetup(it) }, onCancel = null) }
                }
                state.enabled && !state.patternSet -> {
                    item { NoticeCard("迁移已完成，但该私密室还没有图案。请先解锁（旧数据若没有图案则需在迁移后立即补设）；若已锁定，请重试迁移或清空重建。", isError = true) }
                }
                state.enabled && !state.unlocked -> {
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("私密室已锁定", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("点出解锁图案（至少 4 个点，按顺序）。数据文件在锁定时保持密文，内存中不保留密钥与笔记。")
                                if (state.recoveredFromPrevious) Text("上次异常退出或文件损坏，已从上一份安全副本恢复。")
                                PatternPad(draft) { draft = it }
                                PatternSummary(draft)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(enabled = draft.size >= 4, onClick = { setPatternOrSetup(draft) }) { Text("解锁") }
                                    TextButton(onClick = { draft = emptyList(); error = null }) { Text("清空已点") }
                                }
                                TextButton(onClick = { showReset = true }) { Text("忘记图案？清空私密室…") }
                            }
                        }
                    }
                }
                state.enabled && state.unlocked && state.patternSet -> {
                    // ② 安全与锁定设置
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("安全", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("已解锁。空白超时、退到后台或切换助手时自动锁定并清理内存。")
                                Text("自动锁定：")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(60 to "1 分钟", 120 to "2 分钟", 300 to "5 分钟", 600 to "10 分钟").forEach { (sec, label) ->
                                        FilterChip(
                                            selected = state.autoLockSeconds == sec,
                                            onClick = {
                                                val r = PrivateRoomStore.setAutoLockSeconds(sec)
                                                error = r?.let { privacyErrorText(it) }
                                                refresh += 1
                                            },
                                            label = { Text(label) },
                                        )
                                    }
                                }
                                Text("忘记图案无法找回；请先确认有可用的加密备份（legacy-v1.enc 只是旧数据迁移备份，不等同于完整备份方案）。", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { showReset = true }) { Text("清空私密室…") }
                                }
                            }
                        }
                    }

                    // ③ 我的本机私密笔记（仅人类本机所有，AI 永远读不到）
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("我的私密笔记（仅本机）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = { editingRecord = null; titleDraft = ""; bodyDraft = ""; showEditor = true }) { Text("新建") }
                        }
                    }
                    if (notes.isEmpty()) {
                        item { NoticeCard("还没有私密笔记。旧版迁移来的笔记也会出现在这里；点“新建”开始记录。") }
                    } else {
                        items(notes, key = { it.id }) { rec ->
                            Card(Modifier.fillMaxWidth().clickable {
                                runCatching { PrivateRoomStore.readLocal(rec.id) }
                                    .onSuccess { viewingDoc = it }
                                    .onFailure { error = privacyErrorText(it.message) }
                            }) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(rec.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text("版本 ${rec.version} · 点开查看正文", style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = {
                                            runCatching { PrivateRoomStore.readLocal(rec.id) }.onSuccess {
                                                editingRecord = it; titleDraft = it.title; bodyDraft = it.body; showEditor = true
                                            }.onFailure { error = privacyErrorText(it.message) }
                                        }) { Text("编辑") }
                                        TextButton(onClick = { pendingDelete = rec }) { Text("删除") }
                                    }
                                }
                            }
                        }
                    }

                    // ④ 受控 AI 分享（默认关闭；先为指定助手开启工具权限，再发起限时只读申请，由 AI 批准/拒绝）
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("受控 AI 分享", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text("只有你为指定助手开启后，该助手才能在私密室解锁期间使用专属工具维护“它自己名下”的笔记；它看不到本页的人类本机笔记或其他助手的记录。")
                                Text("每次想查看该助手名下的记录，都要发起一份限时、只读、可撤销的申请；助手必须明确只批准其中选中的记录（至少 1 条、最多 20 条，不能越权），否则读取失败。默认全部关闭。")
                                if (settings.assistants.isEmpty()) {
                                    Text("还没有助手。请先创建助手。")
                                } else {
                                    Text("选择助手：")
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        settings.assistants.take(6).forEach { a ->
                                            val id = a.id.toString()
                                            FilterChip(
                                                selected = id == selectedId,
                                                onClick = { selectedAssistantId = id; grantedList = null; grantedRequestId = null },
                                                label = { Text(a.name.ifBlank { id.take(8) }) },
                                            )
                                        }
                                    }
                                    if (settings.assistants.size > 6) {
                                        Text("（仅列出前 6 个助手；请到助手设置中整理）", style = MaterialTheme.typography.bodySmall)
                                    }
                                    val allowed = selectedId in state.allowedAssistantIds
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(if (allowed) "已允许该助手使用私密室工具（解锁期间可维护自己名下记录）" else "该助手未开启私密室工具（默认关闭）", modifier = Modifier.weight(1f))
                                        Switch(checked = allowed, onCheckedChange = { checked ->
                                            val r = PrivateRoomStore.setAssistantToolsAllowed(selectedId, checked)
                                            error = r?.let { privacyErrorText(it) }
                                            if (r == null) notice = if (checked) "已允许该助手；请确保它知道只能经工具处理自己名下记录。" else "已收回该助手的私密室工具权限。"
                                            refresh += 1
                                        })
                                    }
                                    OutlinedTextField(value = purpose, onValueChange = { purpose = it }, label = { Text("申请用途（给助手看的理由）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(60 to "1 分钟", 300 to "5 分钟", 900 to "15 分钟").forEach { (sec, label) ->
                                            FilterChip(selected = ttlSeconds == sec, onClick = { ttlSeconds = sec }, label = { Text(label) })
                                        }
                                    }
                                    Button(enabled = allowed && selectedId.isNotBlank(), onClick = {
                                        error = null; notice = null
                                        runCatching { PrivateRoomStore.requestAccess(selectedId, purpose, ttlSeconds) }
                                            .onSuccess {
                                                purpose = ""
                                                notice = "已向该助手发起阅读申请 #${it.id.take(8)}。接下来在聊天里由助手明确批准或拒绝；它只能批准其中你允许的记录子集。"
                                                refresh += 1
                                            }
                                            .onFailure { error = privacyErrorText(it.message) }
                                    }) { Text("发起限时只读阅读申请") }
                                    Text("申请只在助手已开启工具且私密室解锁时可被处理；你锁定或发起撤销都会立即失效。助手名下还没有记录时无法发起。", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    // ⑤ 申请、许可与撤销记录
                    if (selectedId.isNotBlank()) {
                        item { Text("该助手的申请与许可（不含正文）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                        if (requests.isEmpty()) {
                            item { NoticeCard("该助手还没有申请记录。") }
                        } else {
                            items(requests, key = { it.id }) { req ->
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("#${req.id.take(8)} · ${statusLabel(req.status)}", fontWeight = FontWeight.SemiBold)
                                        Text("用途：${req.purpose}")
                                        Text("范围：申请 ${req.recordIds.size} 条 · 批准 ${req.approvedRefs.size} 条 · 限时 ${req.ttlSeconds} 秒", style = MaterialTheme.typography.bodySmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (req.status == PrivateRoomAccessStatus.PENDING || req.status == PrivateRoomAccessStatus.APPROVED) {
                                                TextButton(onClick = {
                                                    runCatching { PrivateRoomStore.revokeRequest(selectedId, req.id) }
                                                        .onSuccess { notice = "已撤销该申请对应的许可。"; refresh += 1 }
                                                        .onFailure { error = privacyErrorText(it.message) }
                                                    grantedList = null; grantedRequestId = null
                                                }) { Text("撤销") }
                                            }
                                            if (req.status == PrivateRoomAccessStatus.APPROVED) {
                                                TextButton(onClick = {
                                                    error = null
                                                    runCatching { PrivateRoomStore.grantedRecords(selectedId, req.id) }
                                                        .onSuccess { grantedList = it; grantedRequestId = req.id }
                                                        .onFailure { grantedList = null; error = privacyErrorText(it.message) }
                                                }) { Text("查看许可范围内的记录") }
                                            }
                                        }
                                        if (grantedRequestId == req.id && grantedList != null) {
                                            val list = grantedList.orEmpty()
                                            if (list.isEmpty()) Text("没有可查看的记录。", style = MaterialTheme.typography.bodySmall)
                                            list.forEach { doc ->
                                                TextButton(onClick = {
                                                    runCatching { PrivateRoomStore.readGranted(selectedId, req.id, doc.id) }
                                                        .onSuccess { viewingDoc = it; notice = "已读取“${it.title}”并写入审计（不含正文）。" }
                                                        .onFailure { error = privacyErrorText(it.message) }
                                                }) { Text("只读查看：${doc.title}") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ⑥ 审计（只含动作/主体/id/状态，不含正文）
                    item { Text("最近审计（不含正文）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
                    if (audit.isEmpty()) {
                        item { NoticeCard("暂无审计记录。") }
                    } else {
                        items(audit.take(15), key = { it.seq }) { ev ->
                            Text(
                                "#${ev.seq} · ${ev.type} · ${ev.actor}" + (ev.requestId?.let { " · 申请 ${it.take(8)}" } ?: "") + (ev.recordId?.let { " · 记录 ${it.take(8)}" } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
    }

    // ───────────── 对话框 ─────────────

    if (showMigrate) {
        AlertDialog(
            onDismissRequest = { showMigrate = false },
            title = { Text("加密迁移旧笔记？") },
            text = {
                Text("将把旧版 state.json 的笔记加密迁入新保险库。步骤：①先把旧文件内容 AES-256-GCM 加密备份为 legacy-v1.enc 并解密核对；②建立密钥环与新加密库；③逐字节验证迁移结果；④最后删除旧明文 state.json。\n\n不可逆提示：迁移后旧版 App 无法再读这些笔记。删除旧明文前如果备份写入失败会自动中止，不会丢数据；迁移成功后旧备份只受本机钥保护。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showMigrate = false
                    error = null; notice = null
                    val r = PrivateRoomStore.migrateLegacy()
                    when (r) {
                        null -> notice = "旧笔记已加密迁移到保险库，旧明文已删除。"
                        "legacy_empty" -> notice = "旧版只有空状态，已清理并按新私密室处理。"
                        "legacy_delete_failed" -> error = "旧笔记已加密迁移，但旧明文文件删除失败；请点“重试清理旧明文”。"
                        else -> error = privacyErrorText(r)
                    }
                    draft = emptyList(); firstDraft = null
                    refresh += 1
                }) { Text("确认迁移") }
            },
            dismissButton = { TextButton(onClick = { showMigrate = false }) { Text("取消") } },
        )
    }

    if (showReset) {
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text("清空私密室？") },
            text = {
                Text("⚠️ 不可恢复：将删除加密库、密钥环、迁移备份与所有私密笔记、申请和审计，且会尝试删除旧版明文文件。即使记得图案也无法找回。仅在忘记图案、数据损坏或确定不要这些笔记时使用。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showReset = false
                    PrivateRoomStore.clearAll()
                    notice = "私密室已清空，可重新设置图案开启。"
                    error = null; draft = emptyList(); firstDraft = null
                    viewingDoc = null; grantedList = null; grantedRequestId = null
                    refresh += 1
                }) { Text("确认清空（不可恢复）") }
            },
            dismissButton = { TextButton(onClick = { showReset = false }) { Text("取消") } },
        )
    }

    if (showEditor) {
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editingRecord == null) "新建私密笔记" else "编辑私密笔记") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = titleDraft, onValueChange = { titleDraft = it }, label = { Text("标题（1–80 字）") }, singleLine = true)
                    OutlinedTextField(value = bodyDraft, onValueChange = { bodyDraft = it }, label = { Text("正文（最多 20000 字）") }, minLines = 4)
                    Text("仅保存在本机加密私密室，不进入云记忆/自动备份/普通导出；AI 永远看不到这里的人类本机笔记。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    error = null
                    runCatching { PrivateRoomStore.saveLocal(titleDraft, bodyDraft, editingRecord?.id) }
                        .onSuccess {
                            showEditor = false
                            editingRecord = null; titleDraft = ""; bodyDraft = ""
                            refresh += 1
                        }
                        .onFailure { error = privacyErrorText(it.message) }
                }) { Text("加密保存") }
            },
            dismissButton = { TextButton(onClick = { showEditor = false }) { Text("取消") } },
        )
    }

    pendingDelete?.let { rec ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这条笔记？") },
            text = { Text("⚠️ 不可恢复：将永久删除“${rec.title}”及其历史版本。这条是本机人类笔记，不参与 AI 授权；一旦删除，即使记得图案也无法找回。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    runCatching { PrivateRoomStore.deleteLocal(rec.id) }
                        .onSuccess { notice = "已删除“${rec.title}”。"; refresh += 1 }
                        .onFailure { error = privacyErrorText(it.message) }
                }) { Text("确认永久删除") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }

    viewingDoc?.let { doc ->
        AlertDialog(
            onDismissRequest = { viewingDoc = null },
            title = { Text(doc.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(doc.body)
                    Text("版本 ${doc.version} · 仅在解锁期间显示；锁定后从内存清除。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { viewingDoc = null }) { Text("关闭并清除显示") } },
        )
    }
}

@Composable
private fun PatternPad(pattern: List<Int>, onToggle: (List<Int>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in 0 until 3) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (col in 0 until 3) {
                    val idx = row * 3 + col + 1
                    val order = pattern.indexOf(idx)
                    FilterChip(
                        selected = order >= 0,
                        onClick = {
                            onToggle(
                                when {
                                    order >= 0 -> pattern.filterNot { it == idx }
                                    pattern.size >= 9 -> pattern
                                    else -> pattern + idx
                                }
                            )
                        },
                        label = { Text(if (order >= 0) "${order + 1}" else idx.toString()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PatternSummary(pattern: List<Int>) {
    Text(
        if (pattern.isEmpty()) "尚未点选图案" else "已点 ${pattern.size} 个点：${pattern.joinToString(" → ")}",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun PatternSetupCard(
    draft: List<Int>,
    onToggle: (List<Int>) -> Unit,
    onConfirm: (List<Int>) -> Unit,
    onCancel: (() -> Unit)?,
) {
    var first by remember { mutableStateOf<List<Int>?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("为迁移后的私密室设置解锁图案", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("旧数据没有图案。请设置至少 4 个点的新图案；忘记图案无法恢复笔记。")
            PatternPad(draft, onToggle)
            PatternSummary(draft)
            msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (draft.size >= 4) {
                if (first == null) {
                    Button(onClick = { first = draft; onToggle(emptyList()); msg = null }) { Text("下一步：再点一次") }
                } else {
                    Text("请按同样顺序再点一次确认")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (first == draft) { msg = null; first = null; onConfirm(draft) }
                            else { msg = "两次图案不一致，请重新设置。"; first = null; onToggle(emptyList()) }
                        }) { Text("确认并设置") }
                        TextButton(onClick = { first = null; onToggle(emptyList()); msg = null }) { Text("重新开始") }
                    }
                }
            }
            if (onCancel != null) TextButton(onClick = onCancel) { Text("取消") }
        }
    }
}

@Composable
private fun NoticeCard(text: String, isError: Boolean = false) {
    Card(Modifier.fillMaxWidth()) {
        Text(
            text,
            modifier = Modifier.padding(14.dp),
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private fun statusLabel(status: PrivateRoomAccessStatus): String = when (status) {
    PrivateRoomAccessStatus.PENDING -> "待助手处理"
    PrivateRoomAccessStatus.APPROVED -> "已批准（只读限时）"
    PrivateRoomAccessStatus.DENIED -> "已拒绝"
    PrivateRoomAccessStatus.REVOKED -> "已撤销"
    PrivateRoomAccessStatus.EXPIRED -> "已过期"
}

private fun privacyErrorText(code: String?): String = when (code) {
    null, "" -> "操作未完成，请重试。"
    "room_locked" -> "私密室已锁定或超时，请重新解锁。"
    "assistant_tools_disabled" -> "尚未为该助手开启私密室工具，请先在上方打开开关。"
    "not_configured", "not_initialized" -> "私密室尚未开启或未加载。"
    "invalid_pattern" -> "图案至少要有 4 个点（且不能超过 9 个）。"
    "already_initialized" -> "私密室已存在；如需重置请先清空。"
    "already_has_pattern" -> "已经设置过图案。"
    "legacy_corrupt" -> "旧版明文数据无法解析，迁移已中止，旧文件未删除。请先备份该文件再决定是否清空。"
    "legacy_conflict" -> "检测到新旧数据同时存在，迁移已中止；请勿手动覆盖，先备份后核对。"
    "legacy_missing" -> "没有找到旧版明文数据。"
    "legacy_backup_failed" -> "加密备份写入或校验失败，迁移已中止，旧明文未删除。请检查存储空间后重试。"
    "legacy_verify_failed" -> "迁移后读回校验不一致，已回滚；旧明文未删除。"
    "legacy_delete_failed" -> "旧明文删除失败；加密迁移已完成，请重试清理旧明文。"
    "legacy_pending" -> "还有旧明文待清理，请先完成清理。"
    "legacy_empty" -> "旧数据为空，已清理。"
    "vault_corrupt" -> "加密库已损坏。可尝试重试；如仍失败，请从备份恢复或清空重建（不可恢复）。"
    "security_corrupt" -> "安全元数据损坏。为保护数据不会自动重置；请重试或清空重建（不可恢复）。"
    "vault_missing" -> "加密库文件缺失，无法解锁。"
    "keyring_corrupt" -> "密钥环损坏，无法用当前设备密钥解开加密库。"
    "device_key_lost" -> "设备 Keystore 密钥丢失（可能被清除或换了设备），无法解密。"
    "invalid_title" -> "标题不能为空（1–80 字）。"
    "title_too_long" -> "标题最长 80 字。"
    "body_too_long" -> "正文最长 20000 字。"
    "record_limit" -> "本机笔记数量已达上限。"
    "record_not_found" -> "记录不存在或已被删除。"
    "request_not_found" -> "申请不存在。"
    "request_expired" -> "申请已过期，请重新发起。"
    "request_stale", "grant_stale" -> "记录版本已变化或被删除，请重新发起申请。"
    "grant_expired" -> "许可已过期，请重新发起申请。"
    "access_not_approved" -> "该申请尚未被助手批准。"
    "outside_scope", "invalid_subset" -> "读取超出助手明确批准的子集。"
    "record_missing" -> "记录已不存在。"
    "invalid_purpose" -> "请填写申请用途（最多 200 字）。"
    "invalid_ttl" -> "限时时长不合法（60–900 秒）。"
    "too_many_requests" -> "该助手未处理/有效的申请太多，请先撤销旧申请。"
    "too_many_records" -> "一次最多选择 20 条记录。"
    "no_records" -> "该助手名下还没有记录，无法发起申请。请让它在私密室解锁且已开启工具时先写入自己的笔记。"
    "invalid_assistant" -> "助手不存在。"
    "invalid_auto_lock" -> "自动锁定时长不合法。"
    "invalid_scope", "explicit_scope_required", "empty_subset" -> "批准必须明确选择记录子集；拒绝时不能带记录。"
    "invalid_state" -> "当前状态不允许该操作。"
    "operation_failed", "migration_failed", "unlock_failed" -> "操作失败，请重试。"
    else -> "操作未完成（错误码：$code）。"
}
