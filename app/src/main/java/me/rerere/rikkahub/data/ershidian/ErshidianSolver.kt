package me.rerere.rikkahub.data.ershidian

import kotlin.math.abs
import kotlin.random.Random

/**
 * 精确分数。
 *
 * 24 点里 ÷ 很常见，用浮点小数会有 0.1+0.2 这类误差，
 * 这里全部用整数分子/分母算，最后和 24/1 精确比较。
 */
class Fraction private constructor(val num: Long, val den: Long) {
    operator fun plus(other: Fraction): Fraction = of(num * other.den + other.num * den, den * other.den)

    operator fun minus(other: Fraction): Fraction = of(num * other.den - other.num * den, den * other.den)

    operator fun times(other: Fraction): Fraction = of(num * other.num, den * other.den)

    /** 除以 0 返回 null，由调用方给出中文提示。 */
    operator fun div(other: Fraction): Fraction? {
        if (other.num == 0L) return null
        return of(num * other.den, den * other.num)
    }

    fun is24(): Boolean = den == 1L && num == 24L

    override fun equals(other: Any?): Boolean =
        other is Fraction && num == other.num && den == other.den

    override fun hashCode(): Int = 31 * num.hashCode() + den.hashCode()

    override fun toString(): String = if (den == 1L) num.toString() else "$num/$den"

    companion object {
        fun of(num: Long, den: Long = 1L): Fraction {
            require(den != 0L) { "分母不能为 0" }
            if (num == 0L) return Fraction(0L, 1L)
            val sign = if (den < 0L) -1L else 1L
            val g = gcd(abs(num), abs(den))
            return Fraction(num * sign / g, den * sign / g)
        }

        private fun gcd(a: Long, b: Long): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = x % y
                x = y
                y = t
            }
            return if (x == 0L) 1L else x
        }
    }
}

/** 一次校验的结果。kind: ok / syntax / numbers / wrong / done。 */
data class ErshidianCheck(
    val ok: Boolean,
    val message: String,
    val expression: String = "",
    val kind: String = if (ok) "ok" else "wrong",
)

object ErshidianSolver {
    /** 一个解：完整算式 + 从解里抽出的一步小提示（不给完整算式）。 */
    data class Solution(val expression: String, val hint: String)

    private data class Node(
        val value: Fraction,
        val expr: String,
        val left: Node? = null,
        val right: Node? = null,
        val op: Char? = null,
    )

    fun solve(numbers: List<Int>): Solution? {
        if (numbers.size != 4) return null
        val nodes = numbers.map { Node(Fraction.of(it.toLong()), it.toString()) }
        val root = search(nodes) ?: return null
        return Solution(pretty(root), hintOf(root))
    }

    fun isSolvable(numbers: List<Int>): Boolean = solve(numbers) != null

    /** 随机 4 张 1–13 不重复的牌，保证有解；兜底用 1、3、4、6。 */
    fun generate(random: Random = Random): List<Int> {
        repeat(200) {
            val numbers = (1..13).shuffled(random).take(4)
            if (isSolvable(numbers)) return numbers
        }
        return listOf(1, 3, 4, 6)
    }

    /**
     * 穷举：每次挑两个数做一次运算，放回去继续，直到只剩一个数。
     * 数字顺序、运算符、括号组合都在里面枚举了，不会漏解。
     */
    private fun search(nodes: List<Node>): Node? {
        if (nodes.size == 1) return if (nodes[0].value.is24()) nodes[0] else null
        for (i in nodes.indices) {
            for (j in nodes.indices) {
                if (i == j) continue
                val a = nodes[i]
                val b = nodes[j]
                val rest = nodes.filterIndexed { index, _ -> index != i && index != j }
                val candidates = mutableListOf<Pair<Char, Fraction>>()
                candidates.add('+' to (a.value + b.value))
                candidates.add('-' to (a.value - b.value))
                candidates.add('×' to (a.value * b.value))
                (a.value / b.value)?.let { candidates.add('÷' to it) }
                for ((op, value) in candidates) {
                    val merged = Node(value, "(${a.expr}$op${b.expr})", a, b, op)
                    search(rest + merged)?.let { return it }
                }
            }
        }
        return null
    }

    private fun precedence(op: Char): Int = when (op) {
        '+', '-' -> 1
        '×', '÷' -> 2
        else -> 3
    }

    /** 按运算优先级补最少的括号，让算式看起来像人写的。 */
    private fun pretty(node: Node): String {
        val left = node.left ?: return node.expr
        val right = node.right ?: return node.expr
        val op = node.op ?: return node.expr
        return prettyChild(left, op, isRight = false) + op + prettyChild(right, op, isRight = true)
    }

