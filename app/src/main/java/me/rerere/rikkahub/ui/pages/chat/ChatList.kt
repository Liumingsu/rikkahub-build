package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageQuoteEntry
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.withConversation
import me.rerere.rikkahub.data.usage.TurnModelRefs
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.ui.ErrorCardsDisplay
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.ListSelectableItem

private const val TAG = "ChatList"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val ScrollBottomKey = "ScrollBottomKey"

@Composable
fun ChatList(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    previewListState: LazyListState,
    selectionState: ChatSelectionState,
    scrollAnchor: ChatScrollAnchorState,
    reunionHistory: ReunionHistoryState,
    loading: Boolean,
    compressing: Boolean = false,
    processingStatus: String? = null,
    previewMode: Boolean,
    onPreviewModeChange: (Boolean) -> Unit,
    onSwipeBack: (() -> Unit)? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError> = emptyList(),
    onDismissError: (Uuid) -> Unit = {},
    onClearAllErrors: () -> Unit = {},
    onRegenerate: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onUpdateMessage: (MessageNode) -> Unit = {},
    onClickSuggestion: (String) -> Unit = {},
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onTranslateReasoning: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onJumpToMessage: (Int) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onQuoteMessage: ((MessageNode) -> Unit)? = null,
    onFollowUpMessage: ((MessageNode) -> Unit)? = null,
    onQuoteMessages: ((List<MessageNode>) -> Unit)? = null,
    onQuoteEntryClick: ((UIMessageQuoteEntry) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    onBatchCopy: ((List<MessageNode>) -> Unit)? = null,
    onBatchFavorite: ((List<MessageNode>) -> Unit)? = null,
    onBatchDelete: ((List<MessageNode>) -> Unit)? = null,
) {
    val previewProgress = rememberPreviewSwipeProgress(previewMode)
    val scope = rememberCoroutineScope()
    val currentPreviewMode by rememberUpdatedState(previewMode)
    val currentOnPreviewModeChange by rememberUpdatedState(onPreviewModeChange)
    val currentOnSwipeBack by rememberUpdatedState(onSwipeBack)
    val currentConversation by rememberUpdatedState(conversation)
    val layoutDirection = LocalLayoutDirection.current
    val layoutDirectionSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    // 概览页只在露出来的时候组合，平时不占资源
    val showPreview by remember { derivedStateOf { previewProgress.value > 0f } }
    val showNormal by remember { derivedStateOf { previewProgress.value < 1f } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .previewSwipeGesture(
                progress = previewProgress,
                scope = scope,
                layoutDirection = layoutDirection,
                canEnterPreview = { currentConversation.messageNodes.isNotEmpty() },
                isPreviewMode = { currentPreviewMode },
                onPreviewModeChange = { currentOnPreviewModeChange(it) },
                canSwipeBack = { currentOnSwipeBack != null },
                onSwipeBack = { currentOnSwipeBack?.invoke() },
            ),
    ) {
        // 两页像翻页一样整体平移：聊天页向左滑出，概览页从右侧跟进
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = previewProgress.value
                    translationX = -p * size.width * layoutDirectionSign
                    alpha = if (showNormal) 1f - p * 0.4f else 0f
                },
        ) {
            ChatListNormal(
                innerPadding = innerPadding,
                conversation = conversation,
                state = state,
                scrollAnchor = scrollAnchor,
                loading = loading,
                compressing = compressing,
                processingStatus = processingStatus,
                settings = settings,
                hazeState = hazeState,
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                onRegenerate = onRegenerate,
                onEdit = onEdit,
                onForkMessage = onForkMessage,
                onDelete = onDelete,
                onUpdateMessage = onUpdateMessage,
                onClickSuggestion = onClickSuggestion,
                onTranslate = onTranslate,
                onClearTranslation = onClearTranslation,
                onTranslateReasoning = onTranslateReasoning,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                onQuoteMessage = onQuoteMessage,
                onFollowUpMessage = onFollowUpMessage,
                onQuoteMessages = onQuoteMessages,
                onQuoteEntryClick = onQuoteEntryClick,
                onToggleFavorite = onToggleFavorite,
                onConversationSystemPromptChange = onConversationSystemPromptChange,
                onBatchCopy = onBatchCopy,
                onBatchFavorite = onBatchFavorite,
                onBatchDelete = onBatchDelete,
                selectionState = selectionState,
                reunionHistory = reunionHistory,
            )
        }

        if (showPreview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = previewProgress.value
                        translationX = (1f - p) * size.width * layoutDirectionSign
                        alpha = 0.4f + p * 0.6f
                    },
            ) {
                ChatListPreview(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    chatListState = state,
                    listState = previewListState,
                    settings = settings,
                    hazeState = hazeState,
                    onJumpToMessage = { nodeIndex ->
                        onJumpToMessage(reunionHistory.leadingItemCount + nodeIndex)
                    },
                )
            }
        }
    }
}

