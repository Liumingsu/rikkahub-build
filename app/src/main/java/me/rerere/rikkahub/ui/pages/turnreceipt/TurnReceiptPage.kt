package me.rerere.rikkahub.ui.pages.turnreceipt

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.rikkahub.data.usage.TurnCurrency
import me.rerere.rikkahub.data.usage.TurnManualPrice
import me.rerere.rikkahub.data.usage.TurnManualPriceMode
import me.rerere.rikkahub.data.usage.TurnReceiptExport
import me.rerere.rikkahub.data.usage.TurnReceiptPresenter
import me.rerere.rikkahub.data.usage.TurnReceiptStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.turnreceipt.TurnReceiptSummaryCard
import me.rerere.rikkahub.ui.components.turnreceipt.TurnReceiptTurnCard
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.io.File
import kotlin.uuid.Uuid

/**
 * 027 回合小票整页（独立新页面；路由与入口接线见 handoff）。
 *
 * @param conversationId 会话 id（Uuid 字符串）
 * @param messages 会话当前分支消息；用于把旧消息（无运行时回执）派生/补录进会话小票。
 *                 路由页拿不到时留空即可 —— 只要聊天页/小票入口先调用过 reconcileLegacy 也能显示；
 *                 直接以全屏覆盖层方式从 ChatPage 打开时把 conversation.currentMessages 传进来最完整。
 * @param modelsByConfigId TurnModelRefs.indexModels(settings.providers)，让旧消息能按配置 UUID 找回
 *                 providerId 以匹配供应商精确价目；不传则仅按 modelId 匹配。
 * @param onBack 自定义返回动作（例如从 ChatPage 全屏 Dialog 打开时只关闭弹层）。
 *               为 null 时沿用 [BackButton]（真实导航路由里 popBackStack）。
 * @param onOpenSettings 顶栏右侧「小票与费用设置」入口；为 null 时不显示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TurnReceiptPage(
    conversationId: String,
    messages: List<UIMessage> = emptyList(),
    modelsByConfigId: Map<Uuid, Pair<ProviderSetting, Model>> = emptyMap(),
    onBack: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    store: TurnReceiptStore = koinInject(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val view by store.viewOf(conversationId).collectAsStateWithLifecycle(initialValue = null)
    val receiptSettings by store.settings.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 首次进入：把磁盘回执载入缓存；有消息时把旧消息派生回执补录（幂等，不覆盖运行时回执）。
    LaunchedEffect(conversationId, messages) {
        store.receipts(conversationId)
        if (messages.isNotEmpty()) {
            store.reconcileLegacy(conversationId, messages, modelsByConfigId)
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("回合小票") },
                navigationIcon = {
                    // 从 ChatPage 全屏 Dialog 打开时只关闭弹层；真实导航路由仍用 BackButton。
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            androidx.compose.material3.Icon(
                                imageVector = HugeIcons.ArrowLeft01,
                                contentDescription = "返回",
                            )
                        }
                    } else {
                        BackButton()
                    }
                },
                actions = {
                    if (onOpenSettings != null) {
                        IconButton(onClick = onOpenSettings) {
                            androidx.compose.material3.Icon(HugeIcons.Settings02, contentDescription = "小票与费用设置")
                        }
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "save-toggle") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("在本机保存回合小票", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (receiptSettings.saveReceipts) {
                                "开：回执明细只保存在本机；可在设置中关闭。"
                            } else {
                                "关：不记录、不显示、不从旧消息派生；已保存的回执已清除，价格设置保留。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = receiptSettings.saveReceipts,
                        onCheckedChange = { checked -> scope.launch { store.setSaveReceipts(checked) } },
                    )
                }
            }
            val current = view
            if (current == null || current.rows.isEmpty()) {
                item(key = "empty") {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!receiptSettings.saveReceipts) {
                                Text("已关闭本机保存", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "关闭期间不记录、不显示、不从旧消息派生回执；重新开启后新回合恢复记录，旧消息会按只读证据重新派生。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text("还没有回合小票", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "新回合完成且运行时落账后会出现在这里；旧消息只有带 usage、工具调用或截图/通知证据时才会派生回执，" +
                                        "没有任何用量证据的旧消息不会补造费用。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    "生成中的回合只以临时记录显示，不写入正式账本，也不会影响流式输出。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                item(key = "summary") { TurnReceiptSummaryCard(current) }
                item(key = "actions") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(onClick = {
                            val csv = TurnReceiptExport.csv(current)
                            val name = TurnReceiptExport.fileName(conversationId, "csv")
                            scope.launch {
                                val saved = runCatching {
                                    withContext(Dispatchers.IO) { writeExportFile(context, name, csv) }
                                }.getOrNull()
                                Toast.makeText(
                                    context,
                                    if (saved != null) "CSV 已保存：$saved" else "CSV 保存失败",
                                    Toast.LENGTH_LONG,
                                ).show()
                                runCatching { shareText(context, "回合小票 CSV（估算）", csv) }
                            }
                        }) {
                            androidx.compose.material3.Icon(HugeIcons.FileExport, contentDescription = null)
                            Text("导出 CSV", modifier = Modifier.padding(start = 6.dp))
                        }
                        OutlinedButton(onClick = {
                            val md = TurnReceiptExport.markdown(current)
                            val name = TurnReceiptExport.fileName(conversationId, "md")
                            scope.launch {
                                val saved = runCatching {
                                    withContext(Dispatchers.IO) { writeExportFile(context, name, md) }
                                }.getOrNull()
                                Toast.makeText(
                                    context,
                                    if (saved != null) "Markdown 已保存：$saved" else "Markdown 保存失败",
                                    Toast.LENGTH_LONG,
                                ).show()
                                runCatching { shareText(context, "回合小票（估算）", md) }
                            }
                        }) {
                            Text("导出 Markdown")
                        }
                    }
                }
                item(key = "estimate-note") {
                    Text(
                        "以下金额均为按当前价格设置的估算值，不是供应商账单；未计价回合不显示金额、不计入累计。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                itemsIndexed(current.rows, key = { _, row -> row.entry.id }) { index, row ->
                    TurnReceiptTurnCard(view = row, index = index)
                }
                item(key = "manual-price") {
                    ManualPriceEditor(
                        conversationId = conversationId,
                        current = current.manualPrice,
                        store = store,
                    )
                }
                item(key = "footer-note") {
                    Text(
                        TurnReceiptPresenter.ESTIMATE_DISCLAIMER + "。tokens/耗时来自消息与运行时采集；缺失字段标为「未知/未返回」，不按 0 处理。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** 本会话手动固定价编辑卡：直接给出每次调用/每回合的金额（不是每百万 token 单价），优先于模型价。 */
