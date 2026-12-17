package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.ai.transformers.LorebookEntryHit
import me.rerere.rikkahub.data.ai.transformers.LorebookEntryTriggerConfig
import me.rerere.rikkahub.data.ai.transformers.LorebookTriggerState
import me.rerere.rikkahub.data.ai.transformers.LorebookTriggerStore
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.persona.PersonaConfig
import me.rerere.rikkahub.data.persona.PersonaDimension
import me.rerere.rikkahub.data.persona.PersonaDims
import me.rerere.rikkahub.data.persona.PersonaDimsStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val MIN_WINDOW = 1
private const val MAX_WINDOW = 20

/**
 * 人格维度 + 世界书命中查看。
 *
 * 任务卡只允许新建这一个界面文件，所以世界书命中页作为本页的第二个标签页；
 * 接线只需在助手详情加一个入口跳到这里（见 docs/报告.md）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantPersonaPage(id: String) {
    val vm: AssistantDetailVM = koinViewModel(
        parameters = {
            parametersOf(id)
        }
    )
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val linkedLorebooks = settings.lorebooks.filter { lorebook ->
        lorebook.enabled && assistant.lorebookIds.contains(lorebook.id)
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text("人格与世界书")
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("人格维度") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("世界书命中") },
                )
            }
            when (selectedTab) {
                0 -> PersonaDimensionTab(
                    assistantId = id,
                    modifier = Modifier.weight(1f),
                )
                else -> LorebookHitTab(
                    lorebooks = linkedLorebooks,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PersonaDimensionTab(
    assistantId: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var config by remember(assistantId) {
        mutableStateOf(
            runCatching { PersonaDimsStore.configFor(context, assistantId) }
                .getOrDefault(PersonaConfig())
        )
    }
    val preview = config.promptFragment()

    fun persist(next: PersonaConfig) {
        config = next
        PersonaDimsStore.saveConfig(context, assistantId, next)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "调整这个助手与用户相处的方式。改动只影响表达风格，会追加到系统提示词末尾，不覆盖原本的提示词或角色设定。",
            style = MaterialTheme.typography.bodyMedium,
        )
        CardGroup {
            switchItem(
                checked = config.enabled,
                onCheckedChange = { checked -> persist(config.copy(enabled = checked)) },
                supportingContent = { Text("关闭后不会把人格片段写进提示词") },
                headlineContent = { Text("启用多维人格") },
            )
            PersonaDimension.entries.forEach { dimension ->
                val level = config.dims.levelOf(dimension)
                formItem(
                    headlineContent = { Text(dimension.label) },
                    supportingContent = { Text(dimension.hint) },
                    trailingContent = { CardGroupValue(levelLabel(level)) },
                ) {
                    Slider(
                        value = level.toFloat(),
                        onValueChange = { value ->
                            val newLevel = value.roundToInt()
                                .coerceIn(PersonaDimension.MIN, PersonaDimension.MAX)
                            if (newLevel != level) {
                                persist(config.copy(dims = config.dims.withLevel(dimension, newLevel)))
                            }
                        },
                        valueRange = PersonaDimension.MIN.toFloat()..PersonaDimension.MAX.toFloat(),
                        steps = PersonaDimension.MAX - PersonaDimension.MIN - 1,
                        enabled = config.enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Text("提示词预览", style = MaterialTheme.typography.titleSmall)
        CardGroup {
            formItem {
                Text(
                    text = preview.ifEmpty {
                        if (config.enabled) {
                            "当前所有维度都是中性，不会追加任何内容。"
                        } else {
                            "人格维度已关闭，不会追加任何内容。"
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (!config.dims.isNeutral) {
            TextButton(onClick = { persist(config.copy(dims = PersonaDims())) }) {
                Text("恢复全部中性")
            }
        }
    }
}

@Composable
private fun LorebookHitTab(
    lorebooks: List<Lorebook>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val state = remember(refreshKey) {
        runCatching { LorebookTriggerStore.load(context) }.getOrDefault(LorebookTriggerState())
    }
    var editingEntryId by remember { mutableStateOf<String?>(null) }
    val allEntries = lorebooks.flatMap { it.entries }
    val editingEntry = editingEntryId?.let { entryId ->
        allEntries.firstOrNull { it.id.toString() == entryId }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "世界书条目按触发词、概率和窗口判定是否注入；只有「已注入」的条目才会进入提示词。下面显示每条最近一次对话的结果，点条目可改概率和窗口。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("最近一次判定", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { refreshKey++ }) {
                Text("刷新")
            }
        }
        if (lorebooks.isEmpty()) {
            CardGroup {
                formItem {
                    Text(
                        "这个助手还没有关联已启用的世界书。请到「扩展 → 世界书」里新建并勾选。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            lorebooks.forEach { lorebook ->
                Text(
                    text = lorebook.name.ifBlank { "未命名世界书" },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (lorebook.entries.isEmpty()) {
                    CardGroup {
                        formItem {
                            Text("这本世界书没有条目。", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    CardGroup {
                        lorebook.entries.forEach { entry ->
                            val entryId = entry.id.toString()
                            val config = state.configs[entryId] ?: LorebookEntryTriggerConfig()
                            val hit = state.hits[entryId]
                            item(
                                onClick = { editingEntryId = entryId },
                                headlineContent = {
                                    Text(entry.name.ifBlank { "未命名条目" })
                                },
                                supportingContent = {
                                    Text(
                                        text = entryDetail(entry, hit),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                },
                                trailingContent = {
                                    CardGroupValue(
                                        "${(config.probability.coerceIn(0f, 1f) * 100).roundToInt()}%"
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (editingEntry != null) {
        val initialConfig = state.configs[editingEntry.id.toString()] ?: LorebookEntryTriggerConfig()
        EntryTriggerDialog(
            entry = editingEntry,
            initial = initialConfig,
            onDismiss = { editingEntryId = null },
            onSave = { newConfig ->
                LorebookTriggerStore.saveConfig(context, editingEntry.id.toString(), newConfig)
                editingEntryId = null
                refreshKey++
            },
        )
    }
}

@Composable
private fun EntryTriggerDialog(
    entry: PromptInjection.RegexInjection,
    initial: LorebookEntryTriggerConfig,
    onDismiss: () -> Unit,
    onSave: (LorebookEntryTriggerConfig) -> Unit,
) {
    val defaultWindow = entry.scanDepth.coerceIn(MIN_WINDOW, MAX_WINDOW)
    var probabilityPercent by remember(entry.id) {
        mutableIntStateOf((initial.probability.coerceIn(0f, 1f) * 100).roundToInt())
    }
    var window by remember(entry.id) {
        mutableIntStateOf(
            if (initial.window > 0) initial.window.coerceIn(MIN_WINDOW, MAX_WINDOW) else defaultWindow
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("触发设置：${entry.name.ifBlank { "未命名条目" }}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("触发概率", style = MaterialTheme.typography.titleSmall)
                    CardGroupValue("$probabilityPercent%")
                }
                Slider(
                    value = probabilityPercent.toFloat(),
                    onValueChange = {
                        probabilityPercent = it.roundToInt().coerceIn(0, 100)
                    },
                    valueRange = 0f..100f,
                    steps = 19,
                )
                Text(
                    "100% 表示触发词命中就一定注入；低于 100% 时每轮对话随机判定；0% 表示永不注入。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("扫描窗口", style = MaterialTheme.typography.titleSmall)
                    CardGroupValue("最近 $window 条消息")
                }
                Slider(
                    value = window.toFloat(),
                    onValueChange = {
                        window = it.roundToInt().coerceIn(MIN_WINDOW, MAX_WINDOW)
                    },
                    valueRange = MIN_WINDOW.toFloat()..MAX_WINDOW.toFloat(),
                    steps = MAX_WINDOW - MIN_WINDOW - 1,
                )
                Text(
                    "用最近多少条消息的内容去匹配触发词（条目自带：最近 ${entry.scanDepth} 条）。窗口只影响关键词匹配，不会改变注入位置。",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(
                    onClick = {
                        probabilityPercent = 100
                        window = defaultWindow
                    },
                ) {
                    Text("恢复默认（100%、跟随条目窗口）")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        LorebookEntryTriggerConfig(
                            probability = probabilityPercent / 100f,
                            window = if (window == entry.scanDepth) 0 else window,
                        )
                    )
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

private fun levelLabel(level: Int): String = when (level) {
    0 -> "很低"
    1 -> "偏低"
    2 -> "中性"
    3 -> "偏高"
    else -> "很高"
}

private fun entryDetail(entry: PromptInjection.RegexInjection, hit: LorebookEntryHit?): String {
    val keywordText = when {
        !entry.enabled -> "条目已停用"
        entry.constantActive -> "常驻激活"
        entry.keywords.isEmpty() -> "没有触发词，不会触发"
        else -> "触发词：" + entry.keywords.joinToString("、")
    }
    val last = when {
        hit == null -> "上次：还没判定过"
        hit.injected -> "上次：已注入"
        else -> "上次：未注入"
    }
    val reason = hit?.reason?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
    val time = hit?.at?.takeIf { it > 0L }?.let { " · " + formatTime(it) }.orEmpty()
    return "$keywordText\n$last$reason$time"
}

private fun formatTime(at: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
