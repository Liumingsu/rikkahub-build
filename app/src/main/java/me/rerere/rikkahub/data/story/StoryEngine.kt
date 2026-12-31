package me.rerere.rikkahub.data.story

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 席位类型：主持人、玩家（含先生）、NPC。 */
@Serializable
enum class StorySeatKind {
    @SerialName("host") HOST,
    @SerialName("player") PLAYER,
    @SerialName("npc") NPC,
}

/** 对局阶段：进行中 / 复盘（复盘阶段才允许释放真相与已选结局，并写【游玩】记忆）。 */
@Serializable
enum class StoryPhase {
    @SerialName("playing") PLAYING,
    @SerialName("review") REVIEW,
}

/** 一个独立上下文席位。先生通过 isXiansheng 标记，只给该席位额外拼“本人层”。 */
@Serializable
data class StorySeat(
    val id: String = "",
    val kind: StorySeatKind = StorySeatKind.PLAYER,
    val name: String = "",
    /** 玩家席位对应的角色 id（book.roles[].id）。 */
    val roleId: String = "",
    /** NPC 席位对应的 npc id（book.npcs[].id）。 */
    val npcId: String = "",
    val isXiansheng: Boolean = false,
)

/** 每局按席位保存的模型分配；引擎不调用模型。 */
@Serializable
data class StorySeatModel(
    val provider: String = "",
    val model: String = "",
    val reasoningEffort: String = "",
)

/**
 * 引擎给出的防剧透锁建议，不修改任何全局设置。
 * memoryAllowed=false 时宿主应关闭记忆读写/往昔/搜索/自动抽取/MCP/技能/工作区等。
 */
@Serializable
data class StoryToolPolicy(
    val memoryAllowed: Boolean = false,
    val allowedTools: List<String> = emptyList(),
    val blockedTools: List<String> = emptyList(),
    val note: String = "",
) {
    companion object {
        /** 复盘阶段唯一建议放开的动作：由先生写一条 layer=play 的【游玩】记忆。 */
        const val MEMORY_WRITE_PLAY = "memory_write_play"
        const val MEMORY_READ = "memory_read"
        const val MEMORY_WRITE = "memory_write"
        const val MEMORY_SEARCH = "memory_search"
        const val MEMORY_AUTO = "memory_auto"
        const val PAST_RECALL = "past_recall"
        const val WEB_SEARCH = "web_search"
        const val MCP = "mcp"
        const val SKILLS = "skills"
        const val WORKSPACE = "workspace"

        val PLAYING_BLOCKED: List<String> = listOf(
            MEMORY_READ,
            MEMORY_WRITE,
            MEMORY_SEARCH,
            MEMORY_AUTO,
            PAST_RECALL,
            WEB_SEARCH,
            MCP,
            SKILLS,
            WORKSPACE,
        )
    }
}

@Serializable
data class StoryPropGrant(
    val propId: String = "",
    /** 规范化后的目标：all / 角色 id / npc id / 席位 id。 */
    val to: String = STORY_TARGET_ALL,
    val actId: String = "",
    val at: Long = 0L,
)

@Serializable
data class StoryClueReveal(
    val clueId: String = "",
    val to: String = STORY_TARGET_ALL,
    val actId: String = "",
    val at: Long = 0L,
)

@Serializable
data class StoryInfoReveal(
    val text: String = "",
    val to: String = STORY_TARGET_ALL,
    val actId: String = "",
    val at: Long = 0L,
)

@Serializable
data class StoryEvent(
    val seq: Int = 0,
    val at: Long = 0L,
    val actId: String = "",
    val type: String = "",
    val actor: String = "",
    val to: String = "",
    val detail: String = "",
)

