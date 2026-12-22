package me.rerere.rikkahub.data.anydoor

/**
 * 「任意门」的 HTML 入站处理：把模型输出变成一份能放进 WebView 的小页面。
 *
 * 安全边界（三层叠加，每层单独都不够）：
 * 1. 只保留文档本身，注入限制性 CSP：除内联样式/脚本和 data: 资源外不加载任何东西，也不允许发请求。
 * 2. 去掉 <base>、自动跳转 <meta http-equiv="refresh">、<iframe>/<object>/<embed> 这类容易绕过限制的标签。
 * 3. 打开页面时 WebView 还设置了 blockNetworkLoads=true、allowFileAccess=false，
 *    并拦截一切页面跳转和非 data/about/blob 请求（见 ui/pages/anydoor/AnyDoorWebView.kt）。
 */
internal object AnyDoorHtml {
    const val MAX_HTML_CHARS = 300_000

    private const val CSP = "default-src 'none'; " +
        "img-src data:; media-src data:; font-src data:; " +
        "style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
        "connect-src 'none'; frame-src 'none'; object-src 'none'; " +
        "base-uri 'none'; form-action 'none'"

    private val THINK_BLOCK = Regex("(?is)<think(?:\\s[^>]*)?>.*?</think\\s*>")
    private val CODE_FENCE = Regex("(?is)```(?:html|htm)?\\s*\\n?(.*?)```")
    private val DOCTYPE_OPEN = Regex("(?i)<!doctype\\s+html")
    private val HTML_OPEN = Regex("(?i)<html[\\s>]")
    private val HTML_CLOSE = Regex("(?i)</html\\s*>")
    private val HEAD_OPEN = Regex("(?i)<head[\\s>]")
    private val BODY_OPEN = Regex("(?i)<body[\\s>]")

    /** 认一个文本像不像网页：至少出现一个常见的 HTML 标签开头。 */
    private val HTML_ELEMENTS = Regex(
        "(?i)<(html|body|div|main|section|article|header|footer|style|script|button|input|select|textarea|label|form|canvas|svg|table|ul|ol|li|h[1-6]|p|span|a|img)\\b"
    )
    private val TITLE_TAG = Regex("(?is)<title[^>]*>(.*?)</title>")

    private val META_TAG = Regex("(?is)<meta\\b[^>]*>")
    private val CSP_ATTR = Regex("(?i)http-equiv\\s*=\\s*[\"']?content-security-policy[\"']?")
    private val REFRESH_ATTR = Regex("(?i)http-equiv\\s*=\\s*[\"']?refresh[\"']?")
    private val VIEWPORT_META = Regex("(?i)<meta\\b[^>]*name\\s*=\\s*[\"']?viewport[\"']?[^>]*>")
    private val BASE_TAG = Regex("(?is)<base\\b[^>]*>")
    private val IFRAME_PAIR = Regex("(?is)<iframe\\b[^>]*>.*?</iframe\\s*>")
    private val IFRAME_OPEN = Regex("(?is)<iframe\\b[^>]*>")
    private val OBJECT_PAIR = Regex("(?is)<object\\b[^>]*>.*?</object\\s*>")
    private val OBJECT_OPEN = Regex("(?is)<object\\b[^>]*>")
    private val EMBED_TAG = Regex("(?is)<(embed|frame|applet)\\b[^>]*>")

    /**
     * 从模型回复里找出 HTML。
     * 支持：直接 HTML、包在 ```html 代码块里、<think> 思考块后面再给 HTML、HTML 前后有多余解释。
     * 找不到可用的 HTML 时返回 null（由调用方给中文兜底）。
     */
    fun extractFromModelOutput(raw: String): String? {
        val cleaned = raw.replace("\uFEFF", "")
            .let { THINK_BLOCK.replace(it, "") }
            .trim()
        if (cleaned.isEmpty()) return null

        val candidates = buildList {
            CODE_FENCE.findAll(cleaned).forEach { match ->
                val body = match.groupValues[1].trim()
                if (body.isNotEmpty()) add(body)
            }
            add(cleaned)
        }
        for (candidate in candidates) {
            val doc = locateHtml(candidate) ?: continue
            val trimmed = trimToDocumentEnd(doc)
            if (looksLikeHtml(trimmed)) return trimmed
        }
        return null
    }

