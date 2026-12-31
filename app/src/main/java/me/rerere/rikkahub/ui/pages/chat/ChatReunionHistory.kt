package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.pow
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.reunion.ReunionArchive
import me.rerere.rikkahub.data.reunion.ReunionHistoryPage
import me.rerere.rikkahub.data.reunion.ReunionMessage
import me.rerere.rikkahub.data.reunion.ReunionStore
import me.rerere.rikkahub.data.reunion.ReunionSummary
import me.rerere.rikkahub.ui.components.message.LocalChatBackdrop
import me.rerere.rikkahub.ui.components.message.LocalChatBubbleHaze
import me.rerere.rikkahub.ui.components.message.LocalChatOverlayText
import me.rerere.rikkahub.ui.components.message.bubbleFillColor
import me.rerere.rikkahub.ui.components.message.chatOverlayTextColor
import me.rerere.rikkahub.ui.components.message.liquidGlassBubble
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy

private const val REUNION_HISTORY_PAGE_SIZE = 30
private const val REUNION_HISTORY_MSG_KEY_PREFIX = "reunion-history-msg-"
private const val REUNION_HISTORY_MAX_LAYOUT_WAIT_FRAMES = 12

private val ReunionBubbleCorner = 20.dp
private val ReunionBubbleLightText = Color.White
private val ReunionBubbleDarkText = Color(0xFF111114)
private val ReunionDarkGlassUserFill = Color(0xFF18233D)
private val ReunionDarkGlassAssistantFill = Color(0xFF0D1328)
private val ReunionDarkGlassUserText = Color(0xFFFCFCFF)
private val ReunionDarkGlassAssistantText = Color(0xFFE8E8E8)
private const val ReunionDarkGlassMinBackdropAlpha = 0.68f

/**
 * 顶部虚拟历史的定位锚点：旧消息 prepend 后，用同一 key 的 item 回到原来的视口位置。
 * [offset] 是该项相对于列表视口起点的像素偏移（可能为负）；[totalItemCount] 是变更前的总项数。
 */
internal data class ReunionHistoryAnchor(
    val key: String,
    val offset: Int,
    val totalItemCount: Int,
)

/**
 * 绑定某会话的只读重逢历史状态。只在内存里持有当前已加载的页，不写 Conversation.messageNodes，
 * 也不改数据库；会话切换时由 remember(conversationId) 重建。
 */
@Stable
class ReunionHistoryState(val conversationId: Uuid) {
    var archive by mutableStateOf<ReunionArchive?>(null)
        private set
    var messages by mutableStateOf<List<ReunionMessage>>(emptyList())
        private set
    var hasMore by mutableStateOf(false)
        private set
    var loadingInitial by mutableStateOf(false)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var initialized by mutableStateOf(false)
        private set

    /** 顶部提示项 + 已加载的历史消息项；未绑定档案时为 0。 */
    val leadingItemCount: Int
        get() = if (archive == null) 0 else 1 + messages.size

    val topHintKey: String
        get() = "reunion-history-hint-$conversationId"

    private val messageKeyPrefix: String
        get() = "$REUNION_HISTORY_MSG_KEY_PREFIX$conversationId-"

    fun messageKey(message: ReunionMessage): String = "$messageKeyPrefix${message.id}"

    fun isMessageKey(key: Any?): Boolean = key is String && key.startsWith(messageKeyPrefix)

