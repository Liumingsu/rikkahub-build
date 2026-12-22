package me.rerere.rikkahub.ui.pages.bluetears

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import java.util.concurrent.atomic.AtomicBoolean
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.getActivity

/**
 * 蓝眼泪：原版「心潮 · 蓝眼泪」离线网页版。
 *
 * 页面资源放在 assets/bluetears/ 下（index.html 是自包含的单文件构建产物），
 * 这里用全屏 WebView 原样承载它，尽量不改动原版的画面与交互。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlueTearsPage() {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val view = LocalView.current
    val activity = view.context.getActivity()
    val density = LocalDensity.current

    val alive = remember { AtomicBoolean(true) }
    var pageLoaded by remember { mutableStateOf(false) }
    var pageNight by remember { mutableStateOf(false) }
    var backPending by remember { mutableStateOf(false) }

    val insets = WindowInsets.systemBars.asPaddingValues()
    val topInset = with(density) { insets.calculateTopPadding().roundToPx() }
    val bottomInset = with(density) { insets.calculateBottomPadding().roundToPx() }
    val pageBackground = if (pageNight) NightBackground else DayBackground

    val webView = remember(context) {
        createBlueTearsWebView(
            context = context,
            onPageLoaded = { pageLoaded = true },
            onNightChanged = { pageNight = it },
        )
    }

    DisposableEffect(webView) {
        onDispose {
            alive.set(false)
            webView.removeJavascriptInterface(JS_BRIDGE_NAME)
            webView.stopLoading()
            webView.destroy()
        }
    }

    // 系统栏图标跟随页面自己的「夜潮」切换，退出本页时恢复到进入前的样子
    if (activity != null) {
        DisposableEffect(view, activity) {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            val previousLightStatusBars = controller.isAppearanceLightStatusBars
            val previousLightNavigationBars = controller.isAppearanceLightNavigationBars
            onDispose {
                controller.isAppearanceLightStatusBars = previousLightStatusBars
                controller.isAppearanceLightNavigationBars = previousLightNavigationBars
            }
        }
        LaunchedEffect(view, activity, pageNight) {
            val controller = WindowCompat.getInsetsController(activity.window, view)
            controller.isAppearanceLightStatusBars = !pageNight
            controller.isAppearanceLightNavigationBars = !pageNight
        }
    }

    // WebView 里 env(safe-area-inset-*) 往往拿不到系统栏高度，这里把 Compose 读到的值写进页面
    LaunchedEffect(webView, pageLoaded, topInset, bottomInset) {
        if (!pageLoaded) return@LaunchedEffect
        webView.evaluateJavascript(safeAreaScript(topInset, bottomInset), null)
        webView.evaluateJavascript(nightWatcherScript(), null)
    }

    // 返回键：先收起页面内打开的时间线/纸条，再回退网页历史，最后退出本页
    BackHandler {
        if (backPending) return@BackHandler
        backPending = true
        webView.evaluateJavascript(BACK_JS) { result ->
            backPending = false
            if (!alive.get()) return@evaluateJavascript
            if (result?.trim() != "true") {
                if (webView.canGoBack()) webView.goBack() else navController.popBackStack()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBackground),
    ) {
        AndroidView(
            factory = { webView },
            update = { it.setBackgroundColor(pageBackground.toArgb()) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private val DayBackground = Color(0xFFF3F0F7)
private val NightBackground = Color(0xFF02060E)

private const val PAGE_URL = "file:///android_asset/bluetears/index.html"
private const val PAGE_ASSET_PREFIX = "file:///android_asset/bluetears/"
private const val JS_BRIDGE_NAME = "BlueTearsHost"

private val BACK_JS = """
    (function () {
        var chron = document.querySelector('.chron.open');
        if (chron) {
            var close = chron.querySelector('[data-act="chron"]');
            if (close) { close.click(); return true; }
        }
        var billet = document.querySelector('.billet.open');
        if (billet) { billet.click(); return true; }
        return false;
    })()
""".trimIndent()

private fun safeAreaScript(topPx: Int, bottomPx: Int): String = """
    (function () {
        var stage = document.getElementById('stage');
        if (!stage) return;
        stage.style.setProperty('--sat', '${topPx}px');
        stage.style.setProperty('--sab', '${bottomPx}px');
    })()
""".trimIndent()

private fun nightWatcherScript(): String = """
    (function () {
        var stage = document.getElementById('stage');
        if (!stage || !window.$JS_BRIDGE_NAME) return;
        function report() {
            try { window.$JS_BRIDGE_NAME.setNight(stage.classList.contains('night')); } catch (e) {}
        }
        if (window.__blueTearsNightObserver) window.__blueTearsNightObserver.disconnect();
        window.__blueTearsNightObserver = new MutationObserver(report);
        window.__blueTearsNightObserver.observe(stage, { attributes: true, attributeFilter: ['class'] });
        report();
    })()
""".trimIndent()

private fun createBlueTearsWebView(
    context: Context,
    onPageLoaded: () -> Unit,
    onNightChanged: (Boolean) -> Unit,
): WebView {
    return WebView(context).apply {
        setBackgroundColor(DayBackground.toArgb())
        setOnLongClickListener { true }
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
        }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                onPageLoaded()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                // 这是离线单页，只留在包内页面；外部链接一律不跳转
                return !url.startsWith(PAGE_ASSET_PREFIX)
            }
        }
        addJavascriptInterface(BlueTearsHost(onNightChanged), JS_BRIDGE_NAME)
        loadUrl(PAGE_URL)
    }
}

private class BlueTearsHost(
    private val onNightChanged: (Boolean) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun setNight(isNight: Boolean) {
        mainHandler.post { onNightChanged(isNight) }
    }
}
