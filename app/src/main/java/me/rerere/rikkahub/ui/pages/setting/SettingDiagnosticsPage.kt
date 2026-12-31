package me.rerere.rikkahub.ui.pages.setting

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Bug01
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.CrashEntry
import me.rerere.rikkahub.utils.CrashStore

/**
 * 设置 → 关于 → 诊断日志。
 *
 * 这页解决「崩溃了但没人看得见」：把崩溃记录列出来，每条都能看全文、复制、导出成文件。
 * 记录只在本机 `filesDir/crash/`，不上传（与「崩溃内容不许上服务器」的约定一致）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingDiagnosticsPage() {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val context = LocalContext.current
    var records by remember { mutableStateOf(CrashStore.list(context)) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("诊断日志") },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 12.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp,
                start = 16.dp,
                end = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = "这里留着 App 最近几次没正常结束时的记录：什么时候、哪个版本、什么设备，" +
                        "以及原始的报错内容。记录只存在这台手机上，不会上传到任何地方。" +
                        "最多保留 ${CrashStore.KEEP_FILES} 份，新的在前，更早的会自动清掉。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                CrashRecordList(
                    records = records,
                    onDeleted = { records = CrashStore.list(context) },
                )
            }
        }
    }
}

/**
 * 安全模式页里「查看全部记录」用的整页版本。
 * 它不依赖导航栈（安全模式页不在 NavHost 里），返回靠 [onBack] 回调。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrashRecordsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var records by remember { mutableStateOf(CrashStore.list(context)) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("崩溃记录") },
                navigationIcon = {
                    TextButton(onClick = onBack) { Text("返回") }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 12.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp,
                start = 16.dp,
                end = 16.dp,
            ),
        ) {
            item {
                CrashRecordList(
                    records = records,
                    onDeleted = { records = CrashStore.list(context) },
                )
            }
        }
    }
}

/**
 * 记录列表 + 点开看全文的对话框。两个页面共用这一份，避免两边写法漂移。
 */
@Composable
fun CrashRecordList(
    records: List<CrashEntry>,
    onDeleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var detail by remember { mutableStateOf<CrashEntry?>(null) }
    var pendingDelete by remember { mutableStateOf<CrashEntry?>(null) }
    val containerColor = MaterialTheme.colorScheme.errorContainer
    val contentColor = MaterialTheme.colorScheme.onErrorContainer

    if (records.isEmpty()) {
        CardGroup(modifier = modifier.fillMaxWidth()) {
            item(
                leadingContent = { CardGroupIcon(HugeIcons.Bug01, containerColor = containerColor, contentColor = contentColor) },
                headlineContent = { Text("没有崩溃记录") },
                supportingContent = { Text("App 最近一直是正常打开、正常退出的") },
            )
        }
        return
    }

    CardGroup(modifier = modifier.fillMaxWidth()) {
        records.forEach { entry ->
            item(
                onClick = { detail = entry },
                leadingContent = { CardGroupIcon(HugeIcons.Bug01, containerColor = containerColor, contentColor = contentColor) },
                headlineContent = {
                    Text(
                        text = entry.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                supportingContent = {
                    Text(
                        listOfNotNull(
                            entry.at.takeIf { it.isNotBlank() },
                            entry.version.takeIf { it.isNotBlank() },
                        ).ifEmpty { listOf(entry.file.name) }.joinToString(" · ")
                    )
                },
                trailingContent = { Text("查看") },
            )
        }
    }

    detail?.let { entry ->
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text(entry.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = CrashStore.renderText(entry),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val ok = CrashStore.copyToClipboard(context, entry)
                            Toast.makeText(
                                context,
                                if (ok) "已复制，可以粘到聊天里发出去" else "复制失败",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }) { Text("复制") }
                        TextButton(onClick = { shareCrash(context, entry) }) { Text("分享导出") }
                        TextButton(onClick = { pendingDelete = entry }) { Text("删除这一份") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { detail = null }) { Text("关闭") }
            },
        )
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这份记录？") },
            text = { Text("删掉以后就找不回来了。如果打算把问题发出去，建议先导出。") },
            confirmButton = {
                TextButton(onClick = {
                    CrashStore.delete(entry.file)
                    pendingDelete = null
                    detail = null
                    onDeleted()
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/**
 * 拉起系统分享面板。给一份 .txt 附件 + 纯文本兜底：
 * 发到微信/QQ 时对方拿到文件，粘到别处也能直接读。失败就明说，不让按钮点了没反应。
 */
internal fun shareCrash(context: android.content.Context, entry: CrashEntry) {
    runCatching {
        val intent = CrashStore.buildShareIntent(context, entry)
        context.startActivity(
            android.content.Intent.createChooser(intent, "分享崩溃信息")
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.onFailure {
        Toast.makeText(context, "分享失败：${it.message ?: "系统没有可用的应用"}", Toast.LENGTH_LONG).show()
    }
}
