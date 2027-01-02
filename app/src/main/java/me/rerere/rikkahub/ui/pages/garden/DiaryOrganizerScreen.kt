package me.rerere.rikkahub.ui.pages.garden

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.garden.DiaryGenerationMeta
import me.rerere.rikkahub.data.garden.DiaryGenerationException
import me.rerere.rikkahub.data.garden.DiaryOrganizer
import me.rerere.rikkahub.data.garden.DiaryProgress
import me.rerere.rikkahub.data.garden.DiarySourceSnapshot
import me.rerere.rikkahub.data.garden.GardenEntry
import me.rerere.rikkahub.data.garden.GardenStore
import me.rerere.rikkahub.data.garden.GeneratedDiary
import org.koin.compose.koinInject
import kotlin.uuid.Uuid
import me.rerere.rikkahub.ui.components.ai.AssistantScopeLabel
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

internal fun gardenWeekdayCn(date: LocalDate): String =
    listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[date.dayOfWeek.value - 1]

internal fun gardenDateLabel(date: LocalDate): String = "${date.monthValue}月${date.dayOfMonth}日"

/** 组织页里的一篇待审草稿：标题/正文可改，来源与批次保持这次生成的真实记录。 */
private data class OrganizerDraft(
    val title: String,
    val body: String,
    val result: GeneratedDiary,
)

/**
 * 「整理今天 / 整理这一天」的手动整理页。
 *
 * 流程：清点来源 → 用户点「开始整理」→ 分块摘要 → 成文 → 预览、可改 → 用户点「保存为日记」才落库。
 * 不自动调用：只有本页的「开始整理 / 再试一次」会调用模型。
 */
