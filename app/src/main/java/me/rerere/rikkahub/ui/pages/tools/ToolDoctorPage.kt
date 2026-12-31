package me.rerere.rikkahub.ui.pages.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.ui.context.LocalSettings
import org.koin.compose.koinInject

/**
 * 工具自检：当前这个助手到底能用哪些工具。
 *
 * 用来回答"为什么它说没有这个工具"。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolDoctorPage() {
    val settings = LocalSettings.current
    val localTools = koinInject<LocalTools>()

    val assistant = remember(settings) {
        settings.assistants.firstOrNull { it.id == settings.assistantId }
            ?: settings.assistants.firstOrNull()
    }

    val tools = remember(assistant) {
        assistant?.let { runCatching { localTools.getTools(it.localTools) }.getOrDefault(emptyList()) }
            ?: emptyList()
    }

    val boundMcpIds = assistant?.mcpServers ?: emptySet()

    Scaffold(topBar = { TopAppBar(title = { Text("工具自检") }) }) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "当前助手：${assistant?.name ?: "未知"}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "这个助手能用下面这些本地工具。如果 app_lock 不在里面，就是没注册上。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Text("本地工具（${tools.size}）", style = MaterialTheme.typography.titleSmall)
            }
            items(tools.map { it.name }.sorted()) { name ->
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        "• $name",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (name == "app_lock") MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            item {
                Spacer(Modifier.height(8.dp))
                Text("MCP 服务（${settings.mcpServers.size}）", style = MaterialTheme.typography.titleSmall)
            }
            items(settings.mcpServers) { server ->
                val bound = server.id in boundMcpIds
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        buildString {
                            append(if (server.commonOptions.enable) "● " else "○ ")
                            append(server.commonOptions.name.ifBlank { server.id.toString().take(8) })
                            append(if (bound) "　已被这个助手使用" else "　未绑定")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (bound) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                Spacer(Modifier.height(16.dp))
                Text(
                    "工具是通过 assistant.localTools 和 assistant.mcpServers 两项决定的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
