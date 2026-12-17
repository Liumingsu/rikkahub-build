package me.rerere.rikkahub.ui.pages.screen

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Modality
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.screen.ScreenCaptureBus
import me.rerere.rikkahub.data.screen.ScreenCaptureEvent
import me.rerere.rikkahub.data.screen.ScreenCaptureService
import me.rerere.rikkahub.data.screen.ScreenTogetherRecord
import me.rerere.rikkahub.data.screen.ScreenTogetherStore
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.utils.ImageUtils
import org.koin.compose.koinInject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

private enum class TogetherPhase {
    Choose,
    Encoding,
    Capturing,
    Preview,
    Sending,
    Waiting,
    Replied,
    Failed,
}

private data class MemorySaveOutcome(
    val saved: Boolean,
    val message: String,
)

/**
 * 「一起看屏幕」弹窗。
 *
 * 入口由主窗口接：在 ChatPage 里把通话页的「看一眼」指向本弹窗，或在聊天页的附件面板加一项。
 * 它本身不依赖页面、导航或数据库：截到的图存 filesDir/screen/captures，状态存 filesDir/screen/state.json，
 * 看完的一帧作为普通用户消息（文字 + 图片）发进当前会话，回复走 ChatService 的正常链路。
 *
 * @param conversationId 当前会话；保存总结时写这个会话当前助手的记忆。
 */
