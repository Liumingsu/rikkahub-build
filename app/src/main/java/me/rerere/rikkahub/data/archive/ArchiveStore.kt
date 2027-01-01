package me.rerere.rikkahub.data.archive

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid
import java.util.concurrent.ConcurrentHashMap
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** 往昔里的一条：一句话，或者一段思考/工具记录。 */
@Serializable
data class ArchiveEntry(
    val id: String = "",
    /** 所属的那一段对话，同一段的 id 相同 */
    val sessionId: String = "",
    /** 毫秒时间戳 */
    val at: Long = 0L,
    /** user / assistant / thinking / tool */
    val kind: String = "text",
    val text: String = "",
    /** 工具名，kind=tool 时有值 */
    val tool: String = "",
    /** 是哪一批导进来的，测试数据靠它一次清掉 */
    val batch: String = "",
    /** 向量，导进来之后才填 */
    val embedding: List<Float> = emptyList(),
    /** 逐字引文：从原对话里抠出来的原话，召回时一起带回 */
    val evidenceQuote: String = "",
    /** 引文所在的会话 id */
    val evidenceSessionId: String = "",
    /** 引文发生的时间（毫秒），0 表示未知 */
    val evidenceAt: Long = 0L,
    /** 情绪坐标：愉悦度 -1..1，0 表示未标 / 中性 */
    val valence: Float = 0f,
    /** 情绪坐标：唤醒度 0..1，0 表示未标 / 平静 */
    val arousal: Float = 0f,
    /** 是否置顶；总数上限见 [ArchiveStore.MAX_PINNED] */
    val pinned: Boolean = false,
    /** 用户原话（逐字）：她自己当时说的那句话；旧数据留空 */
    val userQuote: String = "",
    /** 原话 / 原始对话发生的时间（毫秒），0 表示未知（旧数据回退到 evidenceAt / at） */
    val originalAt: Long = 0L,
    /** 语气标注（中文，如「轻快」「低落」），空串表示未标注（旧数据按情绪坐标现算） */
    val tone: String = "",
    /** 是否已归档：归档后不在正常列表与默认召回里出现，可在「已归档」里找回 */
    val archived: Boolean = false,
    /** 归档时间（毫秒），0 表示未归档 */
    val archivedAt: Long = 0L,
) {
    val isMine: Boolean get() = kind == "user"

    /** 展示 / 召回用的原话：优先用户原话，旧数据退回引文，再退回正文。 */
    val quoteText: String
        get() = userQuote.trim().ifBlank {
            if (isMine) text.trim() else evidenceQuote.trim()
        }

    /** 展示 / 召回用的原始时间：优先 originalAt，旧数据退回引文时间，再退回条目时间。 */
    val originalTime: Long
        get() = originalAt.takeIf { it > 0L }
            ?: evidenceAt.takeIf { it > 0L }
            ?: at

    /** 展示 / 召回用的语气：显式标注优先，旧数据按情绪坐标 + 关键词现算，不写盘。 */
    val toneLabel: String
        get() = tone.trim().ifBlank { EmotionTagger.tone(text, valence, arousal) }
}

/** 一段对话。 */
@Serializable
data class ArchiveSession(
    val id: String = "",
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val title: String = "",
    val count: Int = 0,
)

@Serializable
data class ArchiveState(
    val sessions: List<ArchiveSession> = emptyList(),
    val entries: List<ArchiveEntry> = emptyList(),
    /** 查询向量服务的地址，例如 https://sc-mem.liumingsu.com/rest/embed */
    val embedUrl: String = "",
    /** 那个服务要的 token */
    val embedToken: String = "",
    /**
     * 自动收录已经处理过的条目 id（即使用户之后在往昔里删掉了，id 也留在这里）：
     * 下一轮再扫到同一段对话时不会重复追加，也不会把用户删掉的条目补回来。
     * 旧存档没有这个字段，解码后是空列表，不需要迁移。
     */
    val autoArchivedIds: List<String> = emptyList(),
)

/**
 * 往昔：旧的对话都放在这里。
 *
 * 现在只留接口，等正式搬家时由导入器往里写。
 * 数据放在 filesDir/archive 下，跟聊天库分开，删起来也干净。
 */
object ArchiveStore {
    private const val FILE = "archive/state.json"
    private const val TAG = "ArchiveStore"
    private const val MAX_CORRUPT_BACKUPS = 2

    /** 最近一次从磁盘读存档时是否发生「解码失败 → 另存原文件 → 用默认值」的回退。 */
    @Volatile
    var corruptFallback: Boolean = false
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private val cache = ConcurrentHashMap<Uuid, ArchiveState>()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    // ---------------- 存档自保：损坏另存 + 原子写 ----------------

