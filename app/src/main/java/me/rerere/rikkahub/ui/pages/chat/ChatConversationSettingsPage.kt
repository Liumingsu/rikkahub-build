package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.McpServer
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.ai.McpPicker
import me.rerere.rikkahub.ui.components.ai.ModelListState
import me.rerere.rikkahub.ui.components.ai.ReasoningPicker
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.SearchPicker
import me.rerere.rikkahub.ui.components.ai.SearchProviderPicker
import me.rerere.rikkahub.ui.components.ai.searchModeOf
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.ExtensionSelector
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController

private enum class SettingsPage(val parent: SettingsPage?) {
    MAIN(null),
    EXTENSIONS(MAIN),
    MCP(MAIN),
    SEARCH(MAIN),
    SEARCH_PROVIDER(SEARCH),
}

/**
 * Aru 式完整对话设置页：整屏而不是弹层，条目沿用设置页的 CardGroup 分段样式。
 * 模型/思考强度/联网搜索/MCP/扩展都只改当前这条对话（继续走 ChatVM 的会话级更新）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatConversationSettingsPage(
    settings: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    modelListState: ModelListState,
    onDismiss: () -> Unit,
    onUpdateTitle: (String) -> Unit,
    onTogglePin: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onUpdateAssistant: (Assistant) -> Unit,
    onUpdateSearchMode: (Boolean, Boolean) -> Unit,
    onUpdateSearchService: (Int) -> Unit,
    onUpdateContextMessageLimit: (Int) -> Unit,
    onUpdateConversationSystemPrompt: (String?) -> Unit,
    onOpenMessageDisplay: () -> Unit,
    onOpenContextPreview: () -> Unit,
    onOpenReasoningOptimization: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val navController = LocalNavController.current
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    val hasMessages = conversation.messageNodes.isNotEmpty()

    var showRenameDialog by remember { mutableStateOf(false) }
    var titleInput by remember { mutableStateOf("") }
    var showContextDialog by remember { mutableStateOf(false) }
    var contextInput by remember { mutableStateOf("") }
    var showPromptDialog by remember { mutableStateOf(false) }
    var promptInput by remember { mutableStateOf("") }
    var showReasoningPicker by remember { mutableStateOf(false) }

    fun goBack() {
        if (page == SettingsPage.MAIN) onDismiss() else page = page.parent ?: SettingsPage.MAIN
    }

    BackHandler { goBack() }

    val pageTitle = when (page) {
        SettingsPage.MAIN -> "对话设置"
        SettingsPage.EXTENSIONS -> "扩展"
        SettingsPage.MCP -> "MCP 服务器"
        SettingsPage.SEARCH -> "联网搜索"
        SettingsPage.SEARCH_PROVIDER -> "选择搜索服务"
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = pageTitle,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { goBack() }) {
                            Icon(
                                imageVector = HugeIcons.ArrowLeft01,
                                contentDescription = stringResource(R.string.back),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
        ) { innerPadding ->
            when (page) {
                SettingsPage.MAIN -> LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item {
                        CardGroup(
                            modifier = Modifier.fillMaxWidth(),
                            title = { Text("对话") },
                        ) {
                            item(
                                onClick = if (hasMessages) {
                                    {
                                        titleInput = conversation.title
                                        showRenameDialog = true
                                    }
                                } else null,
                                leadingContent = { CardGroupIcon(HugeIcons.PencilEdit01) },
                                supportingContent = {
                                    Text(
                                        text = conversation.title.ifBlank {
                                            stringResource(R.string.chat_page_new_chat)
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            ) {
                                Text("名称")
                            }
                            switchItem(
                                checked = conversation.isPinned,
                                onCheckedChange = { if (hasMessages) onTogglePin() },
                                enabled = hasMessages,
                                leadingContent = { CardGroupIcon(HugeIcons.Pin) },
                                supportingContent = { Text("固定在对话列表顶部") },
                            ) {
                                Text("置顶对话")
                            }
                            item(
                                onClick = if (hasMessages) onExport else null,
                                leadingContent = { CardGroupIcon(HugeIcons.Share04) },
                                supportingContent = { Text("勾选这条对话里的消息并分享") },
                            ) {
                                Text("导出对话")
                            }
                            item(
                                onClick = onDelete,
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.Delete01,
                                        containerColor = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                },
                                supportingContent = { Text("删除后无法恢复") },
                            ) {
                                Text("删除对话", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    item {
                        val showReasoning = chatModel?.abilities?.contains(ModelAbility.REASONING) == true
                        CardGroup(
                            modifier = Modifier.fillMaxWidth(),
                            title = { Text("模型与思考") },
                        ) {
                            item(
                                onClick = { modelListState.open() },
                                leadingContent = { CardGroupIcon(HugeIcons.Brain02) },
                                supportingContent = { Text("点按切换这条对话使用的模型") },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        ValueText(chatModel?.displayName ?: "未选择")
                                        RowChevron()
                                    }
                                },
                            ) {
                                Text("模型")
                            }
                            if (showReasoning) {
                                item(
                                    onClick = { showReasoningPicker = true },
                                    leadingContent = { CardGroupIcon(HugeIcons.Idea01) },
                                    supportingContent = { Text("越高思考越久、消耗越多") },
                                    trailingContent = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            ValueText(reasoningLevelLabel(assistant.reasoningLevel))
                                            RowChevron()
                                        }
                                    },
                                ) {
                                    Text("思考强度")
                                }
                            }
                            item(
                                onClick = {
                                    contextInput = assistant.contextMessageLimit.toString()
                                    showContextDialog = true
                                },
                                leadingContent = { CardGroupIcon(HugeIcons.Message02) },
                                supportingContent = {
                                    Text(
                                        if (assistant.contextMessageLimit > 0) {
                                            "只带最近 ${assistant.contextMessageLimit} 条消息进上下文"
                                        } else {
                                            "不限制条数，全部历史都进上下文"
                                        }
                                    )
                                },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        ValueText(
                                            if (assistant.contextMessageLimit > 0) {
                                                assistant.contextMessageLimit.toString()
                                            } else {
                                                "不限"
                                            }
                                        )
                                        RowChevron()
                                    }
                                },
                            ) {
                                Text("上下文条数")
                            }
                            item(
                                onClick = onOpenContextPreview,
                                leadingContent = { CardGroupIcon(HugeIcons.Eye) },
                                supportingContent = { Text("查看本轮实际发给模型的内容与大小") },
                                trailingContent = { RowChevron() },
                            ) {
                                Text("本轮上下文")
                            }
                            item(
                                onClick = onOpenReasoningOptimization,
                                leadingContent = { CardGroupIcon(HugeIcons.Brain02) },
                                supportingContent = { Text("整理先生的历史思考链，减少第三人称分析腔") },
                                trailingContent = { RowChevron() },
                            ) {
                                Text("思考链优化")
                            }
                            if (assistant.allowConversationSystemPrompt) {
                                item(
                                    onClick = {
                                        promptInput = conversation.customSystemPrompt.orEmpty()
                                        showPromptDialog = true
                                    },
                                    leadingContent = { CardGroupIcon(HugeIcons.Book01) },
                                    supportingContent = {
                                        Text(
                                            text = conversation.customSystemPrompt
                                                ?.takeIf { it.isNotBlank() }
                                                ?: "未设置",
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = { RowChevron() },
                                ) {
                                    Text("对话指令")
                                }
                            }
                        }
                    }

                    item {
                        val searchMode = searchModeOf(assistant.enableWebSearch, chatModel)
                        val extensionCount = assistant.quickMessageIds.size +
                            assistant.modeInjectionIds.size +
                            assistant.lorebookIds.size +
                            assistant.enabledSkills.size
                        val enabledServers = settings.mcpServers.filter { it.commonOptions.enable }
                        val selectedServers = enabledServers.count { it.id in assistant.mcpServers }
                        CardGroup(
                            modifier = Modifier.fillMaxWidth(),
                            title = { Text("能力") },
                        ) {
                            item(
                                onClick = { page = SettingsPage.SEARCH },
                                leadingContent = { CardGroupIcon(HugeIcons.GlobalSearch) },
                                supportingContent = { Text("关闭、本地搜索或模型内置搜索") },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        ValueText(
                                            when (searchMode) {
                                                SearchMode.OFF -> "关闭"
                                                SearchMode.LOCAL -> "本地搜索"
                                                SearchMode.BUILT_IN -> "模型内置"
                                            }
                                        )
                                        RowChevron()
                                    }
                                },
                            ) {
                                Text("联网搜索")
                            }
                            item(
                                onClick = { page = SettingsPage.EXTENSIONS },
                                leadingContent = { CardGroupIcon(HugeIcons.Puzzle) },
                                supportingContent = { Text("快捷消息、模式注入、世界书与技能") },
                                trailingContent = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = "$extensionCount 项",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        RowChevron()
                                    }
                                },
                            ) {
                                Text("扩展")
                            }
                            item(
                                onClick = if (enabledServers.isNotEmpty()) {
                                    { page = SettingsPage.MCP }
                                } else null,
                                leadingContent = { CardGroupIcon(HugeIcons.McpServer) },
                                supportingContent = {
                                    Text(
                                        if (enabledServers.isEmpty()) {
                                            "还没有启用的 MCP 服务器，可在全部设置的 MCP 里添加"
                                        } else {
                                            "选择这条对话可用的 MCP 服务器"
                                        }
                                    )
                                },
                                trailingContent = if (enabledServers.isNotEmpty()) {
                                    {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            CardGroupValue("$selectedServers/${enabledServers.size}")
                                            RowChevron()
                                        }
                                    }
                                } else null,
                            ) {
                                Text("MCP 服务器")
                            }
                        }
                    }

                    item {
                        CardGroup(
                            modifier = Modifier.fillMaxWidth(),
                            title = { Text("界面与全局设置") },
                        ) {
                            item(
                                onClick = onOpenMessageDisplay,
                                leadingContent = { CardGroupIcon(HugeIcons.Eye) },
                                supportingContent = { Text("字号、气泡拆分、模型名与 token 行、思考过程显示") },
                                trailingContent = { RowChevron() },
                            ) {
                                Text("消息显示与气泡")
                            }
                            item(
                                onClick = onOpenAppSettings,
                                leadingContent = { CardGroupIcon(HugeIcons.Settings02) },
                                supportingContent = { Text("助手、模型供应商、搜索、MCP 与备份等") },
                                trailingContent = { RowChevron() },
                            ) {
                                Text("全部设置")
                            }
                        }
                    }
                }

                SettingsPage.EXTENSIONS -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp),
                ) {
                    ExtensionSelector(
                        assistant = assistant,
                        settings = settings,
                        onUpdate = onUpdateAssistant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        onNavigateToQuickMessages = {
                            onDismiss()
                            navController.navigate(Screen.QuickMessages)
                        },
                        onNavigateToPrompts = {
                            onDismiss()
                            navController.navigate(Screen.Prompts)
                        },
                        onNavigateToSkills = {
                            onDismiss()
                            navController.navigate(Screen.Skills)
                        },
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }

                SettingsPage.MCP -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp),
                ) {
                    if (settings.mcpServers.none { it.commonOptions.enable }) {
                        Text(
                            text = "还没有启用的 MCP 服务器。请到 设置 → MCP 添加并启用服务器，再回来为这条对话勾选。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    McpPicker(
                        assistant = assistant,
                        servers = settings.mcpServers,
                        onUpdateAssistant = onUpdateAssistant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    )
                }

                SettingsPage.SEARCH -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    SearchPicker(
                        enableSearch = assistant.enableWebSearch,
                        settings = settings,
                        model = chatModel,
                        onUpdateSearchMode = { mode ->
                            onUpdateSearchMode(mode == SearchMode.LOCAL, mode == SearchMode.BUILT_IN)
                        },
                        onSelectProvider = { page = SettingsPage.SEARCH_PROVIDER },
                        onDismiss = onDismiss,
                    )
                }

                SettingsPage.SEARCH_PROVIDER -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    SearchProviderPicker(
                        settings = settings,
                        onUpdateSearchService = { index ->
                            onUpdateSearchService(index)
                            page = SettingsPage.SEARCH
                        },
                        onBack = { page = SettingsPage.SEARCH },
                        showHeader = false,
                    )
                }
            }
        }
    }

    if (showReasoningPicker) {
        ReasoningPicker(
            reasoningLevel = assistant.reasoningLevel,
            onDismissRequest = { showReasoningPicker = false },
            onUpdateReasoningLevel = { level ->
                onUpdateAssistant(assistant.copy(reasoningLevel = level))
            },
        )
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名对话") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRenameDialog = false
                        onUpdateTitle(titleInput.trim())
                    },
                    enabled = titleInput.isNotBlank(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showContextDialog) {
        AlertDialog(
            onDismissRequest = { showContextDialog = false },
            title = { Text("上下文条数") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = contextInput,
                        onValueChange = { input ->
                            if (input.length <= 5 && input.all { it.isDigit() }) contextInput = input
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text(
                        text = "0 表示不限制；填正整数时只把最近这么多条消息带进上下文。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val value = contextInput.toIntOrNull()
                        if (value != null) {
                            showContextDialog = false
                            onUpdateContextMessageLimit(value.coerceAtLeast(0))
                        }
                    },
                    enabled = contextInput.toIntOrNull() != null,
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showContextDialog = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (showPromptDialog) {
        AlertDialog(
            onDismissRequest = { showPromptDialog = false },
            title = { Text("对话指令") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = promptInput,
                        onValueChange = { promptInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        maxLines = 8,
                    )
                    Text(
                        text = "只影响这条对话，留空则沿用助手原本的提示词。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPromptDialog = false
                        onUpdateConversationSystemPrompt(
                            promptInput.trim().takeIf { it.isNotEmpty() }
                        )
                    },
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPromptDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ValueText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 150.dp),
    )
}

@Composable
private fun RowChevron() {
    Icon(
        imageVector = HugeIcons.ArrowRight01,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun reasoningLevelLabel(level: ReasoningLevel): String = when (level) {
    ReasoningLevel.OFF -> stringResource(R.string.reasoning_off)
    ReasoningLevel.AUTO -> stringResource(R.string.reasoning_auto)
    ReasoningLevel.LOW -> stringResource(R.string.reasoning_light)
    ReasoningLevel.MEDIUM -> stringResource(R.string.reasoning_medium)
    ReasoningLevel.HIGH -> stringResource(R.string.reasoning_heavy)
    ReasoningLevel.XHIGH -> stringResource(R.string.reasoning_xhigh)
    ReasoningLevel.MAX -> stringResource(R.string.reasoning_max)
}
