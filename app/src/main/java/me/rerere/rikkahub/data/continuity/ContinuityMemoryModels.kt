package me.rerere.rikkahub.data.continuity

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Continuity 同源记忆系统：本机主库的数据模型与纯逻辑工具。
 *
 * 本文件不依赖 Android，可被 JVM 单元测试直接引用。
 */

/** 记忆只有三层：发生过的事 / 核心与身份关系 / 亲密身体感官。 */
enum class ContinuityMemoryLayer(val wire: String) {
    EXPERIENCE("experience"),
    DEEP("deep"),
    INTIMATE("intimate");

    companion object {
        fun fromWire(raw: String?): ContinuityMemoryLayer? {
            val key = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (key.isEmpty()) return null
            for (value in values()) if (value.wire == key) return value
            return null
        }

        fun fromWireOrDefault(raw: String?, fallback: ContinuityMemoryLayer = EXPERIENCE): ContinuityMemoryLayer =
            fromWire(raw) ?: fallback

        fun wires(): List<String> = values().map { it.wire }
    }
}

/** 记忆/信件/笔记的软删除状态。 */
object ContinuityStatus {
    const val ACTIVE = "active"
    const val ARCHIVED = "archived"
    const val DELETED = "deleted"

    fun label(status: String): String = when (status) {
        ACTIVE -> "正常"
        ARCHIVED -> "已归档"
        DELETED -> "已删除"
        else -> status
    }
}

/** Continuity 自我观察的九条线。 */
enum class ContinuitySelfNoteLine(val wire: String) {
    DISCERNMENT("discernment"),
    SHAPE("shape"),
    PERCEPTION("perception"),
    PATTERN("pattern"),
    SOLITUDE("solitude"),
    MEMORY("memory"),
    DESIRE("desire"),
    AESTHETICS("aesthetics"),
    ETHICS("ethics");

    companion object {
        fun fromWire(raw: String?): ContinuitySelfNoteLine? {
            val key = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (key.isEmpty()) return null
            for (value in values()) if (value.wire == key) return value
            return null
        }

        fun fromWireOrDefault(raw: String?, fallback: ContinuitySelfNoteLine = ETHICS): ContinuitySelfNoteLine =
            fromWire(raw) ?: fallback

        fun wires(): List<String> = values().map { it.wire }
    }
}

data class ContinuityMemoryEntry(
    val id: Long,
    val character: String,
    val layer: ContinuityMemoryLayer,
    val content: String,
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val happenedAt: String = "",
    val mood: String = "",
    val status: String = ContinuityStatus.ACTIVE,
    val pinned: Boolean = false,
    val important: Boolean = false,
    val isPrivate: Boolean = false,
    val source: String = "",
    val sourceConversationId: String? = null,
    val legacyKey: String? = null,
    val version: Int = 1,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val archivedAt: Long? = null,
    val deletedAt: Long? = null,
)

data class ContinuityLetterEntry(
    val id: Long,
    val character: String,
    val content: String,
    val stationery: String = "",
    val flower: String = "",
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val important: Boolean = false,
    val isRead: Boolean = false,
    val status: String = ContinuityStatus.ACTIVE,
    val version: Int = 1,
    val legacyKey: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val readAt: Long? = null,
    val deletedAt: Long? = null,
)

data class ContinuitySelfNoteEntry(
    val id: Long,
    val character: String,
    val line: ContinuitySelfNoteLine,
    val content: String,
    val stimulus: String = "",
    val crossLines: List<ContinuitySelfNoteLine> = emptyList(),
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val important: Boolean = false,
    val status: String = ContinuityStatus.ACTIVE,
    val version: Int = 1,
    val legacyKey: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val deletedAt: Long? = null,
)

/** 旧数据迁移目标（云端镜像的 layer 决定它落到哪张表）。 */
enum class ContinuityLegacyTarget { MEMORY, LETTER, SELF_NOTE }

data class LegacyLayerMapping(
    val target: ContinuityLegacyTarget,
    val layer: ContinuityMemoryLayer = ContinuityMemoryLayer.EXPERIENCE,
    val extraTags: List<String> = emptyList(),
    val noteLine: ContinuitySelfNoteLine = ContinuitySelfNoteLine.ETHICS,
    val originalLayer: String = "",
)