@Composable
internal fun DiaryOrganizerScreen(
    assistantId: Uuid,
    date: LocalDate,
    focusEntry: GardenEntry?,
    onDismiss: () -> Unit,
    onSaved: (GardenEntry) -> Unit,
) {
    val context = LocalContext.current
    val settingsStore: SettingsStore = koinInject()
    val providerManager: ProviderManager = koinInject()
    val usageRecorder: UsageRecorder = koinInject()
    val messageNodeDAO: MessageNodeDAO = koinInject()
    val conversationDAO: ConversationDAO = koinInject()
    val settings by settingsStore.settingsFlow.collectAsState()
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<DiarySourceSnapshot?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var scanTick by remember { mutableStateOf(0) }

    var generating by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<DiaryProgress?>(null) }
    var draft by remember { mutableStateOf<OrganizerDraft?>(null) }
    var attemptError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showRegenerateConfirm by remember { mutableStateOf(false) }

    // 进入页面先数一遍来源（只读本地数据库，不调用模型）。
    LaunchedEffect(date, scanTick) {
        scanning = true
        scanError = null
        try {
            snapshot = DiaryOrganizer.collectSources(
                context = context.applicationContext,
                assistantId = assistantId,
                messageNodeDAO = messageNodeDAO,
                conversationDAO = conversationDAO,
                date = date,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            scanError = "读取这一天的聊天记录时出错：${DiaryOrganizer.friendlyModelError(t)}"
        } finally {
            scanning = false
        }
    }

    fun stopGeneration() {
        if (!generating || stopping) return
        stopping = true
        job?.cancel()
    }

    fun begin() {
        if (generating || saving) return
        saveError = null
        attemptError = null
        draft = null
        progress = null
        stopping = false
        generating = true
        job = scope.launch {
            try {
                // 开始前重新读一遍：让来源尽量贴近此刻（私密标记、时间锁、阅读状态都最新）。
                val fresh = try {
                    DiaryOrganizer.collectSources(
                        context = context.applicationContext,
                        assistantId = assistantId,
                        messageNodeDAO = messageNodeDAO,
                        conversationDAO = conversationDAO,
                        date = date,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    throw DiaryGenerationException("读取这一天的聊天记录时出错：${DiaryOrganizer.friendlyModelError(t)}")
                }
                snapshot = fresh
                // 只有旧稿仍在本日可读集合里（没被删、没被锁、没被标私密/不参与回忆）才围绕它重写。
                val focusId = focusEntry?.id?.takeIf { id -> fresh.diaries.any { it.id == id } }
                val result = DiaryOrganizer.generate(
                    settings = settings,
                    assistantId = assistantId,
                    providerManager = providerManager,
                    usageRecorder = usageRecorder,
                    snapshot = fresh,
                    focusDiaryId = focusId,
                    onProgress = { progress = it },
                    onPartialDraft = { partial ->
                        draft = OrganizerDraft(
                            title = partial.title,
                            body = partial.body,
                            result = partial,
                        )
                    },
                )
                draft = OrganizerDraft(title = result.title, body = result.body, result = result)
            } catch (e: CancellationException) {
                attemptError = if (draft == null) {
                    "已停止整理，这次没有生成内容。"
                } else {
                    "已停止生成。分段小结已保留，可以继续编辑后保存，或再试一次。"
                }
            } catch (e: DiaryGenerationException) {
                attemptError = e.userMessage
            } catch (t: Throwable) {
                attemptError = "整理没有完成：${DiaryOrganizer.friendlyModelError(t)}"
            } finally {
                generating = false
                stopping = false
                progress = null
                job = null
            }
        }
    }

    fun saveDraft() {
        val current = draft ?: return
        if (saving) return
        val title = current.title.trim()
        val body = current.body.trim()
        if (body.isBlank()) {
            saveError = "正文还是空的，不能保存空日记。"
            return
        }
        saveError = null
        saving = true
        // 以用户点保存的时刻作为最终保存时间；批次与来源保持这次生成的真实记录。
        val meta: DiaryGenerationMeta = current.result
            .copy(generatedAt = System.currentTimeMillis())
            .toMeta()
        val targetDate = current.result.targetDate.ifBlank { date.toString() }
        scope.launch {
            val saved = try {
                withContext(Dispatchers.IO) {
                    GardenStore.addDiary(
                        context = context.applicationContext,
                        assistantId = assistantId,
                        targetDate = targetDate,
                        title = title,
                        body = body,
                        author = "她",
                        generation = meta,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                null
            }
            saving = false
            if (saved != null) {
                onSaved(saved)
            } else {
                saveError = "没能写进日记本：正文为空或本地写入失败。草稿还在，可以再保存一次。"
            }
        }
    }

    fun requestRegenerate() {
        if (generating || saving) return
        if (draft != null) showRegenerateConfirm = true else begin()
    }

    fun requestDiscard() {
        if (saving) return
        if (draft != null) showDiscardConfirm = true else onDismiss()
    }

    fun handleBack() {
        when {
            generating -> stopGeneration()
            saving -> Unit
            draft != null -> showDiscardConfirm = true
            else -> onDismiss()
        }
    }

    BackHandler { handleBack() }

    val currentDraft = draft
    val currentSnapshot = snapshot
    val isToday = date == LocalDate.now()
    val screenTitle = when {
        generating -> "整理中…"
        currentDraft != null -> if (currentDraft.result.partial) "保留的草稿" else "看看这篇日记"
        isToday -> "整理今天"
        else -> "整理这一天"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(GardenBgTop, GardenBgBottom)))
            .statusBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            OrganizerTopBar(title = screenTitle, onBack = { handleBack() })
            AssistantScopeLabel(assistantId = assistantId, label = "正在整理")

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(8.dp))
                when {
                    scanning -> OrganizerScanningCard()
                    currentSnapshot == null -> OrganizerScanErrorCard(
                        message = scanError ?: "读取失败，请再试一次。",
                        onRetry = { scanTick += 1 },
                        onBack = onDismiss,
                    )
                    generating -> OrganizerGeneratingContent(
                        date = date,
                        progress = progress,
                        partial = currentDraft,
                        stopping = stopping,
                        onStop = { stopGeneration() },
                    )
                    currentDraft != null -> OrganizerReviewContent(
                        date = date,
                        draft = currentDraft,
                        attemptError = attemptError,
                        saving = saving,
                        saveError = saveError,
                        onTitleChange = { value ->
                            draft = draft?.copy(title = value.take(80))
                        },
                        onBodyChange = { value ->
                            draft = draft?.copy(body = value.take(60_000))
                        },
                        onSave = { saveDraft() },
                        onRetry = { requestRegenerate() },
                        onDiscard = { requestDiscard() },
                    )
                    else -> OrganizerOverviewContent(
                        date = date,
                        assistantId = assistantId,
                        snapshot = currentSnapshot,
                        focusEntry = focusEntry,
                        attemptError = attemptError,
                        settings = settings,
                        onBegin = { begin() },
                    )
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }

    if (showDiscardConfirm) {
        val partial = draft?.result?.partial == true
        MoonlightAlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            title = { Text("放弃这篇草稿？", color = GardenInk) },
            text = {
                Text(
                    if (partial) {
                        "还没保存。放弃后这次保留的分段小结不会留下，已有日记不受影响。"
                    } else {
                        "还没保存。放弃后这篇草稿不会留下，已有日记不受影响。"
                    },
                    color = GardenMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    showDiscardConfirm = false
                    onDismiss()
                }) { Text("放弃", color = Color(0xFFC96A6A)) }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showDiscardConfirm = false }) { Text("继续写", color = GardenMuted) }
            },
        )
    }

    if (showRegenerateConfirm) {
        MoonlightAlertDialog(
            onDismissRequest = { showRegenerateConfirm = false },
            title = { Text("重新整理？", color = GardenInk) },
            text = {
                Text(
                    "会重新读取聊天并换一个新批次；当前草稿不会保存，已有日记不受影响。",
                    color = GardenMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    showRegenerateConfirm = false
                    begin()
                }) { Text("重新整理", color = MoonPurpleDeep) }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showRegenerateConfirm = false }) { Text("算了", color = GardenMuted) }
            },
        )
    }
}