    /** 首屏：按绑定会话找档案，只取最近一页；没有绑定就保持普通聊天列表。 */
    internal suspend fun loadInitial(context: Context) {
        if (loadingInitial) return
        loadingInitial = true
        failed = false
        try {
            val bound = withContext(Dispatchers.IO) {
                ReunionStore.findArchiveByConversation(context, conversationId.toString())
            }
            if (bound == null) {
                archive = null
                messages = emptyList()
                hasMore = false
                return
            }
            archive = bound
            val page = withContext(Dispatchers.IO) {
                val rolling = ReunionStore.latestRollingSummary(context, bound.id)
                // 滚动压缩之后，最新记忆 + 尚未压缩的尾段原文已经作为真实消息种进重逢对话；
                // 虚拟历史只展示更早的原文，避免与 live 消息重复。旧版只有一次性总记忆时仍展示全部原文；
                // 没有任何摘要的小档案则把全部原文都种进 live，虚拟历史为空。
                val hasLegacyFinal = rolling == null &&
                    ReunionStore.listSummaries(context, bound.id, ReunionSummary.KIND_FINAL).isNotEmpty()
                val cutoff = when {
                    rolling != null -> ReunionStore.orderIndexAtSeq(context, bound.id, rolling.seqEnd)
                    hasLegacyFinal -> null
                    else -> 0
                }
                if (cutoff == 0) {
                    ReunionHistoryPage(emptyList(), false)
                } else {
                    ReunionStore.messagesBefore(context, bound.id, cutoff, REUNION_HISTORY_PAGE_SIZE)
                }
            }
            messages = page.messages
            hasMore = page.hasMore
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 读库失败时退化成普通聊天列表，不崩溃也不写入任何消息。
            failed = true
            messages = emptyList()
            hasMore = false
        } finally {
            initialized = true
            loadingInitial = false
        }
    }

    /**
     * 向更早方向游标分页，把旧消息 prepend 到列表头部。真正修改 [messages] 前取好锚点，
     * 变更后通过 [restore] 把锚点项拉回原来的视口偏移。
     */
    internal suspend fun loadOlder(
        context: Context,
        anchorProvider: () -> ReunionHistoryAnchor?,
        restore: suspend (anchor: ReunionHistoryAnchor, added: Int) -> Unit,
    ) {
        val bound = archive ?: return
        if (!hasMore || loadingOlder || loadingInitial || failed) return
        val known = messages
        if (known.isEmpty()) {
            hasMore = false
            return
        }
        loadingOlder = true
        try {
            val page = withContext(Dispatchers.IO) {
                ReunionStore.messagesBefore(
                    context = context,
                    archiveId = bound.id,
                    beforeOrderIndex = known.first().orderIndex,
                    limit = REUNION_HISTORY_PAGE_SIZE,
                )
            }
            val knownIds = known.mapTo(HashSet()) { it.id }
            val older = page.messages.filterNot { it.id in knownIds }
            if (older.isEmpty()) {
                hasMore = false
            } else {
                val anchor = anchorProvider()
                messages = older + known
                hasMore = page.hasMore
                if (anchor != null) {
                    restore(anchor, older.size)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            failed = true
        } finally {
            loadingOlder = false
        }
    }
}

@Composable
internal fun rememberReunionHistoryState(conversationId: Uuid): ReunionHistoryState {
    val context = LocalContext.current.applicationContext
    val state = remember(conversationId) { ReunionHistoryState(conversationId) }
    LaunchedEffect(state, context) {
        state.loadInitial(context)
    }
    return state
}

/**
 * 滑到顶部时自动加载更早一页。首屏最近一页本身不够长时也会继续向前补，直到可滚动或到最早。
 * 只在档案已绑定、已有历史消息且还有更多时触发；失败后等重新进入会话再试，不在失败态里打转。
 */
@Composable
internal fun ReunionHistoryPagerEffect(
    state: ReunionHistoryState,
    listState: LazyListState,
    enabled: Boolean = true,
) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(state, listState, context, enabled) {
        snapshotFlow {
            enabled &&
                state.archive != null &&
                state.messages.isNotEmpty() &&
                state.hasMore &&
                !state.loadingInitial &&
                !state.loadingOlder &&
                !state.failed &&
                listState.firstVisibleItemIndex <= 1
        }
            .distinctUntilChanged()
            .collect { shouldLoad ->
                if (!shouldLoad) return@collect
                state.loadOlder(
                    context = context,
                    anchorProvider = { listState.currentReunionHistoryAnchor(state) },
                    restore = { anchor, added ->
                        restoreReunionHistoryAnchor(
                            state = state,
                            listState = listState,
                            anchor = anchor,
                            added = added,
                        )
                    },
                )
            }
    }
}

private fun LazyListState.currentReunionHistoryAnchor(state: ReunionHistoryState): ReunionHistoryAnchor? {
    val info = layoutInfo
    val visible = info.visibleItemsInfo.firstOrNull { state.isMessageKey(it.key) } ?: return null
    val key = visible.key as? String ?: return null
    return ReunionHistoryAnchor(
        key = key,
        offset = visible.offset,
        totalItemCount = info.totalItemsCount,
    )
}

/**
 * 等新项进入布局后恢复阅读位置：
 * 1. 若 Compose 已按 key 保持锚点在原位，只做必要的像素校正；
 * 2. 否则滚到锚点的新下标，再按视口偏移差做一次像素校正。
 */
private suspend fun restoreReunionHistoryAnchor(
    state: ReunionHistoryState,
    listState: LazyListState,
    anchor: ReunionHistoryAnchor,
    added: Int,
) {
    var waitedFrames = 0
    while (
        listState.layoutInfo.totalItemsCount < anchor.totalItemCount + added &&
        waitedFrames < REUNION_HISTORY_MAX_LAYOUT_WAIT_FRAMES
    ) {
        withFrameNanos { _ -> }
        waitedFrames++
    }

    val kept = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchor.key }
    if (kept != null) {
        val delta = kept.offset - anchor.offset
        if (delta != 0) {
            listState.scrollBy(delta.toFloat())
        }
        return
    }

