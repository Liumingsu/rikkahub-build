package me.rerere.rikkahub.data.localmemory

import java.util.Locale

/**
 * 纯文本规范化（Unicode 码点安全，不依赖 Android）。
 * 所有截断都按码点进行，不会切坏 emoji / 代理对。
 */
object LocalMemoryText {
    /** Java 的 \s 不含全角空格 U+3000，这里显式补齐常见 Unicode 空白。 */
    private const val WS = "\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"
    private val WHITESPACE = Regex("[$WS]+")
    private val TAG_SPLIT = Regex("[,\\uFF0C、;；$WS]+")

    fun codepointLength(value: String): Int = value.codePointCount(0, value.length)

    private fun prefixByCodePoints(value: String, count: Int): String {
        if (count <= 0) return ""
        if (value.codePointCount(0, value.length) <= count) return value
        val end = value.offsetByCodePoints(0, count)
        return value.substring(0, end)
    }

    /**
     * 取前 [max] 个码点；超长时保留省略号（含省略号在内总长不超过 [max]）。
     * [max] 以码点计，不允许为负（负值按 0 处理）。
     */
    fun takeCodePoints(value: String, max: Int, ellipsis: String = ""): String {
        if (max <= 0) return ""
        if (value.codePointCount(0, value.length) <= max) return value
        val ellipsisLength = ellipsis.codePointCount(0, ellipsis.length)
        if (ellipsisLength == 0) return prefixByCodePoints(value, max)
        if (ellipsisLength >= max) return prefixByCodePoints(ellipsis, max)
        return prefixByCodePoints(value, max - ellipsisLength) + ellipsis
    }

    /** 折叠所有空白为单个空格并去掉首尾空白（同时覆盖全角空格等 Unicode 空白）。 */
    fun collapseWhitespace(value: String): String = value.trim().replace(WHITESPACE, " ")

    /**
     * 自动摘要：折叠空白后取前 [LocalMemoryLimits.DERIVED_SUMMARY_CODEPOINTS]（80）个码点；
     * 超出时以「…」结尾，总长仍不超过 80。
     */
    fun deriveSummary(
        content: String,
        max: Int = LocalMemoryLimits.DERIVED_SUMMARY_CODEPOINTS,
    ): String = takeCodePoints(collapseWhitespace(content), max, "…")

    /** 校验并规范化正文：去首尾空白，不得为空，最长 8000 码点（超限直接报错，不静默截断）。 */
    fun normalizeContent(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "正文不能为空")
        }
        if (codepointLength(trimmed) > LocalMemoryLimits.MAX_CONTENT_CODEPOINTS) {
            throw LocalMemoryException(
                LocalMemoryError.INVALID_ARGUMENT,
                "正文最多 ${LocalMemoryLimits.MAX_CONTENT_CODEPOINTS} 字（按字符计），请精简或拆成多条",
            )
        }
        return trimmed
    }

    /** 规范化摘要：折叠空白；空串表示没有自定义摘要（由调用方回退到自动摘要）；最长 400 码点。 */
    fun normalizeSummary(raw: String?): String {
        if (raw == null) return ""
        val collapsed = collapseWhitespace(raw)
        if (collapsed.isEmpty()) return ""
        return takeCodePoints(collapsed, LocalMemoryLimits.MAX_SUMMARY_CODEPOINTS, "…")
    }

    /** 规范化标签：去首尾空白和开头的 #；去空；大小写不敏感去重；最多 12 个、每个最多 24 码点。 */
    fun normalizeTags(raw: List<String>): List<String> {
        val result = ArrayList<String>()
        val seen = HashSet<String>()
        for (item in raw) {
            val cleaned = takeCodePoints(
                collapseWhitespace(item.trim().trimStart('#')),
                LocalMemoryLimits.MAX_TAG_CODEPOINTS,
                "…",
            )
            if (cleaned.isEmpty()) continue
            val key = cleaned.lowercase(Locale.ROOT)
            if (!seen.add(key)) continue
            result.add(cleaned)
            if (result.size >= LocalMemoryLimits.MAX_TAGS) break
        }
        return result
    }

    /** 把「咖啡、日常 #猫」这类用户输入拆成标签列表。 */
    fun splitTags(raw: String): List<String> =
        normalizeTags(raw.split(TAG_SPLIT).filter { it.isNotBlank() })

    fun normalizeQuery(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "查询内容不能为空")
        }
        return takeCodePoints(trimmed, LocalMemoryLimits.MAX_QUERY_CODEPOINTS, "")
    }

    fun normalizeId(raw: String?): String {
        val id = raw?.trim().orEmpty()
        if (id.isEmpty()) throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "缺少 id")
        if (codepointLength(id) > LocalMemoryLimits.MAX_ID_CODEPOINTS) {
            throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "id 过长")
        }
        return id
    }
}
