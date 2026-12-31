package me.rerere.rikkahub.ui.pages.anydoor

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView as AndroidWebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import me.rerere.ui.webview.WebContent
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.WebViewState
import java.io.ByteArrayInputStream

/**
 * 「任意门」预览用的 WebView：复用项目里已经处理过主题/权限的共享 WebView，
 * 但把网络和跳转关死：
 * - blockNetworkLoads=true、blockNetworkImage=true、allowFileAccess=false、不加载外部混合内容；
 * - 页面里的 href 跳转、window.open 新窗口一律拦下；
 * - 除 data:/about:/blob: 以外的请求直接回 403，不交给系统网络栈。
 *
 * 注意：共享 WebView 每次更新都会把 webViewClient 重设成它自己的内部实现，
 * 所以这里在 onUpdated 里判断一次再包裹，既不会丢它的能力，也不会重复包裹。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AnyDoorWebView(html: String, modifier: Modifier = Modifier) {
    val state = remember(html) {
        WebViewState(
            initialContent = WebContent.Data(
                data = html,
                // 给页面一个固定的本地来源：不访问网络，但 localStorage 能正常工作。
                // 任何相对地址/外部请求都会落在这个域名上，被下面的 CSP 和拦截器一起挡掉。
                baseUrl = "https://anydoor.local/",
                encoding = "utf-8",
                mimeType = "text/html",
            ),
            settings = {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                blockNetworkImage = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
            },
        )
    }
    WebView(
        state = state,
        modifier = modifier,
        onUpdated = { webView ->
            if (webView.webViewClient !is AnyDoorWebViewClient) {
                webView.webViewClient = AnyDoorWebViewClient(webView.webViewClient)
            }
        },
    )
}

private class AnyDoorWebViewClient(private val delegate: WebViewClient) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: AndroidWebView?, request: WebResourceRequest?): Boolean = true

    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(view: AndroidWebView?, url: String?): Boolean = true

    override fun shouldInterceptRequest(
        view: AndroidWebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse? {
        val url = request?.url?.toString().orEmpty()
        if (isLocalOnlyUrl(url)) {
            return delegate.shouldInterceptRequest(view, request)
        }
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Blocked",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0)),
        )
    }

    private fun isLocalOnlyUrl(url: String): Boolean =
        url.startsWith("data:", ignoreCase = true) ||
            url.startsWith("about:", ignoreCase = true) ||
            url.startsWith("blob:", ignoreCase = true)

    override fun onPageStarted(view: AndroidWebView?, url: String?, favicon: Bitmap?) {
        delegate.onPageStarted(view, url, favicon)
    }

    override fun onPageFinished(view: AndroidWebView?, url: String?) {
        delegate.onPageFinished(view, url)
    }

    override fun onReceivedError(view: AndroidWebView?, request: WebResourceRequest?, error: WebResourceError?) {
        delegate.onReceivedError(view, request, error)
    }

    override fun onReceivedHttpError(
        view: AndroidWebView?,
        request: WebResourceRequest?,
        errorResponse: WebResourceResponse?,
    ) {
        delegate.onReceivedHttpError(view, request, errorResponse)
    }

    override fun onReceivedSslError(view: AndroidWebView?, handler: SslErrorHandler?, error: SslError?) {
        delegate.onReceivedSslError(view, handler, error)
    }
}
