package me.rerere.rikkahub.ui.pages.bilibili

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold

import android.webkit.WebSettings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState

private const val KEY_BILI_URL = "bilitube_url"
private const val DEFAULT_BILI_URL = "https://m.liumingsu.com/bili/?token=xiangshen"

/**
 * 哔哩哔哩：把自部署的 bilitube 装进来。
 *
 * 逛片、播放、弹幕都在那个网页里，这边只负责把它显示出来。
 */
@Composable
fun BilibiliPage() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    var url by remember {
        mutableStateOf(GamePrefs.get(context, KEY_BILI_URL, DEFAULT_BILI_URL).orEmpty())
    }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(url) }
    var stuck by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    val state = rememberWebViewState(
        url = url,
        settings = {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        },
    )

    LaunchedEffect(expanded) {
        if (expanded) {
            delay(4_000)
            expanded = false
        }
    }

    LaunchedEffect(url) {
        stuck = false
        delay(10_000)
        if (state.pageTitle == null && state.loadingProgress <= 0f) stuck = true
    }

    BackHandler(enabled = state.canGoBack) {
        state.goBack()
    }

    MoonlightPageScaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            WebView(state = state, modifier = Modifier.fillMaxSize())

            if (state.isLoading) {
                LinearProgressIndicator(
                    progress = { state.loadingProgress },
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                )
            }

            if (stuck) {
                Card(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("连不上 biliTube", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "地址是 $url\n\n" +
                                "biliTube 跑在云端服务器上，四个服务都开着。\n" +
                                "要是打不开，多半是口令过期了：\n" +
                                "点「换个地址」，在地址后面加 ?token=xiangshen 再进一次。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { state.reload(); stuck = false }) { Text("重试") }
                            TextButton(onClick = {
                                runCatching { uriHandler.openUri(url) }
                            }) { Text("用浏览器打开") }
                        }
                    }
                }
            }

            // 收起来只留一个小球，不挡网页底部的导航
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 78.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (expanded) {
                    SmallFloatingActionButton(
                        onClick = { state.reload() },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    ) {
                        Icon(HugeIcons.Refresh01, contentDescription = "重新加载", modifier = Modifier.size(18.dp))
                    }
                    SmallFloatingActionButton(
                        onClick = {
                            draft = url
                            editing = true
                        },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    ) {
                        Icon(HugeIcons.Settings03, contentDescription = "换个地址", modifier = Modifier.size(18.dp))
                    }
                    if (state.canGoBack) {
                        SmallFloatingActionButton(
                            onClick = { state.goBack() },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                        ) {
                            Icon(HugeIcons.ArrowLeft01, contentDescription = "退一步", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                SmallFloatingActionButton(
                    onClick = { expanded = !expanded },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                ) {
                    Icon(HugeIcons.MoreVertical, contentDescription = "更多", modifier = Modifier.size(18.dp))
                }
            }
        }
    }

    if (editing) {
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("biliTube 的地址") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "默认是家里电脑上的后端端口。换机器或者换域名，改这里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = draft.trim().ifBlank { DEFAULT_BILI_URL }
                    GamePrefs.put(context, KEY_BILI_URL, clean)
                    url = clean
                    stuck = false
                    editing = false
                }) { Text("用这个") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("算了") }
            },
        )
    }
}
