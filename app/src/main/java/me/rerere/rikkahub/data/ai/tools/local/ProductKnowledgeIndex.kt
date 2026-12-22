package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 《Elowen 产品知识》手册索引。
 *
 * 手册是 assets/product_knowledge/ 下的一章一个 .md，vectors.json 是每章的预计算向量（bge-m3，1024 维）。
 * 检索用关键词打分 + 向量余弦两路；向量查不了时自动只走关键词，不抛异常。
 */
internal data class ProductKnowledgeChapter(
    val id: String,
    val number: Int,
    val title: String,
    val intro: String,
    val keywords: List<String>,
    val raw: String,
    val summary: String,
    val vector: FloatArray?,
) {
    val label: String get() = title
}

internal object ProductKnowledgeIndex {
    private const val DIR = "product_knowledge"
    private const val VECTORS = "vectors.json"

    @Volatile
    private var cached: List<ProductKnowledgeChapter>? = null

    @Synchronized
    fun load(context: Context): List<ProductKnowledgeChapter> {
        cached?.let { return it }
        val app = context.applicationContext
        val names = runCatching {
            app.assets.list(DIR)?.filter { it.endsWith(".md") }?.sorted().orEmpty()
        }.getOrDefault(emptyList())
        val vectors: Map<String, FloatArray> = runCatching {
            val text = app.assets.open("$DIR/$VECTORS").bufferedReader().use { it.readText() }
            val chaptersObj = Json.parseToJsonElement(text).jsonObject["chapters"]?.jsonObject
            chaptersObj?.mapValues { (_, v) ->
                val arr = v.jsonArray
                FloatArray(arr.size) { i -> arr[i].jsonPrimitive.content.toFloat() }
            }.orEmpty()
        }.getOrDefault(emptyMap())

        val list = names.mapNotNull { name ->
            val raw = runCatching {
                app.assets.open("$DIR/$name").bufferedReader().use { it.readText() }
            }.getOrNull() ?: return@mapNotNull null
            val id = name.removeSuffix(".md")
            val lines = raw.lines()
            val title = lines.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim().orEmpty()
            val intro = lines.firstOrNull { it.trim().startsWith("这一篇会讲到") }
                ?.substringAfter("：", "")?.trim().orEmpty()
            val keywords = lines.firstOrNull { it.trim().startsWith("关键词") }
                ?.substringAfter("：", "")
                ?.split("，", ",", "、", "；", ";", " ")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            ProductKnowledgeChapter(
                id = id,
                number = id.takeWhile { it.isDigit() }.toIntOrNull() ?: 0,
                title = title.ifBlank { id },
                intro = intro,
                keywords = keywords,
                raw = raw,
                summary = firstParagraph(raw),
                vector = vectors[id],
            )
        }
        cached = list
        return list
    }

    private fun firstParagraph(raw: String): String {
        val lines = raw.lines()
        val start = lines.indexOfFirst { it.trimStart().startsWith("## ") }
        val collected = StringBuilder()
        if (start >= 0) {
            for (i in start + 1 until lines.size) {
                val ln = lines[i].trim()
                if (ln.isEmpty()) {
                    if (collected.isNotEmpty()) break else continue
                }
                if (ln.startsWith("## ")) break
                val clean = ln.removePrefix("- ").replace("**", "").trim()
                if (clean.isNotEmpty()) {
                    if (collected.isNotEmpty()) collected.append(" ")
                    collected.append(clean)
                }
                if (collected.length > 150) break
            }
        }
        val text = collected.toString().ifBlank {
            raw.lineSequence().firstOrNull {
                it.isNotBlank() && !it.startsWith("#") && !it.startsWith("这一篇") && !it.startsWith("关键词")
            }.orEmpty()
        }
        return if (text.length > 140) text.take(140) + "…" else text
    }