    private fun prettyChild(child: Node, parentOp: Char, isRight: Boolean): String {
        val childOp = child.op ?: return child.expr
        val childPrec = precedence(childOp)
        val parentPrec = precedence(parentOp)
        val needParens = if (isRight) childPrec <= parentPrec else childPrec < parentPrec
        val inner = pretty(child)
        return if (needParens) "($inner)" else inner
    }

    /**
     * 提示只取解里最低的一步运算，例如 “先算 8 ÷ 3”，
     * 后面的组合留给她自己想。
     */
    private fun hintOf(root: Node): String {
        val step = firstStep(root) ?: return ""
        val left = step.left?.expr.orEmpty()
        val right = step.right?.expr.orEmpty()
        return "先算 $left ${step.op} $right"
    }

    private fun firstStep(node: Node): Node? {
        if (node.op == null) return null
        val left = node.left ?: return null
        val right = node.right ?: return null
        if (left.op == null && right.op == null) return node
        return firstStep(left) ?: firstStep(right)
    }
}

private class ExprError(message: String) : Exception(message)

private data class ParsedExpression(val value: Fraction, val used: List<Int>)

/** 递归下降解析她写的算式；只做数学，不做求值捷径。 */
private class ExpressionParser(private val source: String) {
    private var pos = 0
    val used = mutableListOf<Int>()

    fun parse(): ParsedExpression {
        val value = parseSum()
        skipSpaces()
        if (pos < source.length) {
            fail("式子看不懂：多出了「${source.substring(pos)}」")
        }
        return ParsedExpression(value, used.toList())
    }

    private fun parseSum(): Fraction {
        var value = parseProduct()
        while (true) {
            skipSpaces()
            when (peek()) {
                '+' -> {
                    pos++
                    value = value + parseProduct()
                }
                '-' -> {
                    pos++
                    value = value - parseProduct()
                }
                else -> return value
            }
        }
    }

    private fun parseProduct(): Fraction {
        var value = parseFactor()
        while (true) {
            skipSpaces()
            when (peek()) {
                '*', '×', 'x', 'X' -> {
                    pos++
                    value = value * parseFactor()
                }
                '/', '÷' -> {
                    pos++
                    val divisor = parseFactor()
                    value = value / divisor ?: fail("除数不能是 0。")
                }
                else -> return value
            }
        }
    }

    private fun parseFactor(): Fraction {
        skipSpaces()
        val c = peek() ?: fail("式子没写完，再看看括号和数字。")
        if (c == '(' || c == '（') {
            pos++
            val value = parseSum()
            skipSpaces()
            val close = peek()
            if (close != ')' && close != '）') fail("括号没配对。")
            pos++
            return value
        }
        if (c == '-') {
            pos++
            return Fraction.of(0L) - parseFactor()
        }
        if (c == '+') {
            pos++
            return parseFactor()
        }
        if (c.isDigit()) {
            val start = pos
            while (pos < source.length && source[pos].isDigit()) pos++
            val raw = source.substring(start, pos)
            val n = raw.toIntOrNull() ?: fail("数字太大了。")
            used.add(n)
            return Fraction.of(n.toLong())
        }
        fail("看不懂「$c」：只能用数字、+ - × ÷ 和括号。")
    }

    private fun skipSpaces() {
        while (pos < source.length && source[pos].isWhitespace()) pos++
    }

    private fun peek(): Char? = if (pos < source.length) source[pos] else null

    private fun fail(message: String): Nothing = throw ExprError(message)
}

object ErshidianChecker {
    /**
     * 校验一个算式：先看语法，再看是不是恰好用了这四个数，
     * 最后看结果是不是 24。全部用分数精确比较。
     */
    fun check(numbers: List<Int>, input: String): ErshidianCheck {
        val text = input.trim()
        if (text.isEmpty()) {
            return ErshidianCheck(false, "先写一个算式，比如 (3+3)×(4+4)。", kind = "syntax")
        }
        val parsed = try {
            ExpressionParser(text).parse()
        } catch (e: ExprError) {
            return ErshidianCheck(false, e.message ?: "式子看不懂，检查一下。", kind = "syntax")
        }
        val expected = numbers.sorted()
        val used = parsed.used.sorted()
        if (used != expected) {
            val wanted = numbers.joinToString("、")
            val got = if (used.isEmpty()) "没有数字" else used.joinToString("、")
            return ErshidianCheck(
                false,
                "数字不对：要用这 4 个数各一次（$wanted），你用了 $got。",
                kind = "numbers",
            )
        }
        if (!parsed.value.is24()) {
            return ErshidianCheck(
                false,
                "结果不是 24，你算出来的是 ${parsed.value}。再检查一下运算顺序？",
                kind = "wrong",
            )
        }
        val expression = clean(text)
        return ErshidianCheck(true, "答对了！$expression = 24", expression = expression, kind = "ok")
    }

    /** 只去掉多余空格，保留她写的样子。 */
    private fun clean(text: String): String = text.filterNot { it.isWhitespace() }
}
