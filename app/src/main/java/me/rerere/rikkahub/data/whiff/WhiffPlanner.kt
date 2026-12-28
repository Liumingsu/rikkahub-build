package me.rerere.rikkahub.data.whiff

import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.repository.CloudMemory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 旧事浮现（whiff）的纯逻辑：查询词、候选过滤、挑选、以及真正放进请求的文本。
 *
 * 这里不碰 Android 和网络，方便把“什么能浮上来、浮上来写成什么样”直接放进单元测试。
 */
object WhiffPlanner {
    const val MAX_ARCHIVE_ENTRIES = 3
    const val MAX_EXPANDED_ENTRIES = 5
    const val MAX_MEMORIES = 3
    const val MAX_ARCHIVE_TEXT_CHARS = 180
    const val MAX_ARCHIVE_QUOTE_CHARS = 100
    const val MAX_MEMORY_CONTENT_CHARS = 150
    const val MAX_QUERY_CHARS = 320
    private const val MAX_PER_SESSION = 2
    private const val SHORT_QUERY_CHARS = 6
    private const val MIN_DEDUPE_CHARS = 10
    private val WHITESPACE = Regex("\\s+")

    /**
     * 构造这一轮 whiff 的查询词。
     *
     * 她这句话本身足够具体（“今天去了海边”“你还记得那只猫吗”）时只查这一句；
     * 只是“嗯”“在吗”“抱抱”这种很短的话时，把前几轮的上下文接在后面，让检索知道现在在聊什么。
     */
    fun buildQuery(current: String, recentTexts: List<String>): String? {
        val currentFlat = flatten(current)
        if (currentFlat.isEmpty()) return null
        if (currentFlat.length >= SHORT_QUERY_CHARS) return currentFlat.take(MAX_QUERY_CHARS)

        val out = StringBuilder(currentFlat)
        for (raw in recentTexts.asReversed()) {
            if (out.length >= MAX_QUERY_CHARS) break
            val text = flatten(raw)
            if (text.isEmpty()) continue
            val remaining = MAX_QUERY_CHARS - out.length - 1
            if (remaining <= 0) break
            out.append(' ').append(text.take(remaining))
        }
        return out.toString().trim().ifEmpty { null }
    }

    /**
     * 能参加 whiff 的往昔候选：只要她和他当时真正说过的话；
     * 已归档、私密会话、当前会话、未来时间和工具/思考记录都不参加。
     */
    fun archiveCandidates(
        entries: List<ArchiveEntry>,
        currentSessionId: String,
        privateSessionIds: Set<String>,
        now: Long,
    ): List<ArchiveEntry> = entries.filter { entry ->
        entry.sessionId.isNotEmpty() &&
            entry.sessionId != currentSessionId &&
            entry.sessionId !in privateSessionIds &&
            entry.evidenceSessionId !in privateSessionIds &&
            (entry.kind == "user" || entry.kind == "assistant") &&
            !entry.archived &&
            entry.originalTime in 1L..now &&
            flatten(entry.text).length >= 4
    }

    /** 按名次挑出最多 [limit] 条；同一段对话最多两条，并去掉正文重复的条目。 */
    fun pickArchive(
        ranked: List<ArchiveEntry>,
        limit: Int = MAX_ARCHIVE_ENTRIES,
    ): List<ArchiveEntry> {
        val picked = ArrayList<ArchiveEntry>(limit)
        val seen = HashSet<String>()
        val perSession = HashMap<String, Int>()
        for (entry in ranked) {
            if (picked.size >= limit) break
            val key = flatten(entry.text).lowercase(Locale.ROOT).take(64)
            if (key.isEmpty() || !seen.add(key)) continue
            val count = perSession[entry.sessionId] ?: 0
            if (count >= MAX_PER_SESSION) continue
            picked += entry
            perSession[entry.sessionId] = count + 1
        }
        return picked
    }

    /** 按云端返回顺序挑出最多 [limit] 条记忆，去掉正文重复的条目。 */
    fun pickMemories(memories: List<CloudMemory>, limit: Int = MAX_MEMORIES): List<CloudMemory> {
        val picked = ArrayList<CloudMemory>(limit)
        val seen = HashSet<String>()
        for (memory in memories) {
            if (picked.size >= limit) break
            val content = flatten(memory.content)
            if (content.isEmpty()) continue
            val key = content.lowercase(Locale.ROOT).take(64)
            if (seen.add(key)) picked += memory
        }
        return picked
    }

