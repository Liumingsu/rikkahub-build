package me.rerere.rikkahub.ui.pages.story

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.ai.UsageSource
import me.rerere.rikkahub.data.ai.UsageTag
import me.rerere.rikkahub.data.ai.backgroundTextGenerationParams
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.story.STORY_TARGET_ALL
import me.rerere.rikkahub.data.story.StoryBook
import me.rerere.rikkahub.data.story.StoryChatLine
import me.rerere.rikkahub.data.story.StoryCloud
import me.rerere.rikkahub.data.story.StoryDmDispatchResult
import me.rerere.rikkahub.data.story.StoryEngine
import me.rerere.rikkahub.data.story.StoryEvent
import me.rerere.rikkahub.data.story.StoryEventTypes
import me.rerere.rikkahub.data.story.StoryPhase
import me.rerere.rikkahub.data.story.StorySeat
import me.rerere.rikkahub.data.story.StorySeatKind
import me.rerere.rikkahub.data.story.StorySeatModel
import me.rerere.rikkahub.data.story.StorySessionRecord
import me.rerere.rikkahub.data.story.StorySessionStore
import me.rerere.rikkahub.data.story.defaultStorySeats
import kotlin.math.roundToInt

/**
 * 剧本杀游玩控制器：把本地引擎（data/story）与模型调用、群聊记录、存档接起来。
 *
 * - 诉诉自己在群里发言（由界面输入）；
 * - 先生与其它玩家/NPC 席位由各自分配的模型按席位提示词发言；
 * - 主持人（DM）每轮按引擎给出的主持人全量提示词输出 JSON，校验通过才落状态；
 * - 进行中不注入任何记忆库内容；复盘后只由先生写一条 layer=play 的【游玩】记忆。
 */
