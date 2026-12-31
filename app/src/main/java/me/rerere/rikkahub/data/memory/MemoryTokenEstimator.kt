package me.rerere.rikkahub.data.memory

/**
 * 保守 token 估算器（**不是真分词器**）。
 *
 * 口径（与 handoff-memory-budget.md 一致）：
 * - 非 ASCII 码点：每个 BMP 码点计 1 token，补充平面码点（emoji 等）计 2 token；
 *   中文字符在主流 BPE 分词器下通常 0.6~1 token/字，这里按 1 计，宁高不低。
 * - ASCII 字符（英文、数字、标点、空白）：每 3 个字符计 1 token（向上取整）；
 *   英文通常约 4 字符/token，这里按 3 更保守。
 * - 结果对同一字符串完全确定，用于预算比较与展示；真实请求 token 以模型分词器为准，
 *   因此默认档位给总量留了余量（2000 估算远小于常见上下文窗口），不把估算当精确计数。
 */
object MemoryTokenEstimator {
    /** 每个 ASCII 字符折算的分母：3 字符 ≈ 1 token（比常见 4 更保守）。 */
    const val ASCII_CHARS_PER_TOKEN = 3

    fun estimate(text: String): Int {
        if (text.isEmpty()) return 0
        var ascii = 0
        var wide = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (cp <= 0x7F) {
                ascii++
            } else if (cp <= 0xFFFF) {
                wide++
            } else {
                wide += 2
            }
            i += Character.charCount(cp)
        }
        val asciiTokens = (ascii + ASCII_CHARS_PER_TOKEN - 1) / ASCII_CHARS_PER_TOKEN
        return wide + asciiTokens
    }
}
