package me.rerere.rikkahub.ui.pages.globe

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

private const val KEY_GLOBE_URL = "globe_url"
private const val DEFAULT_GLOBE_URL = "https://earth.liumingsu.com"

/** 旧版用的家里局域网地址（现在改走 https 隧道，已经不用了；读到它就自动换回默认地址）。 */
private const val OLD_LAN_URL = "http://192.168.1.141:4173"

/** 报错卡片的标题：分清「服务没开」和「地址或网络不对」。 */
private fun globeErrorTitle(error: String?): String = when {
    error == null -> "连不上"
    error.startsWith("HTTP 502") || error.startsWith("HTTP 503") || error.startsWith("HTTP 504") -> "地球服务没开"
    else -> "打不开"
}

/** 把 WebView 的英文报错翻译成一句中文。 */
private fun globeErrorText(error: String): String = when {
    error.startsWith("HTTP 502") || error.startsWith("HTTP 503") || error.startsWith("HTTP 504") ->
        "地址能连上，但后面的地球服务没有回应。通常是那台电脑上的 God's Eye View 没开着。等它开起来再点「重试」。"
    error.startsWith("HTTP 404") ->
        "服务器说找不到这个地址，可能是地址写错了。点右下角「换个地址」检查一下。"
    error.startsWith("HTTP ") ->
        "服务器返回了错误（$error）。稍等一会儿再点「重试」。"
    error.contains("ERR_NAME_NOT_RESOLVED") ->
        "这个地址的域名解析不了，可能是地址写错了。点右下角「换个地址」检查一下。"
    error.contains("ERR_CONNECTION_REFUSED") ->
        "对方拒绝了连接，地球服务可能没开着。"
    error.contains("ERR_INTERNET_DISCONNECTED") || error.contains("ERR_NETWORK_CHANGED") ->
        "手机网络断了，检查一下 Wi-Fi 或流量，再点「重试」。"
    error.contains("ERR_CONNECTION_TIMED_OUT") || error.contains("ERR_TIMED_OUT") ->
        "连接超时了，可能是地球服务没开着，或者网络不通。"
    error.contains("证书") ->
        "这个地址的证书不对，没法安全地打开。"
    else ->
        "打不开这个地址（$error）。"
}

/**
 * 地球：把本地跑的 God's Eye View 装进来。
 *
 * 默认地址走 https 隧道，隧道尽头是那台电脑上 4173 端口的 God's Eye View；
 * 电脑关机或者那个服务没开时页面就会打不开。
 */
@Composable
fun GlobePage() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    var url by remember {
        val saved = GamePrefs.get(context, KEY_GLOBE_URL, DEFAULT_GLOBE_URL).orEmpty()
        mutableStateOf(if (saved == OLD_LAN_URL) DEFAULT_GLOBE_URL else saved)
    }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(url) }
    var stuck by remember { mutableStateOf(false) }
    // 每点一次「重试」就加一，让下面的十秒计时重新开始
    var attempt by remember { mutableStateOf(0) }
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

    // 菜单展开四秒后自动收起
    LaunchedEffect(expanded) {
        if (expanded) {
            delay(4_000)
            expanded = false
        }
    }

    // 十秒兜底检测。明确的网络/HTTP 错误由 state.lastError 立即显示；
    // 这里只管「十秒了还没动静」：一直没开始加载、加载完仍是空白、或者还在加载但进度一直是 0。
    LaunchedEffect(state, attempt) {
        stuck = false
        delay(10_000)
        if (state.lastError == null) {
            val nothingYet = state.currentUrl == null
            val blankAfterLoad = !state.isLoading && state.pageTitle.isNullOrEmpty()
            val noProgress = state.isLoading && state.loadingProgress <= 0f
            if (nothingYet || blankAfterLoad || noProgress) stuck = true
        }
    }

    // 后来页面终于打开了，就把提示收起来
    val loadedTitle = state.pageTitle
    LaunchedEffect(loadedTitle) {
        if (!loadedTitle.isNullOrEmpty() && state.lastError == null) {
            stuck = false
        }
    }

    BackHandler(enabled = state.canGoBack) {
        state.goBack()
    }

    val error = state.lastError
    val retry: () -> Unit = {
        stuck = false
        attempt += 1
        state.reload()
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

            if (stuck || error != null) {
                Card(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(globeErrorTitle(error), style = MaterialTheme.typography.titleMedium)
                        Text(
                            buildString {
                                append("地址是 $url\n\n")
                                append(
                                    if (error != null) globeErrorText(error)
                                    else "等了 10 秒还没打开。通常是那台电脑上的地球服务没开着，或者网络不通。"
                                )
                                append("\n\n点「重试」再试一次；要是还不行，点右下角「换个地址」。")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = retry) { Text("重试") }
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
                        onClick = retry,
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
            title = { Text("地球的地址") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "默认地址会通过隧道连到那台电脑上的地球服务。只有换机器或者换地址时才需要改这里。",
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
                    val clean = draft.trim().ifBlank { DEFAULT_GLOBE_URL }
                    GamePrefs.put(context, KEY_GLOBE_URL, clean)
                    if (clean == url) {
                        // 地址没变，也要真的重新加载一次
                        retry()
                    } else {
                        stuck = false
                        url = clean
                    }
                    editing = false
                }) { Text("用这个") }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text("算了") }
            },
        )
    }
}
