package me.rerere.rikkahub.data.whiff

import me.rerere.rikkahub.data.archive.ArchiveEntry
import me.rerere.rikkahub.data.repository.CloudMemory
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一次格式化后的 whiff 正文，以及这次真正写进正文的冷却 key（只记浮现过的，不记被过滤的）。 */
data class WhiffFormatted(
    val text: String,
    val usedKeys: Set<String> = emptySet(),
)

/**
 * 统一召回层递交给 whiff 的一条旧日资料（往昔摘要、心跳分段摘要、旧日心跳或本机记忆）。
 * 只带本轮要读的文字和来源标签，不依赖 Android，方便单元测试。
 */
data class WhiffRecallNote(
    val id: String,
    val source: String = "",
    val label: String = "",
    val title: String = "",
    val text: String = "",
    val ts: Long = 0L,
)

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
    const val MAX_RECALL_NOTES = 3
    const val MAX_RECALL_TEXT_CHARS = 220
    const val MAX_RECALL_TITLE_CHARS = 60
    const val MAX_CONTINUITY_ENTRIES = 3
    const val MAX_REUNION_ENTRIES = 3
    const val MAX_CONTINUITY_TEXT_CHARS = 200
    const val MAX_REUNION_TEXT_CHARS = 200
    const val MAX_BLOCK_CHARS = 3000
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
     * 自动召回结果的保守词面门槛：查询里至少有一个有信息量的二字词/英文词出现在旧事里，
     * 才让它浮上来。只过滤统一召回/本机记忆这类“语义前排可能完全无关”的来源；
     * 不是语义理解，只是挡住完全没有共同词的误带。
     */
    fun filterRelevantNotes(query: String, notes: List<WhiffRecallNote>): List<WhiffRecallNote> {
        if (query.isBlank() || notes.isEmpty()) return emptyList()
        val tokens = WhiffRecallRanking.relevanceTokens(query)
        if (tokens.isEmpty()) return emptyList()
        return notes.filter { note ->
            val haystack = flatten("${note.title} ${note.text}").lowercase(Locale.ROOT)
            tokens.any { token -> haystack.contains(token) }
        }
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
        coolingKeys: Set<String> = emptySet(),
    ): List<ArchiveEntry> = entries.filter { entry ->
        entry.sessionId.isNotEmpty() &&
            entry.sessionId != currentSessionId &&
            entry.sessionId !in privateSessionIds &&
            entry.evidenceSessionId !in privateSessionIds &&
            archiveCooldownKey(entry) !in coolingKeys &&
            archiveTextCooldownKey(entry.text) !in coolingKeys &&
            (entry.kind == "user" || entry.kind == "assistant") &&
            !entry.archived &&
            entry.originalTime in 1L..now &&
            flatten(entry.text).length >= 4
    }

    /** 往昔条目的冷却 key：优先用稳定条目 id；万一旧数据没有 id，退回正文短哈希。 */
    fun archiveCooldownKey(entry: ArchiveEntry): String {
        val id = entry.id.replace(WHITESPACE, "_").trim()
        return "archive:" + id.ifEmpty { shortHash(flatten(entry.text)) }
    }

    /** 往昔正文/引文的冷却 key：同一句话即使换了条目 id 或从另一条回复的引文里出现，也不重复浮出。 */
    fun archiveTextCooldownKey(text: String): String =
        "archive-text:" + shortHash(flatten(text))

    fun filterCoolingArchive(
        entries: List<ArchiveEntry>,
        coolingKeys: Set<String>,
    ): List<ArchiveEntry> =
        if (coolingKeys.isEmpty()) entries
        else entries.filterNot {
            archiveCooldownKey(it) in coolingKeys || archiveTextCooldownKey(it.text) in coolingKeys
        }

    /** 云端记忆的冷却 key：用正文短哈希，服务端重算出新 id 时也能认出是同一件事。 */
    fun memoryCooldownKey(memory: CloudMemory): String =
        "cloud:" + shortHash(flatten(memory.content))

    fun filterCoolingMemories(
        memories: List<CloudMemory>,
        coolingKeys: Set<String>,
    ): List<CloudMemory> =
        if (coolingKeys.isEmpty()) memories
        else memories.filterNot { memoryCooldownKey(it) in coolingKeys }

    /** 统一召回结果的冷却 key；文档 id 自带来源前缀（as:/hsr:/hb:/lm:），不会互相撞车。 */
    fun recallCooldownKey(note: WhiffRecallNote): String =
        "recall:" + note.id.replace(WHITESPACE, "_").trim()

    /** 同一段摘要/记忆换了 id 或来源，正文重复也不重复浮出。 */
    fun recallTextCooldownKey(text: String): String =
        "recall-text:" + shortHash(flatten(text))

    /**
     * 从统一召回候选里挑出最多 [MAX_RECALL_NOTES] 条摘要/心跳/本机记忆：
     * 先去掉冷却中的和正文重复的；第一轮尽量让每个来源各露一面，第二轮再按得分补满。
     */
    fun pickRecallNotes(
        notes: List<WhiffRecallNote>,
        coolingKeys: Set<String> = emptySet(),
    ): List<WhiffRecallNote> {
        val picked = ArrayList<WhiffRecallNote>(MAX_RECALL_NOTES)
        val seen = HashSet<String>()
        val usedSources = HashSet<String>()

        fun take(note: WhiffRecallNote, requireNewSource: Boolean): Boolean {
            if (picked.size >= MAX_RECALL_NOTES) return false
            val content = flatten(note.text)
            if (content.isEmpty()) return false
            if (recallCooldownKey(note) in coolingKeys ||
                recallTextCooldownKey(content) in coolingKeys
            ) return false
            val key = content.lowercase(Locale.ROOT).take(64)
            if (key.isEmpty() || key in seen) return false
            val source = note.source.ifBlank { note.label }
            if (requireNewSource && source in usedSources) return false
            seen += key
            usedSources += source
            picked += note
            return true
        }

        for (note in notes) {
            if (picked.size >= MAX_RECALL_NOTES) break
            take(note, requireNewSource = true)
        }
        for (note in notes) {
            if (picked.size >= MAX_RECALL_NOTES) break
            take(note, requireNewSource = false)
        }
        return picked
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
        coolingKeys: Set<String> = emptySet(),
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
                ?.filter { it.at >= entry.at && it.at - entry.at <= REPLY_WINDOW_MS }
                ?.minByOrNull { it.at }
                ?: continue
            // 紧邻回复本轮已经排在前面打印过：也不补（更不能跳过它去拿更晚的回复）。
            if (reply.id in seen) continue
            // 真正的紧邻回复若还在冷却，宁可这次不补，也不拿更晚的回复张冠李戴。
            if (archiveCooldownKey(reply) in coolingKeys ||
                archiveTextCooldownKey(reply.text) in coolingKeys
            ) continue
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
        coolingKeys: Set<String> = emptySet(),
        recallNotes: List<WhiffRecallNote> = emptyList(),
        continuity: List<WhiffContinuityHit> = emptyList(),
        reunion: List<WhiffReunionHit> = emptyList(),
    ): String = formatBlockWithKeys(
        archive = archive,
        memories = memories,
        alreadyInContext = alreadyInContext,
        coolingKeys = coolingKeys,
        recallNotes = recallNotes,
        continuity = continuity,
        reunion = reunion,
    ).text

    /**
     * 同 [formatBlock]，并带回这次真正写进正文的冷却 key，供调用方记冷却。
     * 被请求中已有内容过滤掉的条目不算浮现过。
     */
    fun formatBlockWithKeys(
        archive: List<ArchiveEntry>,
        memories: List<CloudMemory>,
        alreadyInContext: String = "",
        coolingKeys: Set<String> = emptySet(),
        recallNotes: List<WhiffRecallNote> = emptyList(),
        continuity: List<WhiffContinuityHit> = emptyList(),
        reunion: List<WhiffReunionHit> = emptyList(),
    ): WhiffFormatted {
        val existing = flatten(alreadyInContext)
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val claimed = HashSet<String>()
        val claimedBodies = StringBuilder()

        // 同一段正文不管从记忆库、重逢档案还是旧通道来，都只真正浮现一次（先到先得）。
        fun claim(text: String): Boolean {
            val key = WhiffRecallRanking.contentKey(text)
            if (key.isEmpty() || !claimed.add(key)) return false
            claimedBodies.append(flatten(text)).append('\n')
            return true
        }

        fun wasClaimed(text: String): Boolean {
            val key = WhiffRecallRanking.contentKey(text)
            return key.isNotEmpty() && key in claimed
        }

        val continuitySection = BlockSection("本机记忆库里的事：")
        val reunionSection = BlockSection("重逢档案里的旧对话：")
        val archiveSection = BlockSection("往昔说过的话：")
        val memoriesSection = BlockSection("你记得的事：")
        val notesSection = BlockSection("翻到的旧日记录、摘要与记忆：")

        // 新来源优先：本机 Continuity 共享记忆库，其次重逢档案原文。每条正文前都显式带 [whiff]。
        continuity.forEach { hit ->
            val rawText = flatten(hit.content)
            if (rawText.isEmpty() || alreadyKnown(hit.content, existing)) return@forEach
            val idKey = WhiffRecallRanking.continuityCooldownKey(hit)
            val bodyKey = WhiffRecallRanking.continuityTextCooldownKey(rawText)
            if (idKey in coolingKeys || bodyKey in coolingKeys) return@forEach
            if (!claim(rawText)) return@forEach
            val text = buildString {
                append("- [whiff] ")
                if (hit.date.isNotBlank()) append("（").append(hit.date).append("）")
                val layer = flatten(hit.layer)
                if (layer.isNotEmpty()) append("[").append(layer).append("]")
                val title = flatten(hit.summary)
                if (title.isNotEmpty() && !rawText.startsWith(title)) {
                    append("【").append(clip(title, 40)).append("】")
                }
                append(clip(rawText, MAX_CONTINUITY_TEXT_CHARS))
            }
            continuitySection.pieces += BlockPiece(text, linkedSetOf(idKey, bodyKey))
        }

        reunion.forEach { hit ->
            val rawText = flatten(hit.content)
            if (rawText.length < WhiffRecallRanking.MIN_CONTENT_CHARS) return@forEach
            if (alreadyKnown(hit.content, existing)) return@forEach
            val idKey = WhiffRecallRanking.reunionCooldownKey(hit)
            val bodyKey = WhiffRecallRanking.reunionTextCooldownKey(rawText)
            if (idKey in coolingKeys || bodyKey in coolingKeys) return@forEach
            if (!claim(rawText)) return@forEach
            val text = buildString {
                append("- [whiff] ")
                if (hit.date.isNotBlank()) append("（").append(hit.date).append("）")
                val title = flatten(hit.archiveTitle)
                if (title.isNotEmpty()) append("《").append(title).append("》")
                // 重逢档案沿用旧通道口吻：诉诉（user）是“她”，先生（assistant）是“你”。
                if (hit.role == "user") append("她当时说：“") else append("你当时说：“")
                append(clip(rawText, MAX_REUNION_TEXT_CHARS)).append("”")
            }
            reunionSection.pieces += BlockPiece(text, linkedSetOf(idKey, bodyKey))
        }

        archive.forEach { entry ->
            val rawText = flatten(entry.text)
            if (rawText.isEmpty() || alreadyKnown(entry.text, existing)) return@forEach
            if (!claim(rawText)) return@forEach
            val bodyKey = archiveTextCooldownKey(rawText)
            val keys = linkedSetOf(archiveCooldownKey(entry), bodyKey)
            val whenText = timeFormat.format(Date(entry.originalTime))
            val text = StringBuilder("- [whiff] ").append(whenText)
            if (entry.isMine) {
                text.append(" 她当时说：“").append(clip(rawText, MAX_ARCHIVE_TEXT_CHARS)).append("”")
            } else {
                text.append(" 你当时说：“").append(clip(rawText, MAX_ARCHIVE_TEXT_CHARS)).append("”")
                val rawQuote = flatten(entry.quoteText)
                if (rawQuote.isNotEmpty() && rawQuote != rawText &&
                    !alreadyKnown(rawQuote, existing) && !wasClaimed(rawQuote)
                ) {
                    val quoteKey = archiveTextCooldownKey(rawQuote)
                    if (quoteKey !in coolingKeys && claim(rawQuote)) {
                        keys += quoteKey
                        text.append("\n  [whiff] 她那时说：“")
                            .append(clip(rawQuote, MAX_ARCHIVE_QUOTE_CHARS)).append("”")
                    }
                }
            }
            archiveSection.pieces += BlockPiece(text.toString(), keys)
        }

        val pickedMemories = pickMemories(
            memories.filterNot { alreadyKnown(it.content, existing) || wasClaimed(it.content) }
        )
        pickedMemories.forEach { memory ->
            val rawContent = flatten(memory.content)
            if (rawContent.isEmpty() || !claim(rawContent)) return@forEach
            val rawTitle = flatten(memory.title)
            val content = clip(rawContent, MAX_MEMORY_CONTENT_CHARS)
            val date = memoryDate(memory, dayFormat)
            val text = buildString {
                append("- [whiff] ")
                if (date.isNotEmpty()) append("（").append(date).append("）")
                if (rawTitle.isNotEmpty() && !rawContent.startsWith(rawTitle)) {
                    append("【").append(clip(rawTitle, 40)).append("】")
                }
                append(content)
            }
            memoriesSection.pieces += BlockPiece(text, setOf(memoryCooldownKey(memory)))
        }

        val availableNotes = recallNotes.filterNot { note ->
            alreadyKnown(note.text, existing) ||
                wasClaimed(note.text) ||
                // 和已经浮出的往昔原文/记忆正文重复时，不再换个出处重复说一遍。
                alreadyKnown(note.text, claimedBodies.toString())
        }
        pickRecallNotes(availableNotes, coolingKeys).forEach { note ->
            val rawText = flatten(note.text)
            if (rawText.isEmpty() || !claim(rawText)) return@forEach
            val rawTitle = flatten(note.title)
            val bodyKey = recallTextCooldownKey(rawText)
            val keys = linkedSetOf(recallCooldownKey(note), bodyKey)
            val text = buildString {
                append("- [whiff] ")
                if (note.ts > 0L) append("（").append(dayFormat.format(Date(note.ts))).append("）")
                val label = flatten(note.label).ifEmpty { "旧日记录" }
                append("[").append(label).append("]")
                val title = clip(rawTitle, MAX_RECALL_TITLE_CHARS)
                if (title.isNotEmpty() && title != flatten(label) && !rawText.startsWith(title)) {
                    append(title).append("：")
                } else {
                    append("：")
                }
                append(clip(rawText, MAX_RECALL_TEXT_CHARS))
            }
            notesSection.pieces += BlockPiece(text, keys)
        }

        val sections = listOf(
            continuitySection,
            reunionSection,
            archiveSection,
            memoriesSection,
            notesSection,
        )
        if (sections.all { it.pieces.isEmpty() }) return WhiffFormatted("")

        // 预算内轮转选条目：先保证每个有内容的来源都浮出第一条，再添第二条，避免新来源被旧通道挤掉。
        val selected = List(sections.size) { ArrayList<BlockPiece>() }
        val cursor = IntArray(sections.size)
        val intro = "下面不是诉诉这轮新说的话，而是你此刻自己浮上来的旧事（whiff）——从你们往昔真实说过的话、你记得的事、本机记忆库和旧日摘要里想起来的。带 [whiff] 的每一条都是旧事，不是她这轮新发来的消息。"
        val outro = "\n\n带着它自然地回应，像你本来就记得：不必逐字复述，也不必说明“这是记录或上下文”，更不要把这些当成她刚说的话。想提就轻轻提一句，不想提也可以只让它留在心里；也不用写出 [whiff] 标记。"
        var usedChars = intro.length + outro.length
        var progressed = true
        while (progressed) {
            progressed = false
            for (i in sections.indices) {
                val section = sections[i]
                if (cursor[i] >= section.pieces.size) continue
                val piece = section.pieces[cursor[i]]
                val wrapper = if (selected[i].isEmpty()) "\n\n${section.header}\n" else "\n"
                val cost = wrapper.length + piece.text.length
                if (usedChars + cost > MAX_BLOCK_CHARS) {
                    // 这一条放不下时，同一来源更靠后的条目也不跳过（避免把靠后的弱相关项顶上来）。
                    cursor[i] = section.pieces.size
                    continue
                }
                selected[i] += piece
                usedChars += cost
                cursor[i] += 1
                progressed = true
            }
        }
        if (selected.all { it.isEmpty() }) return WhiffFormatted("")

        val out = StringBuilder(intro)
        val usedKeys = LinkedHashSet<String>()
        for (i in sections.indices) {
            if (selected[i].isEmpty()) continue
            out.append("\n\n").append(sections[i].header)
            for (piece in selected[i]) {
                out.append("\n").append(piece.text)
                usedKeys += piece.keys
            }
        }
        out.append(outro)
        return WhiffFormatted(out.toString(), usedKeys)
    }

    private data class BlockPiece(val text: String, val keys: Set<String>)

    private class BlockSection(val header: String) {
        val pieces = ArrayList<BlockPiece>()
    }

    private fun shortHash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(24)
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
        // 统一折叠空白、大小写和标点，避免请求里已有的话只因换行/标点不同又被带一遍。
        val key = WhiffRecallRanking.contentKey(text)
        if (key.length < MIN_DEDUPE_CHARS) return false
        return WhiffRecallRanking.contentKey(existing).contains(key)
    }

    private const val REPLY_WINDOW_MS = 45L * 60L * 1000L
}
