package me.rerere.rikkahub.data.library

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一章（或整本）的「技能卡 / 读书笔记」。
 *
 * chapterIndex 为 -1 表示整本书；source 为 "draft"（离线草稿）或 "model"（模型总结）。
 */
@Serializable
data class BookSkillCard(
    val bookId: String,
    val bookTitle: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val fingerprint: String,
    val source: String = "draft",
    val overview: String = "",
    val keyPoints: List<String> = emptyList(),
    val reusableTips: List<String> = emptyList(),
    val quotes: List<String> = emptyList(),
    val generatedAt: Long = 0L,
)

sealed interface BookSkillBuildResult {
    data class Success(val card: BookSkillCard) : BookSkillBuildResult
    data class OcrRequired(val message: String) : BookSkillBuildResult
    data class Failed(val message: String) : BookSkillBuildResult
}

/** 内容指纹：书 + 章节 + 正文算出来；一样就不重复生成。 */
object BookSkillFingerprint {
    fun of(bookId: String, chapterIndex: Int, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((bookId + "|" + chapterIndex + "|" + text).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(16)
    }
}

/** 判断正文是不是「读不出字」的坏文本（如扫描件/OCR 失败留下的乱码）。 */
object BookSkillText {
    private const val SAMPLE_CHARS = 20_000

    fun unreadableReason(text: String): String? {
        if (text.isBlank()) return "解析失败：这一章没有正文。"
        val sample = text.take(SAMPLE_CHARS)
        val replacement = sample.count { it == '\uFFFD' }
        val controls = sample.count { it.isISOControl() && it !in "\t\n\r\u000c" }
        if ((replacement + controls) * 20 > sample.length) {
            return "OCR 未完成：这一章有大量无法识别的字符（可能是扫描件或解析失败）。请先 OCR 成清楚的文字，或换成带文字的 TXT / Markdown 再生成。"
        }
        return null
    }
}

/**
 * 离线草稿：不调用任何模型，按规则摘句整理。
 *
 * 先用它保证「读完一章马上有东西可看、可存」，想让内容更好再点「让模型总结」。
 */
object BookSkillDraftBuilder {
    private const val MAX_INPUT_CHARS = 20_000
    private const val MAX_ITEMS = 4

    private val sentenceSplit = Regex("[。！？!?\\n]+")
    private val whitespace = Regex("\\s+")
    private val numberedItem = Regex("^\\d+[.、)]\\s+.*")
    private val numberedPrefix = Regex("^\\d+[.、)]\\s+")
    private val tipWords = listOf(
        "应该", "需要", "必须", "可以", "方法", "技巧", "步骤", "关键", "记住",
        "不要", "务必", "首先", "其次", "最后", "练习", "尝试", "建议",
    )

    fun build(
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        text: String,
    ): BookSkillBuildResult {
        if (text.isBlank()) return BookSkillBuildResult.Failed("解析失败：这一章没有正文。")
        BookSkillText.unreadableReason(text)?.let { return BookSkillBuildResult.OcrRequired(it) }

        val sample = text.take(MAX_INPUT_CHARS)
        val sentences = sentenceSplit.split(sample)
            .map { it.replace(whitespace, " ").trim() }
            .filter { it.length >= 8 }
        if (sentences.isEmpty()) {
            return BookSkillBuildResult.Failed("解析失败：这一章没有可以整理的句子。")
        }

        val keyPoints = sentences.take(MAX_ITEMS).map { it.take(160) }
        val matchedTips = sentences
            .filter { sentence -> tipWords.any { sentence.contains(it) } }
            .take(MAX_ITEMS)
            .map { it.take(160) }
        val tips = matchedTips.ifEmpty {
            listOf("把本章要点讲给先生听，再用自己的话写下一个今天就能做的小行动。")
        }
        val quotes = sentences.filter { it.length in 12..160 }.take(3)

        val card = BookSkillCard(
            bookId = bookId,
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            fingerprint = BookSkillFingerprint.of(bookId, chapterIndex, text),
            source = "draft",
            overview = "《$bookTitle》· $chapterTitle：本章约 ${text.length} 字。这是离线草稿，供快速回顾；想要更细的总结，可以再点「让模型总结」。",
            keyPoints = keyPoints,
            reusableTips = tips,
            quotes = quotes,
            generatedAt = System.currentTimeMillis(),
        )
        return BookSkillBuildResult.Success(card)
    }

