package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.archive.ArchiveStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemoryFile
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** 一条用户原话；[at] 是毫秒时间戳，0 表示时间未知。 */
@Serializable
internal data class NowQuote(
    val text: String = "",
    val at: Long = 0L,
)

/** 一次对话结束时留下的「现在」快照；只存最近够用的几条，不建库表。 */
@Serializable
internal data class NowSnapshot(
    val conversationId: String = "",
    val title: String = "",
    /** 这份快照写入的时刻（毫秒） */
    val updatedAt: Long = 0L,
    /** 最近状态一句话 */
    val status: String = "",
    /** 上次助手最后一句里可读的部分，仅用于新窗交接时提示进度 */
    val lastReply: String = "",
    /** 最近几条用户原话，按时间从旧到新 */
    val quotes: List<NowQuote> = emptyList(),
)

@Serializable
internal data class NowCardState(
    val snapshots: Map<String, NowSnapshot> = emptyMap(),
)

/**
 * now 卡注入参数。默认全开；数量与长度做夹逼，避免恶意或误填的长数字撑爆提示词。
 */
data class NowCardOptions(
    val enabled: Boolean = true,
    val maxQuotes: Int = DEFAULT_MAX_QUOTES,
    val maxQuoteChars: Int = DEFAULT_MAX_QUOTE_CHARS,
    val handoffEnabled: Boolean = true,
    val closingEnabled: Boolean = true,
) {
    internal fun normalized(): NowCardOptions = copy(
        maxQuotes = maxQuotes.coerceIn(0, MAX_QUOTE_COUNT),
        maxQuoteChars = maxQuoteChars.coerceIn(MIN_QUOTE_CHARS, MAX_QUOTE_CHARS),
    )

    companion object {
        const val DEFAULT_MAX_QUOTES = 3
        const val DEFAULT_MAX_QUOTE_CHARS = 80
        const val MIN_QUOTE_CHARS = 20
        const val MAX_QUOTE_CHARS = 200
        const val MAX_QUOTE_COUNT = 8
    }
}

/**
 * 「现在」卡：把今天日期、最近状态、最近几条用户原话注入提示词，并在新开对话时接上一次对话的原话。
 *
 * 只读现有数据：快照由 [remember] 在对话轮次结束时写进 filesDir/now_card/state.json，
 * 没有快照时回退到往昔（[ArchiveStore]）的用户记录与记忆文件里的状态行。
 * 不新增数据库表；坏档另存为 state.json.bad-*（最多留两份）后从空状态继续。
 */
object NowCard {
    private const val TAG = "NowCard"
    private const val DIR_NAME = "now_card"
    private const val FILE_NAME = "state.json"

    private const val MAX_STORED_QUOTES = NowCardOptions.MAX_QUOTE_COUNT
    private const val MAX_STORED_QUOTE_CHARS = NowCardOptions.MAX_QUOTE_CHARS
    private const val MAX_STORED_REPLY_CHARS = 160
    private const val MAX_TITLE_LENGTH = 40
    private const val STATUS_MAX_LENGTH = 60
    private const val HANDOFF_REPLY_MAX_CHARS = 120
    private const val MAX_CORRUPT_BACKUPS = 2

