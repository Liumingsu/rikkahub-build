package me.rerere.rikkahub.data.cipher

/**
 * 从一段文字里解析出来的方括号暗号。
 *
 * 格式（ASCII 方括号，不允许嵌套）：
 *   `[动作]`         —— 没有 ID，按来源消息去重
 *   `[动作/ID]`      —— 带稳定 ID，同一个 ID 只执行一次
 *
 * 动作名支持中英文与数字（1–24 字节），ID 最长 64 字符，不能包含方括号、斜杠或空白。
 * 例如：`[算对/24-3-1765770000000]`。
 */
data class CipherEvent(
    val action: String,
    val id: String?,
    val raw: String,
)

object BracketCipher {
    private val TOKEN = Regex("""\[([\p{L}_][\p{L}\p{N}_-]{0,23})(?:/([^\[\]/\s]{1,64}))?\]""")

    /** 解析文本里所有形如 `[动作]` / `[动作/ID]` 的片段，保留出现顺序；不认识的普通方括号也会返回，由调用方按已注册动作过滤。 */
    fun parse(text: String): List<CipherEvent> {
        if (!text.contains('[')) return emptyList()
        return TOKEN.findAll(text).map { match ->
            CipherEvent(
                action = match.groupValues[1],
                id = match.groupValues[2].takeIf { it.isNotEmpty() },
                raw = match.value,
            )
        }.toList()
    }

    /**
     * 只剥掉 [actions] 里已注册动作的暗号；普通方括号内容（表情、链接文字等）原样保留。
     * 剥离后顺带压掉多余空格和行尾空格，避免消息里留下空洞。
     */
    fun stripKnown(text: String, actions: Set<String>): String {
        if (actions.isEmpty() || !text.contains('[')) return text
        val stripped = TOKEN.replace(text) { match ->
            if (match.groupValues[1] in actions) "" else match.value
        }
        return stripped
            .replace(Regex("[ \\t]{2,}"), " ")
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .trim()
    }
}