object StoryEventTypes {
    const val SESSION_STARTED = "session_started"
    const val ACT_ENTERED = "act_entered"
    const val DM_SAY = "dm_say"
    const val PAGE_REVEALED = "page_revealed"
    const val PROP_RELEASED = "prop_released"
    const val CLUE_REVEALED = "clue_revealed"
    const val INFO_REVEALED = "info_revealed"
    const val ENDING_SELECTED = "ending_selected"
    const val GAME_FINISHED = "game_finished"
}

/**
 * 对局状态。可直接序列化进存档。
 * revealedPages 的 key 是角色的 book id；releasedProps/revealedClues/revealedInfo 保存发放记录。
 */
@Serializable
data class StoryState(
    val started: Boolean = false,
    val phase: StoryPhase = StoryPhase.PLAYING,
    val currentActId: String = "",
    val actHistory: List<String> = emptyList(),
    val revealedPages: Map<String, List<Int>> = emptyMap(),
    val releasedProps: List<StoryPropGrant> = emptyList(),
    val revealedClues: List<StoryClueReveal> = emptyList(),
    val revealedInfo: List<StoryInfoReveal> = emptyList(),
    /** 已选结局 id；空串表示还没选。 */
    val selectedEndingId: String = "",
    val endingChosenAt: Long? = null,
)

/** 给一本书生成默认席位：1 个主持人 + 每个角色 1 个玩家 + 每个 NPC 1 个 NPC 席位。 */
fun defaultStorySeats(book: StoryBook, xianshengRoleId: String? = null): List<StorySeat> = buildList {
    add(StorySeat(id = "host", kind = StorySeatKind.HOST, name = "DM"))
    book.roles.forEach { role ->
        add(
            StorySeat(
                id = "player:${role.id}",
                kind = StorySeatKind.PLAYER,
                name = role.name.ifBlank { role.id },
                roleId = role.id,
                isXiansheng = role.id == xianshengRoleId,
            )
        )
    }
    book.npcs.forEach { npc ->
        add(
            StorySeat(
                id = "npc:${npc.id}",
                kind = StorySeatKind.NPC,
                name = npc.name.ifBlank { npc.id },
                roleId = npc.roleId,
                npcId = npc.id,
            )
        )
    }
}

/**
 * 剧本杀本地状态机。不联网、不调用模型。
 *
 * 玩法驱动：调用 start() 进入第一幕；DM 输出（"say" + "actions"）交给
 * dispatchDmOutput()，由 StoryDmProtocol 做白名单与状态校验，全部通过才原子应用。
 */
