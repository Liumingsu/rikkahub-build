package me.rerere.rikkahub.data.library

/**
 * 章内的一段。by 空行切分：index 从 0 起，start/end 是章内字符偏移（含头不含尾），
 * text 已去掉首尾空白。book_read 的 paragraphs、book_annotate 的 paragraph
 * 和阅读页的段落下标都用这一套，保证 AI 与人类看到的是同一份分段。
 */
data class BookParagraph(
    val index: Int,
    val start: Int,
    val end: Int,
    val text: String,
)

private val paragraphBreakRegex = Regex("\\r?\\n[ \\t]*\\r?\\n+")

/** 按空行分段。只有空白的内容返回空列表。 */
fun chapterParagraphs(text: String): List<BookParagraph> {
    if (text.isEmpty()) return emptyList()
    val result = mutableListOf<BookParagraph>()
    var cursor = 0
    fun add(start: Int, end: Int) {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        if (s < e) result.add(BookParagraph(result.size, s, e, text.substring(s, e)))
    }
    paragraphBreakRegex.findAll(text).forEach { match ->
        add(cursor, match.range.first)
        cursor = match.range.last + 1
    }
    add(cursor, text.length)
    return result
}

/** 某个章内偏移落在第几段（落在段间空白时归前一段）；没有段落时返回 -1。 */
fun paragraphIndexAt(text: String, offset: Int): Int {
    val paragraphs = chapterParagraphs(text)
    if (paragraphs.isEmpty()) return -1
    val target = offset.coerceAtLeast(0)
    return paragraphs.lastOrNull { it.start <= target }?.index ?: 0
}

/** 某段在章内字符偏移区间内的位置；越界时返回 null。 */
fun BookParagraph.overlapsVisible(visibleChars: Int): Boolean = end <= visibleChars && start < visibleChars

/** 从正文里找出引文最近一次出现的位置；引文为空或找不到时返回 null。 */
fun findQuoteStart(text: String, quote: String, nearOffset: Int = 0): Int? {
    val q = quote.trim()
    if (q.isEmpty() || text.isEmpty()) return null
    var from = 0
    var best: Int? = null
    var bestDistance = Int.MAX_VALUE
    while (from <= text.length - q.length) {
        val index = text.indexOf(q, from)
        if (index < 0) break
        val distance = kotlin.math.abs(index - nearOffset)
        if (distance < bestDistance) {
            best = index
            bestDistance = distance
        }
        from = index + 1
    }
    return best
}
