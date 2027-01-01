package me.rerere.rikkahub.data.garden

import android.content.Context
import android.database.sqlite.SQLiteBlobTooBigException
import android.util.Log
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.UsageSource
import me.rerere.rikkahub.data.ai.UsageTag
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.privacy.PrivacyStore
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.coroutines.coroutineContext

private const val TAG = "DiaryOrganizer"

/** 整理时读到的一条来源消息（只含当天、当前分支、非空文字）。 */
data class DiarySourceMessage(
    val messageId: String,
    val conversationId: String,
    val conversationTitle: String,
    val role: MessageRole,
    val text: String,
    /** 本地时间 ISO 字符串，例如 2026-12-27T10:30；排序与展示用。 */
    val createdAt: String,
)

/** 整理时可以作为参考的既有日记（已排除私密、时间锁未到、不参与回忆的）。 */
data class DiarySourceDiary(
    val id: String,
    val title: String,
    val body: String,
    val author: String,
)

/**
 * 某一天的整理来源快照。
 * 消息只来自非私密会话；diaries 只含非私密、已解锁、未标「不参与回忆」的当天日记。
 */
data class DiarySourceSnapshot(
    val date: LocalDate,
    val messages: List<DiarySourceMessage>,
    val diaries: List<DiarySourceDiary>,
    /** 当天有消息、但会话被标为私密而整体跳过的会话数。 */
    val skippedPrivateConversations: Int = 0,
    /** 当天日记里，因标了私密而跳过的篇数。 */
    val skippedPrivateDiaries: Int = 0,
    /** 当天日记里，因时间锁未到而跳过的篇数。 */
    val skippedLockedDiaries: Int = 0,
    /** 当天日记里，因「不参与回忆」而跳过的篇数。 */
    val skippedExcludedDiaries: Int = 0,
) {
    val conversationCount: Int get() = messages.map { it.conversationId }.distinct().size

    /** 至少有聊天可读，才能整理出日记；只有旧日记不算。 */
    val canGenerate: Boolean get() = messages.isNotEmpty()

    val skippedTotal: Int
        get() = skippedPrivateConversations + skippedPrivateDiaries + skippedLockedDiaries + skippedExcludedDiaries
}

data class DiaryProgress(
    val stage: Stage,
    val callIndex: Int,
    val totalCalls: Int,
    val chunkIndex: Int = 0,
    val chunkCount: Int = 0,
) {
    enum class Stage { CHUNK_SUMMARY, FINAL }
}

data class GeneratedDiary(
    val title: String,
    val body: String,
    val targetDate: String,
    val batchId: String,
    val generatedAt: Long,
    val modelId: String,
    val modelName: String,
    val chunkCount: Int,
    val callCount: Int,
    val messageCount: Int,
    val conversationCount: Int,
    val sourceConversations: List<DiarySourceConversation>,
    val sourceMessageIds: List<String>,
    val referencedDiaryIds: List<String>,
    val focusDiaryId: String,
    /** true = 成文前被取消/失败，只保留了分段小结草稿（可继续编辑并保存）。 */
    val partial: Boolean = false,
) {
    fun toMeta(): DiaryGenerationMeta = DiaryGenerationMeta(
        batchId = batchId,
        targetDate = targetDate,
        generatedAt = generatedAt,
        modelId = modelId,
        modelName = modelName,
        messageCount = messageCount,
        conversationCount = conversationCount,
        sourceConversations = sourceConversations,
        sourceMessageIds = sourceMessageIds,
        referencedDiaryIds = referencedDiaryIds,
        chunkCount = chunkCount,
        callCount = callCount,
        focusDiaryId = focusDiaryId,
        partial = partial,
    )
}

/** 带用户可读说明的整理失败；[partial] 是失败前已经拿到的分段小结（可能为空）。 */
class DiaryGenerationException(
    val userMessage: String,
    val partial: String = "",
) : Exception(userMessage)

