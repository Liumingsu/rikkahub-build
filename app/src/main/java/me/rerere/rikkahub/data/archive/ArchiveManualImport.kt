package me.rerere.rikkahub.data.archive

import android.content.Context
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * 往昔「手动加一段」：把粘贴的一段对话按行分人、按分钟排时间写进往昔。
 *
 * - 写了「我：」「先生：」这类名字前缀就按名字分；没写就按空行分段交替，第一句是谁由界面选；
 *   没有空行的整段文字只算一条，界面也可以勾「整段算一条」。
 * - 时间填的是第一句的时间（精确到分），后面每句顺延 1 分钟，保证顺序不乱。
 * - 会话沿用当前时间最新的一段（没有就新建），这样新窗交接和普通导入看到的是同一段连续记忆。
 * - 条目标记 batch = manual，不会被「清空测试数据」误删。
 */
object ArchiveManualImport {

    const val BATCH = "manual"

    data class Bubble(val kind: String, val text: String)

    enum class Mode { LABELED, ALTERNATING, WHOLE }

    data class Parsed(val mode: Mode, val bubbles: List<Bubble>)

    data class Result(
        val addedEntries: Int = 0,
        val skipped: Int = 0,
        val sessionId: String = "",
        val firstAt: Long = 0L,
        val lastAt: Long = 0L,
    )

    private val USER_NAMES = setOf("我", "诉诉", "小狐狸", "你", "user", "me", "she", "她")
    private val ASSISTANT_NAMES = setOf("先生", "他", "柳行舟", "家机", "assistant", "ai", "bot")

    /** 「名字：内容」；名字后允许跟一个括号里的时间，如「先生（23:05）：…」。 */
    private val PREFIX = Regex(
        "^[ \\t　]*(?:[0-9]{1,2}[：:][0-9]{2}(?:[：:][0-9]{2})?[ \\t　]+)?" +
            "([^：:\\n]{1,16}?)[ \\t　]*(?:[（(][0-9]{1,2}[：:][0-9]{2}(?:[：:][0-9]{2})?[)）])?[ \\t　]*[：:][ \\t　]*(.*)$"
    )

    // ---------------------------------------------------------------- 解析

    /**
     * 把粘贴的文字拆成一条条对话。
     *
     * 勾了 [wholeAsOne] 就整段只算一条；否则只要文中出现任意一个认识的名字前缀，就按「有名字」模式；
     * 都没写名字时只按空行分段交替（不再按单行拆，免得多段的先生被拆成交替对话）。
     */
    fun parse(text: String, firstIsUser: Boolean, wholeAsOne: Boolean = false): Parsed {
        if (wholeAsOne) {
            val body = text.trim().trim('\n', ' ', '\t', '\u3000')
            if (body.isEmpty()) return Parsed(Mode.WHOLE, emptyList())
            val kind = if (firstIsUser) "user" else "assistant"
            return Parsed(Mode.WHOLE, listOf(Bubble(kind, body)))
        }
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val labeled = lines.any { speakerOf(it.trimStart()) != null }
        if (labeled) {
            val bubbles = ArrayList<Bubble>()
            var kind: String? = null
            val buf = StringBuilder()
            fun flush() {
                val content = buf.toString().trim('\n', ' ', '\t', '\u3000')
                if (kind != null && content.isNotBlank()) {
                    bubbles.add(Bubble(kind!!, content))
                }
                buf.setLength(0)
            }
            for (raw in lines) {
                val line = raw.trimEnd()
                val sp = speakerOf(line.trimStart())
                if (sp != null) {
                    flush()
                    kind = sp.first
                    buf.append(sp.second)
                } else if (kind != null) {
                    if (buf.isNotEmpty()) buf.append('\n')
                    buf.append(line)
                } else if (line.isNotBlank()) {
                    // 第一句带名字之前还有话，归到第一句是谁
                    kind = if (firstIsUser) "user" else "assistant"
                    buf.append(line.trim())
                }
            }
            flush()
            return Parsed(Mode.LABELED, bubbles)
        }

        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Parsed(Mode.ALTERNATING, emptyList())
        val blankGap = Regex("\\n\\s*\\n")
        val blocks = trimmed.split(blankGap).map { it.trim() }.filter { it.isNotEmpty() }
        val bubbles = blocks.mapIndexed { i, body ->
            val mine = if (i % 2 == 0) firstIsUser else !firstIsUser
            Bubble(if (mine) "user" else "assistant", body)
        }
        return Parsed(Mode.ALTERNATING, bubbles)
    }