@Composable
private fun ManualPriceEditor(
    conversationId: String,
    current: TurnManualPrice?,
    store: TurnReceiptStore,
) {
    var mode by remember(current?.mode) { mutableStateOf(current?.mode ?: TurnManualPriceMode.FIXED_PER_CALL) }
    var currency by remember(current?.currency) {
        mutableStateOf(TurnCurrency.normalize(current?.currency ?: TurnCurrency.USD).ifEmpty { TurnCurrency.USD })
    }
    var input by remember(current?.inputPrice) { mutableStateOf(current?.inputPrice.orEmpty()) }
    var output by remember(current?.outputPrice) { mutableStateOf(current?.outputPrice.orEmpty()) }
    val scope = rememberCoroutineScope()

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("本会话手动固定价", style = MaterialTheme.typography.titleSmall)
            Text(
                "直接填「每次调用」或「每回合」的金额（不是每百万 token 单价），可只填输入或输出一项；优先于模型价，改后本会话所有回合立即按新价重算（估算）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == TurnManualPriceMode.FIXED_PER_CALL,
                    onClick = { mode = TurnManualPriceMode.FIXED_PER_CALL },
                    label = { Text("每次模型调用") },
                )
                FilterChip(
                    selected = mode == TurnManualPriceMode.FIXED_PER_TURN,
                    onClick = { mode = TurnManualPriceMode.FIXED_PER_TURN },
                    label = { Text("每回合一次") },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = currency == TurnCurrency.USD,
                    onClick = { currency = TurnCurrency.USD },
                    label = { Text("USD") },
                )
                FilterChip(
                    selected = currency == TurnCurrency.CNY,
                    onClick = { currency = TurnCurrency.CNY },
                    label = { Text("CNY") },
                )
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("输入/提示部分金额") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = output,
                onValueChange = { output = it },
                label = { Text("输出/回复部分金额") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        store.setManualPrice(
                            conversationId = conversationId,
                            price = TurnManualPrice(
                                mode = mode,
                                currency = currency,
                                inputPrice = input.trim().ifBlank { null },
                                outputPrice = output.trim().ifBlank { null },
                            ),
                        )
                    }
                }) { Text("保存手动价") }
                TextButton(onClick = {
                    scope.launch { store.setManualPrice(conversationId, null) }
                }) { Text("清除手动价") }
            }
            if (current != null && (input.isBlank() && output.isBlank())) {
                Text(
                    "当前已保存的手动价两项金额皆为空，按量估算不可用；请填写金额或清除手动价。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private fun writeExportFile(context: Context, fileName: String, content: String): String {
    val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "turn-receipt")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, fileName)
    file.writeText(content, Charsets.UTF_8)
    return file.absolutePath
}

private fun shareText(context: Context, title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, title)
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}
