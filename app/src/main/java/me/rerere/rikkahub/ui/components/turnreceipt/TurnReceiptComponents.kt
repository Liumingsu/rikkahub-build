package me.rerere.rikkahub.ui.components.turnreceipt

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.rikkahub.data.usage.TurnLine
import me.rerere.rikkahub.data.usage.TurnLineTone
import me.rerere.rikkahub.data.usage.TurnReceiptCalculator
import me.rerere.rikkahub.data.usage.TurnReceiptKind
import me.rerere.rikkahub.data.usage.TurnReceiptLegacy
import me.rerere.rikkahub.data.usage.TurnReceiptPricing
import me.rerere.rikkahub.data.usage.TurnReceiptPresenter
import me.rerere.rikkahub.data.usage.TurnReceiptSessionView
import me.rerere.rikkahub.data.usage.TurnReceiptStore
import me.rerere.rikkahub.data.usage.TurnReceiptView
import me.rerere.rikkahub.ui.components.message.ElowenCenterDialog
import kotlin.uuid.Uuid

/**
 * 027 回合小票 UI 组件（新增文件，不改既有页面）。
 *
 * 三层：
 * - [TurnReceiptInlineRow]：纯展示的"小票条"（tokens + 估算费用 + 箭头），放进任意列表；
 * - [TurnReceiptMessageSection]：旧的自包含入口（兼容保留）—— 找到/派生本消息的回执 → 在小票条上点击弹出居中详情；
 * - [rememberTurnReceiptMessageView]：供气泡操作区小票按钮与旧入口共用的可见性/派生逻辑；
 *   流式中的消息直接跳过，不写入、不展示、不影响生成；
 * - [TurnReceiptMessageDialog] / [TurnReceiptDetailDialog]：屏幕中央的小票详情弹窗（会话累计 + 本回合 + 其他回合）；
 * - [TurnReceiptDetailSheet]：旧底部弹层签名，仅作兼容别名委托到居中弹窗；
 * - [TurnReceiptSummaryCard] / [TurnReceiptTurnCard]：详情与列表积木，整页复用于 TurnReceiptPage。
 *
 * 所有金额来自 TurnReceiptPresenter（估算），未计价时显示"费用未知"，不会出现 0 或伪造金额。
 */