    /** 认名字前缀，返回 (kind, 这一行冒号后面的内容)；不认识返回 null。 */
    private fun speakerOf(trimmedLine: String): Pair<String, String>? {
        if (trimmedLine.isEmpty()) return null
        val m = PREFIX.find(trimmedLine) ?: return null
        val rawName = m.groupValues[1].trim().trim('*').trim('【', '】', '[', ']', '【', ' ', '\u3000')
        val name = rawName.lowercase(Locale.ROOT)
        val kind = when {
            rawName in USER_NAMES || name in USER_NAMES -> "user"
            rawName in ASSISTANT_NAMES || name in ASSISTANT_NAMES -> "assistant"
            else -> null
        } ?: return null
        return kind to m.groupValues[2]
    }

    // ---------------------------------------------------------------- 时间

    /** 毫秒 → 「yyyy-MM-dd HH:mm」。 */
    fun formatMinute(at: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(at))

    /** 「2026-12-17 23:05」这类写法 → 毫秒；不合法返回 null。 */
    fun parseMinute(text: String): Long? {
        val norm = text.trim()
            .replace('年', '-').replace('月', '-').replace("日", " ")
            .replace('/', '-').replace('：', ':')
            .replace(Regex("\\s+"), " ")
        if (norm.isEmpty()) return null
        val patterns = listOf("yyyy-MM-dd HH:mm", "yyyy-M-d H:mm", "yyyy-MM-dd HH:mm:ss")
        for (p in patterns) {
            val f = SimpleDateFormat(p, Locale.US).apply { isLenient = false }
            val pos = ParsePosition(0)
            val d = f.parse(norm, pos) ?: continue
            if (pos.index == norm.length) return d.time
        }
        return null
    }

    // ---------------------------------------------------------------- 写入

    /**
     * 把粘贴的文字写进往昔。
     *
     * @param startAt 第一句的时间（毫秒）
     * @param firstIsUser 内容里没写名字时，第一句算不算「我」说的
     * @param wholeAsOne 整段文字只算一条（整段是同一个人说的话时用）
     */
    fun importText(
        assistantId: Uuid,
        context: Context,
        text: String,
        startAt: Long,
        firstIsUser: Boolean,
        wholeAsOne: Boolean = false,
    ): Result {
        val bubbles = parse(text, firstIsUser, wholeAsOne).bubbles
        if (bubbles.isEmpty()) return Result()

        val state = ArchiveStore.load(context, assistantId)
        val existingKeys = HashSet<String>(state.entries.size * 2 + 8)
        state.entries.forEach { existingKeys.add(keyOf(it.sessionId, it.at, it.text)) }

        // 接到时间最新的一段对话；没有会话就新建一段
        val latest = state.sessions.maxByOrNull { it.endedAt }
        val sessionId = latest?.id?.takeIf { it.isNotBlank() } ?: "manual-$startAt"

        var lastUser = state.entries.lastOrNull { it.sessionId == sessionId && it.kind == "user" }?.text.orEmpty()
        val newEntries = ArrayList<ArchiveEntry>(bubbles.size)
        var skipped = 0
        bubbles.forEachIndexed { i, b ->
            val at = startAt + i * 60_000L
            val key = keyOf(sessionId, at, b.text)
            if (!existingKeys.add(key)) {
                skipped++
                return@forEachIndexed
            }
            val userQuote = if (b.kind == "user") b.text else lastUser
            if (b.kind == "user") lastUser = b.text
            val emotion = EmotionTagger.tag(b.text)
            newEntries.add(
                ArchiveEntry(
                    id = Uuid.random().toString(),
                    sessionId = sessionId,
                    at = at,
                    kind = b.kind,
                    text = b.text,
                    batch = BATCH,
                    evidenceQuote = b.text,
                    evidenceSessionId = sessionId,
                    evidenceAt = at,
                    valence = emotion.first,
                    arousal = emotion.second,
                    userQuote = userQuote,
                    originalAt = at,
                    tone = EmotionTagger.tone(b.text, emotion.first, emotion.second),
                )
            )
        }
        if (newEntries.isEmpty()) return Result(0, skipped, sessionId, startAt, startAt)

        val sessions = state.sessions.toMutableList()
        val first = newEntries.first().at
        val last = newEntries.last().at
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx >= 0) {
            val old = sessions[idx]
            sessions[idx] = old.copy(
                startedAt = if (old.startedAt == 0L) first else minOf(old.startedAt, first),
                endedAt = maxOf(old.endedAt, last),
                count = old.count + newEntries.size,
            )
        } else {
            sessions.add(
                ArchiveSession(
                    id = sessionId,
                    startedAt = first,
                    endedAt = last,
                    title = newEntries.first().text.replace('\n', ' ').trim().take(24),
                    count = newEntries.size,
                )
            )
        }
        ArchiveStore.save(context, assistantId, state.copy(sessions = sessions, entries = state.entries + newEntries))
        return Result(newEntries.size, skipped, sessionId, first, last)
    }

    private fun keyOf(sessionId: String, at: Long, text: String): String =
        "$sessionId|$at|${text.hashCode()}"
}