    private val WHITESPACE = Regex("\\s+")
    private val DAY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd EEEE", Locale.getDefault())
    private val CLOCK_FORMATTER = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    private val SHORT_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.getDefault())
    private val FULL_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
    private val STATUS_KEYWORDS = listOf("现在", "目前", "当前", "正在", "最近", "今天", "这周", "本周", "状态")

    /**
     * 一轮对话结束（拿到待整理项）时记下「现在」。只写内存里的轮次，不去翻数据库。
     * 读取和写盘都由调用方切到 IO 线程。
     */
    fun remember(memoryId: String, conversation: Conversation) {
        runCatching {
            val quotes = recentUserQuotes(conversation, MAX_STORED_QUOTES)
            val status = quotes.lastOrNull()?.let { firstSentence(it.text, STATUS_MAX_LENGTH) }.orEmpty()
            val snapshot = NowSnapshot(
                conversationId = conversation.id.toString(),
                title = collapse(conversation.title).take(MAX_TITLE_LENGTH),
                updatedAt = System.currentTimeMillis(),
                status = status,
                lastReply = latestAssistantText(conversation),
                quotes = quotes,
            )
            NowCardStore.put(memoryId, snapshot)
        }.onFailure { Log.w(TAG, "记录 now 卡快照失败", it) }
    }

    /**
     * 主对话提示词开头的 now 卡。返回空串表示开关关闭或没有任何可展示的东西。
     *
     * [conversationId] 传当前对话 id（字符串形式）；只有它和快照里的对话不同才认为「新窗」。
     */
    fun buildPrompt(
        files: List<MemoryFile>,
        now: ZonedDateTime = ZonedDateTime.now(),
        memoryId: String? = null,
        conversationId: String? = null,
        options: NowCardOptions = NowCardOptions(),
    ): String {
        val opts = options.normalized()
        if (!opts.enabled) return ""
        val snapshot = NowCardStore.get(memoryId)
        val storedQuotes = snapshot?.quotes.orEmpty()
        val archiveQuotes = if (storedQuotes.isEmpty() && opts.maxQuotes > 0) recentArchiveQuotes(opts.maxQuotes) else emptyList()
        val rawQuotes = storedQuotes.ifEmpty { archiveQuotes }
        val quoteSource = when {
            storedQuotes.isNotEmpty() -> "最近对话"
            archiveQuotes.isNotEmpty() -> "往昔"
            else -> ""
        }
        val status = snapshot?.status?.takeIf { it.isNotBlank() }
            ?: rawQuotes.lastOrNull()?.text?.let { firstSentence(it, STATUS_MAX_LENGTH) }?.takeIf { it.isNotBlank() }
            ?: statusFromFiles(files)

        return buildString {
            appendLine("<now_card>")
            appendLine("今天：${now.format(DAY_FORMATTER)}（${now.zone.id}）")
            appendLine("最近状态：${escapePromptText(status.ifBlank { "暂无记录，以用户本轮的原话为准" })}")
            if (opts.maxQuotes > 0) {
                val shownQuotes = rawQuotes.takeLast(opts.maxQuotes)
                if (shownQuotes.isEmpty()) {
                    appendLine("最近原话：（暂无记录）")
                } else {
                    val source = if (quoteSource.isNotBlank()) "（来自$quoteSource）" else ""
                    appendLine("最近原话$source：")
                    shownQuotes.forEach { quote ->
                        appendLine("- ${quoteLine(quote, now, opts.maxQuoteChars)}")
                    }
                }
            }
            append("</now_card>")

            if (opts.handoffEnabled && snapshot != null) {
                val newWindow = conversationId != null &&
                    snapshot.conversationId.isNotEmpty() &&
                    snapshot.conversationId != conversationId
                if (newWindow) {
                    appendLine()
                    appendLine()
                    appendLine("<new_window_handoff>")
                    val title = escapePromptText(snapshot.title.ifBlank { "上一次对话" })
                    val recorded = formatSnapshotTime(snapshot.updatedAt, now)
                    val whenNote = if (recorded.isNotBlank()) "（记录于 $recorded）" else ""
                    appendLine("这是新开的对话。上一次${whenNote}在「$title」聊到：")
                    val stopped = snapshot.status.takeIf { it.isNotBlank() }
                        ?: rawQuotes.lastOrNull()?.text?.let { firstSentence(it, STATUS_MAX_LENGTH) }.orEmpty()
                    if (stopped.isNotBlank()) {
                        appendLine("上次到哪了：${escapePromptText(stopped)}")
                    } else {
                        appendLine("上次到哪了：（没有留下状态记录，以 now_card 里的原话和记忆为准）")
                    }
                    if (snapshot.lastReply.isNotBlank()) {
                        appendLine("上次最后一句（助手）：${escapePromptText(truncate(snapshot.lastReply, HANDOFF_REPLY_MAX_CHARS))}")
                    }
                    appendLine("最近原话已在上面的 now_card 里。请直接从这里接着来，不要让用户重复已经说过的内容；记不清的地方先简短问一句，不要把猜测当事实。")
                    append("</new_window_handoff>")
                }
            }
        }
    }

    /**
     * 记忆提示词结尾的「以现在状态收尾」：让模型最后看到的是当下状态，而不是可能过时的旧摘要。
     * 返回空串表示开关关闭。
     */
    fun buildClosing(
        files: List<MemoryFile>,
        now: ZonedDateTime = ZonedDateTime.now(),
        memoryId: String? = null,
        enabled: Boolean = true,
        cardEnabled: Boolean = true,
    ): String {
        if (!enabled) return ""
        val snapshot = NowCardStore.get(memoryId)
        val quotes = snapshot?.quotes.orEmpty()
        val archiveQuotes = if (quotes.isEmpty()) recentArchiveQuotes(NowCardOptions.DEFAULT_MAX_QUOTES) else emptyList()
        val rawQuotes = quotes.ifEmpty { archiveQuotes }
        val status = snapshot?.status?.takeIf { it.isNotBlank() }
            ?: rawQuotes.lastOrNull()?.text?.let { firstSentence(it, STATUS_MAX_LENGTH) }?.takeIf { it.isNotBlank() }
            ?: statusFromFiles(files)
        val subject = if (cardEnabled) "上面 now_card 的日期、最近状态和最近原话" else "最近状态和最近原话"
        return buildString {
            appendLine("<now_state_closing>")
            appendLine("## 以现在状态收尾")
            appendLine("现在：${now.format(DAY_FORMATTER)}（${now.zone.id}）")
            appendLine("最近状态：${escapePromptText(status.ifBlank { "暂无记录，以用户本轮的原话为准" })}")
            appendLine("$subject 是最新的：记忆文件里与它们不一致的旧说法已经过时，不要当成现状转述；冲突时以最新原话为准，拿不准就用一句话向用户确认。不要为了显得记得而主动翻旧状态。")
            append("</now_state_closing>")
        }
    }

    // ---------------- 读取现有数据 ----------------

    private fun recentUserQuotes(conversation: Conversation, limit: Int): List<NowQuote> {
        if (limit <= 0) return emptyList()
        val zone = TimeZone.currentSystemDefault()
        return conversation.currentMessages.asSequence()
            .filter { it.role == MessageRole.USER && !it.isContextCheckpoint && !it.isNoticeOnly }
            .mapNotNull { message ->
                val text = collapse(message.toText()).take(MAX_STORED_QUOTE_CHARS)
                if (text.isBlank()) return@mapNotNull null
                val at = runCatching { message.createdAt.toInstant(zone).toEpochMilliseconds() }.getOrDefault(0L)
                NowQuote(text = text, at = at)
            }
            .toList()
            .takeLast(limit)
    }

    private fun latestAssistantText(conversation: Conversation): String =
        conversation.currentMessages.asSequence()
            .filter { it.role == MessageRole.ASSISTANT && !it.isContextCheckpoint && !it.isNoticeOnly }
            .map { collapse(it.toText()) }
            .lastOrNull { it.isNotBlank() }
            ?.take(MAX_STORED_REPLY_CHARS)
            .orEmpty()

    /** 往昔里用户自己留下的原话，作为没有最近快照时的兜底；按时间从旧到新返回。 */
    private fun recentArchiveQuotes(limit: Int): List<NowQuote> {
        if (limit <= 0) return emptyList()
        val context = appContext() ?: return emptyList()
        val state = runCatching { ArchiveStore.load(context) }.getOrNull() ?: return emptyList()
        return state.entries.asSequence()
            .filter { it.isMine && it.text.isNotBlank() }
            .sortedByDescending { it.at }
            .take(limit)
            .map { NowQuote(text = collapse(it.text).take(MAX_STORED_QUOTE_CHARS), at = it.at) }
            .toList()
            .reversed()
    }

    /** 没有快照也没有原话时，从记忆文件里找一行带「现在/目前/正在…」的状态，按文件更新时间新→旧。 */
    private fun statusFromFiles(files: List<MemoryFile>): String {
        if (files.isEmpty()) return ""
        val ordered = files
            .filter { it.path != MemoryFile.PREFERENCES_PATH }
            .sortedWith(compareByDescending<MemoryFile> { it.updatedAt }.thenBy { if (it.path.startsWith("/areas/")) 0 else 1 })
        for (file in ordered) {
            val lines = runCatching { file.displayBody }.getOrDefault("")
                .lineSequence()
                .map { collapse(it.removePrefix("- ").trim()) }
                .filter { line -> line.isNotEmpty() && STATUS_KEYWORDS.any { line.contains(it) } }
                .toList()
            val line = lines.lastOrNull() ?: continue
            return firstSentence(line, STATUS_MAX_LENGTH)
        }
        return ""
    }

    // ---------------- 文本小工具 ----------------

    private fun quoteLine(quote: NowQuote, now: ZonedDateTime, maxChars: Int): String {
        val time = formatQuoteTime(quote.at, now)
        val stamp = if (time.isBlank()) "" else "[$time] "
        return "${stamp}用户：${escapePromptText(truncate(quote.text, maxChars))}"
    }

    private fun formatQuoteTime(at: Long, now: ZonedDateTime): String {
        if (at <= 0L) return ""
        val time = runCatching { Instant.ofEpochMilli(at).atZone(now.zone) }.getOrNull() ?: return ""
        return if (time.toLocalDate() == now.toLocalDate()) {
            time.format(CLOCK_FORMATTER)
        } else {
            time.format(SHORT_FORMATTER)
        }
    }

    private fun formatSnapshotTime(at: Long, now: ZonedDateTime): String {
        if (at <= 0L) return ""
        val time = runCatching { Instant.ofEpochMilli(at).atZone(now.zone) }.getOrNull() ?: return ""
        return if (time.year == now.year) time.format(SHORT_FORMATTER) else time.format(FULL_FORMATTER)
    }

    private fun firstSentence(text: String, maxChars: Int): String {
        val clean = collapse(text)
        if (clean.isEmpty()) return ""
        val stop = clean.indexOfFirst { it == '。' || it == '！' || it == '？' || it == '!' || it == '?' }
        val cut = if (stop >= 0) clean.substring(0, stop + 1) else clean
        return truncate(cut.trim(), maxChars)
    }

    private fun collapse(text: String): String = text.replace(WHITESPACE, " ").trim()

    private fun truncate(text: String, maxChars: Int): String {
        val limit = maxChars.coerceAtLeast(1)
        return if (text.length <= limit) text else text.take(limit - 1).trimEnd() + "…"
    }

    /** 防止原话里出现标签闭合符，把注入的块撑破；全角化后模型仍能读懂。 */
    private fun escapePromptText(text: String): String =
        text.replace('<', '＜').replace('>', '＞')

    private fun appContext(): Context? = runCatching { GlobalContext.get().get<Context>() }.getOrNull()

    // ---------------- 落盘 ----------------

    internal fun stateFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    /** 坏档另存为 state.json.bad-<时间戳>，只保留最近两份。 */
    internal fun quarantine(file: File) {
        val parent = file.parentFile ?: return
        runCatching {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "$FILE_NAME.bad-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "$FILE_NAME.bad-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏的 now 卡状态另存失败：${file.name}")
                return
            }
            val prefix = "$FILE_NAME.bad-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old -> runCatching { old.delete() } }
        }.onFailure { Log.w(TAG, "损坏的 now 卡状态另存失败", it) }
    }
}