@Composable
fun ScreenTogetherDialog(
    conversationId: Uuid,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val settingsStore: SettingsStore = koinInject()
    val memoryRepository: MemoryRepository = koinInject()
    val chatService: ChatService = koinInject()
    val store = remember { ScreenTogetherStore(context.applicationContext) }
    val scope = rememberCoroutineScope()

    var phase by remember { mutableStateOf(TogetherPhase.Choose) }
    var checkingModel by remember { mutableStateOf(true) }
    var modelIssue by remember { mutableStateOf<String?>(null) }
    var assistantName by remember { mutableStateOf("助手") }
    var history by remember { mutableStateOf<List<ScreenTogetherRecord>>(emptyList()) }
    var imageRelativePath by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var requestId by remember { mutableStateOf("") }
    var sendStartedAt by remember { mutableStateOf(0L) }
    var assistantReply by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var currentRecordId by remember { mutableStateOf<String?>(null) }
    var savedMemoryNote by remember { mutableStateOf<String?>(null) }
    var savingMemory by remember { mutableStateOf(false) }
    var sendAttempt by remember { mutableStateOf(0) }

    val captureAvailable = remember { ScreenCaptureService.isAvailable(context) }

    /** 把界面拉回选图第一步，用于「换一张」/「再看一张」。 */
    fun resetForNewImage() {
        sendAttempt++
        imageRelativePath = null
        assistantReply = ""
        summary = ""
        savedMemoryNote = null
        currentRecordId = null
        errorMessage = null
        requestId = ""
        phase = TogetherPhase.Choose
    }

    LaunchedEffect(conversationId) {
        checkingModel = true
        try {
            val settings = settingsStore.awaitLoaded()
            val conversation = chatService.getConversation(conversationId)
            if (conversation != null) {
                assistantName = settings.getAssistantOf(conversation).name.ifBlank { "助手" }
            }
            history = withContext(Dispatchers.IO) { store.load().records }
            modelIssue = visionIssue(settingsStore, chatService, conversationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            modelIssue = "读取当前会话失败了，关掉窗口再试一次。"
        } finally {
            checkingModel = false
        }
    }

    // 系统授权弹窗回来：授权成功就启动前台截屏服务，5 秒后截一帧
    val projectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val id = Uuid.random().toString()
            requestId = id
            ScreenCaptureBus.clear()
            val started = ScreenCaptureService.start(context, result.resultCode, data, id)
            if (started) {
                phase = TogetherPhase.Capturing
                errorMessage = null
            } else {
                requestId = ""
                errorMessage = "没能开始截屏。可以先试试从相册选一张截图。"
            }
        } else {
            errorMessage = "没有拿到录屏授权。可以再试一次，或从相册选一张截图。"
        }
    }

    // 相册选一张现成截图：复制进应用自己的小存档，避免外部 Uri 权限过期
    val pickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        phase = TogetherPhase.Encoding
        errorMessage = null
        scope.launch {
            val relative = try {
                withContext(Dispatchers.IO) { encodePickedImage(context, uri, store) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (relative == null) {
                phase = TogetherPhase.Choose
                errorMessage = "这张图打不开，换一张试试。"
            } else {
                imageRelativePath = relative
                assistantReply = ""
                summary = ""
                savedMemoryNote = null
                currentRecordId = null
                phase = TogetherPhase.Preview
            }
        }
    }

    val launchProjection: () -> Unit = {
        errorMessage = null
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            errorMessage = "这个设备不支持录屏，请从相册选一张截图。"
        } else {
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        }
    }

    // 前台截屏服务的结果；只认本次请求的 requestId
    LaunchedEffect(Unit) {
        ScreenCaptureBus.event.collect { event ->
            if (event == null) return@collect
            val currentRequest = requestId
            if (currentRequest.isEmpty() || event.requestId != currentRequest) return@collect
            requestId = ""
            ScreenCaptureBus.clear()
            when (event) {
                is ScreenCaptureEvent.Success -> {
                    imageRelativePath = event.relativePath
                    assistantReply = ""
                    summary = ""
                    savedMemoryNote = null
                    currentRecordId = null
                    errorMessage = null
                    phase = TogetherPhase.Preview
                }

                is ScreenCaptureEvent.Failure -> {
                    phase = TogetherPhase.Choose
                    errorMessage = event.message
                }
            }
        }
    }

    // 服务自己的超时是 12 秒；界面再多等一会儿，没人回话就允许重来
    LaunchedEffect(phase, requestId) {
        if (phase == TogetherPhase.Capturing) {
            delay(CAPTURE_WAIT_TIMEOUT_MS)
            if (phase == TogetherPhase.Capturing) {
                requestId = ""
                phase = TogetherPhase.Choose
                errorMessage = "没有等到画面。可以再试一次，或者从相册选一张截图。"
            }
        }
    }

    // 等回复时同时盯着 ChatService 的错误（没网络、没 key、模型报错等）
    LaunchedEffect(phase, sendStartedAt, conversationId) {
        if (phase != TogetherPhase.Waiting) return@LaunchedEffect
        val startedAt = sendStartedAt
        chatService.errors.collect { errors ->
            val error = errors.lastOrNull {
                it.conversationId == conversationId && it.timestamp >= startedAt
            }
            if (error != null && phase == TogetherPhase.Waiting) {
                phase = TogetherPhase.Failed
                errorMessage = errorMessageFor(error)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { ScreenCaptureBus.clear() }
    }

    // 发送一张已经选好的图，等它回复，然后把这一屏收成一条历史记录
    val sendImage: (File) -> Unit = { file ->
        if (phase == TogetherPhase.Preview) {
            scope.launch {
                val attempt = ++sendAttempt
                val issue = try {
                    visionIssue(settingsStore, chatService, conversationId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "读取当前模型失败了，关掉窗口再试一次。"
                }
                if (attempt != sendAttempt) return@launch
                if (issue != null) {
                    errorMessage = issue
                    return@launch
                }
                val conversation = chatService.getConversation(conversationId)
                if (conversation == null) {
                    errorMessage = "这个会话还没准备好，等它加载完再试一次。"
                    return@launch
                }
                if (!file.exists()) {
                    errorMessage = "刚才那张图找不到了，请重新选一张。"
                    return@launch
                }

                val prompt = SEND_PROMPT
                val imageUrl = file.toUri().toString()
                val startedAt = System.currentTimeMillis()
                sendStartedAt = startedAt
                phase = TogetherPhase.Sending
                errorMessage = null
                try {
                    chatService.sendMessage(
                        conversationId = conversationId,
                        content = listOf(
                            UIMessagePart.Text(prompt),
                            UIMessagePart.Image(url = imageUrl),
                        ),
                        answer = true,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    phase = TogetherPhase.Preview
                    errorMessage = "消息没有发出去，请再试一次。"
                    return@launch
                }
                phase = TogetherPhase.Waiting

                val replyConversation = withTimeoutOrNull(WAIT_REPLY_TIMEOUT_MS) {
                    chatService.getConversationFlow(conversationId).first { current ->
                        hasOurExchange(current.currentMessages, prompt, imageUrl)
                    }
                }
                if (attempt != sendAttempt) return@launch
                if (phase != TogetherPhase.Waiting) return@launch
                if (replyConversation == null) {
                    phase = TogetherPhase.Failed
                    errorMessage = "等了两分钟还没等到回复。可以回聊天页看看，或稍后再试。"
                    return@launch
                }
                val error = chatService.errors.value.lastOrNull {
                    it.conversationId == conversationId && it.timestamp >= startedAt
                }
                if (error != null) {
                    phase = TogetherPhase.Failed
                    errorMessage = errorMessageFor(error)
                    return@launch
                }
                val messages = replyConversation.currentMessages
                val ourIndex = messages.indexOfLast { message ->
                    message.role == MessageRole.USER &&
                        containsOurParts(message.parts, prompt, imageUrl)
                }
                val reply = if (ourIndex >= 0) {
                    messages.drop(ourIndex + 1)
                        .firstOrNull { it.role == MessageRole.ASSISTANT && it.finishedAt != null }
                } else {
                    null
                }
                val raw = reply?.toText()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    phase = TogetherPhase.Failed
                    errorMessage = "它看了这张图，但没有说出文字。可以再试一次。"
                    return@launch
                }

                val nextSummary = makeSummary(raw)
                assistantReply = raw
                summary = nextSummary
                phase = TogetherPhase.Replied
                errorMessage = null

                val record = ScreenTogetherRecord(
                    id = Uuid.random().toString(),
                    createdAt = System.currentTimeMillis(),
                    summary = nextSummary,
                    imagePath = imageRelativePath,
                )
                val nextState = runCatching {
                    withContext(Dispatchers.IO) { store.addRecord(record) }
                }.getOrNull()
                if (nextState != null) {
                    history = nextState.records
                    if (attempt == sendAttempt) currentRecordId = record.id
                }
            }
        }
    }

    /** 把这一句总结写进当前助手记忆里的 /topics/screen-together.md。 */
    fun saveSummary() {
        val text = summary.trim()
        if (text.isEmpty()) {
            errorMessage = "先写一句总结，再存进记忆。"
            return
        }
        if (text.length > MAX_SUMMARY_LENGTH) {
            errorMessage = "总结太长了，压到 $MAX_SUMMARY_LENGTH 字以内再存。"
            return
        }
        if (savingMemory) return
        savingMemory = true
        errorMessage = null
        scope.launch {
            val outcome = try {
                saveSummaryToMemory(
                    settingsStore = settingsStore,
                    chatService = chatService,
                    memoryRepository = memoryRepository,
                    conversationId = conversationId,
                    summary = text,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MemorySaveOutcome(false, "没能写进记忆，稍后再试一次。")
            }
            savingMemory = false
            if (outcome.saved) {
                savedMemoryNote = outcome.message
                errorMessage = null
                val recordId = currentRecordId
                if (recordId != null) {
                    val nextState = runCatching {
                        withContext(Dispatchers.IO) {
                            store.markSaved(recordId, text, MEMORY_PATH)
                        }
                    }.getOrNull()
                    if (nextState != null) history = nextState.records
                }
            } else {
                errorMessage = outcome.message
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "一起看屏幕",
                                style = MaterialTheme.typography.titleLargeEmphasized,
                            )
                            Text(
                                text = "只看一帧，不会一直录屏。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onDismiss) { Text("关闭") }
                    }

                    Text(
                        text = "把你现在这一屏给${assistantName}看一眼：它会用一两句话告诉你看到了什么，看完还能留一句总结在记忆里。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    errorMessage?.let { message ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                text = message,
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }

                    when (phase) {
                        TogetherPhase.Choose -> {
                            if (checkingModel) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "正在确认当前模型能不能看图…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                modelIssue?.let { issue ->
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                    ) {
                                        Text(
                                            text = issue,
                                            modifier = Modifier.padding(12.dp),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                }
                                val canShare = modelIssue == null
                                CardGroup {
                                    item(
                                        onClick = if (canShare) {
                                            {
                                                if (captureAvailable) {
                                                    launchProjection()
                                                } else {
                                                    errorMessage = "这个版本还没接通录屏，可以先用「从相册选一张截图」。"
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                        headlineContent = { Text("截取这一屏") },
                                        supportingContent = {
                                            Text(
                                                if (captureAvailable) {
                                                    "先授权，再把手机切到想让我看的画面；${ScreenCaptureService.CAPTURE_DELAY_MS / 1000} 秒后自动截一帧"
                                                } else {
                                                    "暂时用不了录屏；可以先从相册选一张截图"
                                                }
                                            )
                                        },
                                    )
                                    item(
                                        onClick = if (canShare) {
                                            {
                                                pickerLauncher.launch(
                                                    PickVisualMediaRequest(
                                                        ActivityResultContracts.PickVisualMedia.ImageOnly
                                                    )
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        headlineContent = { Text("从相册选一张截图") },
                                        supportingContent = { Text("已经截好图时用这个，只把这一张图发给${assistantName}") },
                                    )
                                }

                                if (history.isNotEmpty()) {
                                    CardGroup(title = { Text("最近一起看过") }) {
                                        history.take(2).forEach { record ->
                                            item(
                                                headlineContent = {
                                                    Text(
                                                        text = record.summary.ifBlank { "看过一屏，还没留下总结" },
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                                supportingContent = {
                                                    Text(
                                                        historyTime(record.createdAt) +
                                                            if (record.savedToMemory) " · 已记进记忆" else ""
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        TogetherPhase.Encoding -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在整理这张图…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        TogetherPhase.Capturing -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "授权好了。",
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Text(
                                        text = "请立刻切到想让我看的画面，${ScreenCaptureService.CAPTURE_DELAY_MS / 1000} 秒后会自动截一帧；截好后切回这里看结果。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(
                                    onClick = {
                                        requestId = ""
                                        phase = TogetherPhase.Choose
                                        errorMessage = null
                                    }
                                ) {
                                    Text("先不截了")
                                }
                            }
                        }

                        TogetherPhase.Preview -> {
                            val imageFile = imageRelativePath?.let { store.fileFor(it) }
                            if (imageFile != null && imageFile.exists()) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                ) {
                                    AsyncImage(
                                        model = imageFile,
                                        contentDescription = "这一屏的画面",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 320.dp)
                                            .clip(RoundedCornerShape(20.dp)),
                                        contentScale = ContentScale.Fit,
                                    )
                                }
                                Text(
                                    text = "这一张会发给${assistantName}，并作为普通消息留在当前聊天里。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = { sendImage(imageFile) },
                                        enabled = !checkingModel && modelIssue == null,
                                    ) {
                                        Text("让${assistantName}看这张")
                                    }
                                    TextButton(onClick = { resetForNewImage() }) {
                                        Text("换一张")
                                    }
                                }
                            } else {
                                Text(
                                    text = "刚才那张图找不到了，请重新选一张。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = { resetForNewImage() }) {
                                        Text("重新选一张")
                                    }
                                }
                            }
                        }

                        TogetherPhase.Sending -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "正在把这张图发给${assistantName}…",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        TogetherPhase.Waiting -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "已经发出去了，等${assistantName}看一眼…",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                    Text(
                                        text = "你可以先关掉这个窗口，回聊天页等它回复；图已经发出去了。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onDismiss) { Text("先关掉，回聊天页看") }
                            }
                        }

                        TogetherPhase.Replied -> {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${assistantName}说",
                                        style = MaterialTheme.typography.labelLargeEmphasized,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Text(
                                        text = assistantReply.ifBlank { "（它看了这张图，但没有说出文字。）" },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }

                            val note = savedMemoryNote
                            if (note == null) {
                                OutlinedTextField(
                                    value = summary,
                                    onValueChange = { summary = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("留一句总结（可以改）") },
                                    supportingText = {
                                        Text("会记在${assistantName}的记忆里，以后聊天时它能想起来。")
                                    },
                                    minLines = 2,
                                    maxLines = 4,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = { saveSummary() },
                                        enabled = !savingMemory && summary.isNotBlank(),
                                    ) {
                                        Text(if (savingMemory) "正在记…" else "存进记忆")
                                    }
                                    TextButton(onClick = onDismiss) { Text("不存了，关闭") }
                                }
                            } else {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                ) {
                                    Text(
                                        text = note,
                                        modifier = Modifier.padding(12.dp),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(onClick = { resetForNewImage() }) {
                                        Text("再看一张")
                                    }
                                    TextButton(onClick = onDismiss) { Text("好") }
                                }
                            }
                        }

                        TogetherPhase.Failed -> {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledTonalButton(onClick = { resetForNewImage() }) {
                                    Text("再试一张")
                                }
                                TextButton(onClick = onDismiss) { Text("关闭") }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 当前会话选的模型能不能看图；能看返回 null，否则返回一句能直接给用户看的说明。 */
private suspend fun visionIssue(
    settingsStore: SettingsStore,
    chatService: ChatService,
    conversationId: Uuid,
): String? {
    val settings = settingsStore.awaitLoaded()
    val conversation = chatService.getConversation(conversationId)
        ?: return "这个会话还没准备好，等它加载完再试一次。"
    val model = settings.getChatModelOf(conversation)
        ?: return "这个会话还没选模型，回聊天页选一个能看图的模型再来。"
    val name = model.displayName.ifBlank { model.modelId.ifBlank { "当前模型" } }
    if (Modality.IMAGE !in model.inputModalities) {
        return "当前模型「$name」看不了图片。先换一个能看图的模型，再回来试。"
    }
    return null
}

/** 把相册里的图缩到最长边 1600 并压成 JPEG，存进应用自己的小存档。 */
private fun encodePickedImage(
    context: Context,
    uri: Uri,
    store: ScreenTogetherStore,
): String? {
    val bitmap = ImageUtils.loadOptimizedBitmap(context, uri, MAX_CAPTURE_SIDE) ?: return null
    return try {
        val scaled = scaleDown(bitmap, MAX_CAPTURE_SIDE)
        try {
            val bytes = ByteArrayOutputStream().use { output ->
                if (scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                    output.toByteArray()
                } else {
                    null
                }
            }
            bytes?.let { store.saveCapture("picked", it) }?.let { store.relativePathOf(it) }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    } finally {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
    val longest = maxOf(bitmap.width, bitmap.height)
    if (longest <= maxSide) return bitmap
    val ratio = maxSide.toFloat() / longest
    val targetWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
    val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
}

/** 把回复的第一行收成一句可编辑的总结；太长就截断。 */
private fun makeSummary(raw: String): String {
    val firstLine = raw.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
    val cleaned = firstLine
        .trimStart('#', '>', '*', '-', ' ', '　')
        .replace("**", "")
        .replace("`", "")
        .trim()
    return cleaned.take(SUMMARY_PREFILL_LENGTH)
}

private fun containsOurParts(
    parts: List<UIMessagePart>,
    prompt: String,
    imageUrl: String,
): Boolean {
    val hasImage = parts.any { it is UIMessagePart.Image && it.url == imageUrl }
    val hasPrompt = parts.any { it is UIMessagePart.Text && it.text == prompt }
    return hasImage || hasPrompt
}

private fun hasOurExchange(
    messages: List<UIMessage>,
    prompt: String,
    imageUrl: String,
): Boolean {
    val index = messages.indexOfLast { message ->
        message.role == MessageRole.USER && containsOurParts(message.parts, prompt, imageUrl)
    }
    if (index < 0) return false
    return messages.drop(index + 1).any {
        it.role == MessageRole.ASSISTANT && it.finishedAt != null
    }
}

private fun errorMessageFor(error: ChatError): String {
    val detail = error.title?.takeIf { it.isNotBlank() }
        ?: error.error.message?.takeIf { it.isNotBlank() }
    return if (detail == null) {
        "这次回复出错了，可以稍后再试一次。"
    } else {
        "这次回复出错了：$detail"
    }
}

private fun historyTime(createdAt: Long): String {
    return SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(Date(createdAt))
}

private suspend fun saveSummaryToMemory(
    settingsStore: SettingsStore,
    chatService: ChatService,
    memoryRepository: MemoryRepository,
    conversationId: Uuid,
    summary: String,
): MemorySaveOutcome {
    val settings = settingsStore.awaitLoaded()
    val conversation = chatService.getConversation(conversationId)
        ?: return MemorySaveOutcome(false, "这个会话还没准备好，稍后再试一次。")
    val assistant = settings.getAssistantOf(conversation)
    val name = assistant.name.ifBlank { "助手" }
    val targetId = assistant.memoryId
    val entry = "- ${timestampNow()}：$summary"
    val existing: MemoryFile? = memoryRepository.getFile(targetId, MEMORY_PATH)
    val result = when {
        existing == null -> memoryRepository.writeFile(
            assistantId = targetId,
            path = MEMORY_PATH,
            content = "$MEMORY_TITLE\n\n$entry\n",
            ifVersion = MemoryRepository.NEW_FILE_VERSION,
        )

        !existing.content.trimStart().startsWith(MEMORY_TITLE) -> memoryRepository.writeFile(
            assistantId = targetId,
            path = MEMORY_PATH,
            content = "$MEMORY_TITLE\n\n${existing.content.trim()}\n$entry\n",
            ifVersion = existing.version,
        )

        else -> memoryRepository.appendToFile(
            assistantId = targetId,
            path = MEMORY_PATH,
            line = entry,
            ifVersion = existing.version,
        )
    }
    return when (result) {
        is MemoryWriteResult.Success -> MemorySaveOutcome(
            saved = true,
            message = if (assistant.enableMemory) {
                "已记进「$name」的记忆里，以后聊天时它能想起来。"
            } else {
                "已记进「$name」的记忆里。注意：这个助手现在没开「记忆」，到助手设置里打开后聊天才会读到。"
            },
        )

        is MemoryWriteResult.Conflict -> MemorySaveOutcome(
            saved = false,
            message = "记忆文件刚被别处改过，请再点一次「存进记忆」。",
        )

        is MemoryWriteResult.Rejected -> MemorySaveOutcome(
            saved = false,
            message = "没能写进记忆：${result.reason}",
        )
    }
}

private fun timestampNow(): String {
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
}

private const val CAPTURE_WAIT_TIMEOUT_MS = 25_000L
private const val WAIT_REPLY_TIMEOUT_MS = 120_000L
private const val MAX_CAPTURE_SIDE = 1600
private const val JPEG_QUALITY = 85
private const val SUMMARY_PREFILL_LENGTH = 120
private const val MAX_SUMMARY_LENGTH = 300
private const val SEND_PROMPT =
    "这是我刚给你看的一张手机屏幕图。请先看一眼图里的内容，再用一两句中文告诉我你看到了什么，别超过 150 字。"
private const val MEMORY_PATH = "/topics/screen-together.md"
private const val MEMORY_TITLE = "# 一起看屏幕"
