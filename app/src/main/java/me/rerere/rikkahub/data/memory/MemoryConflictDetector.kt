package me.rerere.rikkahub.data.memory

import me.rerere.rikkahub.data.model.MemoryFile

/**
 * 规则版记忆冲突检测：不做模型调用，只用关键词重叠 + 否定/喜好/替换词判定。
 *
 * 两条来自不同时间（或同一文件里先后出现）的陈述，如果讲的是同一件事
 * （去掉否定/喜好/替换词后关键词重叠过半），并且出现下面三种情况之一，就判为冲突：
 * 1. 一条带否定词、另一条不带（「喜欢猫」与「不喜欢猫」）；
 * 2. 喜好相反（「喜欢猫」与「讨厌猫」）；
 * 3. 有一条带时间/替换词（「现在」「改成」「搬到」），两条主题不同、关键词至少重合 1/3。
 * 没命中就返回空表，不写任何东西。
 */
object MemoryConflictDetector {
    data class Candidate(
        val key: String,
        val olderPath: String,
        val olderStatement: String,
        val newerPath: String,
        val newerStatement: String,
        val reason: String,
    )

    private const val MAX_STATEMENTS = 240
    private const val MAX_CONFLICTS = 60
    private const val MIN_STATEMENT_CHARS = 3
    private const val MAX_STATEMENT_CHARS = 160

    private val BULLET_PREFIX = Regex("""^\s*(?:[-*+•]|\d+[.)、])\s*""")
    private val INLINE_MARKUP = Regex("""[*_`~]+""")
    private val PUNCTUATION = Regex("""[\s\u3000，。、；：！？,.;:!?"'“”‘’（）()\[\]【】《》<>…—–\-+/\\|@#$%^&]+""")
    private val RUNS = Regex("""[a-z0-9]+|[\u4e00-\u9fff]+""")

    // 顺序很重要：长的写在前面，先整段剥掉再处理短的
    private val NEGATION_MARKERS = listOf(
        "不再是", "从不", "没有", "不是", "不在", "不会", "不能", "不想", "不要",
        "不喜欢", "不爱", "不吃", "不喝", "没", "不",
    )
    private val LIKE_POSITIVE = listOf("偏爱", "迷恋", "喜欢", "爱吃", "爱喝", "爱看", "爱听", "爱玩", "爱")
    private val LIKE_NEGATIVE = listOf("讨厌", "厌恶", "受不了", "忌口", "反感", "恨")
    private val CHANGE_MARKERS = listOf(
        "搬到了", "搬家到", "搬到", "搬去",
        "改成了", "改成", "改为",
        "换成了", "换成", "换为", "更新为",
        "现在是", "现在", "目前", "后来", "已经", "以前", "之前", "原来",
    )

    // 把替换说法归一到同一种表达，这样「搬到上海」和「住在北京」算同一主题
    private val EQUIVALENT_REPLACEMENTS = listOf(
        "搬到了" to "住在", "搬家到" to "住在", "搬到" to "住在", "搬去" to "住在",
        "改成了" to "是", "改成" to "是", "改为" to "是",
        "换成了" to "是", "换成" to "是", "换为" to "是", "更新为" to "是",
        "不再是" to "不是",
    )

    // 归一之后还要从“主题”里剥掉的词：它们说明的是态度/时态，不是主题本身
    private val CORE_REMOVALS = (NEGATION_MARKERS + LIKE_POSITIVE + LIKE_NEGATIVE + CHANGE_MARKERS)
        .distinct()
        .sortedByDescending { it.length }

    private data class Statement(
        val path: String,
        val text: String,
        val normalized: String,
        val core: String,
        val tokens: Set<String>,
        val negated: Boolean,
        val likePositive: Boolean,
        val likeNegative: Boolean,
        val changed: Boolean,
    )