/** now 卡状态的落盘与缓存；线程安全，单进程内共享一份。 */
internal object NowCardStore {
    private const val TAG = "NowCardStore"
    private const val FILE_NAME = "state.json"
    private const val MAX_SNAPSHOTS = 16

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val lock = Any()

    @Volatile
    private var cache: NowCardState? = null

    private fun file(context: Context): File = NowCard.stateFile(context)

    private fun appContext(): Context? = runCatching { GlobalContext.get().get<Context>() }.getOrNull()

    private fun loadLocked(): NowCardState {
        cache?.let { return it }
        val context = appContext()
        val target = context?.let { file(it) }
        val state = if (target != null && target.isFile && target.length() > 0L) {
            runCatching { json.decodeFromString<NowCardState>(target.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "now 卡状态解码失败，原文件另存后改用空状态", error)
                    NowCard.quarantine(target)
                }
                .getOrElse { NowCardState() }
        } else {
            NowCardState()
        }
        cache = state
        return state
    }

    private fun saveLocked(state: NowCardState) {
        cache = state
        val context = appContext() ?: return
        val target = file(context)
        runCatching {
            target.parentFile?.mkdirs()
            val text = json.encodeToString(state)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "now 卡原子替换失败，退回直接写入：${target.name}")
                target.writeText(text)
                runCatching { tmp.delete() }
            }
        }.onFailure { Log.w(TAG, "now 卡状态写盘失败", it) }
    }

    fun get(memoryId: String?): NowSnapshot? = synchronized(lock) {
        val snapshots = loadLocked().snapshots
        if (memoryId != null) {
            snapshots[memoryId]
        } else {
            snapshots.values.maxByOrNull { it.updatedAt }
        }
    }

    fun put(memoryId: String, snapshot: NowSnapshot) {
        synchronized(lock) {
            val state = loadLocked()
            val merged = (state.snapshots + (memoryId to snapshot))
                .entries
                .sortedByDescending { it.value.updatedAt }
                .take(MAX_SNAPSHOTS)
                .associate { it.key to it.value }
            saveLocked(state.copy(snapshots = merged))
        }
    }
}
