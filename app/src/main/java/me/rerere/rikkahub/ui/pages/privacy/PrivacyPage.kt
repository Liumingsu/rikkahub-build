package me.rerere.rikkahub.ui.pages.privacy

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private fun formatTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))

// ============================================================================
// 隐私室：拒绝的权利（功能 56）
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm = remember(context, scope) { PrivacyVM(context.applicationContext, scope) }
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value

    var noteDialog by remember { mutableStateOf(false) }
    var noteDraft by remember { mutableStateOf(vm.boundaryNote) }

    var chatLimit by remember { mutableStateOf(30) }

    LaunchedEffect(vm, assistantId) {
        vm.load(assistantId)
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看隐私设置",
            )
            LargeFlexibleTopAppBar(
                title = { Text("隐私室") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { paddingValues ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = paddingValues.calculateTopPadding() + 8.dp,
                bottom = paddingValues.calculateBottomPadding() + 120.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "这里只有本机能看见。勾上的内容不会交给助手，也不会上传。有些事不同意就不说，这是你的权利。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 边界与拒绝的权利
            item {
                CardGroup(title = { Text("边界与拒绝的权利") }) {
                    switchItem(
                        checked = vm.boundaryEnabled,
                        onCheckedChange = { checked -> vm.setBoundaryEnabled(checked) },
                        headlineContent = { Text("把「我有权不说」告诉助手") },
                        supportingContent = { Text("打开后，助手每次对话都会看到这段边界说明。") },
                    )
                    item(
                        onClick = {
                            noteDraft = vm.boundaryNote
                            noteDialog = true
                        },
                        headlineContent = { Text("边界说明") },
                        supportingContent = { Text(vm.boundaryNote, maxLines = 3) },
                    )
                }
            }

            // 私密聊天
            item {
                Text(
                    text = "私密聊天：勾上的聊天，助手在「最近聊天」等参考里看不到它。",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                )
            }
            item {
                CardGroup {
                    when {
                        vm.chatsLoading -> item(headlineContent = { Text("正在读取本机聊天…") })
                        vm.chats.isEmpty() -> item(headlineContent = { Text("还没有聊天记录。") })
                        else -> {
                            vm.chats.take(chatLimit).forEach { chat ->
                                switchItem(
                                    checked = vm.isPrivateChat(chat.id),
                                    onCheckedChange = { checked ->
                                        vm.setPrivateChat(chat.id, checked)
                                    },
                                    headlineContent = {
                                        Text(chat.title.ifBlank { "未命名聊天" }, maxLines = 1)
                                    },
                                    supportingContent = { Text("最近更新：${formatTime(chat.updateAt)}") },
                                )
                            }
                            if (vm.chats.size > chatLimit) {
                                item(
                                    onClick = { chatLimit += 50 },
                                    headlineContent = {
                                        Text("显示更多（还有 ${vm.chats.size - chatLimit} 个）")
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 私密后花园
            item {
                Text(
                    text = "私密后花园：勾上的日记、心愿等，助手查后花园时看不到它。",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp),
                )
            }
            item {
                CardGroup {
                    if (vm.gardenEntries.isEmpty()) {
                        item(headlineContent = { Text("后花园里还没有内容。") })
                    } else {
                        vm.gardenEntries.forEach { entry ->
                            switchItem(
                                checked = vm.isPrivateGarden(entry.id),
                                onCheckedChange = { checked ->
                                    vm.setPrivateGarden(entry.id, checked)
                                },
                                headlineContent = { Text(entry.title.ifBlank { "未命名" }, maxLines = 1) },
                                supportingContent = { Text(entry.kindLabel) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (noteDialog) {
        MoonlightAlertDialog(
            onDismissRequest = { noteDialog = false },
            title = { Text("边界说明") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("这段话会原样放进助手每次对话的开头。用平常的话写就行。")
                    MoonlightOutlinedTextField(
                        value = noteDraft,
                        onValueChange = { noteDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        shape = RoundedCornerShape(16.dp),
                    )
                    MoonlightTextButtonCompat(onClick = { noteDraft = vm.defaultBoundaryNote }) {
                        Text("恢复默认句子")
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    vm.saveBoundaryNote(noteDraft)
                    noteDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { noteDialog = false }) { Text("取消") }
            },
        )
    }
}

// ============================================================================
// 设置改动记录 / 自检探针（功能 55）
// ============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingChangesPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm = remember(context, scope) { SettingChangesVM(context.applicationContext, scope) }
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看隐私设置",
            )
            LargeFlexibleTopAppBar(
                title = { Text("设置小助手") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { paddingValues ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = paddingValues.calculateTopPadding() + 8.dp,
                bottom = paddingValues.calculateBottomPadding() + 120.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = "小助手替你改的设置会记在这里，改错了可以一键改回去。自检只检查、不改任何东西。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 自检探针
            item {
                CardGroup(title = { Text("自检探针") }) {
                    item(
                        headlineContent = { Text("看看哪里可能让助手不干活") },
                        supportingContent = { Text("只检查，不会改任何东西。") },
                        trailingContent = {
                            MoonlightOutlinedButton(onClick = { vm.refreshProbes() }) { Text("重新自检") }
                        },
                    )
                    vm.probes.forEach { probe ->
                        item(
                            headlineContent = { Text(probe.text) },
                            leadingContent = {
                                Text(
                                    text = probeLevelLabel(probe.level),
                                    color = probeLevelColor(probe.level),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            },
                        )
                    }
                }
            }

            // 修改记录
            item {
                CardGroup(title = { Text("修改记录（可撤销）") }) {
                    if (vm.entries.isEmpty()) {
                        item(
                            headlineContent = {
                                Text("还没有可撤销的修改。设置小助手改完之后，这里会出现一条记录。")
                            },
                        )
                    } else {
                        vm.entries.forEach { entry ->
                            item(
                                headlineContent = { Text(entry.title.ifBlank { "改设置" }) },
                                supportingContent = {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "${formatTime(entry.createdAt)} · " +
                                                if (entry.undone) "已撤销" else "可撤销",
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                        entry.lines.forEach { line ->
                                            Text(line, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                },
                                trailingContent = if (entry.undone) null else {
                                    {
                                        MoonlightOutlinedButton(
                                            onClick = { vm.undo(entry.id) },
                                            enabled = vm.undoingId == null,
                                        ) {
                                            Text(if (vm.undoingId == entry.id) "正在撤销…" else "撤销")
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun probeLevelLabel(level: ProbeLevelUi): String = when (level) {
    ProbeLevelUi.OK -> "正常"
    ProbeLevelUi.INFO -> "提示"
    ProbeLevelUi.WARN -> "注意"
}

@Composable
private fun probeLevelColor(level: ProbeLevelUi): Color = when (level) {
    ProbeLevelUi.OK -> MaterialTheme.colorScheme.primary
    ProbeLevelUi.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    ProbeLevelUi.WARN -> MaterialTheme.colorScheme.error
}
