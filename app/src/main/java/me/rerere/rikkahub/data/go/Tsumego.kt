package me.rerere.rikkahub.data.go

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 解法树里的一个节点。
 *
 * p = 父节点下标，-1 表示这是第一手。
 */
@Serializable
data class TsumegoNode(
    val p: Int = -1,
    val x: Int = 0,
    val y: Int = 0,
    /** 1 黑 2 白 */
    val c: Int = GoEngine.BLACK,
    /** 原来的注释，可能有「Correct」这类字样 */
    val n: String = "",
)

/**
 * 一道死活题。
 *
 * 用 SGF 的坐标习惯：棋盘左上角是 (0,0)，字母从 a 开始。
 */
@Serializable
data class TsumegoProblem(
    val id: String,
    val name: String,
    val size: Int = 9,
    /** 初始摆子，形如 "1,2,1" 表示 (1,2) 放黑（1 黑 2 白） */
    val setup: List<String> = emptyList(),
    /** 谁先走：1 黑 2 白 */
    val toPlay: Int = GoEngine.BLACK,
    /** 正解主线，交替落子，第一手是她要下的 */
    val solution: List<String> = emptyList(),
    /** 难度：入门 / 简单 / 中等 */
    val level: String = "入门",
    /** 这题练什么 */
    val topic: String = "",
    /** 解法树。不为空时优先用它，solution 就不看了 */
    val nodes: List<TsumegoNode> = emptyList(),
) {
    val setupStones: List<Triple<Int, Int, Int>>
        get() = setup.mapNotNull {
            val p = it.split(",")
            if (p.size == 3) {
                val x = p[0].toIntOrNull() ?: return@mapNotNull null
                val y = p[1].toIntOrNull() ?: return@mapNotNull null
                val c = p[2].toIntOrNull() ?: return@mapNotNull null
                Triple(x, y, c)
            } else null
        }

    fun solutionPoints(): List<Pair<Int, Int>> = solution.mapNotNull {
        val p = it.split(",")
        if (p.size >= 2) {
            val x = p[0].toIntOrNull()
            val y = p[1].toIntOrNull()
            if (x != null && y != null) x to y else null
        } else null
    }

    fun initialBoard(): IntArray {
        val b = IntArray(size * size)
        setupStones.forEach { (x, y, c) -> b[y * size + x] = c }
        return b
    }
}

@Serializable
data class TsumegoProgress(
    val solved: List<String> = emptyList(),
    val tried: Int = 0,
)

internal val tsumegoJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * SGF 解析：只认死活题用得上的那部分。
 *
 * 支持 SZ / AB / AW / PL，和主线的 B[] W[]。
 */
object SgfParser {

