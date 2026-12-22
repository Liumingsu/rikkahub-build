package me.rerere.rikkahub.ui.pages.chat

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.ai.ChatContextInjection
import me.rerere.rikkahub.data.ai.ChatContextMessage
import me.rerere.rikkahub.data.ai.ChatContextSection
import me.rerere.rikkahub.data.ai.ChatContextTool
import me.rerere.rikkahub.data.ai.ChatRequestSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「本轮上下文」查看器：展示最近一次实际发给模型的请求快照。
 * 只读，不改变请求组装；没有发过消息时显示空态。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatContextPage(
    snapshot: ChatRequestSnapshot?,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text("本轮上下文") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(HugeIcons.ArrowLeft01, contentDescription = "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
        ) { padding ->
            if (snapshot == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "还没有发送过请求。\n发出第一条消息后，这里会显示实际发给模型的内容与大小。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        ContextSummaryCard(snapshot)
                    }

                    item {
                        ContextSectionHeader(
                            title = "系统提示词",
                            subtitle = "静态前缀：按实际拼接顺序排列，共 ${snapshot.sections.size} 段",
                        )
                    }
                    if (snapshot.sections.isEmpty()) {
                        item { ContextEmptyHint("这次请求没有系统提示词。") }
                    } else {
                        itemsIndexed(snapshot.sections) { _, section ->
                            ContextSectionCard(section)
                        }
                    }

                    item {
                        ContextSectionHeader(
                            title = "动态附加（每轮重建）",
                            subtitle = "共 ${snapshot.dynamicSections.size} 段；放在最后一条用户消息之后，不写进系统提示词",
                        )
                    }
                    if (snapshot.dynamicSections.isEmpty()) {
                        item { ContextEmptyHint("这次请求没有动态附加块。") }
                    } else {
                        itemsIndexed(snapshot.dynamicSections) { _, section ->
                            ContextDynamicSectionCard(section)
                        }
                    }

                    item {
                        ContextSectionHeader(
                            title = "模式与世界书注入",
                            subtitle = "世界书本轮判定 ${snapshot.evaluatedInjections} 条，实际注入 ${snapshot.injections.size} 条",
                        )
                    }
                    if (snapshot.injections.isEmpty()) {
                        item { ContextEmptyHint("这次请求没有命中模式或世界书条目。") }
                    } else {
                        itemsIndexed(snapshot.injections) { _, injection ->
                            ContextInjectionCard(injection)
                        }
                    }

                    item {
                        ContextSectionHeader(
                            title = "工具",
                            subtitle = "共 ${snapshot.tools.size} 个，名称、说明与参数 schema 都会发给模型",
                        )
                    }
                    if (snapshot.tools.isEmpty()) {
                        item { ContextEmptyHint("这次请求没有携带工具。") }
                    } else {
                        itemsIndexed(snapshot.tools) { _, tool ->
                            ContextToolCard(tool)
                        }
                    }

                    item {
                        ContextSectionHeader(
                            title = "消息",
                            subtitle = "共 ${snapshot.messages.size} 条，包含系统提示词、历史消息、工具调用结果与动态附加",
                        )
                    }
                    if (snapshot.messages.isEmpty()) {
                        item { ContextEmptyHint("这次请求没有消息。") }
                    } else {
                        itemsIndexed(snapshot.messages) { index, message ->
                            ContextMessageCard(index, message)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContextSummaryCard(snapshot: ChatRequestSnapshot) {
    val time = remember(snapshot.at) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(snapshot.at))
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "上次实际请求",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "这是发给模型的内容快照，只用于查看；不会改变发送内容，也不会自动更新。新发一条消息后刷新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(8.dp))
            ContextInfoRow("模型", snapshot.modelName)
            ContextInfoRow("时间", time)
            ContextInfoRow("总字符", "${snapshot.totalChars} 字")
            ContextInfoRow("估算 token", "约 ${snapshot.estimatedTokens}（按 2 字符≈1 token 粗估）")
            ContextInfoRow(
                "上次请求输入",
                snapshot.promptTokens?.let { "$it token" } ?: "等待回复",
            )
            ContextInfoRow(
                "上次请求输出",
                snapshot.completionTokens?.let { "$it token" } ?: "等待回复",
            )
            ContextInfoRow(
                "缓存命中",
                snapshot.cachedTokens?.let { cached ->
                    snapshot.promptTokens?.takeIf { it > 0 }?.let { prompt ->
                        "$cached / $prompt（${cached * 100 / prompt}%）"
                    } ?: "$cached token"
                } ?: "—",
            )
            ContextInfoRow("静态分块", "${snapshot.sections.size} 段")
            ContextInfoRow("动态分块", "${snapshot.dynamicSections.size} 段")
            ContextInfoRow("注入条目", "${snapshot.injections.size} 条")
            ContextInfoRow("工具", "${snapshot.tools.size} 个")
            ContextInfoRow("消息", "${snapshot.messages.size} 条")
            ContextInfoRow("静态前缀指纹", snapshot.prefixFingerprint.ifBlank { "—" })
            ContextInfoRow("完整请求指纹", snapshot.fingerprint.ifBlank { "—" })
        }
    }
}

@Composable
private fun ContextInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp),
        )
    }
}