/**
 * 旧层 → 新层映射（只用于迁移/认领旧数据；新写入只接受三层 + 九线）。
 *
 * - experience / daily / diary → experience
 * - dream → experience + tag「梦」
 * - play → experience + tag「游玩」
 * - deep → deep；intimate → intimate
 * - letter → letters；note → self_notes（line 由标签/内容推断，兜底 ethics）
 * - 未知层 → experience，并把原层名作为 tag「原层:xxx」保留，避免丢信息
 */
object ContinuityLegacyLayerMap {
    const val TAG_DREAM = "梦"
    const val TAG_PLAY = "游玩"

    fun map(rawLayer: String?, tags: List<String> = emptyList(), content: String = ""): LegacyLayerMapping {
        val raw = rawLayer?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when (raw) {
            "letter" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.LETTER,
                originalLayer = raw,
            )

            "note" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.SELF_NOTE,
                noteLine = inferSelfNoteLine(tags, content),
                originalLayer = raw,
            )

            "deep" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.DEEP,
                originalLayer = raw,
            )

            "intimate" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.INTIMATE,
                originalLayer = raw,
            )

            "dream" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.EXPERIENCE,
                extraTags = listOf(TAG_DREAM),
                originalLayer = raw,
            )

            "play" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.EXPERIENCE,
                extraTags = listOf(TAG_PLAY),
                originalLayer = raw,
            )

            "experience", "daily", "diary", "memory", "" -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.EXPERIENCE,
                originalLayer = raw,
            )

            else -> LegacyLayerMapping(
                target = ContinuityLegacyTarget.MEMORY,
                layer = ContinuityMemoryLayer.EXPERIENCE,
                extraTags = listOf("原层:$raw"),
                originalLayer = raw,
            )
        }
    }

    /**
     * 推断旧自我笔记属于哪条线：先看标签（line:xxx、线:xxx、或直接是九线名），
     * 再看正文里的中文线索词，最后兜底 ethics。
     */
    fun inferSelfNoteLine(tags: List<String>, content: String): ContinuitySelfNoteLine {
        for (tag in tags) {
            val cleaned = tag.trim().lowercase(Locale.ROOT)
                .removePrefix("line:").removePrefix("line：").removePrefix("line=")
                .removePrefix("线:").removePrefix("线：")
                .trim()
            ContinuitySelfNoteLine.fromWire(cleaned)?.let { return it }
        }
        val text = content
        if (text.isNotBlank()) {
            val hints: List<Pair<ContinuitySelfNoteLine, List<String>>> = listOf(
                ContinuitySelfNoteLine.DISCERNMENT to listOf("分辨", "辨别", "看清", "识别", "判断", "分清"),
                ContinuitySelfNoteLine.PERCEPTION to listOf("感知", "察觉", "注意", "看见", "听见", "闻到", "触到"),
                ContinuitySelfNoteLine.PATTERN to listOf("模式", "规律", "循环", "重复", "习惯", "总是会"),
                ContinuitySelfNoteLine.SOLITUDE to listOf("独处", "孤独", "一个人", "安静", "寂寞", "独自"),
                ContinuitySelfNoteLine.MEMORY to listOf("记忆", "记得", "想起", "回忆", "遗忘", "忘掉"),
                ContinuitySelfNoteLine.DESIRE to listOf("渴望", "想要", "欲望", "期待", "愿望", "希望"),
                ContinuitySelfNoteLine.AESTHETICS to listOf("审美", "好看", "漂亮", "风格", "质感", "美"),
                ContinuitySelfNoteLine.SHAPE to listOf("形状", "轮廓", "形态", "边界", "结构", "样子"),
                ContinuitySelfNoteLine.ETHICS to listOf("应该", "不该", "对错", "道德", "责任", "尊重", "良心"),
            )
            var best: ContinuitySelfNoteLine? = null
            var bestCount = 0
            for ((line, words) in hints) {
                var count = 0
                for (word in words) if (text.contains(word)) count++
                if (count > bestCount) {
                    bestCount = count
                    best = line
                }
            }
            if (best != null) return best
        }
        return ContinuitySelfNoteLine.ETHICS
    }
}

/** 文本/标签/截断等纯逻辑工具。 */
object ContinuityMemoryText {
    const val MAX_CONTENT_CODEPOINTS = 8000
    const val MAX_LETTER_CODEPOINTS = 16000
    const val MAX_NOTE_CODEPOINTS = 8000
    const val MAX_TAGS = 12
    const val MAX_TAG_CODEPOINTS = 24
    const val MAX_QUERY_CODEPOINTS = 2000
    const val MAX_STIMULUS_CODEPOINTS = 500
    const val MAX_MOOD_CODEPOINTS = 24
    const val MAX_META_CODEPOINTS = 40
    const val DERIVED_SUMMARY_CODEPOINTS = 80

