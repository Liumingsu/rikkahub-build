package me.rerere.rikkahub.data.archive

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

/**
 * 往昔导入器：吃 PC 端转好的 NDJSON（一行一条）。
 *
 * 每行格式：{"s":"会话id","at":毫秒,"k":"user|assistant|thinking|tool","t":"正文","tool":"工具名（k=tool 时）","n":原编号}
 *
 * 导入的每一条都打上 batch 标记，测试完可以按 batch 一次清干净。
 */
object ArchiveImporter {

    /** 这一轮测试用的批次标记。清空时只删这个批次。 */
    const val TEST_BATCH = "test-round1"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Serializable
    private data class Line(
        val s: String = "",
        val at: Long = 0L,
        val k: String = "user",
        val t: String = "",
        val n: Int = 0,
        /** 可选：逐字引文；不填就用正文 t 当引文 */
        val q: String = "",
        /** 可选：情绪坐标；不填就本地粗标 */
        val v: Float? = null,
        val a: Float? = null,
        /** 可选：工具名；k=tool 时填 */
        val tool: String = "",
    )

    data class Result(
        val addedEntries: Int = 0,
        val addedSessions: Int = 0,
        val skipped: Int = 0,
        val failedLines: Int = 0,
    )

    /**
     * 从 uri 读 NDJSON 写进往昔。
     *
     * @param batch  批次标记，清空时按它删
     * @param onProgress 已处理的条数
     */
    fun importFrom(
        assistantId: Uuid,
        context: Context,
        uri: Uri,
        batch: String = TEST_BATCH,
        onProgress: (Int) -> Unit = {},
    ): Result {
        val state = ArchiveStore.load(context, assistantId)
        val existingKeys = HashSet<String>(state.entries.size * 2)
        state.entries.forEach { e ->
            existingKeys.add(keyOf(e.sessionId, e.at, e.text))
        }

        val newEntries = ArrayList<ArchiveEntry>(20000)
        val sessionMeta = HashMap<String, LongArray>()
        // 每个会话里「用户上一句原话」：助手条目带上它，旧对话也就能留住当时她说了什么
        val lastUserQuote = HashMap<String, String>()
        val lastUserQuoteAt = HashMap<String, Long>()
        var skipped = 0
        var failed = 0
        var processed = 0

        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val raw = line.trim()
                if (raw.isEmpty()) {
                    line = reader.readLine()
                    continue
                }
                processed++
                val parsed = runCatching { json.decodeFromString<Line>(raw) }.getOrNull()
                if (parsed == null || parsed.s.isEmpty() || parsed.t.isEmpty()) {
                    failed++
                } else {
                    val k = keyOf(parsed.s, parsed.at, parsed.t)
                    // 先更新「上一句用户原话」再判重：上次已导入的用户消息被跳过时，这次的助手条目也能带上它
                    val kind = when (parsed.k) {
                        "assistant" -> "assistant"
                        "thinking" -> "thinking"
                        "tool" -> "tool"
                        else -> "user"
                    }
                    val quote = parsed.q.trim().ifBlank { parsed.t }
                    val userQuote = if (kind == "user") {
                        lastUserQuote[parsed.s] = quote
                        lastUserQuoteAt[parsed.s] = parsed.at
                        quote
                    } else {
                        lastUserQuote[parsed.s].orEmpty()
                    }
                    val originalAt = if (kind == "user") {
                        parsed.at
                    } else {
                        lastUserQuoteAt[parsed.s] ?: parsed.at
                    }
                    if (existingKeys.contains(k)) {
                        skipped++
                    } else {
                        existingKeys.add(k)
                        val emotion = EmotionTagger.tag(parsed.t)
                        val valence = parsed.v?.coerceIn(-1f, 1f) ?: emotion.first
                        val arousal = parsed.a?.coerceIn(0f, 1f) ?: emotion.second
                        newEntries.add(
                            ArchiveEntry(
                                id = Uuid.random().toString(),
                                sessionId = parsed.s,
                                at = parsed.at,
                                kind = kind,
                                text = parsed.t,
                                tool = parsed.tool,
                                batch = batch,
                                evidenceQuote = quote,
                                evidenceSessionId = parsed.s,
                                evidenceAt = parsed.at,
                                valence = valence,
                                arousal = arousal,
                                userQuote = userQuote,
                                originalAt = originalAt,
                                tone = EmotionTagger.tone(parsed.t, valence, arousal),
                            )
                        )
                        val span = sessionMeta.getOrPut(parsed.s) { longArrayOf(parsed.at, parsed.at) }
                        if (parsed.at < span[0]) span[0] = parsed.at
                        if (parsed.at > span[1]) span[1] = parsed.at
                    }
                }
                if (processed % 500 == 0) onProgress(processed)
                line = reader.readLine()
            }
        } ?: return Result(failedLines = 1)

        if (newEntries.isEmpty()) {
            onProgress(processed)
            return Result(0, 0, skipped, failed)
        }

        // 会话表：已有同 id 的合并，其余新增
        val sessions = state.sessions.toMutableList()
        sessionMeta.forEach { (sid, span) ->
            val idx = sessions.indexOfFirst { it.id == sid }
            val countOfSession = newEntries.count { it.sessionId == sid }
            if (idx >= 0) {
                val old = sessions[idx]
                sessions[idx] = old.copy(
                    startedAt = if (old.startedAt == 0L) span[0] else minOf(old.startedAt, span[0]),
                    endedAt = maxOf(old.endedAt, span[1]),
                    count = old.count + countOfSession,
                )
            } else {
                val first = newEntries.first { it.sessionId == sid }
                val titleSource = first.text.replace("\n", " ").trim()
                sessions.add(
                    ArchiveSession(
                        id = sid,
                        startedAt = span[0],
                        endedAt = span[1],
                        title = titleSource.take(24),
                        count = countOfSession,
                    )
                )
            }
        }

        // 用 copy 保留 embedUrl / embedToken 等其它配置，别在导入时把它们抹回默认空串
        val merged = state.copy(
            sessions = sessions,
            entries = state.entries + newEntries,
        )
        ArchiveStore.save(context, assistantId, merged)
        onProgress(processed)
        return Result(newEntries.size, sessionMeta.size, skipped, failed)
    }

    /** 按批次清空（测试数据专用），返回删掉多少条。 */
    fun clearBatch(context: Context, assistantId: Uuid, batch: String = TEST_BATCH): Int {
        val state = ArchiveStore.load(context, assistantId)
        val keep = state.entries.filter { it.batch != batch }
        val removed = state.entries.size - keep.size
        if (removed == 0) return 0

        // 被清掉的条目的版本历史一并清掉，不留孤儿
        val removedIds = state.entries.filter { it.batch == batch }.map { it.id }.toSet()
        ArchiveVersionStore.purge(context, assistantId, removedIds)
        val aliveSessions = keep.map { it.sessionId }.toSet()
        val sessions = state.sessions.filter { it.id in aliveSessions }
        // 用 copy 保留 embedUrl / embedToken，清空测试数据不应丢掉向量检索配置
        ArchiveStore.save(context, assistantId, state.copy(sessions = sessions, entries = keep))
        return removed
    }

    /** 当前有多少条属于某个批次。 */
    fun countBatch(context: Context, assistantId: Uuid, batch: String = TEST_BATCH): Int =
        ArchiveStore.load(context, assistantId).entries.count { it.batch == batch }

    private fun keyOf(sessionId: String, at: Long, text: String): String =
        "$sessionId|$at|${text.hashCode()}"
}
