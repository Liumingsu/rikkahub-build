package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.UIMessageQuoteEntry
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.voice.VoiceCallOutcome
import me.rerere.rikkahub.data.voice.VoiceCallRuntime
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.data.followup.FollowUpPlanner
import me.rerere.rikkahub.data.followup.FollowUpScheduler
import me.rerere.rikkahub.data.followup.FollowUpStore
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.ModelListState
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.ReasoningPicker
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.message.LocalChatBackdrop
import me.rerere.rikkahub.ui.components.message.LocalChatBubbleEdgeFlow
import me.rerere.rikkahub.ui.components.message.LocalChatBubbleHaze
import me.rerere.rikkahub.ui.pages.assistant.ArchivedConversationPage
import me.rerere.rikkahub.ui.theme.MaterialPolicyProvider
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.screen.ScreenTogetherDialog
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.writeClipboardText
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString())
        }
    )
    val filesManager: FilesManager = koinInject()
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    // 已归档助手的历史只能只读回看；旧链接、最近会话等入口也不能进入可发送的聊天页。
    if (assistant?.archivedAt != null) {
        ArchivedConversationPage(id.toString())
        return
    }

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    LaunchedEffect(selectedFolderId) {
        vm.updateDraftFolder(selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }
    // 对话页返回键：回到主页（预览、菜单、设置等内层弹层会先消费返回键）
    BackHandler(enabled = !drawerState.isOpen) {
        navController.navigateHome()
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    // 主动语音来电（#128）：接听/取消接听后的语音启动结果回写给运行时，启动失败要如实记为 FAILED。
    // 只认「本次接听」触发的启动尝试（记录 callId），避免其它语音启动尝试的失败误伤正在 CONNECTING 的来电。
    val voiceCallAppContext = LocalContext.current.applicationContext
    val voiceCallRuntime = remember(voiceCallAppContext) { VoiceCallRuntime.get(voiceCallAppContext) }
    val answeredCallAttempt = remember { mutableStateOf<String?>(null) }
    val startVoiceMode = rememberVoiceModeStarter(
        vm = vm,
        settings = setting,
        onSentence = { line -> vm.setVoiceLine(line) },
        onStartOutcome = { started, reasonCode ->
            val attemptedCallId = answeredCallAttempt.value
            answeredCallAttempt.value = null
            val call = voiceCallRuntime.callState.value
            if (!started && attemptedCallId != null && call != null &&
                call.callId == attemptedCallId && call.outcome == VoiceCallOutcome.CONNECTING
            ) {
                scope.launch { voiceCallRuntime.failCall(call.callId, reasonCode ?: "voice_start_failed") }
            }
        },
    )
    val startVoiceFromAnswer: (String) -> Unit = { callId ->
        answeredCallAttempt.value = callId
        startVoiceMode()
    }

    val inputState = vm.inputState

    // 初始化输入状态（处理传入的 files 和 text 参数）
    LaunchedEffect(files, text) {
        if (files.isNotEmpty()) {
            val localFiles = filesManager.createChatFilesByContents(files)
            val contentTypes = files.mapNotNull { file ->
                filesManager.getFileMimeType(file)
            }
            val parts = buildList {
                localFiles.forEachIndexed { index, file ->
                    val type = contentTypes.getOrNull(index)
                    if (type?.startsWith("image/") == true) {
                        add(UIMessagePart.Image(url = file.toString()))
                    } else if (type?.startsWith("video/") == true) {
                        add(UIMessagePart.Video(url = file.toString()))
                    } else if (type?.startsWith("audio/") == true) {
                        add(UIMessagePart.Audio(url = file.toString()))
                    }
                }
            }
            inputState.messageContent = parts
        }
        text?.base64Decode()?.let { decodedText ->
            if (decodedText.isNotEmpty()) {
                inputState.setMessageText(decodedText)
            }
        }
    }

    val chatListState = rememberLazyListState()
    val reunionHistory = rememberReunionHistoryState(conversation.id)
    LaunchedEffect(nodeId, conversation.messageNodes.size, reunionHistory.initialized, reunionHistory.leadingItemCount) {
        if (!vm.chatListInitialized && reunionHistory.initialized && conversation.messageNodes.isNotEmpty()) {
            val leadingHistoryItems = reunionHistory.leadingItemCount
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(leadingHistoryItems + index)
                }
            } else {
                chatListState.requestScrollToItem(leadingHistoryItems + conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    when {
        isBigScreen -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    onStartVoiceFromAnswer = startVoiceFromAnswer,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    reunionHistory = reunionHistory,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }

        else -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                gesturesEnabled = false,
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    onStartVoiceFromAnswer = startVoiceFromAnswer,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    reunionHistory = reunionHistory,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
            BackHandler(drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
        }
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    onStartVoiceFromAnswer: (String) -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    setting: Settings,
    conversation: Conversation,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    reunionHistory: ReunionHistoryState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val pageContext = LocalContext.current
    val workspaceRepository: WorkspaceRepository = koinInject()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()
    val requestContexts by vm.requestContexts.collectAsStateWithLifecycle()
    val reasoningOptimizationStates by vm.reasoningOptimizationStates.collectAsStateWithLifecycle()

    var previewMode by rememberSaveable { mutableStateOf(false) }
    val selectionState = rememberChatSelectionState()

    // 引用：把选中的气泡（或多选区间）做成带快照的引用卡，放进输入区预览；发送时随消息写入消息体
    fun applyQuote(nodes: List<MessageNode>) {
        val quote = buildQuoteFromNodes(
            conversation = conversation,
            nodes = nodes,
            userName = setting.displaySetting.userNickname,
            assistantName = assistant.name,
        )
        if (quote == null) {
            toaster.show("没有可引用的消息", type = ToastType.Warning)
            return
        }
        inputState.editingMessage = null
        inputState.quote = quote
        selectionState.cancel()
        toaster.show(
            if (quote.entries.size == 1) "已引用 1 条消息，可继续输入后发送"
            else "已引用 ${quote.entries.size} 条消息，可继续输入后发送"
        )
    }

    // 引用卡跳转：精确定位回原会话原节点原消息；原会话/节点/消息变化时留在原地并提示快照仍可读
    fun handleQuoteEntryClick(entry: UIMessageQuoteEntry) {
        scope.launch {
            when (val result = vm.resolveQuoteJump(entry)) {
                is QuoteJumpResult.Jump -> {
                    if (result.conversationId == conversation.id) {
                        previewMode = false
                        val index = conversation.messageNodes.indexOfFirst { it.id == result.nodeId }
                        if (index >= 0) {
                            chatListState.requestScrollToItem(reunionHistory.leadingItemCount + index)
                            toaster.show("已回到原消息")
                        } else {
                            toaster.show("原节点已删除，仅显示引用快照", type = ToastType.Warning)
                        }
                    } else {
                        navigateToChatPage(
                            navigator = navController,
                            chatId = result.conversationId,
                            nodeId = result.nodeId,
                        )
                    }
                }
                is QuoteJumpResult.Unavailable -> {
                    toaster.show(result.reason, type = ToastType.Warning)
                }
            }
        }
    }

    // 多选批量操作：复制、收藏、删除。选中集合始终按会话消息顺序传给 VM，和导出/引用保持一致。
    var pendingBatchDelete by remember { mutableStateOf<List<MessageNode>>(emptyList()) }

    fun copySelectedMessages(nodes: List<MessageNode>) {
        val text = nodes.joinToString(separator = "\n\n") { it.currentMessage.toText() }
        if (text.isBlank()) {
            toaster.show("所选消息没有可复制的文本", type = ToastType.Warning)
            return
        }
        pageContext.writeClipboardText(text)
        toaster.show("已复制 ${nodes.size} 条消息")
        selectionState.cancel()
    }

    fun favoriteSelectedMessages(nodes: List<MessageNode>) {
        scope.launch {
            val added = vm.favoriteMessages(nodes)
            toaster.show(
                if (added == 0) "所选消息均已收藏" else "已收藏 $added 条消息"
            )
            selectionState.cancel()
        }
    }

    fun requestDeleteSelectedMessages(nodes: List<MessageNode>) {
        if (loadingJob != null) {
            vm.showDeleteBlockedWhileGeneratingError()
            return
        }
        pendingBatchDelete = nodes
    }

    var showDeleteConfirm by remember { mutableStateOf(false) }
    val hazeState = rememberHazeState()
    // 整页共用一条流光动画，气泡只消费进度值，不再各自启动无限动画
    val bubbleEdgeFlow = rememberInfiniteTransition(label = "chat_bubble_edge").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)),
        label = "chat_bubble_edge_angle",
    )
    var showScreenTogether by remember { mutableStateOf(false) }
    var showFilesSheet by remember { mutableStateOf(false) }
    var showBackgroundTasks by remember { mutableStateOf(false) }
    // Aru 式顶栏菜单：对话设置弹层、推理强度弹层（模型弹层挂在 modelListState 上）
    var showConversationSettings by remember { mutableStateOf(false) }
    var showReasoningPicker by remember { mutableStateOf(false) }
    var showContextPreview by remember { mutableStateOf(false) }
    var showReasoningOptimization by remember { mutableStateOf(false) }
    // 人类思考链与模型选择状态上提，入口收进「+」菜单
    var chainMode by rememberSaveable { mutableStateOf(false) }
    var chainText by rememberSaveable { mutableStateOf("") }
    val modelListState = rememberModelListState(
        modelId = currentChatModel?.id,
        providers = setting.providers,
        type = ModelType.CHAT,
    )
    val backgroundTasks by vm.backgroundTasks.collectAsStateWithLifecycle()
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { showFilesSheet = false },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    val completionProviders = remember(assistant.workspaceId, conversation.workspaceCwd, workspaceRepository) {
        assistant.workspaceId?.let { workspaceId ->
            listOf(
                WorkspaceCompletionProvider(
                    workspaceId = workspaceId.toString(),
                    repository = workspaceRepository,
                    currentCwd = conversation.workspaceCwd,
                )
            )
        }.orEmpty()
    }

    // 列表滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    // 概览页有自己的列表，切过去后跟着它判断
    val previewListState = rememberLazyListState()
    val chatScrollAnchor = remember { ChatScrollAnchorState() }
    val listScrolledUnderTopBar by remember(chatListState, previewListState) {
        derivedStateOf {
            if (previewMode) previewListState.canScrollBackward else chatListState.canScrollBackward
        }
    }

    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    BackHandler(previewMode) {
        previewMode = false
    }

    val callVoiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val lookLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.TakePicturePreview(),
    ) { bitmap ->
        if (bitmap != null) {
            val stream = java.io.ByteArrayOutputStream()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, stream)
            val base64 = android.util.Base64.encodeToString(stream.toByteArray(), android.util.Base64.NO_WRAP)
            vm.handleMessageSend(
                listOf(me.rerere.ai.ui.UIMessagePart.Image(url = "data:image/jpeg;base64,$base64")),
                answer = true,
            )
        }
    }
    val voiceLine by vm.voiceLine.collectAsStateWithLifecycle()
    var callMuted by remember { mutableStateOf(false) }
    val callContext = androidx.compose.ui.platform.LocalContext.current
    val callRuntime = remember(callContext) { VoiceCallRuntime.get(callContext.applicationContext) }
    val voiceCall by callRuntime.callState.collectAsStateWithLifecycle()
    // 运行时是进程级单例；只接管属于当前会话与当前助手的来电，避免在别的会话里误接、误挂或误显通话面板
    val boundVoiceCall = voiceCall?.takeIf {
        it.conversationId == conversation.id.toString() && it.assistantId == assistant.id.toString()
    }
    val pendingVoiceCall = boundVoiceCall?.takeIf { it.outcome == VoiceCallOutcome.RINGING }
    val activeVoiceCall = boundVoiceCall?.takeIf {
        it.outcome == VoiceCallOutcome.CONNECTING || it.outcome == VoiceCallOutcome.CONNECTED
    }
    // 来电会话或手动语音会话任一活跃都显示通话面板；助手挂断/超时/拒接后随运行时状态一起收起
    val callOverlay = callVoiceState.isActive || activeVoiceCall != null
    androidx.compose.runtime.LaunchedEffect(callVoiceState.isActive) {
        if (callVoiceState.isActive) {
            callMuted = false
            // 唤醒服务一直在听，通话要抢麦克风，先让它让开
            me.rerere.rikkahub.service.VoiceWakeService.pause(callContext)
        } else {
            vm.setVoiceLine("")
            me.rerere.rikkahub.service.VoiceWakeService.resume(callContext)
        }
    }

    // 来电运行时 ↔ 语音会话联动：语音真正连通才记 CONNECTED；语音链路报错则把来电记为 FAILED；
    // 运行时主动结束（助手 end_voice_call 等）时停掉收音与播放并收起面板，唤醒麦克风由上方效果恢复。
    var linkedCallId by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(activeVoiceCall?.callId, activeVoiceCall?.outcome, callVoiceState.phase) {
        val call = activeVoiceCall
        if (call == null) {
            if (linkedCallId != null) {
                linkedCallId = null
                vm.voiceSession.stop()
            }
            return@LaunchedEffect
        }
        linkedCallId = call.callId
        when {
            call.outcome == VoiceCallOutcome.CONNECTED && callVoiceState.phase == VoicePhase.Error -> {
                callRuntime.failCall(call.callId, "voice_error")
            }
            call.outcome == VoiceCallOutcome.CONNECTING &&
                callVoiceState.phase != VoicePhase.Off &&
                callVoiceState.phase != VoicePhase.Connecting &&
                callVoiceState.phase != VoicePhase.Error -> {
                callRuntime.markConnected(call.callId)
            }
            call.outcome == VoiceCallOutcome.CONNECTING && callVoiceState.phase == VoicePhase.Error -> {
                callRuntime.failCall(call.callId, "voice_error")
            }
        }
    }

    // 通话页离开组合（导航切走）或宿主进入后台时收口仍处于 CONNECTING/CONNECTED 的来电：
    // 语音会话会随 VoiceMode 的 ON_STOP/onDispose 停掉，这里同步结束话单，避免残留活动状态长期挡住后续来电。
    // 仅振铃中的来电不在此收口：交给 max_ring_seconds 超时与未接来电通知处理。
    val callLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(callLifecycleOwner, callRuntime, conversation.id, assistant.id) {
        val abandonIfActive = {
            val call = callRuntime.callState.value
            if (call != null &&
                (call.outcome == VoiceCallOutcome.CONNECTING || call.outcome == VoiceCallOutcome.CONNECTED) &&
                call.conversationId == conversation.id.toString() &&
                call.assistantId == assistant.id.toString()
            ) {
                callRuntime.abandonActiveCall(call.callId)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) abandonIfActive()
        }
        callLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            callLifecycleOwner.lifecycle.removeObserver(observer)
            abandonIfActive()
        }
    }

    val hangUpVoiceCall: () -> Unit = {
        val endingCall = activeVoiceCall
        vm.voiceSession.stop()
        if (endingCall != null) {
            scope.launch { callRuntime.hangUpByUser(endingCall.callId) }
        }
    }

    // 〔说〕行首标记流式朗读：通话界面打开期间，把新助手消息的文字喂给解析器，边生成边念。
    // 静音（麦克风关）也照常朗读；未标记的文本不进语音。
    val callTts = me.rerere.rikkahub.ui.context.LocalTTSState.current
    val voiceSpeaker = remember(callTts) {
        me.rerere.rikkahub.data.voice.VoiceCallSpeaker(
            speak = { text, flush ->
                if (callTts.isAvailable.value) callTts.speak(text, flushCalled = flush)
            },
            stop = { callTts.stop() },
            onSaid = { vm.setVoiceLine(it) },
        )
    }
    androidx.compose.runtime.LaunchedEffect(callOverlay, voiceSpeaker) {
        if (!callOverlay) {
            voiceSpeaker.reset()
            return@LaunchedEffect
        }
        // 只朗读通话开始后新出现（或还没生成完）的助手消息，已有的旧回复不重念
        val baseline = vm.conversation.value.currentMessages
            .filter {
                it.role == me.rerere.ai.core.MessageRole.ASSISTANT && it.finishedAt != null
            }
            .map { it.id }
            .toSet()
        vm.conversation.collect { conv ->
            val last = conv.currentMessages
                .lastOrNull { it.role == me.rerere.ai.core.MessageRole.ASSISTANT }
                ?: return@collect
            if (last.id in baseline) return@collect
            val text = last.parts
                .filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>()
                .joinToString(separator = "") { it.text }
            if (text.isEmpty() && last.finishedAt == null) return@collect
            voiceSpeaker.onAssistantText(last.id.toString(), text, last.finishedAt != null)
        }
    }

    MaterialPolicyProvider(setting.displaySetting) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        val material = rememberMaterialPolicy(setting.displaySetting)
        val chatHasBackdrop = assistant.useGradientBackground || assistant.background != null
        // 气泡实时模糊单独一层来源：只在气泡实时模糊真正生效且聊天区有底图时登记来源层，
        // 关掉开关或换到无底图对话后不再挂 hazeSource，Haze 层随重组释放。
        val bubbleHazeState = rememberHazeState()
        val bubbleHazeActive = material.bubbleRealtime && chatHasBackdrop
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (bubbleHazeActive) Modifier.hazeSource(bubbleHazeState) else Modifier),
        ) {
            AssistantBackground(
                // 用当前会话绑定的助手，不要用全局“当前选中的助手”：
                // 两者不一致时头像/气泡是会话助手，背景却会按另一个助手画成空白。
                assistant = assistant,
                // 页面级实时渲染关闭时不再把背景登记为 Haze 来源。
                modifier = if (material.pageRealtime) Modifier.hazeSource(hazeState) else Modifier,
            )
        }

        pendingVoiceCall?.let { call ->
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { scope.launch { callRuntime.reject(call.callId) } },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                IncomingCallOverlay(
                    callerName = call.assistantName.ifBlank { "先生" },
                    reason = call.reason,
                    avatar = setting.assistants.firstOrNull { it.id.toString() == call.assistantId }?.avatar
                        ?: assistant.avatar,
                    onAnswer = {
                        scope.launch {
                            if (callRuntime.answer(call.callId)) {
                                callMuted = false
                                onStartVoiceFromAnswer(call.callId)
                            }
                        }
                    },
                    onDecline = { scope.launch { callRuntime.reject(call.callId) } },
                )
            }
        }

        if (callOverlay) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { hangUpVoiceCall() },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                val liveSubtitle = conversation.currentMessages
                    .lastOrNull { it.role == me.rerere.ai.core.MessageRole.ASSISTANT }
                    ?.parts
                    ?.filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>()
                    ?.joinToString(" ") { it.text }
                    ?.trim()
                    .orEmpty()
                VoiceCallOverlay(
                    name = activeVoiceCall?.assistantName?.ifBlank { "先生" }
                        ?: assistant.name.ifBlank { "先生" },
                    state = callVoiceState,
                    subtitle = voiceLine.ifBlank { liveSubtitle },
                    muted = callMuted,
                    onToggleMute = {
                        callMuted = !callMuted
                        if (callMuted) {
                            vm.voiceSession.stop()
                        } else {
                            onStartVoiceMode()
                        }
                    },
                    onLook = { lookLauncher.launch(null) },
                    onInterrupt = { voiceSpeaker.interrupt() },
                    onReroll = { voiceSpeaker.reroll() },
                    onSendText = { text ->
                        vm.handleMessageSend(
                            listOf(me.rerere.ai.ui.UIMessagePart.Text(text)),
                            answer = true,
                        )
                    },
                    onHangUp = { hangUpVoiceCall() },
                    controls = VoiceCallUiControls(
                        conversationId = conversation.id.toString(),
                        onInterruptSpeech = { vm.voiceSession.interruptSpeech() },
                        onResumeAudio = { vm.voiceSession.resumeAudio() },
                        onConfirmHandsFree = { vm.voiceSession.confirmHandsFreeOnThisDevice() },
                        onRevokeHandsFree = { vm.voiceSession.revokeHandsFreeOnThisDevice() },
                        onTogglePrivate = { vm.voiceSession.togglePrivateMode() },
                        onToggleSleep = { vm.voiceSession.toggleSleepMode() },
                        onSleepAfterChange = { vm.voiceSession.setSleepAfterSeconds(it) },
                        onWake = { vm.voiceSession.wake() },
                        onReconnectNow = { vm.voiceSession.reconnectNow() },
                        onToggleHeartbeat = { vm.voiceSession.toggleHeartbeat() },
                        onStartNewConversation = { navigateToChatPage(navController) },
                    ),
                )
            }
        }
        Scaffold(
            topBar = {
                TopBar(
                    settings = setting,
                    assistant = assistant,
                    hazeState = hazeState,
                    showCapsuleBackground = listScrolledUnderTopBar,
                    onOpenHome = {
                        navController.navigateHome()
                    },
                    onOpenAssistantSettings = {
                        navController.navigate(Screen.AssistantDetail(assistant.id.toString()))
                    },
                    onOpenConversationSettings = {
                        showConversationSettings = true
                    },
                    onOpenHistory = {
                        navController.navigate(Screen.History)
                    },
                    onOpenHeartbeat = {
                        navController.navigate(Screen.HeartbeatTimeline)
                    },
                    onShowOverview = {
                        selectionState.selecting = false
                        previewMode = true
                    },
                    onMultiSelect = {
                        // 进入多选（空选择），底部多选工具栏出现后可以逐条勾选
                        previewMode = false
                        selectionState.start(emptyList())
                    },
                    onShowReasoningPicker = {
                        showReasoningPicker = true
                    },
                    onShowModelPicker = {
                        modelListState.open()
                    }
                )
            },
            bottomBar = {
                val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
                if (showBackgroundTasks) {
                    BackgroundTasksSheet(
                        tasks = backgroundTasks,
                        onStop = vm::stopBackgroundTask,
                        onDismiss = { showBackgroundTasks = false },
                    )
                }
                ChatInput(
                    onStartVoiceMode = onStartVoiceMode,
                    voiceState = voiceState,
                    onStopVoiceMode = vm.voiceSession::stop,
                    state = inputState,
                    messageQueue = messageQueue,
                    onRemoveQueuedMessage = vm::removeQueuedMessage,
                    onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                    onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                    onResumeMessageQueue = vm::resumeMessageQueue,
                    runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
                    onShowBackgroundTasks = { showBackgroundTasks = true },
                    loading = loadingJob != null,
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    hazeState = hazeState,
                    completionProviders = completionProviders,
                    onCancelClick = {
                        vm.stopGeneration()
                    },
                    onSendClick = {
                        if (currentChatModel == null) {
                            toaster.show("请先选择模型", type = ToastType.Error)
                            return@ChatInput
                        }
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                            vm.handleMessageSend(
                                content = inputState.getContents(),
                                quote = inputState.quote,
                            )
                        }
                        inputState.clearInput()
                    },
                    onLongSendClick = {
                        if (inputState.isEditing()) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = inputState.editingMessage!!,
                            )
                        } else {
                            chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                            vm.handleMessageSend(
                                content = inputState.getContents(),
                                answer = false,
                                quote = inputState.quote,
                            )
                        }
                        inputState.clearInput()
                    },
                    onUpdateChatModel = vm::setChatModel,
                    onUpdateAssistant = vm::updateAssistant,
                    chainMode = chainMode,
                    onChainModeChange = { chainMode = it },
                    chainText = chainText,
                    onChainTextChange = { chainText = it },
                    onMoreClick = {
                        showFilesSheet = true
                    },
                )
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            // 有底图时气泡用半透明遮罩，无底图时按用户设定的不透明度绘制
            CompositionLocalProvider(
                LocalChatBackdrop provides (assistant.useGradientBackground || assistant.background != null),
                LocalChatBubbleEdgeFlow provides bubbleEdgeFlow,
                LocalChatBubbleHaze provides if (bubbleHazeActive) bubbleHazeState else null,
            ) {
            ChatList(
                innerPadding = innerPadding,
                conversation = conversation,
                state = chatListState,
                previewListState = previewListState,
                selectionState = selectionState,
                scrollAnchor = chatScrollAnchor,
                reunionHistory = reunionHistory,
                loading = loadingJob != null,
                compressing = sessionActivity == SessionActivity.Compressing,
                processingStatus = processingStatus,
                previewMode = previewMode,
                onPreviewModeChange = { previewMode = it },
                onSwipeBack = { navController.navigateHome() },
                settings = setting,
                hazeState = hazeState,
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRegenerate = {
                    chatScrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                    vm.regenerateAtMessage(it)
                },
                onEdit = {
                    inputState.editingMessage = it.id
                    inputState.setContents(it.parts)
                },
                onForkMessage = {
                    scope.launch {
                        val fork = vm.forkMessage(message = it)
                        navigateToChatPage(navController, chatId = fork.id)
                    }
                },
                onDelete = {
                    if (loadingJob != null) {
                        vm.showDeleteBlockedWhileGeneratingError()
                    } else {
                        vm.deleteMessage(it)
                    }
                },
                onUpdateMessage = { newNode ->
                    vm.selectMessageNode(newNode.id, newNode.selectIndex)
                },
                onClickSuggestion = { suggestion ->
                    inputState.editingMessage = null
                    inputState.setMessageText(suggestion)
                },
                onTranslate = { message, locale ->
                    vm.translateMessage(message, locale)
                },
                onClearTranslation = { message ->
                    vm.clearTranslationField(message.id)
                },
                onTranslateReasoning = { message, locale ->
                    vm.translateReasoning(message, locale)
                },
                onJumpToMessage = { index ->
                    previewMode = false
                    scope.launch {
                        chatListState.requestScrollToItem(index)
                    }
                },
                onToolApproval = { toolCallId, approved, reason ->
                    vm.handleToolApproval(toolCallId, approved, reason)
                },
                onToolAnswer = { toolCallId, answer ->
                    vm.handleToolAnswer(toolCallId, answer)
                },
                onQuoteMessage = { node -> applyQuote(listOf(node)) },
                onFollowUpMessage = { node ->
                    val raw = node.currentMessage.toText().trim()
                    if (!FollowUpStore.isEnabled(pageContext, conversation.assistantId)) {
                        toaster.show("主动跟进还关着，先去设置里打开「主动跟进」", type = ToastType.Warning)
                    } else if (raw.isBlank()) {
                        toaster.show("这条消息没有可跟进的文字", type = ToastType.Warning)
                    } else {
                        val now = System.currentTimeMillis()
                        val dueAt = FollowUpPlanner.defaultDueAt(now)
                        val title = FollowUpPlanner.normalizeTitle("", raw)
                        val added = FollowUpStore.add(
                            context = pageContext,
                            assistantId = conversation.assistantId,
                            question = "问问她「$title」这件事后来怎么样了",
                            quote = raw,
                            title = title,
                            conversationId = conversation.id.toString(),
                            dueAt = dueAt,
                            now = now,
                        )
                        if (added == null) {
                            toaster.show("待续清单满了，先处理掉一些吧", type = ToastType.Warning)
                        } else {
                            FollowUpScheduler.reschedule(pageContext, conversation.assistantId)
                            toaster.show("放进待续清单了，明天 10:00 左右他会回来问", type = ToastType.Success)
                        }
                    }
                },
                onQuoteMessages = { nodes -> applyQuote(nodes) },
                onQuoteEntryClick = { entry -> handleQuoteEntryClick(entry) },
                onToggleFavorite = { node ->
                    vm.toggleMessageFavorite(node)
                },
                onConversationSystemPromptChange = { newPrompt ->
                    vm.updateConversationSystemPrompt(newPrompt)
                },
                onBatchCopy = { nodes -> copySelectedMessages(nodes) },
                onBatchFavorite = { nodes -> favoriteSelectedMessages(nodes) },
                onBatchDelete = { nodes -> requestDeleteSelectedMessages(nodes) },
            )
            }
        }
        OcgFloatingBall(
            setting = setting,
            modifier = Modifier.fillMaxSize(),
        )

        // 模型选择弹层：顶栏鲸鱼按钮和「+」菜单里的模型行共用同一个 modelListState
        ModelListSheet(
            state = modelListState,
            onSelect = vm::setChatModel,
        )

        if (showReasoningPicker) {
            ReasoningPicker(
                reasoningLevel = assistant.reasoningLevel,
                onDismissRequest = { showReasoningPicker = false },
                onUpdateReasoningLevel = { level ->
                    vm.updateAssistant(assistant.copy(reasoningLevel = level))
                },
            )
        }

        if (showConversationSettings) {
            ChatConversationSettingsPage(
                settings = setting,
                conversation = conversation,
                assistant = assistant,
                chatModel = currentChatModel,
                modelListState = modelListState,
                onDismiss = { showConversationSettings = false },
                onUpdateTitle = { vm.updateTitle(it) },
                onTogglePin = { vm.updatePinnedStatus(conversation) },
                onExport = {
                    // 跟消息上的分享一样进入多选，默认全选，用户可以再挑
                    showConversationSettings = false
                    previewMode = false
                    selectionState.start(conversation.messageNodes.map { it.id })
                },
                onDelete = {
                    showConversationSettings = false
                    showDeleteConfirm = true
                },
                onOpenAppSettings = {
                    showConversationSettings = false
                    navController.navigate(Screen.Setting)
                },
                onUpdateAssistant = { vm.updateAssistant(it) },
                onUpdateSearchMode = { enable, builtIn ->
                    vm.updateSearch(enableWebSearch = enable, builtInSearch = builtIn)
                },
                onUpdateSearchService = { index ->
                    vm.updateSettings { it.copy(searchServiceSelected = index) }
                },
                onUpdateContextMessageLimit = { limit ->
                    vm.updateAssistant(assistant.copy(contextMessageLimit = limit))
                },
                onUpdateConversationSystemPrompt = { prompt ->
                    vm.updateConversationSystemPrompt(prompt)
                },
                onOpenMessageDisplay = {
                    showConversationSettings = false
                    navController.navigate(Screen.SettingPreferencesUI)
                },
                onOpenContextPreview = { showContextPreview = true },
                onOpenReasoningOptimization = { showReasoningOptimization = true },
            )
        }

        if (showContextPreview) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showContextPreview = false },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                ChatContextPage(
                    snapshot = requestContexts[conversation.id],
                    onDismiss = { showContextPreview = false },
                )
            }
        }

        if (showReasoningOptimization) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showReasoningOptimization = false },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = false,
                ),
            ) {
                ReasoningOptimizationPage(
                    conversation = conversation,
                    assistant = assistant,
                    state = reasoningOptimizationStates[conversation.id],
                    onDismiss = { showReasoningOptimization = false },
                    onUpdateAssistant = { vm.updateAssistant(it) },
                    onStart = { scope, selectedIds ->
                        vm.startReasoningOptimization(scope, selectedIds)
                    },
                    onCancel = { vm.cancelReasoningOptimization() },
                    onUndo = { vm.undoReasoningOptimization() },
                    onDismissBanner = { vm.dismissReasoningOptimizationBanner() },
                )
            }
        }

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    vm.deleteConversation(conversation).join()
                    navigateToChatPage(navController)
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        RikkaConfirmDialog(
            show = pendingBatchDelete.isNotEmpty(),
            title = "删除所选消息",
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                if (loadingJob != null) {
                    pendingBatchDelete = emptyList()
                    vm.showDeleteBlockedWhileGeneratingError()
                } else {
                    val nodes = pendingBatchDelete
                    pendingBatchDelete = emptyList()
                    vm.deleteMessages(nodes)
                    selectionState.cancel()
                    toaster.show("已删除 ${nodes.size} 条消息")
                }
            },
            onDismiss = { pendingBatchDelete = emptyList() },
            text = {
                Text("将删除选中的 ${pendingBatchDelete.size} 条消息（含各自的回答分支），删除后不可恢复。")
            },
        )

        if (showFilesSheet) {
            ChatFilesPickerSheet(
                inputState = inputState,
                setting = setting,
                conversation = conversation,
                assistant = assistant,
                chatModel = currentChatModel,
                vm = vm,
                attachmentPickerActions = attachmentPickerActions,
                onStartVoiceMode = onStartVoiceMode,
                onDismiss = { showFilesSheet = false },
                onScreenTogether = { showFilesSheet = false; showScreenTogether = true },
                modelListState = modelListState,
                chainMode = chainMode,
                onChainModeChange = { chainMode = it },
                runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
                onShowBackgroundTasks = {
                    showFilesSheet = false
                    showBackgroundTasks = true
                },
            )
        }
        if (showScreenTogether) {
            ScreenTogetherDialog(
                conversationId = conversation.id,
                onDismiss = { showScreenTogether = false },
            )
        }
    }
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onScreenTogether: () -> Unit,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
    modelListState: ModelListState,
    chainMode: Boolean,
    onChainModeChange: (Boolean) -> Unit,
    runningBackgroundTasks: Int,
    onShowBackgroundTasks: () -> Unit,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val toaster = LocalToaster.current
    val hasRealtimeAsr = setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = { dismissAll() },
    ) {
        FilesPicker(
            conversation = conversation,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            mcpManager = vm.mcpManager,
            onCompressContext = vm::handleCompressContext,
            onUpdateAssistant = vm::updateAssistant,
            onUpdateWorkspaceCwd = vm::updateWorkspaceCwd,
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                )
            },
            onUpdateSearchService = { index ->
                vm.updateSettings { it.copy(searchServiceSelected = index) }
            },
            showCompressDialog = showCompressDialog,
            onShowCompressDialogChange = { showCompressDialog = it },
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
            onScreenTogether = onScreenTogether,
            onPickSticker = attachmentPickerActions.onPickSticker,
            onStartVoiceMode = if (voiceState.phase == VoicePhase.Off) {
                {
                    if (!hasRealtimeAsr) {
                        toaster.show(
                            "先在 设置 → 语音 → 语音识别 里选一个支持实时语音的服务（火山引擎 / 阿里云 / OpenAI）",
                            type = ToastType.Warning,
                        )
                    } else {
                        dismissAll()
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                        onStartVoiceMode()
                    }
                }
            } else null,
            modelListState = modelListState,
            onUpdateChatModel = vm::setChatModel,
            chainMode = chainMode,
            onChainModeChange = onChainModeChange,
            runningBackgroundTasks = runningBackgroundTasks,
            onShowBackgroundTasks = { dismissAll(); onShowBackgroundTasks() },
        )
    }
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    onOpenHome: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onOpenConversationSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenHeartbeat: () -> Unit,
    onShowOverview: () -> Unit,
    onMultiSelect: () -> Unit,
    onShowReasoningPicker: () -> Unit,
    onShowModelPicker: () -> Unit
) {
    // Aru 式左上角菜单：展开时占满整行，给 9 个图标让出手机宽度
    var menuExpanded by rememberSaveable { mutableStateOf(false) }

    TopAppBar(
        title = {},
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            AruTopBarNavigation(
                settings = settings,
                assistant = assistant,
                hazeState = hazeState,
                showCapsuleBackground = showCapsuleBackground,
                expanded = menuExpanded,
                onExpandedChange = { menuExpanded = it },
                onOpenHome = onOpenHome,
                onOpenAssistantSettings = onOpenAssistantSettings,
                onOpenConversationSettings = onOpenConversationSettings,
                onOpenHistory = onOpenHistory,
                onOpenHeartbeat = onOpenHeartbeat,
                onShowOverview = onShowOverview,
                onMultiSelect = onMultiSelect,
                onShowReasoningPicker = onShowReasoningPicker,
                onShowModelPicker = onShowModelPicker,
            )
        },
    )
}