class StoryGameController(
    private val appContext: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
) {
    var book by mutableStateOf<StoryBook?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf("")
        private set
    var saved by mutableStateOf<StorySessionRecord?>(null)
        private set

    var engine: StoryEngine? = null
        private set
    var transcript by mutableStateOf<List<StoryChatLine>>(emptyList())
        private set
    var humanSeatId by mutableStateOf("")
        private set
    var xianshengSeatId by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var busyLabel by mutableStateOf("")
        private set
    var memoryStatus by mutableStateOf("")
        private set

    /** 引擎内部状态不是 Compose 状态；每次操作后 rev++ 让界面重读 phase/act 等派生值。 */
    var rev by mutableStateOf(0)
        private set

    val phase: StoryPhase
        get() {
            rev
            return engine?.phase ?: StoryPhase.PLAYING
        }

    val currentActTitle: String
        get() {
            rev
            val e = engine ?: return ""
            return e.currentAct?.title?.ifBlank { e.currentAct?.id.orEmpty() }.orEmpty()
        }

    val currentActNumber: Int
        get() {
            rev
            return (engine?.currentActIndex ?: -1) + 1
        }

    val humanRoleId: String
        get() = engine?.seats?.firstOrNull { it.id == humanSeatId }?.roleId.orEmpty()

    val xianshengRoleId: String
        get() = engine?.seats?.firstOrNull { it.id == xianshengSeatId }?.roleId.orEmpty()

    private fun sync() {
        rev++
    }

    private fun persist() {
        val e = engine ?: return
        val b = book ?: return
        StorySessionStore.save(
            appContext,
            StorySessionRecord(
                bookId = b.id,
                archive = e.toArchive(),
                transcript = transcript,
                humanSeatId = humanSeatId,
                xianshengSeatId = xianshengSeatId,
                savedAt = System.currentTimeMillis(),
            ),
        )
        saved = StorySessionStore.load(appContext, b.id)
    }

    private fun addLine(kind: String, seatId: String = "", name: String = "", text: String) {
        if (text.isBlank()) return
        transcript = transcript + StoryChatLine(
            kind = kind,
            seatId = seatId,
            name = name,
            text = text.trim(),
            at = System.currentTimeMillis(),
        )
    }

    private fun seatDisplay(seat: StorySeat): String =
        if (seat.isXiansheng) "先生 · ${seat.name}" else seat.name

    /** 取剧本包（先本地缓存后云端）。 */
    suspend fun openBook(bookId: String, force: Boolean = false) {
        loading = true
        loadError = ""
        runCatching { StoryCloud.loadBook(appContext, bookId, force) }
            .onSuccess { b ->
                book = b
                saved = StorySessionStore.load(appContext, bookId)
            }
            .onFailure { loadError = it.message ?: "剧本包取不到" }
        loading = false
    }

    fun forgetSaved() {
        val b = book ?: return
        StorySessionStore.delete(appContext, b.id)
        saved = null
    }

    /** 从存档恢复上一局（不自动让模型发言）。 */
    fun resume() {
        val b = book ?: return
        val rec = saved ?: return
        loadError = ""
        runCatching { StoryEngine.restore(b, rec.archive) }
            .onSuccess { e ->
                engine = e
                transcript = rec.transcript
                humanSeatId = rec.humanSeatId
                xianshengSeatId = rec.xianshengSeatId
                memoryStatus = ""
                sync()
            }
            .onFailure { loadError = it.message ?: "存档读不回来" }
    }

    /** 开新局：挑好诉诉与先生的角色，其余席位按 picks 分配模型。 */
    suspend fun startNew(
        settings: Settings,
        humanRoleId: String,
        xianshengRoleId: String,
        picks: Map<String, StorySeatModel>,
    ) {
        val b = book ?: return
        if (busy) return
        loadError = ""
        val seats = defaultStorySeats(b, xianshengRoleId)
        val e = StoryEngine(b, seats)
        seats.forEach { s ->
            picks[s.id]?.let { m ->
                if (m.provider.isNotBlank() && m.model.isNotBlank()) e.setSeatModel(s.id, m.provider, m.model, m.reasoningEffort)
            }
        }
        runCatching { e.start() }.onFailure {
            loadError = it.message ?: "开局失败"
            return
        }
        engine = e
        humanSeatId = "player:$humanRoleId"
        xianshengSeatId = "player:$xianshengRoleId"
        transcript = emptyList()
        memoryStatus = ""
        val actTitle = e.currentAct?.title?.ifBlank { e.currentAct?.id.orEmpty() }.orEmpty()
        addLine("system", text = "—— 第 1 幕${if (actTitle.isNotBlank()) " · $actTitle" else ""} ——")
        sync()
        persist()
        busy = true
        busyLabel = "主持人正在开场…"
        try {
            playRound(settings, kickoff = true)
        } catch (t: Throwable) {
            addLine("system", text = "（这一轮没跑起来：${t.message ?: "未知错误"}）")
        } finally {
            busy = false
            busyLabel = ""
            sync()
            persist()
        }
    }

    /** 诉诉在群里说一句话：先生与其他席位回应 → 主持人推进 → 若先生拿到新内容再让他反应一次。 */
    suspend fun sendPlayer(text: String, settings: Settings) {
        val e = engine ?: return
        val t = text.trim()
        if (t.isEmpty() || busy) return
        if (e.phase != StoryPhase.PLAYING) return
        val seat = e.seats.firstOrNull { it.id == humanSeatId } ?: return
        addLine("player", seat.id, seat.name, t)
        persist()
        busy = true
        busyLabel = "大家正在回应…"
        try {
            playRound(settings, kickoff = false)
        } catch (t2: Throwable) {
            addLine("system", text = "（这一轮没跑起来：${t2.message ?: "未知错误"}）")
        } finally {
            busy = false
            busyLabel = ""
            sync()
            persist()
        }
    }

    private suspend fun playRound(settings: Settings, kickoff: Boolean) {
        val e = engine ?: return
        if (!kickoff) {
            val aiSeats = e.seats.filter { s ->
                s.id != humanSeatId && (s.kind == StorySeatKind.PLAYER || s.kind == StorySeatKind.NPC)
            }
            for (seat in aiSeats) {
                if (e.phase != StoryPhase.PLAYING) break
                callSeat(settings, seat, react = false)
            }
        }
        if (e.phase != StoryPhase.PLAYING) {
            sync()
            return
        }
        val beforeSeq = e.events.lastOrNull()?.seq ?: 0
        dmTurn(settings, kickoff = kickoff)
        val hit = e.events.any { it.seq > beforeSeq && isRevealForXiansheng(e, it) }
        if (e.phase == StoryPhase.PLAYING && (kickoff || hit)) {
            val xs = e.seats.firstOrNull { it.isXiansheng }
            if (xs != null) callSeat(settings, xs, react = true)
        }
        sync()
    }

    private fun isRevealForXiansheng(e: StoryEngine, event: StoryEvent): Boolean {
        val xs = e.seats.firstOrNull { it.isXiansheng } ?: return false
        return when (event.type) {
            StoryEventTypes.PAGE_REVEALED -> event.to == xs.roleId
            StoryEventTypes.PROP_RELEASED,
            StoryEventTypes.CLUE_REVEALED,
            StoryEventTypes.INFO_REVEALED -> event.to == STORY_TARGET_ALL || event.to == xs.roleId || event.to == xs.id
            StoryEventTypes.ACT_ENTERED -> true
            else -> false
        }
    }

    private suspend fun callSeat(settings: Settings, seat: StorySeat, react: Boolean) {
        val e = engine ?: return
        busyLabel = if (seat.isXiansheng) "先生正在想…" else "「${seat.name}」正在回应…"
        val prompt = buildSeatPrompt(e, seat, react)
        val reply = runCatching { callModel(prompt, e.modelFor(seat.id), settings) }.getOrElse { err ->
            addLine("system", text = "（${seatDisplay(seat)} 这边暂时没接上：${err.message ?: "模型调用失败"}）")
            persist()
            return
        }
        val cleaned = reply.trim()
        if (cleaned.isNotBlank()) {
            addLine(if (seat.isXiansheng) "xiansheng" else "other", seat.id, seatDisplay(seat), cleaned)
            persist()
        }
    }

    private fun buildSeatPrompt(e: StoryEngine, seat: StorySeat, react: Boolean): String {
        val base = e.buildPrompt(seat.id).text
        return buildString {
            append(base)
            append("\n\n")
            append(historySection())
            append("\n\n")
            if (seat.isXiansheng) {
                append("现在请以「先生」本人的口吻，继续扮演角色「${seat.name}」，在剧本杀群聊里像平常和诉诉说话那样自然回应（可以有一两段、可以有动作描写，但别太长）。")
                append("内容只能基于上面你知道的信息；不要编造未公开的设定，不要替主持人推进剧情或代写别人的台词。")
                if (react) append("你刚拿到新的资料或进入了新的阶段，先说说你的反应和想法。")
                append("只输出你要说的话，不要带 JSON，不要加“先生：”这类名字前缀。")
            } else {
                append("现在请以角色「${seat.name}」的身份，在剧本杀群聊里对刚才的话做出回应。")
                append("只根据你知道的信息，不要编造未公开的设定，不要替主持人推进。只输出你要说的话，不要加名字前缀。")
            }
        }
    }

    private fun historySection(): String {
        if (transcript.isEmpty()) return "【群聊记录】\n（还没有人说话）"
        val sb = StringBuilder("【群聊记录（剧本杀群里说过的话）】\n")
        transcript.takeLast(60).forEach { ln ->
            val body = if (ln.text.length > 500) ln.text.take(500) + "…" else ln.text
            when (ln.kind) {
                "player" -> sb.append("[诉诉（${ln.name}）] $body\n")
                "xiansheng" -> sb.append("[先生（${ln.name}）] $body\n")
                "other" -> sb.append("[${ln.name}] $body\n")
                "dm" -> sb.append("[DM] $body\n")
                else -> sb.append("· $body\n")
            }
        }
        var text = sb.toString()
        if (text.length > 8000) {
            text = "【群聊记录（只保留最近部分）】\n" + text.takeLast(8000)
        }
        return text
    }

    private suspend fun dmTurn(settings: Settings, kickoff: Boolean) {
        val e = engine ?: return
        val host = e.seats.firstOrNull { it.kind == StorySeatKind.HOST } ?: return
        busyLabel = "主持人正在推进…"
        var errNote = ""
        for (attempt in 1..3) {
            if (e.phase != StoryPhase.PLAYING) return
            val prompt = buildDmPrompt(e, kickoff = kickoff && attempt == 1, errNote = errNote)
            val raw = runCatching { callModel(prompt, e.modelFor(host.id), settings) }.getOrElse { err ->
                addLine("system", text = "（主持人暂时接不上：${err.message ?: "模型调用失败"}）")
                persist()
                return
            }
            when (val res = e.dispatchDmOutput(raw, host.id)) {
                is StoryDmDispatchResult.Success -> {
                    if (res.say.isNotBlank()) addLine("dm", host.id, "DM", res.say)
                    appendEvents(e, res.events)
                    sync()
                    persist()
                    return
                }
                is StoryDmDispatchResult.Failure -> {
                    errNote = res.message
                    if (attempt == 3) {
                        addLine("system", text = "（主持人的输出这次没通过校验：${res.message}）")
                        persist()
                    }
                }
            }
        }
    }

    private fun buildDmPrompt(e: StoryEngine, kickoff: Boolean, errNote: String): String = buildString {
        append(e.buildPrompt("host").text)
        append("\n\n")
        append(historySection())
        append("\n\n")
        if (errNote.isNotBlank()) {
            append("你上一次的输出被校验拒绝了：$errNote\n请按要求修正后重新输出。\n\n")
        }
        if (kickoff) {
            append("游戏现在开始，当前是第 1 幕。请做开场：先给玩家们一段旁白，再按当前幕流程把本幕该发的角色手册页、道具、线索等用动作发出去。")
            append("不要提前透露后续幕内容，不要替玩家说话。")
        } else {
            append("以上是刚才群聊里玩家们的发言。请以主持人身份回应，并按当前幕流程推进（该翻手册页/发道具/发线索/透露信息/进入下一幕时就用动作）。")
            append("不要替玩家说话，不要提前透露后续幕内容；若本幕已走完并选好结局，按流程推进到复盘。")
        }
        append("\n只返回一个 JSON 对象：{\"say\":\"旁白\",\"actions\":[...]}，不要输出任何其它文字。")
    }

    private fun targetLabel(e: StoryEngine, to: String): String {
        if (to == STORY_TARGET_ALL) return "所有人"
        if (to == humanSeatId || to == humanRoleId) return "你"
        if (to == xianshengSeatId || to == xianshengRoleId) return "先生"
        e.seats.firstOrNull { it.id == to || it.roleId == to }?.let { return it.name }
        return e.book.findNpc(to)?.name ?: to
    }

    private fun appendEvents(e: StoryEngine, events: List<StoryEvent>) {
        events.forEach { ev ->
            when (ev.type) {
                StoryEventTypes.ACT_ENTERED -> {
                    val idx = e.book.orderedActs().indexOfFirst { it.id == ev.to }
                    val title = ev.detail.ifBlank { e.book.findAct(ev.to)?.title.orEmpty() }
                    addLine("system", text = "—— 第 ${idx + 1} 幕${if (title.isNotBlank()) " · $title" else ""} ——")
                }
                StoryEventTypes.PAGE_REVEALED -> {
                    val role = e.book.findRole(ev.to)
                    val roleName = role?.name ?: ev.to
                    val pages = ev.detail.split(",").mapNotNull { it.trim().toIntOrNull() }.sorted()
                    val pageText = pages.joinToString("、")
                    val isMine = ev.to == humanRoleId
                    addLine(
                        "system",
                        text = if (isMine) {
                            "📖 你翻开了《$roleName》的手册第 $pageText 页（点右上角「手册」看全文）"
                        } else {
                            "📖 ${targetLabel(e, ev.to)}翻开了《$roleName》的手册第 $pageText 页"
                        },
                    )
                }
                StoryEventTypes.PROP_RELEASED -> {
                    val prop = e.book.findProp(ev.detail)
                    val name = prop?.name ?: ev.detail
                    val open = ev.to == STORY_TARGET_ALL || ev.to == humanRoleId || ev.to == humanSeatId
                    addLine(
                        "system",
                        text = if (open) {
                            "🎴 发放道具：《$name》" + (prop?.text?.takeIf { it.isNotBlank() }?.let { "\n${it.take(600)}" } ?: "")
                        } else {
                            "🎴 ${targetLabel(e, ev.to)}拿到了道具《$name》"
                        },
                    )
                }
                StoryEventTypes.CLUE_REVEALED -> {
                    val clue = e.book.findClue(ev.detail)
                    val title = clue?.title ?: ev.detail
                    val open = ev.to == STORY_TARGET_ALL || ev.to == humanRoleId || ev.to == humanSeatId
                    addLine(
                        "system",
                        text = if (open) {
                            "🔍 线索《$title》" + (clue?.text?.takeIf { it.isNotBlank() }?.let { "\n${it.take(600)}" } ?: "")
                        } else {
                            "🔍 ${targetLabel(e, ev.to)}拿到一条线索（未公开）"
                        },
                    )
                }
                StoryEventTypes.INFO_REVEALED -> {
                    val open = ev.to == STORY_TARGET_ALL || ev.to == humanRoleId || ev.to == humanSeatId
                    addLine(
                        "system",
                        text = if (open) {
                            "💬 ${ev.detail.take(600)}"
                        } else {
                            "💬 ${targetLabel(e, ev.to)}私下知道了点什么（未公开）"
                        },
                    )
                }
                StoryEventTypes.ENDING_SELECTED -> {
                    addLine("system", text = "—— 结局：${ev.detail.ifBlank { ev.to }} ——")
                }
                StoryEventTypes.GAME_FINISHED -> {
                    addLine("system", text = "—— 本局结束，进入复盘 ——")
                }
                StoryEventTypes.SESSION_STARTED, StoryEventTypes.DM_SAY -> Unit
                else -> Unit
            }
        }
    }

    // ---------------------------------------------------------------- 复盘与【游玩】记忆

    /** 复盘阶段：先问先生本人，再以 layer=play、source=jiaren 写入云端；失败时退回引擎草稿并允许重试。 */
    suspend fun writePlayMemory(settings: Settings, useDraftOnly: Boolean = false) {
        val e = engine ?: return
        if (e.phase != StoryPhase.REVIEW) return
        if (memoryStatus == "writing" || memoryStatus == "ok") return
        memoryStatus = "writing"
        sync()
        try {
            val draft = e.buildMemoryDraft()
            val xs = e.seats.firstOrNull { it.isXiansheng }
            val endingName = (e.toArchive().ending?.name ?: "结局未定").ifBlank { "结局未定" }
            val generated = if (useDraftOnly || xs == null) {
                ""
            } else {
                runCatching {
                    val prompt = buildString {
                        append(e.buildPrompt(xs.id).text)
                        append("\n\n")
                        append(historySection())
                        append("\n\n")
                        append("这一局已经结束了（结局：$endingName）。请按上面「复盘与记忆」的要求，用先生本人的第一人称口吻写一条【游玩】记忆的正文：记录这一局我和诉诉是怎么玩的、发生了什么、结尾的感受。")
                        append("150~500 字，只输出正文，不要标题、不要“【游玩】”前缀、不要 JSON、不要解释。")
                    }
                    callModel(prompt, e.modelFor(xs.id), settings)
                }.getOrNull().orEmpty().trim()
            }
            val finalContent = generated.takeIf { it.length >= 40 } ?: draft.content
            MemoryCloudClient.write(
                content = finalContent,
                layer = "play",
                title = draft.title,
                tags = draft.tags,
                importance = (draft.importance * 5f).roundToInt().coerceIn(1, 5),
                source = "jiaren",
                character = CloudMemoryIdentity.memoryCharacterFor(
                    settings.assistants.firstOrNull { it.id == settings.assistantId }
                        ?: error("未选择助手，不能写入归属不明的记忆"),
                ),
            )
            memoryStatus = "ok"
            addLine("system", text = "📝 先生写了一条【游玩】记忆：${draft.title}")
            persist()
        } catch (t: Throwable) {
            memoryStatus = "err:" + (t.message ?: "写入失败")
        }
        sync()
    }

    // ---------------------------------------------------------------- 模型调用

    private suspend fun callModel(prompt: String, assignment: StorySeatModel?, settings: Settings): String {
        val chosenId = assignment?.model?.takeIf { it.isNotBlank() }
        val model = if (chosenId != null) {
            settings.providers.asSequence()
                .flatMap { it.models.asSequence() }
                .firstOrNull { it.id.toString() == chosenId }
                ?: error("找不到这个席位分配到的模型（$chosenId）")
        } else {
            settings.getCurrentChatModel() ?: error("还没给这个席位分配模型，也没有当前聊天模型可用")
        }
        val provider = model.findProvider(settings.providers)
            ?: error("找不到这个模型对应的供应商（${model.displayName.ifBlank { model.modelId }}）")
        val assistant = settings.getCurrentAssistant()
        val handler = usageRecorder.wrap(
            providerManager.getProviderByType(provider),
            UsageTag(source = UsageSource.CHAT, assistantId = assistant.id),
        )
        val result = withContext(Dispatchers.IO) {
            handler.generateText(
                providerSetting = provider,
                messages = listOf(UIMessage.user(prompt)),
                params = backgroundTextGenerationParams(model, Uuid.random()),
            )
        }
        return result.message.toText().trim()
    }
}