    val newMessageIndex = state.messages.indexOfFirst { state.messageKey(it) == anchor.key }
    if (newMessageIndex < 0) return
    // 顶部提示项固定占第 0 项，历史消息从第 1 项开始。
    listState.scrollToItem(newMessageIndex + 1)
    withFrameNanos { _ -> }
    val after = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == anchor.key } ?: return
    val delta = after.offset - anchor.offset
    if (delta != 0) {
        listState.scrollBy(delta.toFloat())
    }
}

/**
 * ChatScrollAnchor 按 nodes 下标与 LazyColumn item 下标对齐；在对话节点前垫上虚拟历史数量个
 * 不可锚定的占位节点，避免会话自身的锚点逻辑把历史项误当消息。占位节点带检查点标记，
 * 因此不会成为发送/重新生成的锚点，也不会与真实节点 id 冲突。
 */
internal fun paddedScrollAnchorNodes(
    nodes: List<MessageNode>,
    leadingItemCount: Int,
): List<MessageNode> {
    if (leadingItemCount <= 0) return nodes
    val placeholder = MessageNode(
        messages = listOf(
            UIMessage(
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Text("")),
                isContextCheckpoint = true,
            ),
        ),
    )
    return List(leadingItemCount) { placeholder } + nodes
}

@Composable
internal fun ReunionHistoryTopHint(
    state: ReunionHistoryState,
    modifier: Modifier = Modifier,
) {
    val displaySetting = LocalSettings.current.displaySetting
    val text = when {
        state.loadingInitial || state.loadingOlder || (state.hasMore && !state.failed) -> "加载更早的往事…"
        state.failed -> "往昔暂时读不出来"
        state.messages.isEmpty() -> "还没有更早的往事"
        else -> "已经到最早了"
    }
    val color = if (state.failed) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.82f)
    } else {
        chatOverlayTextColor(
            themeColor = MaterialTheme.colorScheme.onSurfaceVariant,
            overlay = displaySetting.lightOverlayText,
            alpha = 0.68f,
        )
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = color,
        textAlign = TextAlign.Center,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/**
 * 只读历史消息项：原文正文 + 可见时间；不渲染 thinking、工具 JSON、操作栏或选择能力。
 * 排版与气泡配色复用聊天页同一套主题/底图/对比度规则，角色与现有消息一致（诉诉右侧、先生左侧）。
 */
@Composable
internal fun ReunionHistoryMessageItem(
    message: ReunionMessage,
    settings: Settings,
    modifier: Modifier = Modifier,
) {
    val displaySetting = settings.displaySetting
    val material = rememberMaterialPolicy(displaySetting)
    val darkMode = LocalDarkMode.current
    val hasBackdrop = LocalChatBackdrop.current
    // 与 ChatMessage 保持同一判定：深色主题，或浅色主题下叠加「浅色浮层文字」的底图聊天区。
    val darkChatSurface = darkMode || (hasBackdrop && LocalChatOverlayText.current)
    val isUser = message.isUser

    val userBubbleCustomColor =
        (if (darkMode) displaySetting.userBubbleColorDark else displaySetting.userBubbleColorLight)
            ?.let { Color(it.toInt()) }
    val assistantBubbleCustomColor =
        (if (darkMode) displaySetting.assistantBubbleColorDark else displaySetting.assistantBubbleColorLight)
            ?.let { Color(it.toInt()) }
    val userBubbleColor = userBubbleCustomColor ?: if (darkChatSurface) {
        ReunionDarkGlassUserFill
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val assistantBubbleColor = assistantBubbleCustomColor ?: if (darkChatSurface) {
        ReunionDarkGlassAssistantFill
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val userBubblePreferredTextColor = when {
        userBubbleCustomColor != null -> null
        darkChatSurface -> ReunionDarkGlassUserText
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val assistantBubblePreferredTextColor = when {
        assistantBubbleCustomColor != null -> null
        darkChatSurface -> ReunionDarkGlassAssistantText
        else -> MaterialTheme.colorScheme.onSurface
    }
    val darkGlassBackdropAlpha = if (darkChatSurface && hasBackdrop) {
        maxOf(displaySetting.bubbleOpacity, ReunionDarkGlassMinBackdropAlpha)
    } else {
        displaySetting.bubbleOpacity
    }
    val bubbleColor = if (isUser) userBubbleColor else assistantBubbleColor
    val bubbleAlpha = if (isUser) {
        if (userBubbleCustomColor == null) darkGlassBackdropAlpha else displaySetting.bubbleOpacity
    } else {
        if (assistantBubbleCustomColor == null) darkGlassBackdropAlpha else displaySetting.bubbleOpacity
    }
    val preferredTextColor = if (isUser) userBubblePreferredTextColor else assistantBubblePreferredTextColor
    // Assistant 是否带气泡与普通聊天一致；用户消息始终是气泡。
    val showBubble = isUser || displaySetting.showAssistantBubble

    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(displaySetting)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * displaySetting.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * displaySetting.fontSizeRatio,
        fontFamily = chatFontFamily,
    )
    val metaColor = chatOverlayTextColor(
        themeColor = MaterialTheme.colorScheme.onSurfaceVariant,
        overlay = displaySetting.lightOverlayText,
        alpha = 0.72f,
    )
    val metaText = remember(message.roleLabel, message.timestamp, displaySetting.showSenderName) {
        buildString {
            if (displaySetting.showSenderName) {
                append(message.roleLabel)
                append(" · ")
            }
            append(formatReunionHistoryTimestamp(message.timestamp))
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = metaText,
            style = MaterialTheme.typography.labelSmall,
            color = metaColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        CompositionLocalProvider(
            LocalTextStyle provides textStyle,
            LocalChatOverlayText provides displaySetting.lightOverlayText,
        ) {
            if (showBubble) {
                val shape = RoundedCornerShape(ReunionBubbleCorner)
                val tint = bubbleColor.copy(alpha = bubbleAlpha)
                val bubbleBlurActive = material.bubbleRealtime &&
                    hasBackdrop &&
                    LocalChatBubbleHaze.current != null
                val effectiveFill = bubbleFillColor(
                    tint = tint,
                    hasBackdrop = hasBackdrop,
                    solid = material.solidInterfaces,
                    realtimeBlur = bubbleBlurActive,
                )
                val contentColor = rememberReunionHistoryBubbleContentColor(effectiveFill, preferredTextColor)
                Box(
                    modifier = Modifier
                        .liquidGlassBubble(
                            bubbleShape = shape,
                            tint = tint,
                            dark = darkChatSurface,
                            material = material,
                            blurActive = bubbleBlurActive,
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    CompositionLocalProvider(LocalContentColor provides contentColor) {
                        MarkdownBlock(
                            content = message.content,
                            linkColor = contentColor,
                            quoteTextColor = contentColor,
                        )
                    }
                }
            } else {
                MarkdownBlock(
                    content = message.content,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

private fun formatReunionHistoryTimestamp(timestamp: String): String {
    val raw = timestamp.trim()
    if (raw.isEmpty()) return "时间不详"
    return if (
        raw.length >= 16 &&
        raw[4] == '-' &&
        raw[7] == '-' &&
        (raw[10] == 'T' || raw[10] == ' ')
    ) {
        raw.substring(0, 16).replace('T', ' ')
    } else {
        raw
    }
}

/** 把带透明度的前景色按 sRGB 合成到背景上，得到实际看到的底色。 */
private fun Color.reunionCompositeOver(background: Color): Color {
    val foregroundAlpha = alpha.coerceIn(0f, 1f)
    if (foregroundAlpha >= 0.999f) return copy(alpha = 1f)
    return Color(
        red = red * foregroundAlpha + background.red * (1f - foregroundAlpha),
        green = green * foregroundAlpha + background.green * (1f - foregroundAlpha),
        blue = blue * foregroundAlpha + background.blue * (1f - foregroundAlpha),
        alpha = 1f,
    )
}

/** WCAG 2.x 相对亮度。 */
private fun Color.reunionRelativeLuminance(): Float {
    fun linearize(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)

    return 0.2126f * linearize(red) + 0.7152f * linearize(green) + 0.0722f * linearize(blue)
}

private fun reunionContrastRatio(first: Color, second: Color): Float {
    val firstLuminance = first.reunionRelativeLuminance()
    val secondLuminance = second.reunionRelativeLuminance()
    val lighter = maxOf(firstLuminance, secondLuminance)
    val darker = minOf(firstLuminance, secondLuminance)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/**
 * 历史气泡正文色：与聊天气泡相同，按实际底色亮度选文字色；默认深色玻璃带浅色偏好，
 * 对比度不足 4.5:1 时回退到近白/近黑，自定义色则直接按对比度择优。
 */
@Composable
private fun rememberReunionHistoryBubbleContentColor(
    effectiveTint: Color,
    preferredContentColor: Color?,
): Color {
    val hasBackdrop = LocalChatBackdrop.current
    val overlayText = LocalChatOverlayText.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    return remember(effectiveTint, hasBackdrop, overlayText, surfaceColor, preferredContentColor) {
        val backdropColor = if (hasBackdrop && overlayText) Color.Black else surfaceColor
        val baseColor = effectiveTint.reunionCompositeOver(backdropColor)
        if (preferredContentColor != null && reunionContrastRatio(baseColor, preferredContentColor) >= 4.5f) {
            preferredContentColor
        } else {
            val lightTextContrast = reunionContrastRatio(baseColor, ReunionBubbleLightText)
            val darkTextContrast = reunionContrastRatio(baseColor, ReunionBubbleDarkText)
            if (lightTextContrast >= darkTextContrast) ReunionBubbleLightText else ReunionBubbleDarkText
        }
    }
}