@Composable
private fun ContextSectionHeader(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ContextEmptyHint(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp),
        )
    }
}

@Composable
private fun ContextSectionCard(section: ChatContextSection) {
    ExpandableContextCard(
        title = section.label,
        subtitle = "静态 · ${section.chars} 字",
        content = section.content,
        initiallyExpanded = section.chars <= 1500,
    )
}

@Composable
private fun ContextDynamicSectionCard(section: ChatContextSection) {
    ExpandableContextCard(
        title = "动态 · ${section.label}",
        subtitle = "${section.chars} 字",
        content = section.content,
        initiallyExpanded = section.chars <= 1500,
    )
}

@Composable
private fun ContextInjectionCard(injection: ChatContextInjection) {
    val subtitle = buildString {
        append(injection.source)
        append(" · ")
        append(injection.reason)
        injection.matchedKeyword?.takeIf { it.isNotBlank() }?.let {
            append(" · 命中：")
            append(it)
        }
        append(" · ")
        append(injection.position)
        append("/")
        append(injection.role)
    }
    ExpandableContextCard(
        title = injection.name,
        subtitle = subtitle,
        content = injection.content,
        initiallyExpanded = injection.chars <= 1500,
    )
}

@Composable
private fun ContextToolCard(tool: ChatContextTool) {
    val content = buildString {
        if (tool.description.isNotBlank()) append(tool.description)
        if (tool.parameters.isNotBlank() && tool.parameters != "null") {
            if (isNotEmpty()) append("\n\n")
            append("参数 schema：\n")
            append(tool.parameters)
        }
    }
    ExpandableContextCard(
        title = tool.name,
        subtitle = "${tool.chars} 字",
        content = content.ifBlank { "（没有说明与参数）" },
        initiallyExpanded = tool.chars <= 800,
    )
}

@Composable
private fun ContextMessageCard(index: Int, message: ChatContextMessage) {
    val subtitle = buildString {
        append(message.role)
        if (message.isSynthetic) append(" · 合成")
        if (message.hasImage) append(" · 含图片")
        if (message.hasTool) append(" · 含工具")
        append(" · ")
        append(message.chars)
        append(" 字")
    }
    ExpandableContextCard(
        title = "${index + 1}. ${message.label}",
        subtitle = subtitle,
        content = message.text.ifBlank { "（空）" },
        initiallyExpanded = message.chars <= 1200 && message.role != "SYSTEM",
    )
}

@Composable
private fun ExpandableContextCard(
    title: String,
    subtitle: String,
    content: String,
    initiallyExpanded: Boolean,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起" else "展开")
                }
            }
            if (expanded) {
                SelectionContainer {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 4.dp, end = 8.dp),
                    )
                }
            } else if (content.isNotBlank()) {
                Text(
                    text = content.replace('\n', ' ').take(160),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp, end = 8.dp),
                )
            }
        }
    }
}
