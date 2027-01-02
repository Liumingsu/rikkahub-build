package me.rerere.rikkahub.ui.pages.anydoor

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Delete02
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.rikkahub.data.anydoor.AnyDoorApp
import me.rerere.rikkahub.data.anydoor.AnyDoorGenerator
import me.rerere.rikkahub.data.anydoor.AnyDoorStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 「任意门」：写一句话，用当前聊天模型做一个能离线打开的 HTML 小应用。
 * 入口还没有在 RouteActivity 里注册，接线点见 docs/报告.md。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnyDoorPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val providerManager: ProviderManager = koinInject()
    val settings by rememberUserSettingsState()

    var apps by remember { mutableStateOf(AnyDoorStore.load(context).apps) }
    var prompt by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageIsError by remember { mutableStateOf(false) }
    var viewingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<AnyDoorApp?>(null) }

    val viewing = viewingId?.let { id -> apps.firstOrNull { it.id == id } }
    if (viewing != null) {
        AnyDoorViewerPage(app = viewing, onBack = { viewingId = null })
        return
    }

    fun generate() {
        if (busy) return
        val clean = prompt.trim()
        if (clean.isEmpty()) {
            message = "先写一句你想要什么样的小页面，比如「一个每天喝水打卡的小卡片」。"
            messageIsError = true
            return
        }
        if (clean.length > AnyDoorGenerator.MAX_PROMPT_CHARS) {
            message = "需求描述太长了（最多 ${AnyDoorGenerator.MAX_PROMPT_CHARS} 字），请精简一下。"
            messageIsError = true
            return
        }
        val currentSettings = settings
        busy = true
        message = ""
        messageIsError = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                AnyDoorGenerator.generate(currentSettings, providerManager, clean).mapCatching { generated ->
                    AnyDoorStore.saveApp(context, clean, generated.title, generated.html).getOrThrow()
                }
            }
            busy = false
            result.onSuccess { app ->
                apps = AnyDoorStore.load(context).apps
                prompt = ""
                message = "生成好了，已经保存在本机。"
                messageIsError = false
                viewingId = app.id
            }.onFailure { error ->
                message = error.message?.takeIf { it.isNotBlank() } ?: "生成失败：未知原因，请再试一次。"
                messageIsError = true
            }
        }
    }

    fun delete(app: AnyDoorApp) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { AnyDoorStore.delete(context, app.id) }
            apps = AnyDoorStore.load(context).apps
            if (viewingId == app.id) viewingId = null
            if (ok) {
                message = "已删除「${app.title.ifBlank { "我的小页面" }}」。"
                messageIsError = false
            } else {
                message = "没找到要删除的小页面，可能已经被删掉了。"
                messageIsError = true
            }
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("任意门") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("想要一个什么样的小页面？", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "用一句话说清楚就行，比如「一个记录每天喝水次数的小卡片」或「一个随机决定午饭吃什么的小转盘」。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MoonlightOutlinedTextField(
                            value = prompt,
                            onValueChange = { value -> prompt = value.take(AnyDoorGenerator.MAX_PROMPT_CHARS) },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("用一句话描述…") },
                            minLines = 3,
                            maxLines = 6,
                            shape = RoundedCornerShape(20.dp),
                            enabled = !busy,
                        )
                        MoonlightButton(
                            onClick = { generate() },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            if (busy) {
                                MoonlightCircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text("正在生成…", modifier = Modifier.padding(start = 8.dp))
                            } else {
                                Icon(HugeIcons.MagicWand01, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("生成", modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        Text(
                            "会用当前的聊天模型来生成，保存在手机本地；小页面里不允许访问外部网络。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    )
                }
            }
            item {
                Text(
                    "已经做好的小应用（${apps.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, top = 6.dp),
                )
            }
            if (apps.isEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Text(
                            "还没有任意门。上面写一句话，让它给你做一个小页面。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            } else {
                items(apps.reversed(), key = { it.id }) { app ->
                    AnyDoorAppCard(
                        app = app,
                        onOpen = { viewingId = app.id },
                        onDelete = { pendingDelete = app },
                    )
                }
            }
        }
    }

    pendingDelete?.let { app ->
        MoonlightAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这个小应用？") },
            text = {
                Text("「${app.title.ifBlank { "我的小页面" }}」和它的网页文件会一起删掉，删了找不回来。")
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    pendingDelete = null
                    delete(app)
                }) { Text("删除") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { pendingDelete = null }) { Text("算了") }
            },
        )
    }
}

@Composable
private fun AnyDoorAppCard(app: AnyDoorApp, onOpen: () -> Unit, onDelete: () -> Unit) {
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    app.title.ifBlank { "我的小页面" },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                )
                if (app.prompt.isNotBlank()) {
                    Text(
                        app.prompt.replace(Regex("\\s+"), " "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                Text(
                    formatAnyDoorTime(app.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MoonlightIconButtonCompat(onClick = onDelete) {
                Icon(
                    HugeIcons.Delete02,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnyDoorViewerPage(app: AnyDoorApp, onBack: () -> Unit) {
    val context = LocalContext.current
    var html by remember(app.id) { mutableStateOf<String?>(null) }
    var error by remember(app.id) { mutableStateOf("") }

    LaunchedEffect(app.id) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { AnyDoorStore.readHtml(context, app.id) }.getOrNull()
        }
        if (loaded.isNullOrBlank()) {
            error = "打不开这个小页面：找不到它的网页文件，可能已经被删掉了。返回列表把它删掉，再重新生成一个吧。"
        } else {
            html = loaded
        }
    }

    BackHandler(onBack = onBack)

    MoonlightPageScaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        app.title.ifBlank { "任意门" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                    )
                },
                navigationIcon = {
                    MoonlightIconButtonCompat(onClick = onBack) {
                        Icon(HugeIcons.ArrowLeft01, contentDescription = "返回")
                    }
                },
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            val content = html
            when {
                error.isNotBlank() -> CenteredAnyDoorHint(error)
                content == null -> CenteredAnyDoorHint("正在打开…")
                else -> AnyDoorWebView(html = content, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun CenteredAnyDoorHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatAnyDoorTime(epochMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when {
        date == today -> "今天"
        date == today.minusDays(1) -> "昨天"
        else -> "${date.year}-${date.monthValue.toString().padStart(2, '0')}-${date.dayOfMonth.toString().padStart(2, '0')}"
    }
}
