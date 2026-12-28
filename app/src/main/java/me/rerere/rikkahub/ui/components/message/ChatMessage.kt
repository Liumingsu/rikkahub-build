package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.UIMessageQuoteEntry
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.PauseCircle
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Video01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.data.usage.TurnModelRefs
import me.rerere.rikkahub.data.usage.TurnReceiptStore
import me.rerere.rikkahub.ui.components.turnreceipt.TurnReceiptMessageDialog
import me.rerere.rikkahub.ui.components.turnreceipt.rememberTurnReceiptMessageView
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker
import me.rerere.tts.provider.TTSManager
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.ResolvedMaterial
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.urlDecode
import me.rerere.ui.charts.ChartCard
import me.rerere.ui.charts.ChartSpec
import me.rerere.ui.webview.WebViewContentCache
import java.util.Locale
import kotlin.math.pow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

/** 主聊天区「浅色浮层文字」：只作用于直接画在聊天背景上的文字与图标，卡片和弹层内部保持主题色 */
internal val LocalChatOverlayText = compositionLocalOf { false }

internal fun chatOverlayTextColor(themeColor: Color, overlay: Boolean, alpha: Float = 1f): Color =
    if (overlay) Color.White.copy(alpha = alpha) else themeColor.copy(alpha = alpha)

@Composable
internal fun chatOverlayTextColor(themeColor: Color, alpha: Float = 1f): Color =
    chatOverlayTextColor(themeColor, LocalChatOverlayText.current, alpha)