@Composable
private fun OrganizerTopBar(title: String, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "返回",
            fontSize = 14.sp,
            color = GardenMuted,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onBack)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.weight(1f))
        // 与左侧「返回」占位对称，让标题视觉居中。
        Spacer(Modifier.width(44.dp))
    }
}

@Composable
private fun OrganizerScanningCard() {
    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MoonlightCircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "正在数这一天的聊天记录…",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = GardenInk,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "只读本机数据库，不会调用模型。私密会话会在读取内容之前就跳过。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
    }
}

@Composable
private fun OrganizerScanErrorCard(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    GlassCard {
        Text(
            text = "这一天的聊天没能读出来",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(4.dp))
        Text(text = message, fontSize = 12.sp, lineHeight = 19.sp, color = GardenMuted)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OrganizerPillButton(
                text = "再试一次",
                onClick = onRetry,
                modifier = Modifier.weight(1f),
                primary = true,
            )
            OrganizerPillButton(
                text = "先回去",
                onClick = onBack,
                modifier = Modifier.weight(1f),
                primary = false,
            )
        }
    }
}

@Composable
private fun OrganizerOverviewContent(
    date: LocalDate,
    assistantId: Uuid,
    snapshot: DiarySourceSnapshot,
    focusEntry: GardenEntry?,
    attemptError: String?,
    settings: me.rerere.rikkahub.data.datastore.Settings,
    onBegin: () -> Unit,
) {
    val model = settings.getCurrentChatModel()
    val provider = model?.findProvider(settings.providers)
    val assistantName = settings.getAssistantById(assistantId)?.name?.trim()?.ifBlank { "先生" } ?: "先生"
    val plannedChunks = remember(snapshot, assistantName) {
        DiaryOrganizer.buildChunkPrompts(snapshot, assistantName).size
    }
    val focusValid = focusEntry != null && snapshot.diaries.any { it.id == focusEntry.id }
    val modelError = when {
        model == null -> "还没有可用的聊天模型。请先到设置里选一个模型，再回来整理。"
        provider == null -> "找不到当前模型所属的供应商配置，请到设置里检查一下。"
        else -> null
    }
    val canStart = snapshot.canGenerate && modelError == null
    val isToday = date == LocalDate.now()
    val titles = snapshot.messages.map { it.conversationTitle }.distinct()
    val skipped = buildList {
        if (snapshot.skippedPrivateConversations > 0) add("私密会话 ${snapshot.skippedPrivateConversations} 个")
        if (snapshot.skippedPrivateDiaries > 0) add("私密日记 ${snapshot.skippedPrivateDiaries} 篇")
        if (snapshot.skippedLockedDiaries > 0) add("时间锁未到的日记 ${snapshot.skippedLockedDiaries} 篇")
        if (snapshot.skippedExcludedDiaries > 0) add("不参与回忆的日记 ${snapshot.skippedExcludedDiaries} 篇")
    }

    GlassCard {
        Text(
            text = if (isToday) "把今天的聊天整理成日记" else "把 ${gardenDateLabel(date)} 的聊天整理成日记",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = "只读这一天的聊天：私密会话、时间锁未到的日记和标了「不参与回忆」的日记都会跳过。整理结果先作为草稿给你看，确认后才保存成一篇新日记；不会覆盖已有手写稿或旧整理稿。",
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = GardenMuted,
        )
        if (focusValid && focusEntry != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "这次围绕《${focusEntry.title.ifBlank { "未命名旧稿" }}》重新整理；旧稿保留不动。",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = MoonPurpleDeep,
            )
        }
        if (focusEntry != null && !focusValid) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "这篇旧稿这次不能作为参考（私密、时间锁未到或标了「不参与回忆」）；会按当天聊天新整理一篇，旧稿保留不动。",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = Color(0xFFB07A3A),
            )
        }
    }

    if (attemptError != null) {
        GlassCard {
            Text(
                text = "上次没有写成日记",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFB07A3A),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = attemptError,
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = Color(0xFF6F5A45),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "没有保存任何空日记或半成品。可以点下面的按钮再试一次。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
    }

    GlassCard {
        Text(
            text = "这一天的聊天",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(5.dp))
        if (snapshot.canGenerate) {
            Text(
                text = "可整理 ${snapshot.messages.size} 条消息 · ${snapshot.conversationCount} 个会话",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = GardenInk,
            )
            if (titles.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "来源会话：" + titles.take(3).joinToString("、") { "《${it.ifBlank { "未命名会话" }}》" } +
                        if (titles.size > 3) " 等 ${titles.size} 个" else "",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = GardenMuted,
                )
            }
        } else {
            Text(
                text = "这一天没有可整理的聊天记录",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = GardenInk,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "当前日期还没有你或助手的对话。可以换一天，或聊几句再回来。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
        if (skipped.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            Text(
                text = "已跳过：" + skipped.joinToString(" · "),
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = "当天可读的日记：${snapshot.diaries.size} 篇（已解锁、未标「不参与回忆」），会作为这次整理的参考。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
        if (snapshot.diaries.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = snapshot.diaries.take(3).joinToString("、") { "《${it.title.ifBlank { "未命名日记" }}》" } +
                    if (snapshot.diaries.size > 3) " 等 ${snapshot.diaries.size} 篇" else "",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
    }

    GlassCard {
        Text(
            text = "模型与调用",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(5.dp))
        if (model == null) {
            Text(
                text = "还没有可用的聊天模型。请先到设置里选一个模型，再回来整理。",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = Color(0xFFC96A6A),
            )
        } else {
            Text(
                text = "模型：${model.displayName.trim().ifBlank { model.modelId }}",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = GardenInk,
            )
            if (provider == null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "找不到这个模型所属的供应商配置，请到设置里检查一下。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = Color(0xFFC96A6A),
                )
            }
            if (snapshot.canGenerate) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "预计调用模型 ${plannedChunks + 1} 次：分段摘要 $plannedChunks 次 + 成文 1 次。会产生少量模型用量。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = GardenMuted,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = "只在你点下面按钮时调用模型；不会自动写入云记忆，也不会在后台定时整理。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
    }

    Spacer(Modifier.height(4.dp))
    OrganizerPillButton(
        text = when {
            attemptError != null -> "再试一次"
            isToday -> "开始整理今天"
            else -> "开始整理这一天"
        },
        onClick = onBegin,
        modifier = Modifier.fillMaxWidth(),
        enabled = canStart,
        primary = true,
    )
    if (!canStart) {
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (modelError != null) "解决上面的模型问题后就能开始。" else "这一天没有可整理的聊天，先不生成。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun OrganizerGeneratingContent(
    date: LocalDate,
    progress: DiaryProgress?,
    partial: OrganizerDraft?,
    stopping: Boolean,
    onStop: () -> Unit,
) {
    val progressText = when {
        progress == null -> "正在重新清点这一天的聊天记录，马上开始。"
        progress.stage == DiaryProgress.Stage.CHUNK_SUMMARY ->
            "正在读第 ${progress.chunkIndex}/${progress.chunkCount} 段聊天 · 第 ${progress.callIndex}/${progress.totalCalls} 次模型调用"
        else -> "正在把这一天写成日记 · 第 ${progress.callIndex}/${progress.totalCalls} 次模型调用"
    }

    GlassCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MoonlightCircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "正在整理 ${gardenDateLabel(date)} 的聊天…",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = GardenInk,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = progressText,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = GardenMuted,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "先分块读聊天，再合成一篇日记；完成后不会直接保存，会先停下来让你看草稿。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
    }

    if (partial != null && partial.body.isNotBlank()) {
        GlassCard {
            Text(
                text = "已经拿到的分段小结",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = GardenInk,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "先保留在这里。就算现在停止，它也会成为可编辑、可保存的草稿，不会丢；如果一段都没完成，则不会留下半成品。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = partial.body,
                fontSize = 12.sp,
                lineHeight = 20.sp,
                color = GardenInk.copy(alpha = 0.86f),
            )
        }
    }

    Spacer(Modifier.height(4.dp))
    OrganizerPillButton(
        text = if (stopping) "正在停止…" else "停止生成",
        onClick = onStop,
        modifier = Modifier.fillMaxWidth(),
        enabled = !stopping,
        primary = false,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "停止后，已拿到的分段小结会保留为可编辑草稿；点左上角返回也会先停止这次生成。",
        fontSize = 11.sp,
        lineHeight = 17.sp,
        color = GardenMuted,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun OrganizerReviewContent(
    date: LocalDate,
    draft: OrganizerDraft,
    attemptError: String?,
    saving: Boolean,
    saveError: String?,
    onTitleChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
) {
    val result = draft.result
    val targetDate = result.targetDate.ifBlank { date.toString() }

    if (result.partial) {
        GlassCard {
            Text(
                text = "这是一份保留的草稿",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFB07A3A),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = attemptError
                    ?: "上次整理在成文前中断，保留的是分段小结，还不是完整日记。",
                fontSize = 12.sp,
                lineHeight = 19.sp,
                color = Color(0xFF6F5A45),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "你可以继续编辑后保存（会如实标记为未完成草稿），或点「再试一次」重新整理。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
    } else {
        Text(
            text = "草稿还没有保存。确认后会新增一篇日记，归属 ${gardenDateLabel(date)}${
                if (date == LocalDate.now()) "（今天）" else ""
            }；已有手写稿和旧整理稿都不会被覆盖。",
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = GardenMuted,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    Spacer(Modifier.height(10.dp))
    OrganizerGlassField {
        BasicTextField(
            value = draft.title,
            onValueChange = onTitleChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = TextStyle(
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                color = GardenInk,
            ),
            cursorBrush = SolidColor(MoonPurpleDeep),
            decorationBox = { inner ->
                if (draft.title.isEmpty()) {
                    Text(
                        text = "标题",
                        fontSize = 17.sp,
                        color = GardenMuted.copy(alpha = 0.6f),
                    )
                }
                inner()
            },
        )
    }

    Spacer(Modifier.height(10.dp))
    OrganizerGlassField(verticalPadding = 14.dp) {
        Box(modifier = Modifier.heightIn(min = 260.dp)) {
            BasicTextField(
                value = draft.body,
                onValueChange = onBodyChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp),
                textStyle = TextStyle(
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = GardenInk,
                ),
                cursorBrush = SolidColor(MoonPurpleDeep),
                decorationBox = { inner ->
                    if (draft.body.isEmpty()) {
                        Text(
                            text = "日记正文（不能为空）",
                            fontSize = 15.sp,
                            color = GardenMuted.copy(alpha = 0.55f),
                        )
                    }
                    inner()
                },
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (result.partial) {
            Text(
                text = "未完成草稿",
                fontSize = 10.sp,
                color = Color(0xFFB07A3A),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x1FB07A3A))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            text = "${draft.body.length} 字",
            fontSize = 11.sp,
            color = GardenMuted.copy(alpha = 0.8f),
        )
    }

    Spacer(Modifier.height(10.dp))
    GlassCard {
        Text(
            text = if (result.partial) "草稿来路（未完成）" else "这篇草稿的来路",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = GardenInk,
        )
        Spacer(Modifier.height(4.dp))
        val finalCalls = if (result.partial) 0 else 1
        Text(
            text = "归属日期 $targetDate · 读取 ${result.messageCount} 条消息 / ${result.conversationCount} 个会话 · 参考 ${result.referencedDiaryIds.size} 篇日记",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
        if (result.sourceConversations.isNotEmpty()) {
            Text(
                text = "来源会话：" + result.sourceConversations.joinToString("；") { item ->
                    "《${item.title.ifBlank { "未命名会话" }}》${item.messageCount} 条"
                },
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
        Text(
            text = "模型 ${result.modelName.ifBlank { result.modelId }.ifBlank { "未记录" }} · 模型调用 ${result.callCount} 次（分段摘要 ${result.chunkCount} 次 + 成文 $finalCalls 次）",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
        if (result.focusDiaryId.isNotBlank()) {
            Text(
                text = "这次是在旧稿的基础上重新整理；旧稿仍保留在花园里。",
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = GardenMuted,
            )
        }
        Text(
            text = "批次 ${result.batchId.ifBlank { "（未记录）" }}",
            fontSize = 10.sp,
            lineHeight = 16.sp,
            color = GardenMuted.copy(alpha = 0.85f),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "确认保存后，会把来源会话 id、消息 id、生成批次、目标日期与模型信息一起记在这篇日记里；不会写入云记忆。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = GardenMuted,
        )
    }

    if (saveError != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = saveError,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            color = Color(0xFFC96A6A),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    if (draft.body.isBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = "正文为空，还不能保存。",
            fontSize = 12.sp,
            color = Color(0xFFC96A6A),
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OrganizerPillButton(
            text = when {
                saving -> "保存中…"
                result.partial -> "保存草稿为日记"
                else -> "保存为日记"
            },
            onClick = onSave,
            modifier = Modifier.weight(1f),
            enabled = !saving && draft.body.isNotBlank(),
            primary = true,
        )
        OrganizerPillButton(
            text = "再试一次",
            onClick = onRetry,
            modifier = Modifier.weight(1f),
            enabled = !saving,
            primary = false,
        )
    }
    Spacer(Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "放弃这篇草稿",
            fontSize = 12.sp,
            color = GardenMuted,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = !saving, onClick = onDiscard)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
internal fun OrganizerPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    val bgModifier = when {
        primary && enabled -> Modifier.background(Brush.verticalGradient(listOf(MoonPurple, MoonPurpleDeep)))
        primary -> Modifier.background(MoonPurple.copy(alpha = 0.35f))
        else -> Modifier
            .background(Color.White.copy(alpha = 0.8f))
            .border(1.dp, GlassStroke, RoundedCornerShape(16.dp))
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .then(bgModifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = when {
                primary && enabled -> Color.White
                primary -> Color.White.copy(alpha = 0.75f)
                enabled -> MoonPurpleDeep
                else -> GardenMuted.copy(alpha = 0.6f)
            },
        )
    }
}

/** 与 GardenEditor 同风格的玻璃输入框。 */
@Composable
private fun OrganizerGlassField(
    verticalPadding: Dp = 12.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(GlassFill)
            .border(1.dp, GlassStroke, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp)
            .padding(vertical = verticalPadding),
    ) {
        content()
    }
}