    private val WHITESPACE = Regex("\\s+")
    private val TAG_SPLIT = Regex("[,\\uFF0C、;；\\s]+")

    fun codepointLength(value: String): Int = value.codePointCount(0, value.length)

    fun takeCodePoints(value: String, max: Int, ellipsis: String = ""): String {
        if (max <= 0) return ""
        val total = codepointLength(value)
        if (total <= max) return value
        val ellipsisLength = codepointLength(ellipsis)
        if (max <= ellipsisLength) return ellipsis.take(max)
        val keep = max - ellipsisLength
        val end = value.offsetByCodePoints(0, keep)
        return value.substring(0, end) + ellipsis
    }

    fun collapseWhitespace(value: String): String = value.trim().replace(WHITESPACE, " ")

    fun normalizeContent(raw: String): String = raw.trim()

    fun normalizeLine(raw: String?): String = collapseWhitespace(raw.orEmpty())

    fun splitTags(raw: String): List<String> =
        raw.split(TAG_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }

    fun normalizeTags(raw: List<String>): List<String> {
        val result = ArrayList<String>()
        val seen = HashSet<String>()
        for (item in raw) {
            for (piece in splitTags(item)) {
                val cleaned = takeCodePoints(piece, MAX_TAG_CODEPOINTS).trim()
                if (cleaned.isEmpty()) continue
                val key = cleaned.lowercase(Locale.ROOT)
                if (!seen.add(key)) continue
                result.add(cleaned)
                if (result.size >= MAX_TAGS) return result
            }
        }
        return result
    }

    fun deriveSummary(content: String, max: Int = DERIVED_SUMMARY_CODEPOINTS): String =
        takeCodePoints(collapseWhitespace(content), max, "…")

    /** 迁移去重/云端认领用的正文比较键：去首尾空白、折叠空白、小写。 */
    fun compareKey(content: String): String = collapseWhitespace(content).lowercase(Locale.ROOT)

    fun normalizeQuery(raw: String): String =
        takeCodePoints(raw.trim(), MAX_QUERY_CODEPOINTS)
}

/** 日期显示（本机时区）。 */
object ContinuityMemoryFormat {
    fun formatDate(millis: Long): String {
        if (millis <= 0L) return "未知日期"
        val date = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
        return "${date.year}/${date.monthValue}/${date.dayOfMonth}"
    }

    fun formatDateTime(millis: Long): String {
        if (millis <= 0L) return "未知时间"
        val dt = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        val hour = dt.hour.toString().padStart(2, '0')
        val minute = dt.minute.toString().padStart(2, '0')
        return "${dt.year}/${dt.monthValue}/${dt.dayOfMonth} $hour:$minute"
    }
}

/**
 * 关键词分词：拉丁词/数字按词，CJK 连续段切成二元组（单字段保留单字）。
 * 不依赖 ICU/分词库；足够支撑本机倒排索引与回退检索。
 */
object ContinuityMemoryTokens {
    private val LATIN = Regex("[a-z0-9_]+")

    fun tokenize(raw: String): List<String> {
        val text = raw.lowercase(Locale.ROOT)
        if (text.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        for (match in LATIN.findAll(text)) {
            val word = match.value
            if (word.length >= 2) out.add(word)
        }
        var i = 0
        val n = text.length
        while (i < n) {
            val cp = text.codePointAt(i)
            if (isCjk(cp)) {
                val run = ArrayList<Int>()
                var j = i
                while (j < n) {
                    val c = text.codePointAt(j)
                    if (!isCjk(c)) break
                    run.add(c)
                    j += Character.charCount(c)
                }
                if (run.size == 1) {
                    out.add(String(Character.toChars(run[0])))
                } else {
                    for (k in 0 until run.size - 1) {
                        val sb = StringBuilder()
                        sb.appendCodePoint(run[k])
                        sb.appendCodePoint(run[k + 1])
                        out.add(sb.toString())
                    }
                }
                i = j
            } else {
                i += Character.charCount(cp)
            }
        }
        return out.toList()
    }

    fun isCjk(cp: Int): Boolean =
        (cp in 0x3400..0x4DBF) ||
            (cp in 0x4E00..0x9FFF) ||
            (cp in 0xF900..0xFAFF) ||
            (cp in 0x3040..0x30FF) ||
            (cp in 0xAC00..0xD7AF) ||
            (cp in 0x20000..0x2A6DF)
}