    fun detect(files: List<MemoryFile>): List<Candidate> {
        val ordered = files.sortedWith(compareBy<MemoryFile>({ it.updatedAt }, { it.path }))
        val statements = ArrayList<Statement>()
        for (file in ordered) {
            if (statements.size >= MAX_STATEMENTS) break
            for (text in extractStatements(file)) {
                if (statements.size >= MAX_STATEMENTS) break
                val normalized = normalize(text)
                val core = coreOf(normalized)
                statements += Statement(
                    path = file.path,
                    text = text,
                    normalized = normalized,
                    core = core.trim(),
                    tokens = tokenize(core),
                    negated = hasNegation(normalized),
                    likePositive = LIKE_POSITIVE.any { it in normalized },
                    likeNegative = LIKE_NEGATIVE.any { it in normalized },
                    changed = CHANGE_MARKERS.any { it in normalized },
                )
            }
        }

        val result = ArrayList<Candidate>()
        val seenKeys = HashSet<String>()
        for (i in statements.indices) {
            for (j in i + 1 until statements.size) {
                if (result.size >= MAX_CONFLICTS) return result
                val older = statements[i]
                val newer = statements[j]
                if (older.text == newer.text) continue
                val tokensA = older.tokens
                val tokensB = newer.tokens
                if (tokensA.isEmpty() || tokensB.isEmpty()) continue
                val shared = tokensA.count { it in tokensB }
                if (shared == 0) continue
                val minSize = minOf(tokensA.size, tokensB.size)
                val overlapHalf = shared * 2 >= minSize

                val negationConflict = older.negated != newer.negated && overlapHalf
                val likeConflict = overlapHalf &&
                    ((older.likePositive && newer.likeNegative) || (older.likeNegative && newer.likePositive))
                val changeConflict = (older.changed || newer.changed) &&
                    older.core != newer.core &&
                    shared >= 1 && minSize >= 2 && shared * 3 >= minSize

                val reason = when {
                    negationConflict -> "否定说法不一致"
                    likeConflict -> "喜好相反"
                    changeConflict -> "时间/替换说法不一致"
                    else -> continue
                }
                val key = keyOf(older.normalized, newer.normalized)
                if (!seenKeys.add(key)) continue
                result += Candidate(
                    key = key,
                    olderPath = older.path,
                    olderStatement = older.text,
                    newerPath = newer.path,
                    newerStatement = newer.text,
                    reason = reason,
                )
            }
        }
        return result
    }

    /** 把记忆文件正文按行拆成一条条“说法”。标题、表格、代码块、引用都跳过。 */
    fun extractStatements(file: MemoryFile): List<String> =
        file.displayBody.lineSequence()
            .map { it.trim() }
            .filterNot { line ->
                line.isEmpty() ||
                    line.startsWith("#") ||
                    line.startsWith("```") ||
                    line.startsWith("|") ||
                    line.startsWith(">")
            }
            .map { line ->
                line.replace(BULLET_PREFIX, "").replace(INLINE_MARKUP, "").trim()
            }
            .filter { it.length in MIN_STATEMENT_CHARS..MAX_STATEMENT_CHARS }
            .distinct()
            .toList()

    private fun normalize(raw: String): String =
        raw.lowercase().replace(PUNCTUATION, " ").trim()

    private fun coreOf(normalized: String): String {
        var text = normalized
        for ((from, to) in EQUIVALENT_REPLACEMENTS) {
            text = text.replace(from, to)
        }
        for (marker in CORE_REMOVALS) {
            text = text.replace(marker, "")
        }
        return text
    }

    private fun tokenize(core: String): Set<String> {
        val tokens = LinkedHashSet<String>()
        for (match in RUNS.findAll(core)) {
            val part = match.value
            val first = part.first()
            val isCjk = first.code >= 0x4e00
            if (isCjk) {
                if (part.length == 1) {
                    tokens += part
                } else {
                    for (index in 0 until part.length - 1) {
                        tokens += part.substring(index, index + 2)
                    }
                }
            } else if (part.length >= 2) {
                tokens += part
            }
        }
        return tokens
    }

    private fun hasNegation(normalized: String): Boolean = NEGATION_MARKERS.any { it in normalized }

    private fun keyOf(a: String, b: String): String {
        val pair = if (a <= b) "$a|$b" else "$b|$a"
        // 不需要密码学哈希；两个 32 位滚动值拼起来足够区分同一记忆库里的冲突对
        var h1 = 17
        var h2 = 31
        for (ch in pair) {
            h1 = h1 * 31 + ch.code
            h2 = h2 * 131 + ch.code
        }
        return "${h1.toUInt().toString(16)}-${h2.toUInt().toString(16)}"
    }
}