    fun parse(text: String, id: String, name: String): TsumegoProblem? {
        val size = Regex("""SZ\[(\d+)]""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 19

        val setup = mutableListOf<String>()
        fun collect(tag: String, color: Int) {
            Regex("""$tag((?:\[[a-z]{2}])+)""").findAll(text).forEach { m ->
                Regex("""\[([a-z]{2})]""").findAll(m.groupValues[1]).forEach { p ->
                    val xy = p.groupValues[1]
                    val x = xy[0] - 'a'
                    val y = xy[1] - 'a'
                    if (x in 0 until size && y in 0 until size) setup.add("$x,$y,$color")
                }
            }
        }
        collect("AB", GoEngine.BLACK)
        collect("AW", GoEngine.WHITE)

        val toPlay = if (Regex("""PL\[W]""").containsMatchIn(text)) GoEngine.WHITE else GoEngine.BLACK

        val solution = mutableListOf<String>()
        Regex("""([BW])\[([a-z]{2})]""").findAll(text).forEach { m ->
            val xy = m.groupValues[2]
            val x = xy[0] - 'a'
            val y = xy[1] - 'a'
            if (x in 0 until size && y in 0 until size) solution.add("$x,$y")
        }

        if (setup.isEmpty() && solution.isEmpty()) return null
        return TsumegoProblem(
            id = id,
            name = name,
            size = size,
            setup = setup,
            toPlay = toPlay,
            solution = solution,
        )
    }

    /** 从一段多题 SGF 里拆出每一题。 */
    fun parseCollection(text: String, prefix: String): List<TsumegoProblem> {
        val out = mutableListOf<TsumegoProblem>()
        // 顶层每个 ( ... ) 是一局/一题，按括号配对切
        var depth = 0
        var start = -1
        for (i in text.indices) {
            when (text[i]) {
                '(' -> {
                    if (depth == 0) start = i
                    depth++
                }
                ')' -> {
                    depth--
                    if (depth == 0 && start >= 0) {
                        val chunk = text.substring(start, i + 1)
                        val name = Regex("""GN\[([^]]*)]""").find(chunk)?.groupValues?.get(1)
                            ?: "第 ${out.size + 1} 题"
                        parse(chunk, "$prefix-${out.size + 1}", name)?.let { out.add(it) }
                        start = -1
                    }
                }
            }
        }
        if (out.isEmpty()) {
            parse(text, "$prefix-1", "导入的题目")?.let { out.add(it) }
        }
        return out
    }
}

/**
 * 内置的入门题。
 *
 * 都是「提子」练习：一块白棋只剩最后一口气，找到那个点就提掉。
 * 这些局面我用引擎验过，不是拍脑袋写的。
 */
object BuiltinTsumego {

    val problems: List<TsumegoProblem> = listOf(
        // 角上一子：白只剩 (0,1) 一口气
        TsumegoProblem(
            id = "cap-1", name = "角上一子", size = 9, level = "入门", topic = "提子",
            setup = listOf("0,0,2", "1,0,1"),
            solution = listOf("0,1"),
        ),
        // 边上一子：两侧被堵，只剩下一路
        TsumegoProblem(
            id = "cap-2", name = "边上一子", size = 9, level = "入门", topic = "提子",
            setup = listOf("4,0,2", "3,0,1", "5,0,1"),
            solution = listOf("4,1"),
        ),
        // 中腹两子：围到只剩右边一口气
        TsumegoProblem(
            id = "cap-3", name = "中腹两子", size = 9, level = "入门", topic = "提子",
            setup = listOf("4,4,2", "5,4,2", "4,3,1", "5,3,1", "4,5,1", "5,5,1", "3,4,1"),
            solution = listOf("6,4"),
        ),
        // 角上三子：三面包住，填最后一口气
        TsumegoProblem(
            id = "cap-4", name = "角上三子", size = 9, level = "简单", topic = "提子",
            setup = listOf("0,0,2", "1,0,2", "0,1,2", "2,0,1", "0,2,1"),
            solution = listOf("1,1"),
        ),
        // 边上两子：上下左右只剩一路
        TsumegoProblem(
            id = "cap-5", name = "边上两子", size = 9, level = "简单", topic = "提子",
            setup = listOf("3,0,2", "4,0,2", "2,0,1", "5,0,1", "3,1,1"),
            solution = listOf("4,1"),
        ),
    )

    /** 检查内置题是否真的成立：解的每一手都得合法，最后一手提子。 */
    fun verify(): List<String> {
        val issues = mutableListOf<String>()
        for (p in problems) {
            var board = p.initialBoard()
            var ko = -1
            var stone = p.toPlay
            var lastCaptured = 0
            p.solutionPoints().forEachIndexed { i, (x, y) ->
                when (val r = GoEngine.play(board, p.size, x, y, stone, ko)) {
                    is GoEngine.MoveResult.Ok -> {
                        board = r.board
                        ko = GoEngine.koPointAfter(board, p.size, x, y, r.captured)
                        lastCaptured = r.captured.size
                    }
                    else -> issues.add("${p.id} 第 ${i + 1} 手不合法: $r")
                }
                stone = if (stone == GoEngine.BLACK) GoEngine.WHITE else GoEngine.BLACK
            }
            if (lastCaptured == 0) issues.add("${p.id} 最后一手没提子，不像提子题")
        }
        return issues
    }
}