/**
 * 后花园「管理这一天 / 整理今天」的本地整理管线。
 *
 * - 纯用户触发：本文件没有任何定时器、后台任务或启动时调用；
 * - 只读本地聊天库与本地 garden 存档，不调用云记忆写入；
 * - 模型未配置 / 调用失败 / 返回空正文都会抛出明确错误，不落库；
 * - 每次成功整理生成一篇新的 DIARY，调用方预览确认后才 [GardenStore.addDiary]。
 */
object DiaryOrganizer {
    /** 每个分段送给模型的大致字符上限。 */
    internal const val MAX_CHUNK_CHARS = 6_000
    private const val MAX_MESSAGE_CHARS = 1_800
    private const val MAX_REFERENCE_BLOCK_CHARS = 6_000
    private const val MAX_REFERENCE_DIARY_CHARS = 1_800
    private const val MAX_FOCUS_DIARY_CHARS = 5_000
    private const val MAX_TITLE_CHARS = 40
    private const val PAGE_SIZE = 64

    /**
     * 读取某一天的整理来源。必须在协程里调用；会检查取消。
     * 私密会话在解码消息前就跳过，私密/锁定/不参与回忆的日记不会进入 diaries。
     */
    suspend fun collectSources(
        context: Context,
        assistantId: Uuid,
        messageNodeDAO: MessageNodeDAO,
        conversationDAO: ConversationDAO,
        date: LocalDate,
        now: Long = System.currentTimeMillis(),
    ): DiarySourceSnapshot = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val privacy = PrivacyStore.load(context)
        val datePrefix = date.toString()
        val nowMinute = Instant.ofEpochMilli(now)
            .atZone(ZoneId.systemDefault())
            .toLocalDateTime()
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))

        // 与「那年今日」相同的粗筛：messages JSON 里 createdAt 的日期片段。
        val pattern = "%\"createdAt\":\"${datePrefix}T%"
        val rawMessages = ArrayList<RawSourceMessage>()
        val skippedPrivateConversations = HashSet<String>()
        val seenMessageIds = HashSet<String>()

        var offset = 0
        while (true) {
            coroutineContext.ensureActive()
            val page = try {
                messageNodeDAO.getNodesContaining(pattern, PAGE_SIZE, offset)
            } catch (e: SQLiteBlobTooBigException) {
                Log.w(TAG, "整理 $datePrefix：有一页消息过大，跳过该页")
                offset += PAGE_SIZE
                continue
            }
            if (page.isEmpty()) break
            for (node in page) {
                coroutineContext.ensureActive()
                if (privacy.privateChatIds.contains(node.conversationId)) {
                    skippedPrivateConversations.add(node.conversationId)
                    continue
                }
                // ELO-002：整理「今天」只读目标助手自己的会话，不混入其他助手的聊天。
                val owner = runCatching { conversationDAO.getConversationById(node.conversationId)?.assistantId }.getOrNull()
                if (owner != assistantId) continue
                val messages = runCatching {
                    JsonInstant.decodeFromString<List<UIMessage>>(node.messages)
                }.getOrNull() ?: continue
                // 只取当前选中的分支，重新生成留下的旧分支不算。
                val selected = messages.getOrNull(node.selectIndex) ?: continue
                if (selected.isContextCheckpoint) continue
                if (selected.role != MessageRole.USER && selected.role != MessageRole.ASSISTANT) continue
                val createdAt = selected.createdAt.toString()
                if (!createdAt.startsWith(datePrefix)) continue
                // 今天只整理已经发生过的消息；同一天里晚于当前时刻的不算。
                if (createdAt.take(16) > nowMinute) continue
                val text = selected.toText().trim()
                if (text.isEmpty()) continue
                val messageId = selected.id.toString()
                if (!seenMessageIds.add(messageId)) continue
                rawMessages += RawSourceMessage(
                    messageId = messageId,
                    conversationId = node.conversationId,
                    role = selected.role,
                    text = text,
                    createdAt = createdAt,
                )
            }
            offset += page.size
        }

        // 会话标题只用于界面展示与来源记录；查不到就记「未命名会话」。
        val titles = HashMap<String, String>()
        rawMessages.map { it.conversationId }.distinct().forEach { conversationId ->
            coroutineContext.ensureActive()
            titles[conversationId] = runCatching {
                conversationDAO.getConversationById(conversationId)?.title?.trim().orEmpty()
            }.getOrDefault("").ifBlank { "未命名会话" }
        }

        val messages = rawMessages
            .map {
                DiarySourceMessage(
                    messageId = it.messageId,
                    conversationId = it.conversationId,
                    conversationTitle = titles[it.conversationId] ?: "未命名会话",
                    role = it.role,
                    text = it.text,
                    createdAt = it.createdAt,
                )
            }
            .sortedWith(compareBy({ it.createdAt }, { it.conversationId }, { it.messageId }))

        var skippedPrivateDiaries = 0
        var skippedLockedDiaries = 0
        var skippedExcludedDiaries = 0
        val diaries = ArrayList<DiarySourceDiary>()
        // ofKind 已排除软删（待恢复）的条目。
        GardenStore.ofKind(context, assistantId, GardenKind.DIARY)
            .filter { it.dayKey() == datePrefix }
            .forEach { entry ->
                when {
                    PrivacyStore.isPrivateGarden(privacy, entry.id) -> skippedPrivateDiaries++
                    entry.isLocked(now) -> skippedLockedDiaries++
                    entry.recallExcluded -> skippedExcludedDiaries++
                    entry.body.isBlank() -> Unit
                    else -> diaries += DiarySourceDiary(
                        id = entry.id,
                        title = entry.title,
                        body = entry.body,
                        author = entry.author,
                    )
                }
            }

        DiarySourceSnapshot(
            date = date,
            messages = messages,
            diaries = diaries,
            skippedPrivateConversations = skippedPrivateConversations.size,
            skippedPrivateDiaries = skippedPrivateDiaries,
            skippedLockedDiaries = skippedLockedDiaries,
            skippedExcludedDiaries = skippedExcludedDiaries,
        )
    }

    /**
     * 生成一篇待审日记草稿。
     *
     * @param onProgress 每次模型调用前回调，用于界面显示进度与停止按钮。
     * @param onPartialDraft 每完成一段摘要后回调当前已拿到的分段小结（[GeneratedDiary.partial] = true，
     *   带完整来源信息与批次）；取消/失败时界面把它保留成可编辑、可保存的草稿。
     * @throws DiaryGenerationException 未配置模型、调用失败、空输出；[DiaryGenerationException.partial] 带已得小结。
     * @throws CancellationException 用户主动停止或界面销毁导致协程取消。
     */
    suspend fun generate(
        settings: Settings,
        assistantId: Uuid,
        providerManager: ProviderManager,
        usageRecorder: UsageRecorder,
        snapshot: DiarySourceSnapshot,
        focusDiaryId: String? = null,
        onProgress: (DiaryProgress) -> Unit = {},
        onPartialDraft: (GeneratedDiary) -> Unit = {},
    ): GeneratedDiary {
        val assistant = settings.getAssistantById(assistantId)
            ?: throw DiaryGenerationException("助手不存在，不能整理日记。")
        val assistantName = assistant.name.trim().ifBlank { "未命名助手" }
        val chunks = buildChunkPrompts(snapshot, assistantName)
        if (chunks.isEmpty()) {
            throw DiaryGenerationException("这一天没有可整理的聊天记录，先不写日记。")
        }
        val model = settings.getAssistantById(assistantId)?.chatModelId?.let { settings.findModelById(it, settings.chatModelId) }
            ?: settings.getCurrentChatModel()
            ?: throw DiaryGenerationException("还没有可用的聊天模型，请先到设置里选一个模型，再回来整理。")
        val provider = model.findProvider(settings.providers)
            ?: throw DiaryGenerationException("找不到当前聊天模型所属的供应商配置，请到设置里检查一下。")
        val batchId = UUID.randomUUID().toString()
        val totalCalls = chunks.size + 1
        val summaries = ArrayList<String>(chunks.size)
        val modelName = model.displayName.trim().ifBlank { model.modelId }

        // 来源与参考在分块之前算好：分段小结草稿也要能带上完整的来路。
        val focusDiary = focusDiaryId?.let { id -> snapshot.diaries.firstOrNull { it.id == id } }
        val referenceCandidates = snapshot.diaries.filter { it.id != focusDiary?.id }
        val (referenceBlock, usedReferenceIds) = buildReferenceBlock(referenceCandidates)
        val focusBlock = focusDiary?.let { buildFocusBlock(it) }.orEmpty()
        val referencedDiaryIds = buildList {
            focusDiary?.let { add(it.id) }
            addAll(usedReferenceIds)
        }
        val conversations = snapshot.messages
            .groupBy { it.conversationId }
            .map { (conversationId, list) ->
                DiarySourceConversation(
                    conversationId = conversationId,
                    title = list.first().conversationTitle,
                    messageCount = list.size,
                )
            }
            .sortedByDescending { it.messageCount }

        fun partialText(): String = summaries.joinToString("\n\n")

        fun partialDraft(): GeneratedDiary = GeneratedDiary(
            title = fallbackTitle(snapshot.date),
            body = partialText(),
            targetDate = snapshot.date.toString(),
            batchId = batchId,
            generatedAt = System.currentTimeMillis(),
            modelId = model.modelId,
            modelName = modelName,
            chunkCount = summaries.size,
            callCount = summaries.size,
            messageCount = snapshot.messages.size,
            conversationCount = conversations.size,
            sourceConversations = conversations,
            sourceMessageIds = snapshot.messages.map { it.messageId },
            referencedDiaryIds = referencedDiaryIds,
            focusDiaryId = focusDiary?.id.orEmpty(),
            partial = true,
        )

        // 第一遍：逐段把聊天压缩成可信的小结，保留时间线、事实、原话和情绪。
        for ((index, chunk) in chunks.withIndex()) {
            onProgress(
                DiaryProgress(
                    stage = DiaryProgress.Stage.CHUNK_SUMMARY,
                    callIndex = index + 1,
                    totalCalls = totalCalls,
                    chunkIndex = index + 1,
                    chunkCount = chunks.size,
                ),
            )
            val prompt = buildChunkSummaryPrompt(
                date = snapshot.date,
                chunk = chunk,
                index = index + 1,
                total = chunks.size,
                assistantName = assistantName,
            )
            val raw = try {
                callModel(
                    settings = settings,
                    providerManager = providerManager,
                    usageRecorder = usageRecorder,
                    assistantId = assistant.id,
                    model = model,
                    prompt = prompt,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                throw DiaryGenerationException(
                    "整理第 ${index + 1}/${chunks.size} 段聊天时模型调用失败：${friendlyModelError(t)}",
                    partialText(),
                )
            }
            val summary = raw.trim()
            if (summary.isBlank()) {
                throw DiaryGenerationException(
                    "模型在第 ${index + 1}/${chunks.size} 段返回了空内容，这次没有写成日记。",
                    partialText(),
                )
            }
            summaries += summary
            onPartialDraft(partialDraft())
        }

        // 第二遍：把分段小结与可参考的旧日记合成一篇完整的日记草稿。
        onProgress(
            DiaryProgress(
                stage = DiaryProgress.Stage.FINAL,
                callIndex = totalCalls,
                totalCalls = totalCalls,
                chunkIndex = chunks.size,
                chunkCount = chunks.size,
            ),
        )
        val finalPrompt = buildFinalDiaryPrompt(
            date = snapshot.date,
            summaries = summaries,
            referenceBlock = referenceBlock,
            focusBlock = focusBlock,
            assistantName = assistantName,
        )
        val finalRaw = try {
            callModel(
                settings = settings,
                providerManager = providerManager,
                usageRecorder = usageRecorder,
                assistantId = assistant.id,
                model = model,
                prompt = finalPrompt,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw DiaryGenerationException(
                "把这一天写成日记时模型调用失败：${friendlyModelError(t)}",
                partialText(),
            )
        }
        val parsed = parseDiaryOutput(finalRaw, snapshot.date)
            ?: throw DiaryGenerationException(
                "模型这次没有写出日记正文，所以不会生成空日记。可以重试一次。",
                partialText(),
            )

        return GeneratedDiary(
            title = parsed.first,
            body = parsed.second,
            targetDate = snapshot.date.toString(),
            batchId = batchId,
            generatedAt = System.currentTimeMillis(),
            modelId = model.modelId,
            modelName = modelName,
            chunkCount = chunks.size,
            callCount = totalCalls,
            messageCount = snapshot.messages.size,
            conversationCount = conversations.size,
            sourceConversations = conversations,
            sourceMessageIds = snapshot.messages.map { it.messageId },
            referencedDiaryIds = referencedDiaryIds,
            focusDiaryId = focusDiary?.id.orEmpty(),
            partial = false,
        )
    }

    // ---------------- 模型调用 ----------------

    private suspend fun callModel(
        settings: Settings,
        providerManager: ProviderManager,
        usageRecorder: UsageRecorder,
        assistantId: Uuid,
        model: me.rerere.ai.provider.Model,
        prompt: String,
    ): String {
        val provider = model.findProvider(settings.providers)
            ?: throw DiaryGenerationException("找不到当前聊天模型所属的供应商配置，请到设置里检查一下。")
        val providerHandler = usageRecorder.wrap(
            providerManager.getProviderByType(provider),
            UsageTag(source = UsageSource.CHAT, assistantId = assistantId),
        )
        val result = withContext(Dispatchers.IO) {
            providerHandler.generateText(
                providerSetting = provider,
                messages = listOf(UIMessage.user(prompt)),
                params = backgroundTextGenerationParams(model, Uuid.random()),
            )
        }
        return result.message.toText().trim()
    }

    // ---------------- 提示词与解析（纯函数，便于静态核对） ----------------

    internal fun fallbackTitle(date: LocalDate): String =
        "${date.monthValue}月${date.dayOfMonth}日的日记"

    private fun dateLabel(date: LocalDate): String =
        "${date.year}年${date.monthValue}月${date.dayOfMonth}日"

    /**
     * 把当天的消息切成若干段，每段尽量不超过 [MAX_CHUNK_CHARS] 字符。
     * 单条超长消息先截到 [MAX_MESSAGE_CHARS]，并明确标「后略」。
     */
    internal fun buildChunkPrompts(snapshot: DiarySourceSnapshot, assistantName: String): List<String> {
        val chunks = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotBlank()) {
                chunks += current.toString().trimEnd()
                current.clear()
            }
        }
        for (message in snapshot.messages) {
            val speaker = if (message.role == MessageRole.USER) "她" else assistantName
            val time = message.createdAt.drop(11).take(5).ifBlank { "--:--" }
            val original = message.text.trim()
            val shortened = if (original.length > MAX_MESSAGE_CHARS) {
                original.take(MAX_MESSAGE_CHARS) + "…（后略）"
            } else {
                original
            }
            val line = "[$time] $speaker：$shortened"
            if (current.isNotEmpty() && current.length + line.length + 1 > MAX_CHUNK_CHARS) flush()
            if (current.isNotEmpty()) current.append('\n')
            current.append(line)
            if (current.length >= MAX_CHUNK_CHARS) flush()
        }
        flush()
        return chunks
    }

    internal fun buildChunkSummaryPrompt(
        date: LocalDate,
        chunk: String,
        index: Int,
        total: Int,
        assistantName: String,
    ): String = buildString {
        append("你是「$assistantName」。下面是你和「她」在 ${dateLabel(date)} 的聊天记录，")
        append("这是第 $index/$total 段（共 $total 段）。\n")
        append("请先把这一段做成一份给「之后写日记」用的要点小结，不要直接写成日记成稿。\n")
        append("要求：\n")
        append("1. 只依据这段记录，不编造没出现的事件、时间、地点或感受；记录里没有的就略过。\n")
        append("2. 按时间顺序保留发生了什么、她说了什么、你怎么回应；关键原话用引号保留。\n")
        append("3. 留意她的情绪变化、在意的小事、你们之间的约定、玩笑、称呼、礼物或计划。\n")
        append("4. 用第三人称客观整理（她/他），不要改成第一人称；用中文，300～600 字。\n")
        append("5. 不要输出标题，不要写“以下是小结”之类的开场白，直接给要点。\n\n")
        append("【聊天记录｜${dateLabel(date)}｜第 $index/$total 段】\n")
        append(chunk)
    }

    /** 参考日记块：按顺序装到字符上限；返回实际用到的日记 id，避免来源记录虚报。 */
    internal fun buildReferenceBlock(diaries: List<DiarySourceDiary>): Pair<String, List<String>> {
        if (diaries.isEmpty()) return "" to emptyList()
        val used = ArrayList<String>()
        val text = StringBuilder()
        for (diary in diaries) {
            val title = diary.title.trim().ifBlank { "未命名日记" }
            val body = diary.body.trim().let {
                if (it.length > MAX_REFERENCE_DIARY_CHARS) it.take(MAX_REFERENCE_DIARY_CHARS) + "…（后略）" else it
            }
            val piece = buildString {
                append("《$title》\n")
                append(body)
                append("\n\n")
            }
            if (text.length + piece.length > MAX_REFERENCE_BLOCK_CHARS) break
            text.append(piece)
            used += diary.id
        }
        if (text.isBlank()) return "" to emptyList()
        return buildString {
            append("【可以参照的已有日记】\n")
            append("下面这些是这一天已经存在的日记，只用于衔接记忆与口吻参考；不要照抄，不要被旧稿的措辞绑住，也不要在正文里提到“参考日记”。\n\n")
            append(text.toString().trimEnd())
        } to used
    }

    internal fun buildFocusBlock(focus: DiarySourceDiary): String {
        val title = focus.title.trim().ifBlank { "未命名旧稿" }
        val body = focus.body.trim().let {
            if (it.length > MAX_FOCUS_DIARY_CHARS) it.take(MAX_FOCUS_DIARY_CHARS) + "…（后略）" else it
        }
        return buildString {
            append("【这次要重新整理的旧稿】\n")
            append("这次是在重新整理旧稿《$title》。请以旧稿为参照，再结合原聊天记录把它重新写一遍：让它更完整、更准确、更自然，但不要照抄，也不要把旧稿里的偏差当成事实。\n\n")
            append(body)
        }
    }

    internal fun buildFinalDiaryPrompt(
        date: LocalDate,
        summaries: List<String>,
        referenceBlock: String,
        focusBlock: String,
        assistantName: String,
    ): String = buildString {
        append("你是「$assistantName」。请根据下面 ${dateLabel(date)} 的分段小结（它们来自当天你和「她」的真实聊天），")
        append("替「她」写一篇回看这一天的中文日记。\n\n")
        append("写作要求：\n")
        append("1. 只依据材料，不编造材料里没有的事件、原话、地点或承诺。不确定的细节就不写具体。\n")
        append("2. 用「我」作为「她」的第一人称来写这一天的经历与心情；可以自然地对「你」（$assistantName）说话，保留你们平时的称呼与语气。\n")
        append("3. 留住具体的东西：做过什么、聊到了什么、她的情绪转弯、你们之间的小约定/玩笑/礼物/计划，以及当天的时间线索。\n")
        append("4. 这是一篇日记，不是聊天记录，也不是要点清单：要有连贯的叙述和自己的感受，600～1200 字；不要写成流水账。\n")
        append("5. 不要提到“聊天记录”“摘要”“参考日记”“模型”等来源字样；不要编造系统说明。\n")
        append("6. 不要使用 Markdown 标题、加粗或项目符号；正文自然分段。\n")
        if (focusBlock.isNotBlank()) {
            append("7. 这次是重新整理旧稿：保留旧稿里仍然成立的内容，把遗漏的细节补上，把不准确或生硬的地方改写掉。\n")
        }
        append("\n输出格式必须严格是下面两段（“标题：”和“正文：”各占一行开头）：\n")
        append("标题：（8～20 字，带这一天独有的细节，不要用“美好的一天”这类空话）\n")
        append("正文：\n（正文内容）\n\n")
        append("【这一天的分段小结】\n")
        summaries.forEachIndexed { index, summary ->
            append("—— 第 ${index + 1} 段 ——\n")
            append(summary.trim())
            append("\n\n")
        }
        if (focusBlock.isNotBlank()) {
            append(focusBlock)
            append("\n\n")
        }
        if (referenceBlock.isNotBlank()) {
            append(referenceBlock)
            append("\n\n")
        }
        append("请现在开始写这篇日记，只输出“标题：”和“正文：”。")
    }

    private val titleLineRegex = Regex("^(?:标题|题目|Title)\\s*[:：]\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val bodyPrefixRegex = Regex("^(?:正文|内容|Body)\\s*[:：]\\s*(.*)$", RegexOption.IGNORE_CASE)

    /**
     * 解析模型输出的「标题/正文」。正文为空返回 null（调用方据此不生成空日记）。
     * 模型没写标题时用日期兜底；多余的 Markdown 标记、代码围栏会被清掉。
     */
    internal fun parseDiaryOutput(raw: String, date: LocalDate): Pair<String, String>? {
        val lines = raw.lines()
            .map { normalizeOutputLine(it) }
            .filterNot { it.startsWith("```") }
        var title: String? = null
        var titleIndex = -1
        for ((index, line) in lines.withIndex()) {
            val match = titleLineRegex.matchEntire(line)
            if (match != null) {
                title = cleanInlineTitle(match.groupValues[1])
                titleIndex = index
                break
            }
        }
        var bodyLines = if (titleIndex >= 0) lines.drop(titleIndex + 1) else lines
        bodyLines = bodyLines.dropWhile { it.isBlank() }
        val body = if (bodyLines.isEmpty()) {
            ""
        } else {
            val first = bodyPrefixRegex.matchEntire(bodyLines.first())
            if (first != null) {
                (listOf(first.groupValues[1]) + bodyLines.drop(1)).joinToString("\n").trim()
            } else {
                bodyLines.joinToString("\n").trim()
            }
        }
        if (body.isBlank()) return null
        val finalTitle = title?.takeIf { it.isNotBlank() }?.take(MAX_TITLE_CHARS) ?: fallbackTitle(date)
        return finalTitle to body
    }

    private fun normalizeOutputLine(raw: String): String {
        var line = raw.trim()
        line = line.replace(Regex("^#{1,6}\\s*"), "")
        line = line.replace("**", "")
        return line.trim()
    }

    private fun cleanInlineTitle(raw: String): String =
        raw.trim()
            .trim('"', '\'', '“', '”', '‘', '’', '《', '》', '「', '」', '【', '】', '：', ':')
            .trim()
            .take(MAX_TITLE_CHARS)

    /** 把模型/网络异常压成一句可展示的短说明；不把可能出现的密钥片段带到界面上。 */
    internal fun friendlyModelError(t: Throwable): String {
        val raw = t.message?.trim().orEmpty().ifBlank { t::class.simpleName ?: "未知错误" }
        val masked = raw.replace(Regex("sk-[A-Za-z0-9_\\-]{8,}"), "sk-***")
        return masked.take(160)
    }

    private data class RawSourceMessage(
        val messageId: String,
        val conversationId: String,
        val role: MessageRole,
        val text: String,
        val createdAt: String,
    )
}
