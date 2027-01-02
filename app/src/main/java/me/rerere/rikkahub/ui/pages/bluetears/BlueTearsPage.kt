package me.rerere.rikkahub.ui.pages.bluetears

import me.rerere.rikkahub.ui.theme.MoonlightTokens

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
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.data.bluetears.HeartTidePayloadDto
import me.rerere.rikkahub.data.bluetears.HeartTideRuntime
import me.rerere.rikkahub.data.bluetears.heartTideJson
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.getActivity
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId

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
    val appContext = context.applicationContext
    val navController = LocalNavController.current
    val view = LocalView.current
    val activity = view.context.getActivity()
    val density = LocalDensity.current

    val alive = remember { AtomicBoolean(true) }
    var pageLoaded by remember { mutableStateOf(false) }
    var pageNight by remember { mutableStateOf(false) }
    var backPending by remember { mutableStateOf(false) }
    var tideRefresh by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()

    val insets = WindowInsets.systemBars.asPaddingValues()
    val topInset = with(density) { insets.calculateTopPadding().roundToPx() }
    val bottomInset = with(density) { insets.calculateBottomPadding().roundToPx() }
    val pageBackground = if (pageNight) NightBackground else DayBackground

    val webView = remember(context) {
        createBlueTearsWebView(
            context = context,
            onPageLoaded = { pageLoaded = true },
            onNightChanged = { pageNight = it },
            onHeartTideOnChanged = { on ->
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            HeartTideRuntime.setOn(appContext, on)
                        }
                    }
                    tideRefresh += 1
                }
            },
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

    // 本机心潮：页面加载后包一层 window.heartTide，把本地推演的 16 条测线喂给页面；
    // 页面自己的 demo 数据被忽略，ON/OFF 写回本地归档（不联网、不调用模型）。
    val scopeId = LocalAssistantScopeId.current
    LaunchedEffect(webView, pageLoaded, appContext, tideRefresh, scopeId) {
        if (!pageLoaded) return@LaunchedEffect
        while (true) {
            val payload = runCatching {
                withContext(Dispatchers.IO) {
                    HeartTideRuntime.settle(appContext, scopeId)
                    HeartTideRuntime.snapshot(appContext)
                }
            }.getOrNull()
            webView.evaluateJavascript(heartTideWrapperScript(), null)
            if (payload != null) {
                webView.evaluateJavascript(heartTidePayloadScript(payload), null)
            }
            delay(30_000)
        }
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

private val DayBackground = MoonlightTokens.BgTop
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
    onHeartTideOnChanged: (Boolean) -> Unit,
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
        addJavascriptInterface(
            BlueTearsHost(
                onNightChanged = onNightChanged,
                onHeartTideOnChanged = onHeartTideOnChanged,
            ),
            JS_BRIDGE_NAME,
        )
        loadUrl(PAGE_URL)
    }
}

private class BlueTearsHost(
    private val onNightChanged: (Boolean) -> Unit,
    private val onHeartTideOnChanged: (Boolean) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun setNight(isNight: Boolean) {
        mainHandler.post { onNightChanged(isNight) }
    }

    @JavascriptInterface
    fun setHeartTideOn(on: Boolean) {
        onHeartTideOnChanged(on)
    }
}

/**
 * 覆写蓝眼泪页面的 heartTide 接口：
 * - show 不再吃页面自带的 demo 数据，只用我们推演出来的本地视图；
 * - turn(on) 把开关写回本地，并继续驱动页面自己的开/关画面；
 * - __elowernHeartTideApply(payload) 由 Android 每 30 秒调用一次。
 */
private fun heartTideWrapperScript(): String = """
    (function () {
        if (window.__elowernHeartTideInstalled) return;
        if (!window.heartTide || !window.$JS_BRIDGE_NAME) return;
        var originalShow = window.heartTide.show;
        var originalTurn = window.heartTide.turn;
        if (typeof originalShow !== 'function' || typeof originalTurn !== 'function') return;
        window.__elowernHeartTideInstalled = true;
        try {
            var sub = document.querySelector('#stage .sub');
            if (sub && !sub.querySelector('.elowern-tide-source')) {
                var label = document.createElement('span');
                label.className = 'elowern-tide-source';
                label.textContent = '本机心潮';
                label.title = '本机推演，不联网，不是模型真实情绪';
                label.style.cssText = 'margin-left:8px;font-size:11px;letter-spacing:.08em;opacity:.72;';
                sub.appendChild(label);
            }
        } catch (e) {}
        window.__elowernHeartTideView = null;
        window.__elowernHeartTideOn = false;
        var allowOriginalShow = false;
        function applyLocalView() {
            if (!window.__elowernHeartTideOn || !window.__elowernHeartTideView) return;
            if (typeof originalShow !== 'function') return;
            allowOriginalShow = true;
            try {
                originalShow.call(window.heartTide, {
                    on: true,
                    view: window.__elowernHeartTideView
                });
            }
            catch (e) {}
            finally { allowOriginalShow = false; }
        }
        window.heartTide.show = function (next) {
            if (allowOriginalShow) return originalShow.call(window.heartTide, next);
            if (window.__elowernHeartTideOn && window.__elowernHeartTideView) {
                return originalShow.call(window.heartTide, {
                    on: true,
                    view: window.__elowernHeartTideView
                });
            }
        };
        window.heartTide.turn = function (on) {
            on = !!on;
            window.__elowernHeartTideOn = on;
            try { window.$JS_BRIDGE_NAME.setHeartTideOn(on); } catch (e) {}
            return Promise.resolve().then(function () {
                if (on) applyLocalView();
                return { on: on, view: on ? window.__elowernHeartTideView : null };
            });
        };
        window.__elowernHeartTideApply = function (payload) {
            if (!payload) return;
            window.__elowernHeartTideOn = !!payload.on;
            window.__elowernHeartTideView = payload.view || null;
            allowOriginalShow = true;
            try {
                originalShow.call(window.heartTide, {
                    on: window.__elowernHeartTideOn,
                    view: window.__elowernHeartTideOn ? window.__elowernHeartTideView : null
                });
            } catch (e) {}
            finally { allowOriginalShow = false; }
        };
    })()
""".trimIndent()

private fun heartTidePayloadScript(payload: HeartTidePayloadDto): String {
    val json = heartTideJson.encodeToString(HeartTidePayloadDto.serializer(), payload)
    return "window.__elowernHeartTideApply && window.__elowernHeartTideApply($json);"
}
