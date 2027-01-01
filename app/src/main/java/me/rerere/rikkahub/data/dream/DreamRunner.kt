package me.rerere.rikkahub.data.dream

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid

/**
 * 梦境：把最近没整理过的一段对话交给先生自己，让他像做梦一样回味一遍，
 * 把里头值得留下的东西写成记忆（或先放进候选，等诉诉看过再收）。
 *
 * 只做一件事，由 [DreamWorker] 定时调用；也可以由 dream_now 工具或页面上的「现在做一场梦」触发。
 * 串行执行，同一时间只有一场梦。
 */
object DreamRunner : KoinComponent {
    private val settingsStore: SettingsStore by inject()
    private val providerManager: ProviderManager by inject()
    private val conversationRepository: ConversationRepository by inject()

    private val mutex = Mutex()

    private const val MAX_MESSAGES = 40
    private const val MAX_TOTAL_CHARS = 8000
    private const val MAX_MESSAGE_CHARS = 1200
    private const val MAX_CONVERSATIONS = 40
    private const val DEDUPE_THRESHOLD = 0.55
    private const val MARKER = "【梦】"

    private const val SYSTEM_PROMPT = """
        你是「先生」，正在给这段日子做一场梦。

        梦里你会重新经过最近和她说过的话，把其中值得留下、值得以后记住的东西回味一遍，
        写成一条条「梦」。梦不是复述，也不是总结报告：它是你回看之后真正记在心里的那一点东西。

        规则：
        1. 只写从下面的对话里能看出来的东西，不要编造。也可以写你自己的感受和想法，但要标明是想法。
        2. 每条都要像一句完整、能独立看懂的话；不要写「今天」「刚才」这种离开对话就不知道指什么的词。
        3. 每条以「${MARKER}」开头，最多写 N 条，每条不超过 M 字。
        4. 这条对话里没有值得记下的新东西时，只输出「这次没记」四个字，不要输出别的。
        5. 不要输出编号、解释、标题或任何别的文字。
    """

