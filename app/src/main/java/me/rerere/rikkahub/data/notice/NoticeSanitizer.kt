package me.rerere.rikkahub.data.notice

/** 按 Unicode 码点截断的结果；[truncated] 表示后面还有内容被丢掉。 */
data class CappedText(
    val value: String,
    val truncated: Boolean,
)

/** 验证码隐藏的结果；[changed] 表示是否发生过替换。 */
data class RedactedText(
    val text: String,
    val changed: Boolean,
)

/** 入库前的清洗结果。 */
data class PreparedNotice(
    val title: String,
    val text: String,
    val titleTruncated: Boolean,
    val truncated: Boolean,
    val codeRedacted: Boolean,
)

/**
 * 通知文本清洗（纯逻辑）：
 *
 * 1. 去除控制字符，标题压成单行，正文保留换行；
 * 2. **在入库前**隐藏疑似验证码（关键字前后 4–8 位含数字的验证码），占位为「[验证码已隐藏]」——
 *    `get_notifications` 因此从源头读不到验证码，本地记录里也不留原文；工具输出时还会再洗一遍做纵深防御；
 * 3. 标题 / 正文按码点上限截断并返回截断标记（不会把 emoji 劈成半个）。
 *
 * 已知边界：只识别含数字的 4–8 位验证码（纯字母口令、数字被空格/横线拆开、藏在图片里的验证码不保证识别）；
 * 宁可多隐藏也不泄露，因此关键字附近疑似验证码的数字会被隐藏。
 */
object NoticeSanitizer {
    private const val KEYWORD =
        "(?:验证码|校验码|动态码|安全码|确认码|登录码|verification\\s*code|security\\s*code|one[- ]?time\\s*(?:password|code)|otp(?:\\s*code)?|passcode)"

    private const val SEPARATOR =
        "(?:\\s|[:：=\\-—]|[()（）【】\\[\\]<>《》]|是|为|作为|您的|你的|is|your|code(?:\\s+is)?){0,8}"

    private const val TOKEN =
        "(?=[0-9A-Za-z]{4,8}(?![0-9A-Za-z]))(?=[0-9A-Za-z]*[0-9])[0-9A-Za-z]{4,8}"

    /** 关键字在前的形态：「验证码：123456」「Your OTP code is 123456」「验证码是您的 123456」。 */
    private val afterKeyword = Regex("(?i)($KEYWORD)($SEPARATOR)(?<![0-9A-Za-z])($TOKEN)")

    /** 验证码在前的形态：「123456 是您的验证码」「123456（验证码）」「123456 is your OTP」。 */
    private val beforeKeyword = Regex("(?i)(?<![0-9A-Za-z])($TOKEN)($SEPARATOR)($KEYWORD)")

    private val controlChars = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")

    /** 连续空白（标题压单行用）。 */
    private val whitespace = Regex("\\s+")

    /**
     * 把文本里疑似验证码的片段替换成占位符。
     * @return 替换后的文本，以及是否发生过替换。
     */
    fun redact(text: String): RedactedText {
        if (text.isEmpty()) return RedactedText(text, false)
        var out = afterKeyword.replace(text) { match ->
            match.groupValues[1] + match.groupValues[2] + NoticeLimits.CODE_PLACEHOLDER
        }
        out = beforeKeyword.replace(out) { match ->
            NoticeLimits.CODE_PLACEHOLDER + match.groupValues[2] + match.groupValues[3]
        }
        return RedactedText(out, out != text)
    }

    /**
     * 清洗标题 + 正文 + 隐藏验证码 + 截断。纯函数，无 Android 依赖。
     */
    fun prepare(rawTitle: String, rawText: String): PreparedNotice {
        val titleSingleLine = controlChars
            .replace(rawTitle.replace('\r', '\n'), " ")
            .replace(whitespace, " ")
            .trim()
        val textBody = controlChars
            .replace(rawText.replace("\r\n", "\n").replace('\r', '\n'), "")
            .trim()

        val titleRedacted = redact(titleSingleLine)
        val textRedacted = redact(textBody)

        val titleCapped = takeCodePoints(titleRedacted.value, NoticeLimits.TITLE_STORE_MAX)
        val textCapped = takeCodePoints(textRedacted.value, NoticeLimits.TEXT_STORE_MAX)

        return PreparedNotice(
            title = titleCapped.value,
            text = textCapped.value,
            titleTruncated = titleCapped.truncated,
            truncated = textCapped.truncated,
            codeRedacted = titleRedacted.changed || textRedacted.changed,
        )
    }

    /**
     * 按 Unicode 码点截断，最多保留 [max] 个码点。
     * 边界：max <= 0 时返回空串，并在原串非空时标 truncated。
     */
    fun takeCodePoints(value: String, max: Int): CappedText {
        if (value.isEmpty()) return CappedText("", false)
        if (max <= 0) return CappedText("", true)
        var count = 0
        var end = 0
        while (end < value.length) {
            if (count == max) return CappedText(value.substring(0, end), true)
            val codePoint = value.codePointAt(end)
            count += 1
            end += Character.charCount(codePoint)
        }
        return CappedText(value, false)
    }

    /** 字符串码点数（隐藏验证码后的「原始正文长度」用它，避免 UTF-16 长度误导）。 */
    fun codePointLength(value: String): Int = value.codePointCount(0, value.length)
}