    /** 把模型返回的 Markdown（## 要点 / ## 可复用技巧 / ## 原文摘录）解析成卡片。 */
    fun fromModelOutput(
        bookId: String,
        bookTitle: String,
        chapterIndex: Int,
        chapterTitle: String,
        text: String,
        raw: String,
    ): BookSkillCard {
        val sections = parseSections(raw)
        val fallbackLines = raw.lines()
            .map {
                it.trim()
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .removePrefix("• ")
                    .trim()
            }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .take(MAX_ITEMS)

        val points = sections["要点"].orEmpty().ifEmpty { fallbackLines }
        val tips = sections["可复用技巧"].orEmpty().ifEmpty { sections["技巧"].orEmpty() }
        val quotes = sections["原文摘录"].orEmpty().ifEmpty { sections["摘录"].orEmpty() }

        return BookSkillCard(
            bookId = bookId,
            bookTitle = bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            fingerprint = BookSkillFingerprint.of(bookId, chapterIndex, text),
            source = "model",
            overview = "《$bookTitle》· $chapterTitle：由模型根据正文总结。",
            keyPoints = points.map { it.take(200) }.take(6),
            reusableTips = tips.map { it.take(200) }.take(5),
            quotes = quotes.map { it.take(200) }.take(4),
            generatedAt = System.currentTimeMillis(),
        )
    }

    private fun parseSections(raw: String): Map<String, List<String>> {
        val result = linkedMapOf<String, MutableList<String>>()
        var current = ""
        raw.lines().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("#") -> {
                    current = trimmed.trimStart('#').trim().trimEnd('：', ':').trim()
                    result.getOrPut(current) { mutableListOf() }
                }

                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                    if (current.isNotEmpty()) {
                        val item = trimmed
                            .removePrefix("- ")
                            .removePrefix("* ")
                            .removePrefix("• ")
                            .trim()
                        if (item.isNotEmpty()) result.getOrPut(current) { mutableListOf() }.add(item)
                    }
                }

                numberedItem.matches(trimmed) -> {
                    if (current.isNotEmpty()) {
                        val item = numberedPrefix.replace(trimmed, "").trim()
                        if (item.isNotEmpty()) result.getOrPut(current) { mutableListOf() }.add(item)
                    }
                }
            }
        }
        return result.filterValues { it.isNotEmpty() }
    }
}

/** 把技能卡变成「记忆库」里的 Markdown 文件（带 frontmatter，助手聊天可召回）。 */
object BookSkillMarkdown {
    private const val DATE_PATTERN = "yyyy-MM-dd HH:mm"
    private val whitespace = Regex("\\s+")

    fun path(card: BookSkillCard): String {
        val base = slug(card.bookTitle) + "-" + card.bookId.take(12)
        val suffix = if (card.chapterIndex < 0) "" else "-c${card.chapterIndex + 1}"
        return "/books/$base$suffix.md"
    }

    fun content(card: BookSkillCard): String {
        val fileName = path(card).substringAfterLast('/').removeSuffix(".md")
        val description = "《${oneLine(card.bookTitle)}》· ${oneLine(card.chapterTitle)} 的读书记忆：要点、可复用技巧与原文摘录".take(120)
        val values = linkedMapOf<String, Any?>(
            "name" to fileName,
            "title" to "读书记忆：《${oneLine(card.bookTitle)}》· ${oneLine(card.chapterTitle)}",
            "description" to description,
            "aliases" to listOfNotNull(
                card.bookTitle.takeIf { it.isNotBlank() },
                card.chapterTitle.takeIf { it.isNotBlank() },
                "读书记忆",
            ).distinct(),
        )
        val body = buildString {
            appendLine("# 读书记忆：《${card.bookTitle}》")
            appendLine()
            appendLine("- 章节：${card.chapterTitle}")
            appendLine("- 生成方式：${if (card.source == "model") "模型总结" else "离线草稿（未调用模型）"}")
            appendLine("- 内容指纹：${card.fingerprint}")
            appendLine("- 生成时间：${SimpleDateFormat(DATE_PATTERN, Locale.getDefault()).format(Date(card.generatedAt))}")
            appendLine()
            if (card.overview.isNotBlank()) {
                appendLine(card.overview)
                appendLine()
            }
            appendSection("要点", card.keyPoints)
            appendSection("可复用技巧", card.reusableTips)
            appendSection("原文摘录", card.quotes, quote = true)
        }
        return SkillFrontmatterParser.compose(values, body)
    }

    private fun StringBuilder.appendSection(title: String, items: List<String>, quote: Boolean = false) {
        if (items.isEmpty()) return
        appendLine("## $title")
        items.forEach { item ->
            val single = oneLine(item).take(300)
            if (single.isNotEmpty()) appendLine(if (quote) "> $single" else "- $single")
        }
        appendLine()
    }

    private fun oneLine(text: String): String = text.replace(whitespace, " ").trim()

    private fun slug(title: String): String {
        val cleaned = title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}\s]+"""), "-")
            .trim('-', '.', ' ')
            .take(24)
        return cleaned.ifBlank { "book" }
    }
}