// 顶部渐隐：消息滚到标题栏下面时逐渐透明，从状态栏一直淡出到标题栏下沿之外，保证标题可读。
// 让内容自己变透明而不是盖一层背景色，背景图和动态渐变背景才不会被盖住。
internal fun Modifier.topFadingEdge(height: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fadeHeight = height.toPx()
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            0.6f to Color.Black.copy(alpha = 0.15f),
            1f to Color.Black,
            startY = 0f,
            endY = fadeHeight,
        )
        onDrawWithContent {
            drawContent()
            drawRect(brush, size = Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
        }
    }

@Composable
private fun ChatListNormal(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean,
    processingStatus: String? = null,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    onRegenerate: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onClickSuggestion: (String) -> Unit,
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onTranslateReasoning: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onQuoteMessage: ((MessageNode) -> Unit)? = null,
    onFollowUpMessage: ((MessageNode) -> Unit)? = null,
    onQuoteMessages: ((List<MessageNode>) -> Unit)? = null,
    onQuoteEntryClick: ((UIMessageQuoteEntry) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    onBatchCopy: ((List<MessageNode>) -> Unit)? = null,
    onBatchFavorite: ((List<MessageNode>) -> Unit)? = null,
    onBatchDelete: ((List<MessageNode>) -> Unit)? = null,
    selectionState: ChatSelectionState,
    reunionHistory: ReunionHistoryState,
) {
    val scope = rememberCoroutineScope()
    val loadingState by rememberUpdatedState(loading)
    var isRecentScroll by remember { mutableStateOf(false) }
    val conversationUpdated by rememberUpdatedState(conversation)
    val density = LocalDensity.current
    val activity = LocalContext.current as? me.rerere.rikkahub.RouteActivity

    DisposableEffect(Unit) {
        val listener: (Boolean) -> Boolean = { isVolumeUp ->
            if (settings.displaySetting.enableVolumeKeyScroll) {
                // 列表视口包含标题栏和输入区遮住的部分，翻页时只按可见区域计算
                val coveredPx = with(density) {
                    (innerPadding.calculateTopPadding() + 32.dp + innerPadding.calculateBottomPadding()).toPx()
                }
                val scrollAmount = (state.layoutInfo.viewportSize.height - coveredPx) *
                    settings.displaySetting.volumeKeyScrollRatio
                scope.launch { state.scrollBy(if (isVolumeUp) -scrollAmount else scrollAmount) }
                true
            } else false
        }
        activity?.volumeKeyListeners?.add(listener)
        onDispose {
            activity?.volumeKeyListeners?.remove(listener)
        }
    }

    fun List<LazyListItemInfo>.isAtBottom(): Boolean {
        val lastItem = lastOrNull() ?: return false
        val inputBarHeight = with(density) { innerPadding.calculateBottomPadding().toPx() }
        val lastPos = lastItem.offset + lastItem.size
        val inputPos = (state.layoutInfo.viewportEndOffset - inputBarHeight.roundToInt())
        // println("lastPos = $lastPos, inputPos = $inputPos  | ${lastPos <= inputPos - 8}")
        return lastPos <= inputPos - 8
    }

    // 聊天选择
    val selectedItems = selectionState.selectedItems
    val orderedIds = conversation.messageNodes.map { it.id }
    var showExportSheet by remember { mutableStateOf(false) }

    // 自动跟随键盘滚动
    ImeLazyListAutoScroller(lazyListState = state)

    val reunionLeadingCount = reunionHistory.leadingItemCount
    val currentReunionLeadingCount by rememberUpdatedState(reunionLeadingCount)
    val scrollAnchorNodes = remember(conversation.messageNodes, reunionLeadingCount) {
        paddedScrollAnchorNodes(conversation.messageNodes, reunionLeadingCount)
    }
    val historyOnly = conversation.messageNodes.isEmpty()
    var historyOnlyPositioned by remember(conversation.id) { mutableStateOf(false) }
    LaunchedEffect(
        conversation.id,
        historyOnly,
        reunionHistory.archive?.id,
        reunionHistory.loadingInitial,
    ) {
        if (!historyOnly) {
            historyOnlyPositioned = true
            return@LaunchedEffect
        }
        if (reunionHistory.loadingInitial || reunionHistory.archive == null) return@LaunchedEffect
        if (reunionHistory.failed) {
            historyOnlyPositioned = true
            return@LaunchedEffect
        }
        // 纯历史（尚无新消息）的首屏：等最近一页排进列表后落到最底，先看到最新往事。
        var waitedFrames = 0
        while (state.layoutInfo.totalItemsCount < reunionHistory.leadingItemCount && waitedFrames < 12) {
            withFrameNanos { _ -> }
            waitedFrames++
        }
        val lastItemIndex = state.layoutInfo.totalItemsCount - 1
        if (lastItemIndex > 0 && reunionHistory.messages.isNotEmpty()) {
            state.scrollToItem(lastItemIndex)
        }
        historyOnlyPositioned = true
    }

    // 发送后用户消息置顶，最后一条消息把下面不够一屏的部分用空白补上
    val lastNodeMinHeight = scrollAnchor.rememberLastNodeMinHeight(
        listState = state,
        nodes = scrollAnchorNodes,
        bottomKey = ScrollBottomKey,
    )

    val assistant = remember(
        settings.assistants,
        conversation.assistantId,
        conversation.config,
        conversation.modeInjectionIds,
        conversation.lorebookIds,
    ) {
        // 工作区等配置在会话开始后以会话上固定的为准
        settings.getAssistantById(conversation.assistantId)?.withConversation(conversation)
    }
    val modelById = remember(settings.providers) {
        settings.providers
            .flatMap { it.models }
            .associateBy { it.id }
    }
    val lastMessageIndex = conversation.messageNodes.lastIndex

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        // 只读的旧 Continuity 历史：滑到顶部时自动游标分页，并在 prepend 后保持原阅读位置
        ReunionHistoryPagerEffect(
            state = reunionHistory,
            listState = state,
            enabled = !historyOnly || historyOnlyPositioned,
        )

        // 自动滚动到底部；发送过消息后改为用户消息置顶，回复不再跟随
        if (settings.displaySetting.enableAutoScroll) {
            LaunchedEffect(state) {
                snapshotFlow { state.layoutInfo.visibleItemsInfo }.collect { visibleItemsInfo ->
                    // println("is bottom = ${visibleItemsInfo.isAtBottom()}, scroll = ${state.isScrollInProgress}, can_scroll = ${state.canScrollForward}, loading = $loading")
                    if (!state.isScrollInProgress && loadingState && scrollAnchor.nodeId == null) {
                        if (visibleItemsInfo.isAtBottom()) {
                            state.requestScrollToItem(
                                currentReunionLeadingCount + conversationUpdated.messageNodes.lastIndex + 10
                            )
                            // Log.i(TAG, "ChatList: scroll to ${conversationUpdated.messageNodes.lastIndex}")
                        }
                    }
                }
            }
        }

        // 判断最近是否滚动
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        // 页面级实时渲染关闭（总开关 / 纯色档 / 降档）时不再向 Haze 登记可模糊来源层。
        val material = rememberMaterialPolicy(settings.displaySetting)
        ChatFontProvider(displaySetting = settings.displaySetting) {
            LazyColumn(
                state = state,
                // 顶部留白放进 contentPadding，让消息可以滚动到透明标题栏下面
                contentPadding = PaddingValues(16.dp) + PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .topFadingEdge(innerPadding.calculateTopPadding() + 24.dp)
                    .then(if (material.pageRealtime) Modifier.hazeSource(state = hazeState) else Modifier),
            ) {
            // 旧 Continuity 原文：只读、无选择/编辑/删除，按时间升序排在当前会话消息之前
            if (reunionHistory.archive != null) {
                item(
                    key = reunionHistory.topHintKey,
                    contentType = "reunion-history-hint",
                ) {
                    ReunionHistoryTopHint(
                        state = reunionHistory,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                items(
                    items = reunionHistory.messages,
                    key = { message -> reunionHistory.messageKey(message) },
                    contentType = { "reunion-history-message" },
                ) { message ->
                    ReunionHistoryMessageItem(
                        message = message,
                        settings = settings,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            itemsIndexed(
                items = conversation.messageNodes,
                key = { index, item -> item.id },
            ) { index, node ->
                Column(
                    modifier = if (index == lastMessageIndex) Modifier.chatAnchorMinHeight(lastNodeMinHeight) else Modifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListSelectableItem(
                        key = node.id,
                        onSelectChange = {
                            selectionState.toggleRange(node.id, orderedIds)
                        },
                        selectedKeys = selectedItems,
                        enabled = selectionState.selecting,
                    ) {
                        Box {
                            ChatMessage(
                            node = node,
                            model = node.currentMessage.modelId?.let(modelById::get)
                                ?: node.currentMessage.snapshotModel(),
                            assistant = assistant,
                            loading = loading && !compressing && index == lastMessageIndex,
                            onRegenerate = {
                                onRegenerate(node.currentMessage)
                            },
                            onEdit = {
                                onEdit(node.currentMessage)
                            },
                            onFork = {
                                onForkMessage(node.currentMessage)
                            },
                            onDelete = {
                                onDelete(node.currentMessage)
                            },
                            onShare = {
                                // 默认选中从第一条到这一条
                                selectionState.start(
                                    conversation.messageNodes.map { it.id }
                                        .subList(0, conversation.messageNodes.indexOf(node) + 1)
                                )
                            },
                            onUpdate = {
                                onUpdateMessage(it)
                            },
                            isFavorite = node.isFavorite,
                            onToggleFavorite = {
                                onToggleFavorite?.invoke(node)
                            },
                            onTranslate = onTranslate,
                            onClearTranslation = onClearTranslation,
                            onTranslateReasoning = onTranslateReasoning,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            onQuote = onQuoteMessage?.let { callback -> { callback(node) } },
                            onFollowUp = onFollowUpMessage?.let { callback -> { callback(node) } },
                            onQuoteEntryClick = onQuoteEntryClick,
                            lastMessage = index == lastMessageIndex,
                            conversationId = conversation.id.toString(),
                            turnReceiptModelsByConfigId = remember(settings.providers) {
                                TurnModelRefs.indexModels(settings.providers)
                            },
                        )
                            // 多选态用透明遮罩接管整条气泡点击：点任意消息 = 选它或从锚点区间连选
                            if (selectionState.selecting) {
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .clickable {
                                            selectionState.toggleRange(node.id, orderedIds)
                                        }
                                )
                            }
                        }
                    }
                    // 加载行放在最后一条消息的 item 里，置顶补的空白才会在它下面，而不是把它挤到输入框上面
                    if (loading && index == lastMessageIndex) {
                        ChatLoadingIndicator(
                            processingStatus = processingStatus,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }

            if (!loading && assistant?.allowConversationSystemPrompt == true && onConversationSystemPromptChange != null) {
                item(key = "ConversationSystemPrompt") {
                    ConversationSystemPromptButton(
                        customSystemPrompt = conversation.customSystemPrompt,
                        onSystemPromptChange = onConversationSystemPromptChange,
                    )
                }
            }

            // 还没有消息时没有地方放加载行，单独占一项
            if (loading && conversation.messageNodes.isEmpty()) {
                item(LoadingIndicatorKey) {
                    ChatLoadingIndicator(processingStatus = processingStatus)
                }
            }

            // 为了能正确滚动到这
            item(ScrollBottomKey) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                )
            }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 错误消息卡片
            ErrorCardsDisplay(
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(5f)
            )

            // 完成选择
            val collectSelectedNodes = {
                conversation.messageNodes.filter { it.id in selectionState.orderedSelection(orderedIds) }
            }
            ChatSelectionToolbar(
                state = selectionState,
                allIds = orderedIds,
                onConfirm = {
                    selectionState.selecting = false
                    if (conversation.messageNodes.any { it.id in selectedItems }) {
                        showExportSheet = true
                    }
                },
                onQuote = onQuoteMessages?.let { callback ->
                    {
                        val nodes = conversation.messageNodes.filter {
                            it.id in selectionState.orderedSelection(orderedIds)
                        }
                        if (nodes.isNotEmpty()) callback(nodes)
                    }
                },
                onCopy = onBatchCopy?.let { callback ->
                    {
                        val nodes = collectSelectedNodes()
                        if (nodes.isNotEmpty()) callback(nodes)
                    }
                },
                onFavorite = onBatchFavorite?.let { callback ->
                    {
                        val nodes = collectSelectedNodes()
                        if (nodes.isNotEmpty()) callback(nodes)
                    }
                },
                onDelete = onBatchDelete?.let { callback ->
                    {
                        val nodes = collectSelectedNodes()
                        if (nodes.isNotEmpty()) callback(nodes)
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
            )

            // 导出对话框
            ChatExportSheet(
                visible = showExportSheet,
                onDismissRequest = {
                    showExportSheet = false
                    selectedItems.clear()
                },
                conversation = conversation,
                selectedMessages = conversation.messageNodes.filter { it.id in selectedItems }
                    .map { it.currentMessage }
            )

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && settings.displaySetting.showMessageJumper && !captureProgress,
                onLeft = settings.displaySetting.messageJumperOnLeft,
                scope = scope,
                state = state
            )

            // Suggestion
            if (conversation.chatSuggestions.isNotEmpty() && !captureProgress) {
                ChatSuggestionsRow(
                    conversation = conversation,
                    onClickSuggestion = onClickSuggestion,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

// 压缩时也用这一行，processingStatus 显示的是压缩中
@Composable
private fun ChatLoadingIndicator(processingStatus: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ContainedLoadingIndicator(
            modifier = Modifier.size(28.dp)
        )
        AnimatedVisibility(
            visible = processingStatus != null,
        ) {
            Text(
                text = processingStatus ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
