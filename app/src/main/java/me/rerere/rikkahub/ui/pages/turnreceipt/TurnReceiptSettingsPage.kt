package me.rerere.rikkahub.ui.pages.turnreceipt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.rikkahub.data.usage.TurnCurrency
import me.rerere.rikkahub.data.usage.TurnModelPriceRule
import me.rerere.rikkahub.data.usage.TurnReceiptPresenter
import me.rerere.rikkahub.data.usage.TurnReceiptSettings
import me.rerere.rikkahub.data.usage.TurnReceiptStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.pages.setting.SettingVM
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.math.BigDecimal

/**
 * 027 小票设置页（独立新页面）：显示币种 / 汇率口径 / 模型价目表 / 已设置的会话手动价。
 * 价目表是全局的（按 providerId + modelId 匹配；providerId 留空=任意供应商通配）；
 * 手动固定价按会话在小票页设置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TurnReceiptSettingsPage(
    store: TurnReceiptStore = koinInject(),
    vm: SettingVM = koinViewModel(),
) {
    val settings by store.settings.collectAsStateWithLifecycle()
    val appSettings by vm.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var rateText by remember { mutableStateOf(settings.usdToCnyRate) }
    LaunchedEffect(settings.usdToCnyRate) { rateText = settings.usdToCnyRate }
    var showAddRule by remember { mutableStateOf(false) }

    val choices = remember(appSettings.providers) {
        appSettings.providers.flatMap { provider ->
            provider.models.map { model -> ModelChoice(provider = provider, model = model) }
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("小票与费用设置") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SettingsCard(title = "本机保存") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("保存回合小票明细", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (settings.saveReceipts) {
                                "开：回执明细只保存在本机，可随时导出或关闭。"
                            } else {
                                "关：不记录、不显示、不从旧消息派生；已保存的回执已清除（价目/汇率/手动价保留）。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.saveReceipts,
                        onCheckedChange = { checked -> scope.launch { store.setSaveReceipts(checked) } },
                    )
                }
            }
            SettingsCard(title = "费用只是估算") {
                Text(
                    "小票里的金额按「当前价目/手动价 + 显示币种 + 汇率」实时估算，不是供应商账单；调价、补填或改汇率后历史回合的估算会同步变化。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "找不到价格、缺少汇率或用量缺失时显示「费用未知」或「未返回」，绝不显示 0 或猜一个金额；只有真正算出 0（如整回合输入输出均为 0 token、四舍五入为 0、手动固定价为 0）才显示 0。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsCard(title = "显示币种与汇率") {
                Text(
                    "显示币种：小票金额以它展示。汇率口径：1 USD = ? CNY（设置一次，双向折算都用它）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TurnCurrency.DISPLAY_CURRENCIES.forEach { code ->
                        FilterChip(
                            selected = TurnCurrency.normalize(settings.displayCurrency) == code,
                            onClick = { scope.launch { store.setDisplayCurrency(code) } },
                            label = { Text(TurnCurrency.displayName(code)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { rateText = it },
                    label = { Text("1 USD = ? CNY") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { scope.launch { store.setUsdToCnyRate(rateText) } }) { Text("保存汇率") }
                    Text(
                        "当前汇率：${settings.usdToCnyRate.ifBlank { "未填" }}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "留空、非数字或 ≤ 0 时视为未填汇率：价目币种与显示币种不同的回合会显示「未填汇率，无法折算」，不猜默认汇率。价目币种与显示币种相同则不需要汇率。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsCard(title = "模型价目表（每 100 万 tokens）") {
                Text(
                    "按可用模型填单价后，匹配到的回合会按量估算；未填价的模型显示「未配置该模型价格」。价目统一以 ${TurnCurrency.normalize(settings.priceBook.currency).ifEmpty { TurnCurrency.USD }} 计。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (settings.priceBook.rules.isEmpty()) {
                    Text(
                        "还没有价目。点下方「添加模型价目」为常用模型填输入/输出单价。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    settings.priceBook.rules.forEach { rule ->
                        PriceRuleRow(
                            rule = rule,
                            currency = settings.priceBook.currency,
                            onDelete = {
                                scope.launch { store.removePriceRule(rule.providerId, rule.modelId) }
                            },
                        )
                    }
                }
                OutlinedButton(onClick = { showAddRule = true }) { Text("添加模型价目") }
            }

            SettingsCard(title = "本机已设置的会话手动价") {
                if (settings.manualPrices.isEmpty()) {
                    Text(
                        "没有手动固定价。需要时打开某个会话的回合小票页，在「本会话手动固定价」里填每次调用或每回合的金额；手动价优先于模型价，同样随当前设置实时重算。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    settings.manualPrices.forEach { (conversationId, price) ->
                        ManualPriceRow(
                            conversationId = conversationId,
                            settings = settings,
                            onDelete = { scope.launch { store.setManualPrice(conversationId, null) } },
                        )
                    }
                }
            }

            Text(
                "估算声明：${TurnReceiptPresenter.ESTIMATE_DISCLAIMER}。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showAddRule) {
        AddPriceRuleDialog(
            choices = choices,
            bookCurrency = settings.priceBook.currency,
            onDismiss = { showAddRule = false },
            onSave = { rule, currency ->
                scope.launch { store.upsertPriceRule(rule, currency) }
                showAddRule = false
            },
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun PriceRuleRow(rule: TurnModelPriceRule, currency: String, onDelete: () -> Unit) {
    val label = buildString {
        append(rule.modelDisplayName.ifBlank { rule.modelId })
        if (rule.modelDisplayName.isNotBlank() && rule.modelDisplayName != rule.modelId) append("（${rule.modelId}）")
        append(" · ")
        append(rule.providerName.ifBlank { if (rule.providerId.isBlank()) "任意供应商" else rule.providerId })
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                "输入 ${rule.inputPerMillion.ifBlank { "未填" }} · 输出 ${rule.outputPerMillion.ifBlank { "0" }} · 缓存命中 ${rule.cachedInputPerMillion.ifBlank { "同输入价" }} · 推理输出 ${rule.reasoningOutputPerMillion.ifBlank { "同输出价" }}（每百万 tokens，${TurnCurrency.normalize(currency)}）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(HugeIcons.Delete02, contentDescription = "删除该价目", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ManualPriceRow(
    conversationId: String,
    settings: TurnReceiptSettings,
    onDelete: () -> Unit,
) {
    val price = settings.manualPrices[conversationId] ?: return
    val modeText = when (price.mode) {
        me.rerere.rikkahub.data.usage.TurnManualPriceMode.FIXED_PER_CALL -> "每次模型调用"
        me.rerere.rikkahub.data.usage.TurnManualPriceMode.FIXED_PER_TURN -> "每回合一次"
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("会话 ${conversationId.take(8)}…", style = MaterialTheme.typography.bodyMedium)
            Text(
                "${modeText} · 输入部分 ${price.inputPrice?.ifBlank { null } ?: "未填"} · 输出部分 ${price.outputPrice?.ifBlank { null } ?: "未填"} · ${TurnCurrency.normalize(price.currency)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(HugeIcons.Delete02, contentDescription = "清除该会话手动价", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private data class ModelChoice(val provider: ProviderSetting, val model: Model)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddPriceRuleDialog(
    choices: List<ModelChoice>,
    bookCurrency: String,
    onDismiss: () -> Unit,
    onSave: (TurnModelPriceRule, String) -> Unit,
) {
    var selected by remember { mutableStateOf<ModelChoice?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var cached by remember { mutableStateOf("") }
    var reasoning by remember { mutableStateOf("") }
    var currency by remember {
        mutableStateOf(TurnCurrency.normalize(bookCurrency).ifEmpty { TurnCurrency.USD })
    }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加模型价目") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "从当前模型列表选一个模型；若列表里没有，可先到供应商/模型设置添加再回来。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box {
                    OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            selected?.let { c ->
                                "${c.model.displayName.ifBlank { c.model.modelId }} · ${c.provider.name.ifBlank { c.provider.id.toString().take(8) }}"
                            } ?: "选择模型",
                            maxLines = 1,
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        choices.forEach { choice ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "${choice.model.displayName.ifBlank { choice.model.modelId }}（${choice.model.modelId}） · ${choice.provider.name.ifBlank { choice.provider.id.toString().take(8) }}",
                                    )
                                },
                                onClick = {
                                    selected = choice
                                    menuOpen = false
                                    error = null
                                },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TurnCurrency.DISPLAY_CURRENCIES.forEach { code ->
                        FilterChip(
                            selected = currency == code,
                            onClick = { currency = code },
                            label = { Text(code) },
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("输入单价（每百万 tokens）必填") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = output,
                    onValueChange = { output = it },
                    label = { Text("输出单价（每百万 tokens）必填，可填 0") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cached,
                    onValueChange = { cached = it },
                    label = { Text("缓存命中输入单价（可空=同输入价）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = reasoning,
                    onValueChange = { reasoning = it },
                    label = { Text("推理输出单价（可空=同输出价）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "单价单位为「每 100 万 tokens」，与供应商价目一致；缓存写入（cache write）当前没有独立字段/单价，按普通输入价计入或忽略，见 handoff 说明。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val choice = selected
                if (choice == null) {
                    error = "请先选择模型"
                    return@TextButton
                }
                val inp = input.trim()
                val out = output.trim()
                if (!isPriceText(inp) || !isPriceText(out)) {
                    error = "输入价与输出价都要填，且为不小于 0 的数字"
                    return@TextButton
                }
                if (!isPriceText(cached.trim()) || !isPriceText(reasoning.trim())) {
                    error = "缓存价与推理价要么留空，要么填不小于 0 的数字"
                    return@TextButton
                }
                onSave(
                    TurnModelPriceRule(
                        providerId = choice.provider.id.toString(),
                        providerName = choice.provider.name,
                        modelId = choice.model.modelId,
                        modelDisplayName = choice.model.displayName,
                        inputPerMillion = inp,
                        outputPerMillion = out,
                        cachedInputPerMillion = cached.trim(),
                        reasoningOutputPerMillion = reasoning.trim(),
                    ),
                    currency,
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 空串视为"未填/未设"（由调用方决定是否必填）；非空必须是 >= 0 的十进制数。 */
private fun isPriceText(raw: String): Boolean {
    if (raw.isBlank()) return true
    val value = raw.toBigDecimalOrNull() ?: return false
    return value >= BigDecimal.ZERO
}