    private fun locateHtml(text: String): String? {
        val doctype = DOCTYPE_OPEN.find(text)?.range?.first
        val htmlTag = HTML_OPEN.find(text)?.range?.first
        val start = listOfNotNull(doctype, htmlTag).minOrNull()
        if (start != null) return text.substring(start).trim()
        val trimmed = text.trim()
        return trimmed.takeIf { it.startsWith("<") }
    }

    private fun trimToDocumentEnd(html: String): String {
        val lastClose = HTML_CLOSE.findAll(html).lastOrNull() ?: return html
        return html.substring(0, lastClose.range.last + 1).trim()
    }

    private fun looksLikeHtml(text: String): Boolean = HTML_ELEMENTS.containsMatchIn(text)

    /**
     * 补全成完整文档、注入 CSP 和 viewport、去掉危险标签，并检查大小。
     * 返回 Result 失败时带中文原因，页面直接展示给用户。
     */
    fun prepare(html: String): Result<String> {
        if (html.isBlank()) {
            return Result.failure(IllegalStateException("模型返回的网页是空的。"))
        }

        var doc = html.replace("\uFEFF", "").trim()
        doc = META_TAG.replace(doc) { match ->
            if (CSP_ATTR.containsMatchIn(match.value) || REFRESH_ATTR.containsMatchIn(match.value)) "" else match.value
        }
        doc = BASE_TAG.replace(doc, "")
        doc = IFRAME_PAIR.replace(doc, "")
        doc = IFRAME_OPEN.replace(doc, "")
        doc = OBJECT_PAIR.replace(doc, "")
        doc = OBJECT_OPEN.replace(doc, "")
        doc = EMBED_TAG.replace(doc, "")
        doc = trimToDocumentEnd(doc)

        if (!HTML_OPEN.containsMatchIn(doc)) {
            doc = if (HEAD_OPEN.containsMatchIn(doc) || BODY_OPEN.containsMatchIn(doc)) {
                "<!DOCTYPE html><html lang=\"zh-CN\">\n$doc\n</html>"
            } else {
                "<!DOCTYPE html><html lang=\"zh-CN\"><head></head><body>\n$doc\n</body></html>"
            }
        }

        if (!HEAD_OPEN.containsMatchIn(doc)) {
            val htmlTag = HTML_OPEN.find(doc)
                ?: return Result.failure(IllegalStateException("模型生成的网页缺少 <html> 标签，没法打开。"))
            doc = doc.substring(0, htmlTag.range.last + 1) +
                "<head></head>" +
                doc.substring(htmlTag.range.last + 1)
        }

        val head = HEAD_OPEN.find(doc)
            ?: return Result.failure(IllegalStateException("模型生成的网页缺少 <head> 标签，没法打开。"))
        val extras = buildString {
            append("<meta charset=\"utf-8\">")
            if (!VIEWPORT_META.containsMatchIn(doc)) {
                append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            }
            append("<meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">")
        }
        doc = doc.substring(0, head.range.last + 1) + "\n" + extras + doc.substring(head.range.last + 1)

        if (doc.length > MAX_HTML_CHARS) {
            return Result.failure(
                IllegalStateException("生成的小页面太大了（超过 ${MAX_HTML_CHARS / 1000} 千字），请把需求写小一点再试。")
            )
        }
        return Result.success(doc.trim())
    }

    /** 取页面 <title> 作为列表标题；没有就返回 null，由调用方用需求描述兜底。 */
    fun extractTitle(preparedHtml: String): String? {
        val raw = TITLE_TAG.findAll(preparedHtml).firstOrNull()?.groupValues?.get(1)?.trim() ?: return null
        if (raw.isEmpty()) return null
        return raw.replace(Regex("\\s+"), " ").take(40).ifBlank { null }
    }
}