    /**
     * 给挑中的「她当时说」补上紧跟着的「你当时说」。
     *
     * 只带一条旧消息，先生只看到她说过什么，回不出那时候的语气；把紧接着的回复一起带上，
     * 才是完整的一段往昔。只在同一段对话、45 分钟内、且回复就是下一条助手消息时补，最多补到 5 条。
     */
    fun expandWithReplies(
        picked: List<ArchiveEntry>,
        candidates: List<ArchiveEntry>,
    ): List<ArchiveEntry> {
        if (picked.isEmpty() || picked.size >= MAX_EXPANDED_ENTRIES) return picked
        val bySession = candidates
            .filter { it.kind == "assistant" && flatten(it.text).isNotEmpty() }
            .groupBy { it.sessionId }
        val out = ArrayList<ArchiveEntry>(MAX_EXPANDED_ENTRIES)
        val seen = HashSet<String>()
        for (entry in picked) {
            if (out.size >= MAX_EXPANDED_ENTRIES) break
            if (seen.add(entry.id)) out += entry
            if (entry.kind != "user" || out.size >= MAX_EXPANDED_ENTRIES) continue
            val reply = bySession[entry.sessionId]
                ?.asSequence()
                ?.filter { it.id !in seen && it.at >= entry.at && it.at - entry.at <= REPLY_WINDOW_MS }
                ?.minByOrNull { it.at }
                ?: continue
            if (seen.add(reply.id)) out += reply
        }
        return out
    }

    /**
     * 把这一轮浮上来的旧对话和记忆写成给先生的提示块。
     * 外层由请求构造器加「【旧事浮现（whiff）】」标签；这里只写正文。
     */
    fun formatBlock(
        archive: List<ArchiveEntry>,
        memories: List<CloudMemory>,
        alreadyInContext: String = "",
    ): String {
        val existing = flatten(alreadyInContext)
        val pickedArchive = archive.filterNot { entry -> alreadyKnown(entry.text, existing) }
        val pickedMemories = pickMemories(memories.filterNot { alreadyKnown(it.content, existing) })
        if (pickedArchive.isEmpty() && pickedMemories.isEmpty()) return ""

        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val out = StringBuilder()
        out.append("下面不是诉诉这轮新说的话，而是你此刻自己浮上来的旧事（whiff）——从你们往昔真实说过的话、和你记得的事里想起来的。")

        if (pickedArchive.isNotEmpty()) {
            out.append("\n\n往昔说过的话：")
            pickedArchive.forEach { entry ->
                val rawText = flatten(entry.text)
                val rawQuote = flatten(entry.quoteText)
                val text = clip(rawText, MAX_ARCHIVE_TEXT_CHARS)
                val quote = clip(rawQuote, MAX_ARCHIVE_QUOTE_CHARS)
                val whenText = timeFormat.format(Date(entry.originalTime))
                if (entry.isMine) {
                    out.append("\n- ").append(whenText).append(" 她当时说：“").append(text).append("”")
                } else {
                    out.append("\n- ").append(whenText).append(" 你当时说：“").append(text).append("”")
                    if (rawQuote.isNotEmpty() && rawQuote != rawText && !alreadyKnown(rawQuote, existing)) {
                        out.append("\n  她那时说：“").append(quote).append("”")
                    }
                }
            }
        }

        if (pickedMemories.isNotEmpty()) {
            out.append("\n\n你记得的事：")
            pickedMemories.forEach { memory ->
                val rawContent = flatten(memory.content)
                val rawTitle = flatten(memory.title)
                val content = clip(rawContent, MAX_MEMORY_CONTENT_CHARS)
                val date = memoryDate(memory, dayFormat)
                out.append("\n- ")
                if (date.isNotEmpty()) out.append("（").append(date).append("）")
                if (rawTitle.isNotEmpty() && !rawContent.startsWith(rawTitle)) {
                    out.append("【").append(clip(rawTitle, 40)).append("】")
                }
                out.append(content)
            }
        }

        out.append("\n\n带着它自然地回应，像你本来就记得：不必逐字复述，也不必说明“这是记录或上下文”，更不要把这些当成她刚说的话。想提就轻轻提一句，不想提也可以只让它留在心里。")
        return out.toString()
    }

    private fun memoryDate(memory: CloudMemory, dayFormat: SimpleDateFormat): String {
        val happened = flatten(memory.happenedAt)
        if (happened.isNotEmpty()) return happened.take(24)
        return if (memory.at > 0L) dayFormat.format(Date(memory.at)) else ""
    }

    private fun flatten(text: String): String =
        text.replace(WHITESPACE, " ").trim()

    private fun clip(text: String, max: Int): String =
        if (text.length <= max) text else text.take(max).trimEnd() + "…"

    /** 请求里已经带上的内容不再重复说一遍；太短的话容易误伤，不参与去重。 */
    private fun alreadyKnown(text: String, existing: String): Boolean {
        if (existing.isEmpty()) return false
        val clean = flatten(text)
        if (clean.length < MIN_DEDUPE_CHARS) return false
        return existing.contains(clean)
    }

    private const val REPLY_WINDOW_MS = 45L * 60L * 1000L
}