    /** 解码失败时把原文件另存为 <名字>.corrupt-<时间戳>，只保留最近 [MAX_CORRUPT_BACKUPS] 份。 */
    private fun quarantineCorruptFile(file: File): File? {
        val parent = file.parentFile ?: return null
        return try {
            val stamp = System.currentTimeMillis()
            var backup = File(parent, "${file.name}.corrupt-$stamp")
            var seq = 1
            while (backup.exists()) {
                backup = File(parent, "${file.name}.corrupt-$stamp-$seq")
                seq++
            }
            val saved = file.renameTo(backup) ||
                runCatching { file.copyTo(backup, overwrite = false); true }.getOrDefault(false)
            if (!saved) {
                Log.w(TAG, "损坏存档另存失败：${file.name}")
                return null
            }
            val prefix = "${file.name}.corrupt-"
            parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) }
                ?.sortedByDescending { it.name }
                ?.drop(MAX_CORRUPT_BACKUPS)
                ?.forEach { old ->
                    if (!old.delete()) Log.w(TAG, "旧损坏存档删除失败：${old.name}")
                }
            backup
        } catch (t: Throwable) {
            Log.w(TAG, "损坏存档另存失败：${file.name}", t)
            null
        }
    }

    /** 先写同目录的 .tmp，再 rename 替换原文件；rename 失败就退回直接写，并记一条日志。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            Log.w(TAG, "原子替换失败，退回直接写入：${file.name}")
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (t: Throwable) {
            Log.w(TAG, "原子写入失败，退回直接写入：${file.name}", t)
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
                .onFailure { Log.e(TAG, "直接写入也失败：${file.name}", it) }
        }
    }

    fun load(context: Context,
        assistantId: Uuid): ArchiveState {
        cache[assistantId]?.let { return it }
        val f = file(context, assistantId)
        val state = if (!f.exists()) {
            ArchiveState()
        } else {
            corruptFallback = false
            runCatching { json.decodeFromString<ArchiveState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "往昔存档解码失败，原文件另存后改用默认值", error)
                    quarantineCorruptFile(f)
                    corruptFallback = true
                }
                .getOrElse { ArchiveState() }
        }
        cache[assistantId] = state
        return state
    }

    fun save(context: Context,
        assistantId: Uuid, state: ArchiveState) {
        cache[assistantId] = state
        writeTextAtomic(file(context, assistantId), json.encodeToString(state))
    }

    fun isEmpty(context: Context,
        assistantId: Uuid): Boolean = load(context, assistantId).entries.isEmpty()

    /** 置顶（pinned）上限。 */
    const val MAX_PINNED = 20

    /** 置顶结果：成功返回新状态，超限/找不到给出中文提示。 */
    sealed interface PinResult {
        data class Success(val pinned: Boolean) : PinResult
        data class Rejected(val message: String) : PinResult
    }

    /** 置顶/取消置顶一条；超过 [MAX_PINNED] 时拒绝并返回中文提示。 */
    @Synchronized
    fun setPinned(context: Context,
        assistantId: Uuid, id: String, pinned: Boolean): PinResult {
        val state = load(context, assistantId)
        val target = state.entries.firstOrNull { it.id == id }
            ?: return PinResult.Rejected("没有找到这条记录")
        if (pinned && !target.pinned) {
            val pinnedCount = state.entries.count { it.pinned }
            if (pinnedCount >= MAX_PINNED) {
                return PinResult.Rejected("最多只能置顶 $MAX_PINNED 条，先取消一条旧的再置顶")
            }
        }
        val updated = state.entries.map { if (it.id == id) it.copy(pinned = pinned) else it }
        save(context, assistantId, state.copy(entries = updated))
        return PinResult.Success(pinned)
    }

    /** 编辑 / 归档 / 恢复的结果：成功返回改完后的条目，失败给出中文提示。 */
    sealed interface EntryResult {
        data class Success(val entry: ArchiveEntry) : EntryResult
        data class Rejected(val message: String) : EntryResult
    }

    /** 列表 / 筛选用到的类型（顺序即界面顺序）。 */
    val KNOWN_KINDS: List<String> = listOf("user", "assistant", "thinking", "tool", "text")

    /** 类型的中文名。 */
    fun kindLabel(kind: String): String = when (kind) {
        "user" -> "你说的"
        "assistant" -> "他说的"
        "thinking" -> "他的思考"
        "tool" -> "工具记录"
        "text" -> "文本"
        else -> kind.ifBlank { "其他" }
    }

    /**
     * 归档 / 取消归档一条。归档不改正文，只在列表与默认召回里隐藏。
     */
    @Synchronized
    fun setArchived(context: Context,
        assistantId: Uuid, id: String, archived: Boolean): EntryResult {
        val state = load(context, assistantId)
        val target = state.entries.firstOrNull { it.id == id }
            ?: return EntryResult.Rejected("没有找到这条记录")
        if (target.archived == archived) return EntryResult.Success(target)
        val updated = target.copy(
            archived = archived,
            archivedAt = if (archived) System.currentTimeMillis() else 0L,
        )
        save(context, assistantId, state.copy(entries = state.entries.map { if (it.id == id) updated else it }))
        return EntryResult.Success(updated)
    }

    /**
     * 修改一条的记忆内容：正文 / 用户原话 / 语气。
     *
     * 改之前先把旧内容记进 [ArchiveVersionStore]，改完再写回；内容没变不记版本。
     */
    @Synchronized
    fun updateEntry(
        context: Context,
        assistantId: Uuid,
        id: String,
        text: String,
        userQuote: String? = null,
        tone: String? = null,
    ): EntryResult {
        val state = load(context, assistantId)
        val target = state.entries.firstOrNull { it.id == id }
            ?: return EntryResult.Rejected("没有找到这条记录")
        val newText = text.trim()
        if (newText.isEmpty()) return EntryResult.Rejected("内容不能为空")
        // 用户消息的「原话」原来就等于正文时，改正文就一起改，别让旧正文留在原话里
        val newQuote = (userQuote?.trim() ?: target.userQuote).let {
            if (target.kind == "user" && it == target.text.trim()) newText else it
        }
        val newTone = tone?.trim() ?: target.tone
        if (newText == target.text && newQuote == target.userQuote && newTone == target.tone) {
            return EntryResult.Success(target)
        }
        // 旧版本先留档，再改正文
        ArchiveVersionStore.record(context, assistantId, target, "修改前")
        val emotion = if (newText != target.text) {
            EmotionTagger.tag(newText)
        } else {
            target.valence to target.arousal
        }
        val updated = target.copy(
            text = newText,
            userQuote = newQuote,
            tone = newTone.ifBlank { EmotionTagger.tone(newText, emotion.first, emotion.second) },
            valence = emotion.first,
            arousal = emotion.second,
        )
        save(context, assistantId, state.copy(entries = state.entries.map { if (it.id == id) updated else it }))
        return EntryResult.Success(updated)
    }

    /**
     * 回到某一版：把当前内容先留一版，再把旧版本的内容写回去。
     */
    @Synchronized
    fun restoreVersion(context: Context,
        assistantId: Uuid, entryId: String, versionId: String): EntryResult {
        val state = load(context, assistantId)
        val target = state.entries.firstOrNull { it.id == entryId }
            ?: return EntryResult.Rejected("没有找到这条记录")
        val version = ArchiveVersionStore.find(context, assistantId, entryId, versionId)
            ?: return EntryResult.Rejected("没有找到这一版")
        ArchiveVersionStore.record(context, assistantId, target, "恢复旧版本前自动备份")
        val snapshot = version.entry
        val restored = target.copy(
            kind = snapshot.kind.ifBlank { target.kind },
            text = snapshot.text,
            tool = snapshot.tool,
            evidenceQuote = snapshot.evidenceQuote,
            evidenceSessionId = snapshot.evidenceSessionId,
            evidenceAt = snapshot.evidenceAt,
            valence = snapshot.valence,
            arousal = snapshot.arousal,
            userQuote = snapshot.userQuote,
            originalAt = snapshot.originalAt,
            tone = snapshot.tone,
        )
        save(context, assistantId, state.copy(entries = state.entries.map { if (it.id == entryId) restored else it }))
        return EntryResult.Success(restored)
    }

    /**
     * 真正删掉一条往昔（连带它的版本历史）。
     *
     * 删完后按剩下的条目把这段会话的时间范围与条数重算一遍，空了就把会话也收掉。
     */
    @Synchronized
    fun deleteEntry(context: Context,
        assistantId: Uuid, id: String): EntryResult {
        val state = load(context, assistantId)
        val target = state.entries.firstOrNull { it.id == id }
            ?: return EntryResult.Rejected("没有找到这条记录")
        val keep = state.entries.filter { it.id != id }
        ArchiveVersionStore.purge(context, assistantId, setOf(id))
        save(context, assistantId, state.copy(entries = keep, sessions = syncSessions(state.sessions, keep)))
        return EntryResult.Success(target)
    }

    /**
     * 按批次整批删掉（比如「手动加一段」加的 manual 批次），返回删了几条。
     */
    @Synchronized
    fun deleteBatch(context: Context,
        assistantId: Uuid, batch: String): Int {
        val state = load(context, assistantId)
        val removed = state.entries.filter { it.batch == batch }
        if (removed.isEmpty()) return 0
        val keep = state.entries.filter { it.batch != batch }
        ArchiveVersionStore.purge(context, assistantId, removed.map { it.id }.toSet())
        save(context, assistantId, state.copy(entries = keep, sessions = syncSessions(state.sessions, keep)))
        return removed.size
    }

    /**
     * 自动收录：把正在聊的对话里新出现的消息追加进往昔。
     *
     * - 只追加，不改 / 不删已有条目；[entries] 必须属于同一段会话，id 按「会话 id + 消息 id」确定性生成，
     *   重扫、重试用同一个 id 不会重复；
     * - [ArchiveState.autoArchivedIds] 记住处理过的条目 id：用户在往昔里删掉某条自动收录后，
     *   下一轮重扫不会把它补回来；如果该 id 的条目本来就在存档里（例如上次写完 id 记录缺了），也按已存在跳过；
     * - 这段会话的元数据（起止时间、条数）按全部条目重算，标题优先用对话现在的标题，其次沿用旧标题，
     *   最后退回第一条用户消息的开头；
     * - 调用方负责筛掉私密会话和非可见文本。
     *
     * @return 本次实际新增的条数
     */
    @Synchronized
    fun appendAutoEntries(
        context: Context,
        assistantId: Uuid,
        entries: List<ArchiveEntry>,
        sessionTitle: String = "",
    ): Int {
        if (entries.isEmpty()) return 0
        val state = load(context, assistantId)
        val logged = state.autoArchivedIds.toHashSet()
        val knownIds = state.entries.mapTo(HashSet()) { it.id }
        val processed = ArrayList<String>()
        val fresh = ArrayList<ArchiveEntry>()
        for (entry in entries) {
            val id = entry.id
            if (id.isBlank()) continue
            if (!logged.add(id)) continue
            processed += id
            if (!knownIds.add(id)) continue
            fresh += entry
        }
        if (processed.isEmpty()) return 0
        val allEntries = state.entries + fresh
        val sessionId = entries.first().sessionId
        val sessionEntries = allEntries.filter { it.sessionId == sessionId }
        val sessions = if (sessionEntries.isEmpty()) {
            state.sessions
        } else {
            val existing = state.sessions.firstOrNull { it.id == sessionId }
            val firstUserText = sessionEntries.firstOrNull { it.kind == "user" }?.text?.trim().orEmpty()
            val title = sessionTitle.trim().ifBlank {
                existing?.title?.trim().orEmpty().ifBlank { firstUserText.take(24).trim() }
            }
            val updated = ArchiveSession(
                id = sessionId,
                startedAt = sessionEntries.minOf { it.at },
                endedAt = sessionEntries.maxOf { it.at },
                title = title,
                count = sessionEntries.size,
            )
            if (existing == null) {
                state.sessions + updated
            } else {
                state.sessions.map { if (it.id == sessionId) updated else it }
            }
        }
        save(
            context,
            state.copy(
                sessions = sessions,
                entries = allEntries,
                autoArchivedIds = state.autoArchivedIds + processed,
            ),
        )
        return fresh.size
    }

    /** 按剩下的条目重算每段会话的条数与起止时间；一条都不剩的会话移除。 */
    private fun syncSessions(
        sessions: List<ArchiveSession>,
        entries: List<ArchiveEntry>,
    ): List<ArchiveSession> {
        val bySession = entries.groupBy { it.sessionId }
        return sessions.mapNotNull { s ->
            val list = bySession[s.id] ?: return@mapNotNull null
            s.copy(
                startedAt = list.minOf { it.at },
                endedAt = list.maxOf { it.at },
                count = list.size,
            )
        }
    }

    /**
     * 按关键词找。先只做文字搜索，向量那条等导入之后再接。
     *
     * @param kind 只找这个类型；null 表示全部
     * @param archived false 只看正常的（默认，兼容旧调用）；true 只看已归档的；null 两者都要
     */
    fun search(
        context: Context,
        assistantId: Uuid,
        keyword: String,
        from: Long = 0L,
        to: Long = Long.MAX_VALUE,
        kind: String? = null,
        archived: Boolean? = false,
    ): List<ArchiveEntry> {
        val kw = keyword.trim()
        return load(context, assistantId).entries.filter { entry ->
            entry.at in from..to &&
                (archived == null || entry.archived == archived) &&
                (kind == null || entry.kind == kind) &&
                (kw.isEmpty() || entry.text.contains(kw, ignoreCase = true))
        }
    }

    /** 这段时间里有几天有记录，用来给时间筛选做标记。 */
    fun daysWithRecords(context: Context,
        assistantId: Uuid): List<Long> =
        load(context, assistantId).entries
            .map { entry ->
                val cal = java.util.Calendar.getInstance()
                cal.timeInMillis = entry.at
                cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
                cal.set(java.util.Calendar.MINUTE, 0)
                cal.set(java.util.Calendar.SECOND, 0)
                cal.set(java.util.Calendar.MILLISECOND, 0)
                cal.timeInMillis
            }
            .distinct()
            .sortedDescending()
}