@Composable
fun TurnReceiptInlineRow(
    view: TurnReceiptView,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val priced = view.resolution.pricing != null
    Surface(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = HugeIcons.TransactionHistory,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = TurnReceiptPresenter.compactTokenLine(view),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = TurnReceiptPresenter.compactCostLine(view),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (priced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = TurnReceiptPresenter.inlineMetaLine(view),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = "查看本回合小票",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 找到/派生本消息的回执并判断是否应在消息流中露出入口。
 *
 * 返回 null 表示不展示：消息未完成（finishedAt == null）、存在未落账的临时回执、关闭"保存回合小票"、
 * 或 [TurnReceiptPresenter.shouldShowInMessage] 为 false（普通单步且无费用的回复、单步不慢等）。
 * 供气泡操作区的小票按钮（[ChatMessage] 经此取状态）与旧入口 [TurnReceiptMessageSection] 共用，
 * 避免查找/派生逻辑在多个入口重复；本函数只读，不写入、不改 message、不参与生成流程。
 *
 * - 有临时回执（provisional：流式中、待审批、或整轮尚未收尾而某步已结束）时先不展示，
 *   避免每步结束闪现又跳动；正式回执落账后临时条目被清掉，自然显示；
 * - 未落账但消息已完成的旧消息会即时派生（reconcileLegacy 会持久化），仅当该消息存在回执时才返回。
 */
@Composable
internal fun rememberTurnReceiptMessageView(
    conversationId: String,
    message: UIMessage,
    store: TurnReceiptStore,
    modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
): TurnReceiptView? {
    if (message.finishedAt == null) return null
    val entries by store.flowOf(conversationId).collectAsStateWithLifecycle(initialValue = store.cached(conversationId))
    val settings by store.settings.collectAsStateWithLifecycle()
    // 用户关闭"保存回合小票"后，不在历史消息下展示任何回执（重新开启后旧消息可按只读派生恢复）。
    if (!settings.saveReceipts) return null
    val entriesForMessage = remember(entries, message.id) {
        entries.filter { it.assistantMessageId == message.id.toString() }
    }
    val entry = remember(entriesForMessage, message, modelsByConfigId, conversationId) {
        // 只要该消息还有未落账的临时回执（流式中/待审批/步间等待），就整体不显示：
        // 临时条目撤销后这里回落到正式回执或旧消息派生，不会出现"临时→正式"的闪烁或重复。
        if (entriesForMessage.any { it.provisional }) {
            null
        } else {
            entriesForMessage.firstOrNull { it.receiptKind == TurnReceiptKind.RUNTIME }
                ?: entriesForMessage.firstOrNull()
                ?: TurnReceiptLegacy.fromAssistantMessage(
                    message = message,
                    conversationId = conversationId,
                    modelsByConfigId = modelsByConfigId,
                )
        }
    }
    if (entry == null) return null
    val view = remember(entry, settings, conversationId) {
        val resolution = TurnReceiptCalculator.priceForEntry(
            entry = entry,
            context = TurnReceiptPricing.contextFor(entry.model, settings, conversationId),
        )
        val state = TurnReceiptCalculator.classify(entry.effectiveSnapshot())
        TurnReceiptView(
            entry = entry,
            resolution = resolution,
            usageState = state,
            longTurn = TurnReceiptPresenter.isLongTurn(entry),
        )
    }
    // 文档 027：单步、不慢、也没有产生费用（未知价格/零费用/未返回 usage 均不算产生费用）的普通回复不露出摘要。
    if (!TurnReceiptPresenter.shouldShowInMessage(view)) return null
    return view
}

/**
 * 旧的小票自包含入口（兼容保留；当前 ChatMessage 已改为操作区按钮 + [TurnReceiptMessageDialog]）。
 * 自行渲染小票条并打开屏幕中央的详情弹窗；没有可展示小票时（同 [rememberTurnReceiptMessageView] 的可见性判断）
 * 整体不渲染，不写入、不影响生成。
 *
 * 用法：
 * ```
 * TurnReceiptStore.ensureLegacy(...) 由会话层/页面进入时调用一次；
 * TurnReceiptMessageSection(conversationId = conversation.id.toString(), message = message, store = store)
 * ```
 */
@Composable
fun TurnReceiptMessageSection(
    conversationId: String,
    message: UIMessage,
    store: TurnReceiptStore,
    modifier: Modifier = Modifier,
    modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
) {
    val view = rememberTurnReceiptMessageView(
        conversationId = conversationId,
        message = message,
        store = store,
        modelsByConfigId = modelsByConfigId,
    ) ?: return
    var showDialog by remember(message.id, view.entry.id) { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TurnReceiptInlineRow(view = view, onClick = { showDialog = true })
    }
    if (showDialog) {
        TurnReceiptMessageDialog(
            conversationId = conversationId,
            store = store,
            initialReceiptId = view.entry.id,
            fallbackView = view,
            onDismiss = { showDialog = false },
        )
    }
}

/**
 * 回合小票详情弹窗（自订阅会话数据）：会话累计 + 当前回合（默认展开）+ 其他回合列表。
 * 由消息操作区的小票按钮或旧入口 [TurnReceiptMessageSection] 打开，屏幕中央弹出。
 */
@Composable
fun TurnReceiptMessageDialog(
    conversationId: String,
    store: TurnReceiptStore,
    initialReceiptId: String,
    fallbackView: TurnReceiptView,
    onDismiss: () -> Unit,
) {
    val session by store.viewOf(conversationId).collectAsStateWithLifecycle(initialValue = null)
    TurnReceiptDetailDialog(
        session = session,
        initialReceiptId = initialReceiptId,
        fallbackView = fallbackView,
        onDismiss = onDismiss,
    )
}

/**
 * 回合小票居中详情弹窗：标题、关闭（标题栏图标 + 底部"关闭"按钮）、限高与滚动由
 * [ElowenCenterDialog] 统一提供；此处只负责内容。session 为 null（数据尚未加载完）时退回只展示
 * fallbackView 的详情，不让弹窗空白。内容与原底部弹层一致：估算免责声明、会话累计、本回合、其他回合。
 */
@Composable
fun TurnReceiptDetailDialog(
    session: TurnReceiptSessionView?,
    initialReceiptId: String?,
    onDismiss: () -> Unit,
    fallbackView: TurnReceiptView? = null,
) {
    ElowenCenterDialog(
        title = "回合小票（估算）",
        onDismiss = onDismiss,
    ) {
        Text(
            text = TurnReceiptPresenter.ESTIMATE_DISCLAIMER,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            session != null -> {
                TurnReceiptSummaryContent(session)
                val row = session.rows.firstOrNull { it.entry.id == initialReceiptId }
                if (row != null) {
                    Text(
                        "本回合",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TurnReceiptTurnCard(view = row, index = session.rows.indexOf(row), defaultExpanded = true)
                } else if (fallbackView != null) {
                    TurnReceiptTurnCard(view = fallbackView, index = 0, defaultExpanded = true)
                }
                val others = session.rows.filter { it.entry.id != initialReceiptId }
                if (others.isNotEmpty()) {
                    Text(
                        "本会话其他回合",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    others.forEachIndexed { i, item ->
                        TurnReceiptTurnCard(view = item, index = session.rows.indexOf(item).takeIf { it >= 0 } ?: i)
                    }
                }
            }
            fallbackView != null -> TurnReceiptTurnCard(view = fallbackView, index = 0, defaultExpanded = true)
            else -> Text("回执数据加载中…", style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
    }
}

/**
 * 旧底部弹层签名（兼容保留，当前无调用方）：已改为屏幕中央的 [TurnReceiptDetailDialog]。
 * 保留旧名字只做委托，避免旧调用方崩溃；新代码请使用 [TurnReceiptDetailDialog] 或 [TurnReceiptMessageDialog]。
 */
@Composable
fun TurnReceiptDetailSheet(
    session: TurnReceiptSessionView?,
    initialReceiptId: String?,
    onDismiss: () -> Unit,
    fallbackView: TurnReceiptView? = null,
) {
    TurnReceiptDetailDialog(
        session = session,
        initialReceiptId = initialReceiptId,
        fallbackView = fallbackView,
        onDismiss = onDismiss,
    )
}

/** 会话累计摘要卡（可独立用在详情、页面）。 */
@Composable
fun TurnReceiptSummaryCard(
    view: TurnReceiptSessionView,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TurnReceiptSummaryContent(view)
        }
    }
}

@Composable
private fun TurnReceiptSummaryContent(view: TurnReceiptSessionView) {
    Text("会话累计（估算）", style = MaterialTheme.typography.titleSmall)
    Text(
        TurnReceiptPresenter.sessionHeadline(view),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TurnReceiptPresenter.summaryLines(view).forEach { line -> TurnReceiptLineRow(line) }
}

/** 单个回合卡：默认折叠成两行（tokens / 费用），点开是完整明细（含逐次模型调用）。 */
@Composable
fun TurnReceiptTurnCard(
    view: TurnReceiptView,
    index: Int,
    modifier: Modifier = Modifier,
    defaultExpanded: Boolean = false,
) {
    var expanded by remember(view.entry.id, defaultExpanded) { mutableStateOf(defaultExpanded) }
    val priced = view.resolution.pricing != null
    Card(
        modifier = modifier.fillMaxWidth().clickable { expanded = !expanded },
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = TurnReceiptPresenter.turnTitle(view, index),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = TurnReceiptPresenter.compactTokenLine(view),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = TurnReceiptPresenter.compactCostLine(view),
                style = MaterialTheme.typography.bodySmall,
                color = if (priced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
            )
            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                TurnReceiptPresenter.detailLines(view).forEach { line -> TurnReceiptLineRow(line) }
            }
        }
    }
}

@Composable
private fun TurnReceiptLineRow(line: TurnLine) {
    val color: Color = when (line.tone) {
        TurnLineTone.NORMAL -> MaterialTheme.colorScheme.onSurface
        TurnLineTone.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        TurnLineTone.WARN -> MaterialTheme.colorScheme.error
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = line.label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(118.dp),
        )
        Text(
            text = line.value,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}
