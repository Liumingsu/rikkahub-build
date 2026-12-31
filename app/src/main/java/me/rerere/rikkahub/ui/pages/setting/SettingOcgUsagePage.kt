package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.rikkahub.data.ocg.OcgAccount
import me.rerere.rikkahub.data.ocg.OcgBalance
import me.rerere.rikkahub.data.ocg.OcgModel
import me.rerere.rikkahub.data.ocg.OcgUsage
import me.rerere.rikkahub.data.ocg.OcgUsageClient
import me.rerere.rikkahub.data.ocg.OcgUsageWindow
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import okhttp3.OkHttpClient
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingOcgUsagePage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val httpClient: OkHttpClient = koinInject()
    val client = remember { OcgUsageClient(httpClient) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var usageByAccount by remember { mutableStateOf<Map<Uuid, OcgUsage>>(emptyMap()) }
    var errorByAccount by remember { mutableStateOf<Map<Uuid, String>>(emptyMap()) }
    var models by remember { mutableStateOf(OcgUsageClient.BUILT_IN_MODELS) }
    var modelsError by remember { mutableStateOf<String?>(null) }
    var fx by remember { mutableStateOf(OcgUsageClient.DEFAULT_FX_USD_CNY) }
    var fxError by remember { mutableStateOf<String?>(null) }
    var balance by remember { mutableStateOf<OcgBalance?>(null) }
    var balanceError by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var lastUpdated by remember { mutableStateOf<Long?>(null) }
    var refreshTick by remember { mutableStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var newLabel by remember { mutableStateOf("") }
    var newKey by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<OcgAccount?>(null) }
    var showRefDialog by remember { mutableStateOf(false) }
    var deepSeekKeyInput by remember { mutableStateOf(settings.ocgDeepSeekApiKey) }

    LaunchedEffect(settings.ocgDeepSeekApiKey) {
        deepSeekKeyInput = settings.ocgDeepSeekApiKey
    }

    LaunchedEffect(settings.ocgAccounts, settings.ocgDeepSeekApiKey, refreshTick) {
        refreshing = true
        val modelsResult = client.fetchModels()
        models = modelsResult.getOrElse { OcgUsageClient.BUILT_IN_MODELS }
        modelsError = modelsResult.exceptionOrNull()?.message
        val fxResult = client.fetchFxUsdCny()
        fx = fxResult.getOrDefault(OcgUsageClient.DEFAULT_FX_USD_CNY)
        fxError = fxResult.exceptionOrNull()?.message

        val newUsage = mutableMapOf<Uuid, OcgUsage>()
        val newErrors = mutableMapOf<Uuid, String>()
        settings.ocgAccounts
            .filter { it.enabled && it.apiKey.isNotBlank() }
            .forEach { account ->
                client.fetchUsage(account.apiKey)
                    .onSuccess { newUsage[account.id] = it }
                    .onFailure { newErrors[account.id] = it.message ?: "查询失败" }
            }
        usageByAccount = newUsage
        errorByAccount = newErrors

        val key = settings.ocgDeepSeekApiKey.trim()
        if (key.isNotEmpty()) {
            client.fetchBalance(key)
                .onSuccess {
                    balance = it
                    balanceError = null
                }
                .onFailure {
                    balance = null
                    balanceError = it.message ?: "余额查询失败"
                }
        } else {
            balance = null
            balanceError = null
        }
        lastUpdated = System.currentTimeMillis()
        refreshing = false
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("OCG 余量") },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { refreshTick++ }) {
                        Icon(HugeIcons.Refresh01, contentDescription = "刷新")
                    }
                },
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
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("OpenCode Go 套餐用量", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "每个账户一把 API Key，独立查询各自的 5 小时 / 本周 / 本月用量。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        when {
                            refreshing -> "正在刷新…"
                            lastUpdated != null -> "上次刷新：${formatTime(lastUpdated!!)}"
                            else -> "尚未刷新"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("显示设置", style = MaterialTheme.typography.titleMedium)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("百分比", style = MaterialTheme.typography.bodyMedium)
                        FilterChip(
                            selected = settings.ocgPercentMode == "used",
                            onClick = { vm.updateSettings { it.copy(ocgPercentMode = "used") } },
                            label = { Text("显示已用") },
                        )
                        FilterChip(
                            selected = settings.ocgPercentMode == "left",
                            onClick = { vm.updateSettings { it.copy(ocgPercentMode = "left") } },
                            label = { Text("显示剩余") },
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("货币", style = MaterialTheme.typography.bodyMedium)
                        FilterChip(
                            selected = settings.ocgCurrencyMode == "auto",
                            onClick = { vm.updateSettings { it.copy(ocgCurrencyMode = "auto") } },
                            label = { Text("自动") },
                        )
                        FilterChip(
                            selected = settings.ocgCurrencyMode == "cny",
                            onClick = { vm.updateSettings { it.copy(ocgCurrencyMode = "cny") } },
                            label = { Text("¥ 人民币") },
                        )
                        FilterChip(
                            selected = settings.ocgCurrencyMode == "usd",
                            onClick = { vm.updateSettings { it.copy(ocgCurrencyMode = "usd") } },
                            label = { Text("$ 美元") },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("参考模型", style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { showRefDialog = true }) {
                            Text("选择（${settings.ocgRefModels.size}/5）")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("对话页悬浮球", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "在对话页显示可拖动的小球，点开看各账户余额",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.ocgFloatingBallEnabled,
                            onCheckedChange = { enabled ->
                                vm.updateSettings { it.copy(ocgFloatingBallEnabled = enabled) }
                            },
                        )
                    }
                    if (modelsError != null) {
                        Text(
                            "模型表刷新失败，已用内置表：$modelsError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (fxError != null) {
                        Text(
                            "汇率获取失败，已用默认 ${OcgUsageClient.DEFAULT_FX_USD_CNY}：$fxError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (settings.ocgAccounts.isEmpty()) {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("还没有 OCG 账户", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "添加 OpenCode Go 的 API Key 后，这里会显示套餐用量与参考模型配额。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                settings.ocgAccounts.forEachIndexed { index, account ->
                    OcgAccountCard(
                        account = account,
                        index = index,
                        usage = usageByAccount[account.id],
                        error = errorByAccount[account.id],
                        settings = settings,
                        fx = fx,
                        models = models,
                        refreshing = refreshing,
                        onToggle = { enabled ->
                            vm.updateSettings { latest ->
                                latest.copy(
                                    ocgAccounts = latest.ocgAccounts.map {
                                        if (it.id == account.id) it.copy(enabled = enabled) else it
                                    },
                                )
                            }
                        },
                        onDelete = { deleteTarget = account },
                    )
                }
            }

            Button(
                onClick = {
                    newLabel = ""
                    newKey = ""
                    showAdd = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("添加 OCG 账户")
            }

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("DeepSeek 官方余额（可选）", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "这是 DeepSeek 官方账户余额，不等同于 OCG 配额。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (balance != null) {
                        Text(
                            "总计 ${formatCny(balance!!.total, settings.ocgCurrencyMode, fx)} · 赠送 ${formatCny(balance!!.granted, settings.ocgCurrencyMode, fx)} · 充值 ${formatCny(balance!!.toppedUp, settings.ocgCurrencyMode, fx)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else if (balanceError != null) {
                        Text(
                            "余额查询失败：$balanceError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (settings.ocgDeepSeekApiKey.isBlank()) {
                        Text(
                            "未填写 DeepSeek API Key",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = deepSeekKeyInput,
                        onValueChange = { deepSeekKeyInput = it },
                        label = { Text("DeepSeek API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vm.updateSettings {
                                    it.copy(ocgDeepSeekApiKey = deepSeekKeyInput.trim())
                                }
                                refreshTick++
                            },
                        ) {
                            Text("保存并查询")
                        }
                        if (settings.ocgDeepSeekApiKey.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    deepSeekKeyInput = ""
                                    vm.updateSettings { it.copy(ocgDeepSeekApiKey = "") }
                                    refreshTick++
                                },
                            ) {
                                Text("清除")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("添加 OCG 账户") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newLabel,
                        onValueChange = { newLabel = it },
                        label = { Text("备注名（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newKey,
                        onValueChange = { newKey = it },
                        label = { Text("OpenCode Go API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newKey.isNotBlank(),
                    onClick = {
                        vm.updateSettings { latest ->
                            latest.copy(
                                ocgAccounts = latest.ocgAccounts + OcgAccount(
                                    label = newLabel.trim(),
                                    apiKey = newKey.trim(),
                                ),
                            )
                        }
                        newLabel = ""
                        newKey = ""
                        showAdd = false
                        refreshTick++
                    },
                ) {
                    Text("添加")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("取消") }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除 OCG 账户") },
            text = { Text("确定删除「${target.label.ifBlank { "未命名账户" }}」吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.updateSettings { latest ->
                            latest.copy(ocgAccounts = latest.ocgAccounts.filterNot { it.id == target.id })
                        }
                        deleteTarget = null
                        refreshTick++
                    },
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }

    if (showRefDialog) {
        AlertDialog(
            onDismissRequest = { showRefDialog = false },
            title = { Text("参考模型（最多 5 个）") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    models.forEach { model ->
                        val selected = model.id in settings.ocgRefModels
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val current = settings.ocgRefModels
                                    val next = when {
                                        model.id in current -> current - model.id
                                        current.size < 5 -> current + model.id
                                        else -> current
                                    }
                                    vm.updateSettings { it.copy(ocgRefModels = next) }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = selected,
                                onCheckedChange = { checked ->
                                    val current = settings.ocgRefModels
                                    val next = when {
                                        checked && model.id !in current && current.size < 5 -> current + model.id
                                        !checked -> current - model.id
                                        else -> current
                                    }
                                    vm.updateSettings { it.copy(ocgRefModels = next) }
                                },
                            )
                            Text(model.name, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRefDialog = false }) { Text("完成") }
            },
        )
    }
}

@Composable
private fun OcgAccountCard(
    account: OcgAccount,
    index: Int,
    usage: OcgUsage?,
    error: String?,
    settings: me.rerere.rikkahub.data.datastore.Settings,
    fx: Double,
    models: List<OcgModel>,
    refreshing: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    HugeIcons.Key01,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        account.label.ifBlank { "OCG 账户 ${index + 1}" },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        maskKey(account.apiKey),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = account.enabled, onCheckedChange = onToggle)
                IconButton(onClick = onDelete) {
                    Icon(HugeIcons.Delete02, contentDescription = "删除")
                }
            }

            when {
                !account.enabled -> Text(
                    "已停用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                account.apiKey.isBlank() -> Text(
                    "未填写 API Key",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                usage != null -> {
                    OcgWindowRow("5 小时滚动", usage.rolling, settings.ocgPercentMode)
                    OcgWindowRow("本周", usage.weekly, settings.ocgPercentMode)
                    OcgWindowRow("本月", usage.monthly, settings.ocgPercentMode)
                    ModelQuotaSection(
                        models = models,
                        refModelIds = settings.ocgRefModels,
                        monthlyPercent = usage.monthly.percent,
                        currencyMode = settings.ocgCurrencyMode,
                        fx = fx,
                    )
                }
                error != null -> Text(
                    "查询失败：$error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Text(
                    if (refreshing) "正在查询…" else "暂无数据",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun OcgWindowRow(
    label: String,
    window: OcgUsageWindow,
    percentMode: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                percentText(window.percent, percentMode),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        LinearProgressIndicator(
            progress = { (window.percent / 100.0).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "重置：${resetText(window.resetsAt)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelQuotaSection(
    models: List<OcgModel>,
    refModelIds: List<String>,
    monthlyPercent: Double,
    currencyMode: String,
    fx: Double,
) {
    val selected = refModelIds.mapNotNull { id -> models.firstOrNull { it.id == id } }
    if (selected.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("参考模型月度配额", style = MaterialTheme.typography.titleSmall)
        selected.forEach { model ->
            val quota = model.monthlyQuota
            if (quota == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(model.name, style = MaterialTheme.typography.bodySmall)
                    Text("免费", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                val used = quota * monthlyPercent / 100.0
                val left = (quota - used).coerceAtLeast(0.0)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(model.name, style = MaterialTheme.typography.bodySmall)
                        Text(
                            formatUsd(quota, currencyMode, fx),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        "已用 ${formatUsd(used, currencyMode, fx)} · 剩余 ${formatUsd(left, currencyMode, fx)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun maskKey(key: String): String {
    val trimmed = key.trim()
    return when {
        trimmed.isEmpty() -> "未填写"
        trimmed.length <= 8 -> "••••••••"
        else -> "${trimmed.take(4)}••••${trimmed.takeLast(4)}"
    }
}

private fun percentText(percent: Double, mode: String): String {
    val value = if (mode == "left") 100.0 - percent else percent
    return String.format(Locale.US, "%.1f%%", value.coerceIn(0.0, 100.0))
}

private fun formatUsd(usd: Double, mode: String, fx: Double): String {
    return when (mode) {
        "usd" -> "$" + String.format(Locale.US, "%.2f", usd)
        "cny" -> "¥" + String.format(Locale.US, "%.2f", usd * fx)
        else -> "¥" + String.format(Locale.US, "%.2f", usd * fx)
    }
}

private fun formatCny(cny: Double, mode: String, fx: Double): String {
    return when (mode) {
        "usd" -> "$" + String.format(Locale.US, "%.2f", if (fx > 0.0) cny / fx else cny)
        else -> "¥" + String.format(Locale.US, "%.2f", cny)
    }
}

private fun resetText(resetsAt: String): String {
    if (resetsAt.isBlank()) return "未知"
    val reset = try {
        Instant.parse(resetsAt)
    } catch (_: DateTimeParseException) {
        try {
            OffsetDateTime.parse(resetsAt).toInstant()
        } catch (_: DateTimeParseException) {
            return resetsAt
        }
    }
    val seconds = Duration.between(Instant.now(), reset).seconds
    if (seconds <= 0) return "已重置"
    val days = seconds / 86400
    val hours = (seconds % 86400) / 3600
    val minutes = (seconds % 3600) / 60
    return buildString {
        if (days > 0) append("${days} 天 ")
        if (hours > 0) append("${hours} 小时 ")
        if (minutes > 0 || (days == 0L && hours == 0L)) append("${minutes} 分钟")
    }.trim()
}

private fun formatTime(millis: Long): String {
    val instant = Instant.ofEpochMilli(millis)
    val local = instant.atZone(java.time.ZoneId.systemDefault())
    return String.format(
        Locale.US,
        "%02d:%02d:%02d",
        local.hour,
        local.minute,
        local.second,
    )
}
