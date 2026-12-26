package me.rerere.rikkahub.data.memory

/**
 * 解析云端 `/rest/context` 返回的渲染块（`memory_mcp._build_context` → `memory.format_block/format_recent/format_candidates`）。
 *
 * 服务端当前格式（2026-12 核对 tools/_srv_mem/memory.py）：
 * - `【你记得的事】…` 每行 `- #12 · 2026-12-25 · 深层记忆 · 标题：正文｜标签1、标签2`
 * - `【你以前写下的】…`（foreign）每行 `- 2026-12-25 · 标题：正文`（无 id；正文 ≤160 字）
 * - `【最近发生的】…` 每行同命中（`- #id · day · 层名 · 标题：正文｜标签`）
 * - `【刚捞到的几件事】…` 每行 `- 素材#7 · 12-26 14:30 · 事 · 诉诉：「quote」`
 *
 * 这里只做确定性、容错解析：认不出的行跳过（不抛异常）；解析不到任何条目时规划器按原文附加。
 */
data class ParsedEntry(
    val key: String,
    val rawId: String?,
    val materialId: String?,
    val title: String,
    val body: String,
    val tags: List<String>,
    val layer: String,
    val layerLabel: String,
    val occurred: String,
    val section: MemorySection,
    val foreign: Boolean,
    val kind: String = "",
    val who: String = "",
    val order: Int = 0,
)

data class ParsedBlock(
    val entries: List<ParsedEntry>,
    val hitIds: List<String>,
    val recentIds: List<String>,
    val candidateIds: List<String>,
)

object MemoryContextBlockParser {
    private enum class Region { NONE, HITS, RECENT, CANDIDATES, FOREIGN }

    private val layerAliases: Map<String, String> = buildMap {
        fun add(id: String, vararg labels: String) {
            put(id, id)
            labels.forEach { put(it, id) }
        }
        add("deep", "深层记忆", "深层")
        add("experience", "经历")
        add("intimate", "私密记忆", "私密")
        add("letter", "信件")
        add("note", "自我笔记")
        add("dream", "梦")
    }

    fun layerIdOf(layerLabelOrId: String): String {
        val v = layerLabelOrId.trim()
        if (v.isEmpty()) return ""
        return layerAliases[v] ?: v.lowercase()
    }

    fun layerLabelOf(layerId: String): String = when (layerId) {
        "deep" -> "深层记忆"
        "experience" -> "经历"
        "intimate" -> "私密记忆"
        "letter" -> "信件"
        "note" -> "自我笔记"
        "dream" -> "梦"
        else -> layerId
    }

    fun parse(block: String): ParsedBlock {
        val entries = mutableListOf<ParsedEntry>()
        val hitIds = mutableListOf<String>()
        val recentIds = mutableListOf<String>()
        val candidateIds = mutableListOf<String>()
        var region = Region.NONE
        var order = 0

        for (rawLine in block.lineSequence()) {
            val line = rawLine.trimEnd('\r', ' ', '\t')
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            when {
                trimmed.startsWith("【你记得的事】") -> { region = Region.HITS; continue }
                trimmed.startsWith("【最近发生的】") -> { region = Region.RECENT; continue }
                trimmed.startsWith("【刚捞到的几件事】") -> { region = Region.CANDIDATES; continue }
                trimmed.startsWith("【你以前写下的】") -> { region = Region.FOREIGN; continue }
                trimmed.startsWith("【") -> { region = Region.NONE; continue }
            }
            if (!trimmed.startsWith("- ")) continue
            val payload = trimmed.substring(2).trim()
            if (payload.isEmpty()) continue
            val entry = when (region) {
                Region.CANDIDATES -> parseMaterial(payload, order)
                Region.FOREIGN -> parseForeign(payload, order)
                Region.HITS, Region.RECENT -> parseNumbered(payload, order, if (region == Region.HITS) MemorySection.HIT else MemorySection.RECENT)
                Region.NONE -> null
            } ?: continue
            entries += entry
            when (region) {
                Region.HITS -> entry.rawId?.let { hitIds += it }
                Region.RECENT -> entry.rawId?.let { recentIds += it }
                Region.CANDIDATES -> entry.materialId?.let { candidateIds += it }
                else -> Unit
            }
            order++
        }
        return ParsedBlock(entries, hitIds, recentIds, candidateIds)
    }