    /** 关键词一路：标题/关键词直接命中 + 中文二元组 + 英文词。 */
    fun keywordScore(ch: ProductKnowledgeChapter, query: String): Double {
        val q = query.lowercase()
        if (q.isBlank()) return 0.0
        var score = 0.0
        val title = ch.title.lowercase()
        if (title.isNotEmpty() && q.contains(title)) score += 6.0
        val keywordsText = ch.keywords.joinToString(" ").lowercase()
        for (k in ch.keywords) {
            val kk = k.lowercase()
            if (kk.isBlank()) continue
            if (kk.length == 1) {
                // 单字关键词（书、信、图…）只在查询很短时才计分，避免「世界书」误命中
                if (q.length <= 4 && q.contains(kk)) score += 2.0
            } else if (q.contains(kk)) {
                score += 4.0
            } else if (kk.contains(q) && q.length >= 2) {
                score += 1.5
            }
        }
        val titleAndIntro = (ch.title + " " + ch.intro).lowercase()
        val body = ch.raw.lowercase()
        val seen = HashSet<String>()
        for (i in 0 until q.length - 1) {
            val bg = q.substring(i, i + 2)
            if (!bg.all { it.code > 0x2E80 }) continue
            if (!seen.add(bg)) continue
            if (bg == "先生" || bg == "诉诉" || bg == "小深" || bg == "怎么") continue
            if (keywordsText.contains(bg)) score += 1.2
            else if (titleAndIntro.contains(bg)) score += 0.8
            else if (body.contains(bg)) score += 0.15
        }
        val terms = q.split(Regex("[^a-z0-9_]+")).filter { it.length >= 3 }
        for (t in terms) {
            if (keywordsText.contains(t)) score += 2.0
            else if (body.contains(t)) score += 0.5
        }
        return score
    }

    /** 向量一路：查询向量与章节向量的余弦；不可用时返回 0。 */
    fun vectorScore(query: FloatArray?, ch: ProductKnowledgeChapter): Double {
        val v = ch.vector ?: return 0.0
        if (query == null || query.size != v.size) return 0.0
        var dot = 0.0
        var qn = 0.0
        var cn = 0.0
        for (i in query.indices) {
            dot += query[i] * v[i]
            qn += query[i] * query[i]
            cn += v[i] * v[i]
        }
        if (qn == 0.0 || cn == 0.0) return 0.0
        return dot / (sqrt(qn) * sqrt(cn))
    }

    /** 按章节号、文件名、标题找一章。 */
    fun find(context: Context, chapter: String): ProductKnowledgeChapter? {
        val all = load(context)
        val q = chapter.trim().lowercase()
        if (q.isEmpty()) return null
        return all.firstOrNull { it.id.lowercase() == q }
            ?: all.firstOrNull { it.id.lowercase() == q.padStart(2, '0') }
            ?: all.firstOrNull { it.number.toString() == q }
            ?: all.firstOrNull { it.title.lowercase().contains(q) || q.contains(it.title.lowercase()) }
            ?: all.firstOrNull { it.id.lowercase().startsWith(q) }
    }

    /** 命中片段：找查询词所在的那一行；找不到就用章首摘要。 */
    fun snippet(ch: ProductKnowledgeChapter, query: String): String {
        val q = query.lowercase()
        val lines = ch.raw.lines().filter { it.trim().isNotEmpty() && !it.startsWith("#") }
        val candidates = buildList {
            for (k in ch.keywords) if (q.contains(k.lowercase())) add(k.lowercase())
            for (i in 0 until q.length - 1) {
                val bg = q.substring(i, i + 2)
                if (bg.all { it.code > 0x2E80 }) add(bg)
            }
        }
        for (term in candidates) {
            val line = lines.firstOrNull { it.lowercase().contains(term) } ?: continue
            val clean = line.trim().removePrefix("- ").replace("**", "")
            return if (clean.length > 90) clean.take(90) + "…" else clean
        }
        return ch.summary
    }
}