class StoryEngine(
    val book: StoryBook,
    val seats: List<StorySeat> = defaultStorySeats(book),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    var state: StoryState = StoryState()
        private set

    private val eventList = mutableListOf<StoryEvent>()
    val events: List<StoryEvent> get() = eventList.toList()

    private val modelMap = mutableMapOf<String, StorySeatModel>()
    val modelAssignments: Map<String, StorySeatModel> get() = modelMap.toMap()

    private var startedAt: Long = 0L
    private var updatedAt: Long = 0L
    private var endedAt: Long? = null
    private var eventSeq: Int = 0

    val phase: StoryPhase get() = state.phase
    val isPlaying: Boolean get() = state.phase == StoryPhase.PLAYING
    val isReview: Boolean get() = state.phase == StoryPhase.REVIEW
    val currentAct: StoryAct? get() = book.orderedActs().firstOrNull { it.id == state.currentActId }
    val currentActIndex: Int get() = book.orderedActs().indexOfFirst { it.id == state.currentActId }

    /** 防剧透锁建议：进行中 false；复盘阶段 true（只建议放开写【游玩】记忆）。 */
    val memoryAllowed: Boolean get() = state.phase == StoryPhase.REVIEW

    val allowedTools: List<String> get() = toolPolicy().allowedTools

    fun toolPolicy(): StoryToolPolicy = when (state.phase) {
        StoryPhase.PLAYING -> StoryToolPolicy(
            memoryAllowed = false,
            allowedTools = emptyList(),
            blockedTools = StoryToolPolicy.PLAYING_BLOCKED,
            note = "游戏进行中：禁用记忆读写/往昔/搜索/自动抽取/MCP/技能/工作区；只走剧本引擎动作。引擎只给建议，不改全局设置。",
        )

        StoryPhase.REVIEW -> StoryToolPolicy(
            memoryAllowed = true,
            allowedTools = listOf(StoryToolPolicy.MEMORY_WRITE_PLAY),
            blockedTools = emptyList(),
            note = "复盘阶段：先生可写一条 layer=play 的【游玩】记忆（建议使用引擎草稿）；是否解锁其他工具由宿主决定，引擎不改全局设置。",
        )
    }

    /** 进入第一幕。只能调用一次。 */
    fun start(): StoryState {
        check(!state.started) { "游戏已经开始，不能重复 start()" }
        val now = clock()
        val acts = book.orderedActs()
        val first = acts.firstOrNull()
        val firstId = first?.id.orEmpty()
        state = state.copy(
            started = true,
            phase = StoryPhase.PLAYING,
            currentActId = firstId,
            actHistory = if (firstId.isNotBlank()) listOf(firstId) else emptyList(),
        )
        startedAt = now
        updatedAt = now
        endedAt = null
        logEvent(StoryEventTypes.SESSION_STARTED, actor = "engine", to = "", detail = book.id, at = now)
        if (first != null) {
            logEvent(
                StoryEventTypes.ACT_ENTERED,
                actor = "engine",
                to = first.id,
                detail = first.title,
                at = now,
            )
        }
        return state
    }

    /**
     * 解析并应用一条 DM 输出。所有动作先按顺序校验，任一非法则整批回滚并返回明确错误。
     * 成功时把 say 记为公开旁白事件（dm_say），并按顺序应用动作。
     */
    fun dispatchDmOutput(raw: String, actor: String = "host"): StoryDmDispatchResult {
        if (!state.started) return StoryDmDispatchResult.Failure("游戏尚未开始，请先调用 start()")
        if (state.phase != StoryPhase.PLAYING) {
            return StoryDmDispatchResult.Failure("当前为复盘阶段，不再接受 DM 输出或游戏动作")
        }
        val response = when (val parsed = StoryDmProtocol.parse(raw)) {
            is StoryDmParseResult.Error -> return StoryDmDispatchResult.Failure(parsed.message)
            is StoryDmParseResult.Ok -> parsed.response
        }

        val now = clock()
        val originalState = state
        val originalEvents = eventList.toList()
        val originalSeq = eventSeq
        val originalUpdatedAt = updatedAt
        val originalEndedAt = endedAt
        val beforeSize = eventList.size

        if (response.say.isNotBlank()) {
            logEvent(StoryEventTypes.DM_SAY, actor = actor, to = STORY_TARGET_ALL, detail = response.say, at = now)
        }
        response.actions.forEachIndexed { index, action ->
            val error = StoryDmProtocol.validate(action, book, state, seats)
            if (error != null) {
                state = originalState
                eventList.clear()
                eventList.addAll(originalEvents)
                eventSeq = originalSeq
                updatedAt = originalUpdatedAt
                endedAt = originalEndedAt
                return StoryDmDispatchResult.Failure("actions[$index] 被拒绝：$error")
            }
            applyValidated(action, actor, now)
        }
        updatedAt = now
        val created = eventList.subList(beforeSize, eventList.size).toList()
        return StoryDmDispatchResult.Success(response.say, response.actions, created)
    }

    private fun applyValidated(action: StoryDmAction, actor: String, now: Long) {
        when (StoryDmProtocol.canonicalActionType(action.type)) {
            StoryDmProtocol.ACTION_REVEAL_PAGE -> {
                val roleId = StoryDmProtocol.resolveRoleId(action.target, book, seats) ?: return
                val existing = state.revealedPages[roleId].orEmpty()
                val added = action.pageList.filter { it !in existing }.distinct()
                if (added.isNotEmpty()) {
                    state = state.copy(
                        revealedPages = state.revealedPages + (roleId to (existing + added).sorted()),
                    )
                    logEvent(
                        StoryEventTypes.PAGE_REVEALED,
                        actor = actor,
                        to = roleId,
                        detail = added.joinToString(","),
                        at = now,
                    )
                }
            }

            StoryDmProtocol.ACTION_RELEASE_PROP -> {
                val prop = book.findProp(action.propRef) ?: return
                val rawTarget = action.target.ifBlank {
                    prop.release?.to?.ifBlank { STORY_TARGET_ALL } ?: STORY_TARGET_ALL
                }
                val target = StoryDmProtocol.normalizeTarget(rawTarget, book, seats) ?: return
                val exists = state.releasedProps.any { it.propId == prop.id && it.to == target }
                if (!exists) {
                    state = state.copy(
                        releasedProps = state.releasedProps + StoryPropGrant(
                            propId = prop.id,
                            to = target,
                            actId = state.currentActId,
                            at = now,
                        )
                    )
                    logEvent(StoryEventTypes.PROP_RELEASED, actor = actor, to = target, detail = prop.id, at = now)
                }
            }

            StoryDmProtocol.ACTION_REVEAL_CLUE -> {
                val clue = book.findClue(action.clueRef) ?: return
                val rawTarget = action.target.ifBlank {
                    clue.to.ifBlank { STORY_TARGET_ALL }
                }
                val target = StoryDmProtocol.normalizeTarget(rawTarget, book, seats) ?: return
                val exists = state.revealedClues.any { it.clueId == clue.id && it.to == target }
                if (!exists) {
                    state = state.copy(
                        revealedClues = state.revealedClues + StoryClueReveal(
                            clueId = clue.id,
                            to = target,
                            actId = state.currentActId,
                            at = now,
                        )
                    )
                    logEvent(StoryEventTypes.CLUE_REVEALED, actor = actor, to = target, detail = clue.id, at = now)
                }
            }

            StoryDmProtocol.ACTION_REVEAL_INFO -> {
                val target = StoryDmProtocol.normalizeTarget(
                    action.target.ifBlank { STORY_TARGET_ALL },
                    book,
                    seats,
                ) ?: return
                state = state.copy(
                    revealedInfo = state.revealedInfo + StoryInfoReveal(
                        text = action.text.trim(),
                        to = target,
                        actId = state.currentActId,
                        at = now,
                    )
                )
                logEvent(
                    StoryEventTypes.INFO_REVEALED,
                    actor = actor,
                    to = target,
                    detail = action.text.trim(),
                    at = now,
                )
            }

            StoryDmProtocol.ACTION_ADVANCE -> {
                val acts = book.orderedActs()
                val index = acts.indexOfFirst { it.id == state.currentActId }
                if (index < 0) return
                if (index == acts.lastIndex) {
                    enterReview(actor, now, detail = "advance")
                } else {
                    val next = acts[index + 1]
                    state = state.copy(
                        currentActId = next.id,
                        actHistory = state.actHistory + next.id,
                    )
                    logEvent(
                        StoryEventTypes.ACT_ENTERED,
                        actor = actor,
                        to = next.id,
                        detail = next.title,
                        at = now,
                    )
                }
            }

            StoryDmProtocol.ACTION_CHOOSE_ENDING -> {
                val ending = book.findEnding(action.endingRef) ?: return
                state = state.copy(selectedEndingId = ending.id, endingChosenAt = now)
                logEvent(
                    StoryEventTypes.ENDING_SELECTED,
                    actor = actor,
                    to = ending.id,
                    detail = ending.name,
                    at = now,
                )
            }

            StoryDmProtocol.ACTION_FINISH -> {
                enterReview(
                    actor,
                    now,
                    detail = state.selectedEndingId.ifBlank { "finish" },
                )
            }
        }
    }

    private fun enterReview(actor: String, now: Long, detail: String) {
        state = state.copy(phase = StoryPhase.REVIEW)
        endedAt = now
        logEvent(
            StoryEventTypes.GAME_FINISHED,
            actor = actor,
            to = state.selectedEndingId.ifBlank { STORY_TARGET_ALL },
            detail = detail,
            at = now,
        )
    }

    private fun logEvent(type: String, actor: String, to: String, detail: String, at: Long) {
        eventSeq += 1
        eventList += StoryEvent(
            seq = eventSeq,
            at = at,
            actId = state.currentActId,
            type = type,
            actor = actor,
            to = to,
            detail = detail,
        )
    }

    /** 按席位拼装提示词；完整隔离规则见 StoryPromptBuilder。 */
    fun buildPrompt(seatId: String): StoryPrompt =
        StoryPromptBuilder(book, seats, state, eventList.toList()).build(seatId)

    fun buildPrompts(): List<StoryPrompt> =
        StoryPromptBuilder(book, seats, state, eventList.toList()).buildAll()

    /** 设置某席位的 provider/model（只保存，不调用模型）。席位不存在或参数为空返回 false。 */
    fun setSeatModel(
        seatId: String,
        provider: String,
        model: String,
        reasoningEffort: String = "",
    ): Boolean {
        if (seats.none { it.id == seatId }) return false
        val p = provider.trim()
        val m = model.trim()
        if (p.isEmpty() || m.isEmpty()) return false
        modelMap[seatId] = StorySeatModel(
            provider = p,
            model = m,
            reasoningEffort = reasoningEffort.trim(),
        )
        updatedAt = clock()
        return true
    }

    fun modelFor(seatId: String): StorySeatModel? = modelMap[seatId]

    /** 生成完整对局存档（含选角、幕次、事件、发放、结局、模型分配、时间）。 */
    fun toArchive(): StoryArchive {
        val ending = state.selectedEndingId.takeIf { it.isNotBlank() }?.let { id ->
            val found = book.findEnding(id)
            StoryEndingResult(
                id = id,
                name = found?.name?.ifBlank { id } ?: id,
                chosenAt = state.endingChosenAt ?: updatedAt,
            )
        }
        return StoryArchive(
            schemaVersion = STORY_ARCHIVE_SCHEMA_VERSION,
            bookId = book.id,
            bookTitle = book.title,
            bookType = book.type,
            bookVersion = book.version,
            playerCount = book.players,
            seats = seats,
            modelAssignments = modelMap.toMap(),
            state = state,
            events = eventList.toList(),
            ending = ending,
            startedAt = startedAt,
            endedAt = endedAt,
            updatedAt = updatedAt,
        )
    }

    /** 结束后的【游玩】记忆草稿；未结束会抛 IllegalArgumentException（只返回对象，不写库）。 */
    fun buildMemoryDraft(): StoryMemoryDraft = StoryMemory.buildPlayMemoryDraft(toArchive(), book)

    companion object {
        /** 从存档恢复对局（需重新加载对应本地 book.json）。bookId 不一致会抛 IllegalArgumentException。 */
        fun restore(
            book: StoryBook,
            archive: StoryArchive,
            clock: () -> Long = { System.currentTimeMillis() },
        ): StoryEngine {
            require(archive.bookId == book.id) {
                "存档 bookId（${archive.bookId}）与剧本包（${book.id}）不一致"
            }
            val engine = StoryEngine(
                book = book,
                seats = archive.seats.ifEmpty { defaultStorySeats(book) },
                clock = clock,
            )
            engine.state = archive.state
            engine.eventList.clear()
            engine.eventList.addAll(archive.events)
            engine.modelMap.clear()
            engine.modelMap.putAll(archive.modelAssignments)
            engine.startedAt = archive.startedAt
            engine.updatedAt = archive.updatedAt
            engine.endedAt = archive.endedAt
            engine.eventSeq = archive.events.maxOfOrNull { it.seq } ?: 0
            return engine
        }
    }
}