    private fun splitTitleBody(text: String): Pair<String, String> {
        val idx = text.indexOf('：')
        return if (idx >= 0) text.substring(0, idx).trim() to text.substring(idx + 1).trim()
        else text.trim() to ""
    }

    private fun parseNumbered(payload: String, order: Int, section: MemorySection): ParsedEntry? {
        val parts = payload.split(" · ", limit = 4)
        if (parts.isEmpty()) return null
        val rawId = parts[0].trim().removePrefix("#").trim()
        if (rawId.isEmpty()) return null
        if (rawId.any { it.isWhitespace() } || rawId.any { !(it.isLetterOrDigit() || it == '_' || it == '-') }) return null
        val day: String
        val layerLabel: String
        val titleBody: String
        when (parts.size) {
            4 -> {
                day = parts[1].trim()
                layerLabel = parts[2].trim()
                titleBody = parts[3]
            }
            3 -> {
                day = parts[1].trim()
                layerLabel = ""
                titleBody = parts[2]
            }
            2 -> {
                day = ""
                layerLabel = ""
                titleBody = parts[1]
            }
            else -> return null
        }
        var bodyAndTags = titleBody
        var tags: List<String> = emptyList()
        val sep = titleBody.indexOf('｜')
        if (sep >= 0) {
            bodyAndTags = titleBody.substring(0, sep)
            tags = titleBody.substring(sep + 1).split('、').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val (title, body) = splitTitleBody(bodyAndTags)
        return ParsedEntry(
            key = "mem:$rawId",
            rawId = rawId,
            materialId = null,
            title = title,
            body = body,
            tags = tags,
            layer = layerIdOf(layerLabel),
            layerLabel = layerLabel,
            occurred = day,
            section = section,
            foreign = false,
            order = order,
        )
    }

    private fun parseForeign(payload: String, order: Int): ParsedEntry? {
        val dot = payload.indexOf(" · ")
        val day: String
        val titleBody: String
        if (dot >= 0) {
            day = payload.substring(0, dot).trim()
            titleBody = payload.substring(dot + 3)
        } else {
            day = ""
            titleBody = payload
        }
        val (title, body) = splitTitleBody(titleBody)
        if (title.isEmpty() && body.isEmpty()) return null
        return ParsedEntry(
            key = "foreign:$order",
            rawId = null,
            materialId = null,
            title = title,
            body = body,
            tags = emptyList(),
            layer = "",
            layerLabel = "",
            occurred = day,
            section = MemorySection.HIT,
            foreign = true,
            order = order,
        )
    }

    private fun parseMaterial(payload: String, order: Int): ParsedEntry? {
        val hash = payload.indexOf('#')
        if (hash < 0) return null
        val afterHash = payload.substring(hash + 1)
        val firstDot = afterHash.indexOf(" · ")
        val materialId: String
        var rest: String
        if (firstDot >= 0) {
            materialId = afterHash.substring(0, firstDot).trim()
            rest = afterHash.substring(firstDot + 3)
        } else {
            materialId = afterHash.trim()
            rest = ""
        }
        if (materialId.isEmpty()) return null
        val parts = rest.split(" · ", limit = 3)
        val whenText = parts.getOrNull(0)?.trim().orEmpty()
        val kind = parts.getOrNull(1)?.trim().orEmpty()
        val whoQuote = parts.getOrNull(2)?.trim().orEmpty()
        var who = ""
        var quote = whoQuote
        val open = whoQuote.indexOf('「')
        if (open >= 0) {
            who = whoQuote.substring(0, open).trim().trimEnd('：', ':', ' ').trim()
            quote = whoQuote.substring(open + 1)
            val close = quote.lastIndexOf('」')
            if (close >= 0) quote = quote.substring(0, close)
        }
        return ParsedEntry(
            key = "material:$materialId:$order",
            rawId = null,
            materialId = materialId,
            title = "素材#$materialId",
            body = quote.trim(),
            tags = emptyList(),
            layer = "",
            layerLabel = "",
            occurred = whenText,
            section = MemorySection.CANDIDATE,
            foreign = false,
            kind = kind,
            who = who,
            order = order,
        )
    }
}