@Composable
fun ChatMessage(
    node: MessageNode,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    lastMessage: Boolean = false,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onTranslate: ((UIMessage, Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onTranslateReasoning: ((UIMessage, Locale) -> Unit)? = null,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onQuote: (() -> Unit)? = null,
    onFollowUp: (() -> Unit)? = null,
    onQuoteEntryClick: ((UIMessageQuoteEntry) -> Unit)? = null,
    conversationId: String? = null,
    turnReceiptModelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
) {
    val message = node.messages[node.selectIndex]
    if (message.isContextCheckpoint) {
        CompositionLocalProvider(
            LocalChatOverlayText provides LocalSettings.current.displaySetting.lightOverlayText,
        ) {
            ChatMessageContextCheckpoint(
                message = message,
                onEdit = onEdit,
                onDelete = onDelete,
                modifier = modifier,
            )
        }
        return
    }
    // 助手消息在第一个 token 之前也可能只有 Notice，那时要走下面的流程才有加载状态和操作栏
    if (message.role == MessageRole.USER && message.isNoticeOnly) {
        CompositionLocalProvider(
            LocalChatOverlayText provides LocalSettings.current.displaySetting.lightOverlayText,
        ) {
            ChatMessageNotices(
                message = message,
                // 回复失败时这是最后一个节点，没有助手消息可以点重新生成
                onRetry = onRegenerate.takeIf { lastMessage && !loading },
                onDelete = onDelete,
                modifier = modifier,
            )
        }
        return
    }
    val settings = LocalSettings.current.displaySetting
    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(settings)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * settings.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * settings.fontSizeRatio,
        fontFamily = chatFontFamily
    )
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    var actionsExpanded by remember(message.id) { mutableStateOf(false) }
    // 回合小票入口：仅助手消息、落账且通过可见性判断时，才在展开的操作区露出小票按钮。
    // 可见性/派生逻辑与旧 TurnReceiptMessageSection 共用 rememberTurnReceiptMessageView，不重复实现。
    val receiptStore: TurnReceiptStore? = if (message.role == MessageRole.ASSISTANT && conversationId != null) {
        koinInject<TurnReceiptStore>()
    } else {
        null
    }
    val receiptView = if (receiptStore != null && conversationId != null) {
        rememberTurnReceiptMessageView(
            conversationId = conversationId,
            message = message,
            store = receiptStore,
            modelsByConfigId = turnReceiptModelsByConfigId,
        )
    } else {
        null
    }
    var showTurnReceipt by remember(message.id, receiptView?.entry?.id) { mutableStateOf(false) }
    val navController = LocalNavController.current
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val isUser = message.role == MessageRole.USER
    val hasParts = !message.parts.isEmptyUIMessage()
    val hasText = message.parts.any { it is UIMessagePart.Text && it.text.isNotBlank() }
    val senderName = if (isUser) {
        settings.userNickname.ifEmpty { stringResource(R.string.user_default_name) }
    } else {
        assistant?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.assistant_page_default_assistant)
    }
    val showAssistantAvatar = !isUser && hasParts && settings.showModelIcon &&
        (model != null || assistant?.useAssistantAvatar == true)
    val showUserAvatar = isUser && hasParts && settings.showUserAvatar
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (hasParts) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            ) {
                if (showAssistantAvatar) {
                    ChatMessageAssistantAvatar(
                        message = message,
                        model = model,
                        assistant = assistant,
                        loading = loading,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Column(
                    modifier = Modifier.weight(1f, fill = false),
                    horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (settings.showSenderName) {
                        Text(
                            text = senderName,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = chatOverlayTextColor(
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                overlay = settings.lightOverlayText,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    CompositionLocalProvider(
                        LocalTextStyle provides textStyle,
                        LocalWorkspaceId provides assistant?.workspaceId?.toString(),
                        LocalChatOverlayText provides settings.lightOverlayText,
                    ) {
                        message.quote?.takeIf { it.entries.isNotEmpty() }?.let { quote ->
                            ChatMessageQuoteCard(
                                quote = quote,
                                onEntryClick = onQuoteEntryClick,
                            )
                        }
                        MessagePartsBlock(
                            assistant = assistant,
                            role = message.role,
                            parts = message.parts,
                            annotations = message.annotations,
                            loading = loading,
                            model = model,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            onTranslateReasoning = onTranslateReasoning?.let { callback ->
                                { locale: Locale -> callback(message, locale) }
                            },
                            onMessageClick = if (hasText) {
                                { actionsExpanded = !actionsExpanded }
                            } else {
                                null
                            },
                        )

                        message.translation?.let { translation ->
                            CollapsibleTranslationText(
                                content = translation,
                                onClickCitation = {}
                            )
                        }
                    }

                    EditedFilesList(
                        parts = message.parts,
                        assistant = assistant,
                    )

                    ProvideTextStyle(textStyle) {
                        ChatMessageNerdLine(message = message, model = model)
                    }

                    val showActions = if (hasText) {
                        actionsExpanded && !(lastMessage && loading)
                    } else {
                        if (lastMessage) !loading else hasParts
                    }

                    val motionScheme = MaterialTheme.motionScheme
                    AnimatedVisibility(
                        visible = showActions,
                        enter = slideInVertically(motionScheme.defaultSpatialSpec()) { it / 2 } +
                            fadeIn(motionScheme.defaultEffectsSpec()),
                        exit = slideOutVertically(motionScheme.fastSpatialSpec()) { it / 2 } +
                            fadeOut(motionScheme.fastEffectsSpec())
                    ) {
                        Column(
                            modifier = Modifier.animateContentSize()
                        ) {
                            ChatMessageActionButtons(
                                message = message,
                                onRegenerate = onRegenerate,
                                node = node,
                                onUpdate = onUpdate,
                                onOpenActionSheet = {
                                    showActionsSheet = true
                                },
                                onTranslate = onTranslate,
                                onClearTranslation = onClearTranslation
                                ,
                                onQuote = onQuote,
                                onOpenTurnReceipt = receiptView?.let { { showTurnReceipt = true } },
                            )
                        }
                    }
                }
                if (showUserAvatar) {
                    Spacer(Modifier.width(8.dp))
                    ChatMessageUserAvatar(
                        message = message,
                        avatar = settings.userAvatar,
                        nickname = settings.userNickname,
                    )
                }
            }
        }
    }
    if (showActionsSheet) {
        ChatMessageActionsSheet(
            message = message,
            onEdit = onEdit,
            onDelete = onDelete,
            onShare = onShare,
            onFork = onFork,
            model = model,
            onSelectAndCopy = {
                showSelectCopySheet = true
            },
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onWebViewPreview = {
                val textContent = message.parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()
                if (textContent.isNotBlank()) {
                    val htmlContent = buildMarkdownPreviewHtml(
                        context = context,
                        markdown = textContent,
                        colorScheme = colorScheme
                    )
                    val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
                    navController.navigate(Screen.WebView(contentId = contentId))
                }
            },
            onQuote = onQuote,
            onFollowUp = onFollowUp.takeIf { message.role == MessageRole.USER },
            onDismissRequest = {
                showActionsSheet = false
            }
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = message,
            onDismissRequest = {
                showSelectCopySheet = false
            }
        )
    }

    // 操作区小票按钮打开的居中详情弹窗（不再在气泡下方渲染小票卡，也不从底部弹出）。
    if (showTurnReceipt && receiptView != null && receiptStore != null && conversationId != null) {
        TurnReceiptMessageDialog(
            conversationId = conversationId,
            store = receiptStore,
            initialReceiptId = receiptView.entry.id,
            fallbackView = receiptView,
            onDismiss = { showTurnReceipt = false },
        )
    }
}

// 思考链折叠时默认保留的尾部步骤数

@OptIn(FlowPreview::class)
@Composable
private fun MessagePartsBlock(
    assistant: Assistant?,
    role: MessageRole,
    model: Model?,
    parts: List<UIMessagePart>,
    annotations: List<UIMessageAnnotation>,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onTranslateReasoning: ((Locale) -> Unit)? = null,
    onMessageClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // 消息输出HapticFeedback
    val hapticFeedback = LocalHapticFeedback.current
    val settings = LocalSettings.current
    val displaySetting = settings.displaySetting
    val material = rememberMaterialPolicy(displaySetting)
    val darkMode = LocalDarkMode.current
    val hasBackdrop = LocalChatBackdrop.current
    // 深色聊天表面：深色主题，或浅色主题下开启「浅色浮层文字」的底图聊天区（底图按暗图处理）。
    // 仅「有底图」不足以判定为暗色，浅色壁纸仍使用主题的浅色气泡。
    val darkChatSurface = darkMode || (hasBackdrop && LocalChatOverlayText.current)
    val userBubbleCustomColor =
        (if (darkMode) displaySetting.userBubbleColorDark else displaySetting.userBubbleColorLight)
            ?.let { Color(it.toInt()) }
    val assistantBubbleCustomColor =
        (if (darkMode) displaySetting.assistantBubbleColorDark else displaySetting.assistantBubbleColorLight)
            ?.let { Color(it.toInt()) }
    val userBubbleColor = userBubbleCustomColor ?: if (darkChatSurface) {
        DarkGlassUserFill
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val assistantBubbleColor = assistantBubbleCustomColor ?: if (darkChatSurface) {
        DarkGlassAssistantFill
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    // 默认气泡：浅色表面沿用主题的 on-container 文字色，深色表面用深色玻璃配套的浅色文字；
    // 自定义气泡不指定偏好，由对比度逻辑在近白与近黑之间选。对比度不足 4.5:1 时都会回退。
    val userBubblePreferredTextColor = when {
        userBubbleCustomColor != null -> null
        darkChatSurface -> DarkGlassUserText
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val assistantBubblePreferredTextColor = when {
        assistantBubbleCustomColor != null -> null
        darkChatSurface -> DarkGlassAssistantText
        else -> MaterialTheme.colorScheme.onSurface
    }
    // 有底图时默认深色玻璃保留最低覆盖度，避免调低气泡不透明度或底图局部过亮时白字被洗掉；
    // 仅对未自定义颜色的气泡生效，自定义颜色仍按用户设定的不透明度与既有对比度规则绘制。
    val darkGlassBackdropAlpha = if (darkChatSurface && hasBackdrop) {
        maxOf(displaySetting.bubbleOpacity, DarkGlassMinBackdropAlpha)
    } else {
        displaySetting.bubbleOpacity
    }
    val userBubbleAlpha =
        if (userBubbleCustomColor == null) darkGlassBackdropAlpha else displaySetting.bubbleOpacity
    val assistantBubbleAlpha =
        if (assistantBubbleCustomColor == null) darkGlassBackdropAlpha else displaySetting.bubbleOpacity
    val partsState by rememberUpdatedState(parts)

    val handleClickCitation: (String) -> Unit = remember {
        handler@{ citationId ->
            partsState.forEach { part ->
                if (part is UIMessagePart.Tool && part.toolName == "search_web" && part.isExecuted) {
                    val outputText = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                    val items =
                        runCatching { JsonInstant.parseToJsonElement(outputText).jsonObject["items"]?.jsonArray }.getOrNull()
                            ?: return@forEach
                    items.forEach { item ->
                        val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                        val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                        if (citationId == id) {
                            context.openUrl(url)
                            return@handler
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(settings.displaySetting) {
        snapshotFlow { partsState }
            .debounce(50.milliseconds)
            .collect { parts ->
                if (parts.isNotEmpty() && loading && settings.displaySetting.enableMessageGenerationHapticEffect) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                }
            }
    }

    // Render parts in original order (group thinking/tool as chain-of-thought)
    val groupedParts = remember(parts) { parts.groupMessageParts() }
    val generatedImages = remember(parts) {
        parts
            .filterIsInstance<UIMessagePart.Tool>()
            .filter { it.toolName == "generate_image" && it.isExecuted }
            .flatMap { tool -> tool.output.filterIsInstance<UIMessagePart.Image>() }
            .map { it.url }
            .filter { it.isNotBlank() }
    }
    groupedParts.fastForEach { block ->
        when (block) {
            is MessagePartBlock.ThinkingBlock -> {
                if (block.steps.isNotEmpty()) {
                    ChatMessageThinkingBlock(
                        steps = block.steps,
                        model = model,
                        assistant = assistant,
                        loading = loading,
                        onToolApproval = onToolApproval,
                        onToolAnswer = onToolAnswer,
                        onTranslateReasoning = onTranslateReasoning,
                    )
                }
            }

            is MessagePartBlock.ChartBlock -> key(block.index) {
                val spec = remember(block.tool.input) { ChartSpec.fromJson(block.tool.inputAsJson()) }
                spec?.let { ChartCard(spec = it) }
            }

            is MessagePartBlock.ContentBlock -> key(block.index) {
                when (val part = block.part) {
                    is UIMessagePart.Text -> {
                        // 只有正在生成的最后一段文字可能停在没写完的语法上
                        val streamingText = loading && block.index == parts.lastIndex
                        val textContent = @Composable {
                            if (role == MessageRole.USER) {
                                // 人类思考链：一条消息里塞了思考和正文，显示时拆开
                                val ht = remember(part.text) { splitHumanThought(part.text) }
                                Column(
                                    horizontalAlignment = Alignment.End,
                                ) {
                                    if (ht.chain != null) {
                                        HumanThoughtFold(
                                            chain = ht.chain!!,
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                                .copy(alpha = settings.displaySetting.bubbleOpacity),
                                        )
                                    }
                                    ChatMessageBubble(
                                        role = role,
                                        color = userBubbleColor.copy(alpha = userBubbleAlpha),
                                        material = material,
                                        onClick = { onMessageClick?.invoke() },
                                        modifier = Modifier.animateContentSize(),
                                        preferredContentColor = userBubblePreferredTextColor,
                                    ) { contentColor ->
                                        MarkdownBlock(
                                            content = ht.body.replaceRegexes(
                                                assistant = assistant,
                                                scope = AssistantAffectScope.USER,
                                                visual = true,
                                            ),
                                            onClickCitation = handleClickCitation,
                                            linkColor = contentColor,
                                            quoteTextColor = contentColor,
                                        )
                                    }
                                }
                            } else {
                                if (settings.displaySetting.showAssistantBubble) {
                                    val content = part.text.replaceRegexes(
                                        assistant = assistant,
                                        scope = AssistantAffectScope.ASSISTANT,
                                        visual = true,
                                    )
                                    val splitByParagraph = settings.displaySetting.splitAssistantBubbleByParagraph
                                    // 拆成多个气泡只影响显示，消息本身还是一条
                                    val paragraphs = remember(content, splitByParagraph) {
                                        if (splitByParagraph) {
                                            splitMarkdownParagraphs(content).ifEmpty { listOf(content) }
                                        } else {
                                            listOf(content)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        paragraphs.fastForEachIndexed { index, paragraph ->
                                            key(index) {
                                                ChatMessageBubble(
                                                    role = role,
                                                    color = assistantBubbleColor.copy(alpha = assistantBubbleAlpha),
                                                    material = material,
                                                    streaming = streamingText,
                                                    onClick = { onMessageClick?.invoke() },
                                                    modifier = Modifier.animateContentSize(),
                                                    preferredContentColor = assistantBubblePreferredTextColor,
                                                ) { contentColor ->
                                                    MarkdownBlock(
                                                        content = paragraph,
                                                        streaming = streamingText && index == paragraphs.lastIndex,
                                                        onClickCitation = handleClickCitation,
                                                        linkColor = contentColor,
                                                        quoteTextColor = contentColor,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    val noBubbleInteraction = remember { MutableInteractionSource() }
                                    MarkdownBlock(
                                        content = part.text.replaceRegexes(
                                            assistant = assistant,
                                            scope = AssistantAffectScope.ASSISTANT,
                                            visual = true,
                                        ),
                                        streaming = streamingText,
                                        onClickCitation = handleClickCitation,
                                        modifier = Modifier
                                            .animateContentSize()
                                            .then(
                                                if (onMessageClick != null) {
                                                    Modifier.clickable(
                                                        interactionSource = noBubbleInteraction,
                                                        indication = null,
                                                    ) { onMessageClick?.invoke() }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                    )
                                }
                            }
                        }

                        // Markdown 由 BetterText 渲染，要用它自己的选择容器；生成中也可以选择
                        SelectableContent {
                            textContent()
                        }
                    }

                    is UIMessagePart.Video -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.Video01,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Audio -> {
                        val isVoice = part.metadata?.get("kind")?.toString()?.contains("voice") == true
                        if (isVoice) {
                            VoiceBubble(
                                url = part.url,
                                english = part.metadata?.get("en")?.toString()?.trim('"').orEmpty(),
                                chinese = part.metadata?.get("zh")?.toString()?.trim('"').orEmpty(),
                            )
                        } else {
                            ChatMessageMediaTile(
                                icon = HugeIcons.MusicNote03,
                                onClick = { context.openLocalFile(part.url) },
                            )
                        }
                    }

                    is UIMessagePart.Image -> {
                        val isImageLoading =
                            part.url.isBlank() || part.url.matches(Regex("^data:image/[^;]*;base64,\\s*$"))
                        if (isImageLoading) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .shimmer(isLoading = true)
                            )
                        } else {
                            ZoomableAsyncImage(
                                model = part.url,
                                contentDescription = null,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.large)
                                    .height(72.dp)
                            )
                        }
                    }

                    is UIMessagePart.Document -> {
                        ChatMessageFileChip(
                            text = part.fileName,
                            onClick = { context.openLocalFile(part.url) },
                            icon = {
                                when (part.mime) {
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.docx),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    "application/pdf" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.pdf),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    else -> {
                                        Icon(
                                            imageVector = HugeIcons.File02,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        // Skip unknown part types (e.g., deprecated ToolCall, ToolResult, Search)
                    }
                }
            }
        }
    }

    if (role == MessageRole.ASSISTANT && generatedImages.isNotEmpty()) {
        ChatMessageGeneratedImages(urls = generatedImages)
    }

    // Annotations (always rendered at the end)
    if (annotations.isNotEmpty()) {
        ChatMessageCitations(annotations = annotations)
    }
}

private val BubbleCorner = 20.dp
private val BubblePressedCorner = 10.dp
private val BubbleLightText = Color.White
private val BubbleDarkText = Color(0xFF111114)

// 深色聊天表面的默认气泡色，与 DESIGN.md「深色模式气泡」及气泡颜色弹窗的深色建议色一致
private val DarkGlassUserFill = Color(0xFF18233D)
private val DarkGlassAssistantFill = Color(0xFF0D1328)
private val DarkGlassUserText = Color(0xFFFCFCFF)
private val DarkGlassAssistantText = Color(0xFFE8E8E8)

/**
 * 有底图时默认深色玻璃的最小覆盖度。按最坏情况（底图局部为纯白）估算：
 * #18233D / #0D1328 以 0.68 合成到白色上，配套文字 #FCFCFF / #E8E8E8 的对比度约 5.3:1 / 5.2:1，
 * 满足 WCAG AA 正文 4.5:1；LiquidGlass 在底图上仍把上限定在 0.75。
 */
private const val DarkGlassMinBackdropAlpha = 0.68f

/** 把带透明度的前景色按 sRGB 合成到背景上，得到实际看到的底色 */
private fun Color.compositeOver(background: Color): Color {
    val foregroundAlpha = alpha.coerceIn(0f, 1f)
    if (foregroundAlpha >= 0.999f) return copy(alpha = 1f)
    return Color(
        red = red * foregroundAlpha + background.red * (1f - foregroundAlpha),
        green = green * foregroundAlpha + background.green * (1f - foregroundAlpha),
        blue = blue * foregroundAlpha + background.blue * (1f - foregroundAlpha),
        alpha = 1f,
    )
}

/** WCAG 2.x 相对亮度 */
private fun Color.relativeLuminance(): Float {
    fun linearize(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)

    return 0.2126f * linearize(red) + 0.7152f * linearize(green) + 0.0722f * linearize(blue)
}

private fun contrastRatio(first: Color, second: Color): Float {
    val firstLuminance = first.relativeLuminance()
    val secondLuminance = second.relativeLuminance()
    val lighter = maxOf(firstLuminance, secondLuminance)
    val darker = minOf(firstLuminance, secondLuminance)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * 气泡正文颜色：按气泡实际底色的亮度决定文字色，不依赖主题对半透明副本推导出的 contentColor。
 * [effectiveTint] 是 LiquidGlass 实际用来铺底的遮罩色（已完成纯色 / 实时模糊的不透明度收敛），
 * 这里只负责把它合成到估算背景上；有底图且开启「浅色浮层文字」时背景按深色照片估算。
 * 默认气泡带入与底色配套的偏好文字色（深色玻璃为浅色文字），只有对比度不足 4.5:1 时才回退；
 * 自定义气泡不指定偏好，直接在近白与近黑之间选对比度更高的一种。
 */
@Composable
private fun rememberBubbleContentColor(effectiveTint: Color, preferredContentColor: Color?): Color {
    val hasBackdrop = LocalChatBackdrop.current
    val overlayText = LocalChatOverlayText.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    return remember(effectiveTint, hasBackdrop, overlayText, surfaceColor, preferredContentColor) {
        // 有底图且开启浅色浮层文字时，聊天背景按深色照片估算
        val backdropColor = if (hasBackdrop && overlayText) Color.Black else surfaceColor
        val baseColor = effectiveTint.compositeOver(backdropColor)
        if (preferredContentColor != null && contrastRatio(baseColor, preferredContentColor) >= 4.5f) {
            preferredContentColor
        } else {
            val lightTextContrast = contrastRatio(baseColor, BubbleLightText)
            val darkTextContrast = contrastRatio(baseColor, BubbleDarkText)
            if (lightTextContrast >= darkTextContrast) BubbleLightText else BubbleDarkText
        }
    }
}

/**
 * 消息气泡：四角统一大圆角（和 Aru 一样没有小尾巴）；可点击时按下圆角跟着收紧
 */
@Composable
private fun ChatMessageBubble(
    role: MessageRole,
    color: Color,
    material: ResolvedMaterial,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    preferredContentColor: Color? = null,
    /** 正在流式生成的文字气泡暂不启用实时模糊，避免逐字刷新时整层重算；读完自动恢复。 */
    streaming: Boolean = false,
    content: @Composable (contentColor: Color) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val corner = lerp(BubbleCorner, BubblePressedCorner, pressProgress)
    val shape = RoundedCornerShape(corner)
    val hasBackdrop = LocalChatBackdrop.current
    // 流式生成的文字气泡、未开气泡实时模糊、被降档或没有底图来源时都不挂 Haze 层。
    val bubbleBlurActive = !streaming &&
        material.bubbleRealtime &&
        hasBackdrop &&
        LocalChatBubbleHaze.current != null
    // 气泡文字色、底色透明度与背景模糊共用同一份实际状态，避免没真正挂 Haze 时也套用实时档的透明范围。
    val effectiveFill = bubbleFillColor(
        tint = color,
        hasBackdrop = hasBackdrop,
        solid = material.solidInterfaces,
        realtimeBlur = bubbleBlurActive,
    )
    val contentColor = rememberBubbleContentColor(effectiveFill, preferredContentColor)
    // 浅色主题的深色玻璃气泡也使用深色系的细边与流光，避免亮边过重
    val darkChatSurface = LocalDarkMode.current || (hasBackdrop && LocalChatOverlayText.current)
    Box(
        modifier = modifier
            .liquidGlassBubble(
                bubbleShape = shape,
                tint = color,
                dark = darkChatSurface,
                material = material,
                blurActive = bubbleBlurActive,
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interactionSource, indication = ripple(), onClick = onClick)
                } else {
                    Modifier
                },
            )
            // MarkdownBlock 自带 4dp 的水平内边距
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content(contentColor) }
    }
}

@Composable
private fun ChatMessageCitations(annotations: List<UIMessageAnnotation>) {
    var expand by remember { mutableStateOf(false) }
    val urls = remember(annotations) {
        annotations.map { annotation ->
            when (annotation) {
                is UIMessageAnnotation.UrlCitation -> annotation.url
            }
        }
    }
    Column(
        modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChatMessageFileChip(
            text = stringResource(R.string.citations_count, annotations.size),
            onClick = { expand = !expand },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = { FaviconRow(urls = urls, size = 18.dp) },
        )
        if (expand) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelMedium.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        annotations.fastForEachIndexed { index, annotation ->
                            when (annotation) {
                                is UIMessageAnnotation.UrlCitation -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Favicon(annotation.url, modifier = Modifier.size(20.dp))
                                        Text(
                                            text = buildAnnotatedString {
                                                append("${index + 1}. ")
                                                withLink(LinkAnnotation.Url(annotation.url)) {
                                                    append(annotation.title.urlDecode())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 人类思考链的一条消息拆成两半。不是这种消息就原样返回。 */
internal data class HumanThought(val chain: String?, val body: String)

internal fun splitHumanThought(text: String): HumanThought {
    val chainTag = "【人类思考链】"
    val bodyTag = "【正文回复】"
    val ci = text.indexOf(chainTag)
    val bi = text.indexOf(bodyTag)
    if (ci < 0 || bi < 0 || bi < ci) return HumanThought(null, text)
    val chain = text.substring(ci + chainTag.length, bi).trim()
    val body = text.substring(bi + bodyTag.length).trim()
    return HumanThought(
        chain = chain.ifBlank { "（为空）" },
        body = body,
    )
}

/** 折叠的「思考链」，点了展开全文。不显示时长。 */
@Composable
private fun HumanThoughtFold(chain: String, containerColor: androidx.compose.ui.graphics.Color) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .animateContentSize()
            .clip(RoundedCornerShape(14.dp))
            .background(containerColor)
            .clickable { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = HugeIcons.Idea01,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "思考链",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 5.dp),
            )
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            Text(
                text = chain,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, start = 19.dp),
            )
        }
    }
}