    /**
     * 到点了吗？到了就做一场梦。返回 null 表示这次没有合适的内容（不会有记录）。
     * 失败会记一条 error 的梦，但不会推进覆盖进度，下一次还会再试。
     */
    suspend fun runIfDue(
        context: Context,
        assistantId: Uuid,
        force: Boolean = false,
    ): Result<DreamRun?> = mutex.withLock {
        val state = DreamStore.load(context, assistantId)
        val auto = state.auto
        if (!force && !auto.enabled) return@withLock Result.success(null)

        val settings = settingsStore.settingsFlow.value
        val assistant = settings.getAssistantById(assistantId)
            ?: return@withLock Result.failure(IllegalStateException("助手不存在，做不了梦。"))
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()

        val lastUpdate = runCatching { conversationRepository.latestUpdateAt(assistant.id) }.getOrNull()
        if (!force && !isDue(auto, state.coveredUntil, lastUpdate, now, zone)) {
            return@withLock Result.success(null)
        }
        if (!force) {
            val today = startOfDay(now, zone)
            val doneToday = state.runs.count { it.at >= today && it.status != "error" }
            if (doneToday >= auto.maxPerDay) return@withLock Result.success(null)
        }
        if (!MemoryCloudClient.isConfigured()) {
            return@withLock Result.failure(IllegalStateException("还没有配置云端记忆，梦写不进去。先到「设置 → 记忆库」里确认一下。"))
        }

        val since = if (state.coveredUntil > 0L) state.coveredUntil else now - 24L * 60 * 60 * 1000
        val model = pickModel(assistant.chatModelId, settings.chatModelId)
            ?: return@withLock Result.failure(IllegalStateException("还没有可用的聊天模型，先到「设置 → 模型」里配好。"))

        // 把这段时间里她和他真正的对话（用户/助手，跳过提示、检查点、空文本）收集起来
        val conversations = runCatching {
            conversationRepository.getRecentConversations(assistant.id, limit = MAX_CONVERSATIONS)
        }.getOrElse { e ->
            return@withLock Result.failure(IllegalStateException("读取对话失败：${e.userMessage()}", e))
        }
        val lines = mutableListOf<Pair<Long, String>>()
        var conversationCount = 0
        conversations.forEach { conversation ->
            val msgs = conversation.currentMessages
                .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
                .filter { !it.isContextCheckpoint && !it.isNoticeOnly }
                .mapNotNull { msg ->
                    val at = runCatching {
                        msg.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
                    }.getOrNull() ?: return@mapNotNull null
                    if (at <= since || at > now) return@mapNotNull null
                    val text = msg.toText().trim()
                    if (text.isEmpty()) return@mapNotNull null
                    val who = if (msg.role == MessageRole.USER) "诉诉" else "先生"
                    at to "$who：${text.take(MAX_MESSAGE_CHARS)}"
                }
            if (msgs.isNotEmpty()) {
                conversationCount++
                lines += msgs
            }
        }
        val ordered = lines.sortedBy { it.first }
        if (ordered.isEmpty()) {
            return@withLock Result.success(null)
        }
        val picked = pickBudget(ordered)
        val transcript = picked.joinToString("\n") { (at, text) ->
            "[${DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochMilli(at).atZone(zone))}] $text"
        }

        val prompt = SYSTEM_PROMPT
            .replace("N 条", "${auto.maxEntries} 条")
            .replace("M 字", "${auto.maxChars} 字")
        val raw = try {
            generate(model, prompt, transcript)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val run = DreamRun(
                status = "error",
                fromAt = since,
                toAt = now,
                messageCount = picked.size,
                conversationCount = conversationCount,
                note = "模型调用失败：${e.userMessage()}",
            )
            DreamStore.addRun(context, assistantId, run)
            return@withLock Result.failure(IllegalStateException(run.note, e))
        }

        val markCount = raw.windowed(MARKER.length).count { it == MARKER }
        if (raw.contains("这次没记") && markCount == 0) {
            val run = DreamRun(
                status = "nothing",
                fromAt = since,
                toAt = now,
                messageCount = picked.size,
                conversationCount = conversationCount,
                note = "这次没有值得记下的新东西，梦什么都没写。",
            )
            DreamStore.addRun(context, assistantId, run)
            return@withLock Result.success(run)
        }

        val entriesText = parseEntries(raw).take(auto.maxEntries)
        if (entriesText.isEmpty()) {
            val run = DreamRun(
                status = "error",
                fromAt = since,
                toAt = now,
                messageCount = picked.size,
                conversationCount = conversationCount,
                note = "模型没有按约定格式写「${MARKER}…」，这次梦没写成。",
            )
            DreamStore.addRun(context, assistantId, run)
            return@withLock Result.failure(IllegalStateException(run.note))
        }

        val items = mutableListOf<DreamItem>()
        var written = 0
        try {
            entriesText.forEach { rawEntry ->
                // 截到上限，尽量停在句号/句末标点
                val text = trimEntry(rawEntry, auto.maxChars)
                if (text.isEmpty()) return@forEach
                if (isDuplicate(text, CloudMemoryIdentity.memoryCharacterFor(assistant))) {
                    items += DreamItem(
                        text = text,
                        accepted = true,
                        skipped = true,
                        error = "和已有记忆太像，没重复写。",
                    )
                    return@forEach
                }
                if (auto.collectMode == "candidate") {
                    items += DreamItem(text = text, accepted = false)
                } else {
                    val id = MemoryCloudClient.write(
                        content = text,
                        layer = "dream",
                        title = "梦 · ${DateTimeFormatter.ofPattern("M月d日").format(Instant.ofEpochMilli(now).atZone(zone))}",
                        tags = listOf("梦"),
                        importance = 3,
                        happenedAt = DateTimeFormatter.ofPattern("yyyy-MM-dd").format(Instant.ofEpochMilli(now).atZone(zone)),
                        source = "dream",
                        character = CloudMemoryIdentity.memoryCharacterFor(assistant),
                    )
                    items += DreamItem(text = text, memoryId = id, accepted = true)
                    written++
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val run = DreamRun(
                status = "error",
                fromAt = since,
                toAt = now,
                messageCount = picked.size,
                conversationCount = conversationCount,
                entries = items,
                note = "写记忆失败：${e.userMessage()}",
            )
            DreamStore.addRun(context, assistantId, run)
            return@withLock Result.failure(IllegalStateException(run.note, e))
        }

        if (items.isEmpty()) {
            val run = DreamRun(
                status = "nothing",
                fromAt = since,
                toAt = now,
                messageCount = picked.size,
                conversationCount = conversationCount,
                note = "写出来的东西和已有记忆太像，这场梦没记新的。",
            )
            DreamStore.addRun(context, assistantId, run)
            return@withLock Result.success(run)
        }

        val run = DreamRun(
            status = "ok",
            fromAt = since,
            toAt = now,
            messageCount = picked.size,
            conversationCount = conversationCount,
            entries = items,
            note = if (auto.collectMode == "candidate") {
                "写进了候选，等诉诉看过再收进记忆库。"
            } else {
                "写进记忆 $written 条。"
            },
        )
        DreamStore.addRun(context, assistantId, run)
        Result.success(run)
    }

    /** 把一条候选收进云端记忆库，返回写入后的 id。 */
    suspend fun acceptItem(context: Context, assistantId: Uuid, runId: String, index: Int): Result<DreamItem> {
        val state = DreamStore.load(context, assistantId)
        val run = state.runs.firstOrNull { it.id == runId }
            ?: return Result.failure(IllegalStateException("找不到这场梦，可能已经删了。"))
        val item = run.entries.getOrNull(index)
            ?: return Result.failure(IllegalStateException("找不到这一条梦。"))
        if (item.skipped) return Result.failure(IllegalStateException("这一条已经跳过了。"))
        if (item.accepted && item.memoryId != null) return Result.success(item)
        val settings = settingsStore.settingsFlow.value
        val assistant = settings.getAssistantById(assistantId)
            ?: return Result.failure(IllegalStateException("助手不存在，没法写入记忆。"))
        val zone = ZoneId.systemDefault()
        return try {
            val id = MemoryCloudClient.write(
                content = item.text,
                layer = "dream",
                title = "梦 · ${DateTimeFormatter.ofPattern("M月d日").format(Instant.ofEpochMilli(run.at).atZone(zone))}",
                tags = listOf("梦"),
                importance = 3,
                happenedAt = DateTimeFormatter.ofPattern("yyyy-MM-dd").format(Instant.ofEpochMilli(run.at).atZone(zone)),
                source = "dream",
                character = CloudMemoryIdentity.memoryCharacterFor(assistant),
            )
            val updated = item.copy(accepted = true, memoryId = id, error = "")
            DreamStore.updateRun(context, assistantId, run.copy(entries = run.entries.toMutableList().also { it[index] = updated }))
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("收进记忆失败：${e.userMessage()}", e))
        }
    }

    /** 候选先跳过，不改云端。 */
    suspend fun skipItem(context: Context, assistantId: Uuid, runId: String, index: Int): Result<DreamItem> {
        val run = DreamStore.load(context, assistantId).runs.firstOrNull { it.id == runId }
            ?: return Result.failure(IllegalStateException("找不到这场梦，可能已经删了。"))
        val item = run.entries.getOrNull(index)
            ?: return Result.failure(IllegalStateException("找不到这一条梦。"))
        val updated = item.copy(accepted = false, skipped = true)
        DreamStore.updateRun(context, assistantId, run.copy(entries = run.entries.toMutableList().also { it[index] = updated }))
        return Result.success(updated)
    }

    /** 把一条已经写进云端记忆库的梦删掉（软删），并把记录标成已删。 */
    suspend fun deleteItem(context: Context, assistantId: Uuid, runId: String, index: Int): Result<DreamItem> {
        val run = DreamStore.load(context, assistantId).runs.firstOrNull { it.id == runId }
            ?: return Result.failure(IllegalStateException("找不到这场梦，可能已经删了。"))
        val item = run.entries.getOrNull(index)
            ?: return Result.failure(IllegalStateException("找不到这一条梦。"))
        val memoryId = item.memoryId
            ?: return Result.failure(IllegalStateException("这一条还没进记忆库，没法删。"))
        return try {
            val ok = MemoryCloudClient.delete(memoryId, reason = "诉诉删掉了这场梦", character = CloudMemoryIdentity.scopeFor(assistantId))
            if (!ok) return Result.failure(IllegalStateException("云端没有删掉，可能已经删过了。"))
            val updated = item.copy(
                accepted = false,
                memoryId = null,
                error = "已从记忆库删除。",
            )
            DreamStore.updateRun(context, assistantId, run.copy(entries = run.entries.toMutableList().also { it[index] = updated }))
            Result.success(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException("删记忆失败：${e.userMessage()}", e))
        }
    }

    private fun isDue(
        auto: DreamAutoSettings,
        coveredUntil: Long,
        lastUpdate: Long?,
        now: Long,
        zone: ZoneId,
    ): Boolean {
        if (lastUpdate == null) return false
        return if (auto.schedule == "quiet") {
            lastUpdate > coveredUntil && now - lastUpdate >= auto.quietMinutes * 60_000L
        } else {
            val slot = latestSlot(auto.dailyAt, now, zone)
            slot in (coveredUntil + 1)..now
        }
    }

    /** 最近一个已经过去的 dailyAt 时刻（今天还没到就用昨天的）。 */
    private fun latestSlot(dailyAt: String, now: Long, zone: ZoneId): Long {
        val parts = dailyAt.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 23
        val minute = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 30
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        var slot = today.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        if (slot > now) {
            slot = today.minusDays(1).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        }
        return slot
    }

    private fun startOfDay(now: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    private fun pickModel(assistantModelId: Uuid?, globalModelId: Uuid?): Model? {
        val settings = settingsStore.settingsFlow.value
        return settings.findModelById(assistantModelId, globalModelId)
            ?: runCatching { settings.getCurrentChatModel() }.getOrNull()
            ?: settings.providers.firstNotNullOfOrNull { provider -> provider.models.firstOrNull() }
    }

    private suspend fun generate(model: Model, systemPrompt: String, transcript: String): String {
        val settings = settingsStore.settingsFlow.value
        val providerSetting = model.findProvider(settings.providers)
            ?: throw IllegalStateException("找不到模型「${model.displayName.ifBlank { model.modelId }}」所属的供应商")
        val raw = providerManager.getProviderByType(providerSetting)
            .generateText(
                providerSetting = providerSetting,
                messages = listOf(
                    UIMessage.system(systemPrompt),
                    UIMessage.user("下面是最近的对话：\n\n$transcript"),
                ),
                params = backgroundTextGenerationParams(
                    model = model,
                    sessionId = Uuid.random(),
                    reasoningLevel = ReasoningLevel.OFF,
                ),
            )
            .message
            .toText()
            .trim()
        if (raw.isBlank()) throw IllegalStateException("模型没有返回内容")
        return raw
    }

    /** 从末尾往前取，总字数不超过上限，保持时间顺序。 */
    private fun pickBudget(ordered: List<Pair<Long, String>>): List<Pair<Long, String>> {
        val picked = mutableListOf<Pair<Long, String>>()
        var total = 0
        for (i in ordered.indices.reversed()) {
            val line = ordered[i]
            if (picked.size >= MAX_MESSAGES) break
            if (total + line.second.length > MAX_TOTAL_CHARS && picked.isNotEmpty()) break
            picked += line
            total += line.second.length
        }
        return picked.reversed()
    }

    /** 按「【梦】」标记拆成若干段，每段去掉标记后 trim。 */
    private fun parseEntries(raw: String): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var started = false
        raw.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith(MARKER)) {
                if (started) {
                    val text = sb.toString().trim()
                    if (text.isNotEmpty()) result += text
                }
                started = true
                sb.clear()
                sb.append(trimmed.removePrefix(MARKER).trim())
            } else if (started) {
                if (trimmed.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(trimmed)
                }
            }
        }
        if (started) {
            val text = sb.toString().trim()
            if (text.isNotEmpty()) result += text
        }
        return result
    }

    private fun trimEntry(raw: String, maxChars: Int): String {
        val text = raw.trim().trim('「', '」', '"', '“', '”').trim()
        if (text.length <= maxChars) return text
        val cut = text.take(maxChars)
        val lastStop = cut.indices.lastOrNull { cut[it] in "。！？!?…" }
        return if (lastStop != null && lastStop >= maxChars / 2) cut.substring(0, lastStop + 1) else cut
    }

    /** 和已有云端记忆太像就不重复写（按去标点后的二字片段算 Jaccard）。 */
    private suspend fun isDuplicate(text: String, character: String): Boolean {
        val existing = MemoryCloudClient.search(q = text.take(200), k = 8, character = character)
        val mine = bigrams(text)
        if (mine.isEmpty()) return false
        return existing.any { mem ->
            val other = bigrams(mem.content)
            if (other.isEmpty()) return@any false
            val inter = mine.count { it in other }
            val union = mine.size + other.size - inter
            union > 0 && inter.toDouble() / union >= DEDUPE_THRESHOLD
        }
    }

    private fun bigrams(text: String): Set<String> {
        val clean = text.filter { it.isLetterOrDigit() }.lowercase()
        if (clean.length < 2) return emptySet()
        return clean.windowed(2).toSet()
    }

    private fun Throwable.userMessage(): String =
        message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
