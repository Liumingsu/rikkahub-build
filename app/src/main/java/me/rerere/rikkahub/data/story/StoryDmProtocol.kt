package me.rerere.rikkahub.data.story

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** DM 协议输出的一个白名单动作。未填的字段用空串/0 表示，由校验或默认值处理。 */
@Serializable
data class StoryDmAction(
    val type: String = "",
    /** 目标：角色 id / npc id / 席位 id / "all"；翻页时是角色 id。 */
    val target: String = "",
    /** reveal_page：无 page 时从 fromPage 开始翻 toPage 页（默认 1 页）。 */
    val page: Int = 0,
    /** reveal_page：可一次指定多页（与真实 book.json 的 actions[].pages 兼容）。 */
    val pages: List<Int> = emptyList(),
    val fromPage: Int = 0,
    val toPage: Int = 0,
    /** release_prop：道具 id 或名称。 */
    val propId: String = "",
    val propName: String = "",
    /** reveal_clue：线索 id 或名称。 */
    val clueId: String = "",
    val clueName: String = "",
    /** choose_ending：结局 id 或名称。 */
    val endingId: String = "",
    val endingName: String = "",
    val text: String = "",
)

/** DM 协议输出：旁白 + 动作列表。 */
@Serializable
data class StoryDmResponse(
    val say: String = "",
    val actions: List<StoryDmAction> = emptyList(),
)

sealed class StoryDmParseResult {
    data class Ok(val response: StoryDmResponse) : StoryDmParseResult()
    data class Error(val message: String) : StoryDmParseResult()
}

sealed class StoryDmDispatchResult {
    data class Success(
        val say: String,
        val applied: List<StoryDmAction>,
        val events: List<StoryEvent>,
    ) : StoryDmDispatchResult()

    data class Failure(val message: String, val retryable: Boolean = true) : StoryDmDispatchResult()
}

/**
 * DM 输出解析 + 白名单动作校验。
 * 解析容忍 JSON 代码块包裹；校验只读取 book 与 state，不修改状态。
 */
object StoryDmProtocol {
    const val ACTION_REVEAL_PAGE = "reveal_page"
    const val ACTION_RELEASE_PROP = "release_prop"
    const val ACTION_REVEAL_CLUE = "reveal_clue"
    const val ACTION_REVEAL_INFO = "reveal_info"
    const val ACTION_ADVANCE = "advance"
    const val ACTION_CHOOSE_ENDING = "choose_ending"
    const val ACTION_FINISH = "finish"

    val ALLOWED_ACTIONS: List<String> = listOf(
        ACTION_REVEAL_PAGE,
        ACTION_RELEASE_PROP,
        ACTION_REVEAL_CLUE,
        ACTION_REVEAL_INFO,
        ACTION_ADVANCE,
        ACTION_CHOOSE_ENDING,
        ACTION_FINISH,
    )

    /** 兼容真实 book.json 的 actions[].type 写法（read/release）。 */
    private val ACTION_ALIASES: Map<String, String> = mapOf(
        "read" to ACTION_REVEAL_PAGE,
        "release" to ACTION_RELEASE_PROP,
    )

    fun canonicalActionType(raw: String): String {
        val t = raw.trim()
        return ACTION_ALIASES[t] ?: t
    }

    private const val MAX_PAGES_PER_REVEAL = 20
    private const val MAX_PAGE_NUMBER = 9999
    private const val MAX_INFO_LENGTH = 2000

    /** 解析 DM 输出。失败消息直接可喂回模型重试。 */
    fun parse(raw: String): StoryDmParseResult {
        val cleaned = stripFence(raw.trim())
        if (cleaned.isEmpty()) {
            return StoryDmParseResult.Error("DM 输出为空：请返回 JSON 对象，形如 {\"say\":\"...\",\"actions\":[]}")
        }
        val response = try {
            StoryJson.decodeFromString(StoryDmResponse.serializer(), cleaned)
        } catch (e: Exception) {
            return StoryDmParseResult.Error(
                "DM 输出不是合法 JSON 对象（${e.message?.lineSequence()?.firstOrNull() ?: "解析失败"}）。" +
                    "请只返回一个 JSON 对象，不要附带解释文字，格式：{\"say\":\"...\",\"actions\":[...]}"
            )
        }
        return StoryDmParseResult.Ok(response)
    }

    /**
     * 校验一个动作。返回 null 表示合法，否则返回面向模型/重试的具体错误原因。
     * 规则：
     * - type 必须在白名单内；
     * - reveal_page：必须指定角色；页码必须在角色手册页数内；不得重复翻已翻页；
     * - release_prop：道具必须存在，且属于已解锁幕（没有幕限制视作任意时刻可发）；目标必须有效且不重复发放；
     * - reveal_clue：线索必须存在；目标必须有效且不重复；
     * - reveal_info：文本非空且 <= 2000 字；目标有效；
     * - advance：当前幕必须有后续幕，否则应使用 finish（若存在结局则可先 choose_ending）；
     * - choose_ending：结局必须存在且未被选过；
     * - finish：未选结局时，如果书里定义了结局则拒绝。
     */
    fun validate(
        action: StoryDmAction,
        book: StoryBook,
        state: StoryState,
        seats: List<StorySeat>,
    ): String? {
        val type = canonicalActionType(action.type)
        if (type !in ALLOWED_ACTIONS) {
            return "未知动作类型\"$type\"，只允许：${ALLOWED_ACTIONS.joinToString(", ")}"
        }
        if (state.phase != StoryPhase.PLAYING) {
            return "当前为复盘阶段，不允许再执行动作"
        }
        return when (type) {
            ACTION_REVEAL_PAGE -> validateRevealPage(action, book, state, seats)
            ACTION_RELEASE_PROP -> validateReleaseProp(action, book, state, seats)
            ACTION_REVEAL_CLUE -> validateRevealClue(action, book, state, seats)
            ACTION_REVEAL_INFO -> validateRevealInfo(action, seats)
            ACTION_ADVANCE -> validateAdvance(book, state)
            ACTION_CHOOSE_ENDING -> validateChooseEnding(action, book, state)
            ACTION_FINISH -> validateFinish(book, state)
            else -> "未知动作类型\"$type\""
        }
    }

    private fun validateRevealPage(
        action: StoryDmAction,
        book: StoryBook,
        state: StoryState,
        seats: List<StorySeat>,
    ): String? {
        val roleId = resolveRoleId(action.target, book, seats)
            ?: return "reveal_page 缺少有效的 target（角色 id/名称或玩家席位 id），可选角色：${book.roles.joinToString(", ") { it.id }}"
        if (!book.roleExists(roleId)) return "未知角色\"$roleId\""
        val pages = book.pagesOfRole(roleId)
        val total = pages.size
        if (total == 0) return "角色\"$roleId\"没有可翻的手册页"
        val requested = action.pageList
        if (requested.isEmpty()) {
            return "reveal_page 缺少 pages/page/fromPage/toPage，请指定要翻的页码"
        }
        if (requested.size > MAX_PAGES_PER_REVEAL) {
            return "一次 reveal_page 最多翻 $MAX_PAGES_PER_REVEAL 页，当前请求 ${requested.size} 页"
        }
        if (requested.any { it < 1 || it > total || it > MAX_PAGE_NUMBER }) {
            return "角色\"$roleId\"手册只有 $total 页，请求页码 ${requested.joinToString(",")} 越界"
        }
        if (requested.distinct().size != requested.size) {
            return "reveal_page 请求里有重复页码：${requested.joinToString(",")}"
        }
        val already = state.revealedPages[roleId].orEmpty()
        val dup = requested.filter { it in already }
        if (dup.isNotEmpty()) {
            return "角色\"$roleId\"的第 ${dup.joinToString(",")} 页已经翻过，不能重复翻页；已翻页码：${already.sorted().joinToString(",").ifEmpty { "无" }}"
        }
        return null
    }

    private fun validateReleaseProp(
        action: StoryDmAction,
        book: StoryBook,
        state: StoryState,
        seats: List<StorySeat>,
    ): String? {
        val prop = book.findProp(action.propRef)
            ?: return "release_prop 道具不存在：${action.propRef.ifBlank { "（未填写）" }}；可选道具：${book.props.joinToString(", ") { it.id }}"
        val rawTarget = action.target.ifBlank {
            prop.release?.to?.ifBlank { STORY_TARGET_ALL } ?: STORY_TARGET_ALL
        }
        val target = normalizeTarget(rawTarget, book, seats)
            ?: return "release_prop 的 target\"$rawTarget\"无效；可选：$STORY_TARGET_ALL、角色 id（${book.roles.joinToString(", ") { it.id }}）或席位 id"
        if (state.releasedProps.any { it.propId == prop.id && it.to == target }) {
            return "道具\"${prop.id}\"已经发放给\"$target\"，不能重复发放"
        }
        val allowedActs = prop.release?.act?.trim().orEmpty()
        if (allowedActs.isNotEmpty()) {
            val allowed = allowedActs.split(",", "，", "、").map { it.trim() }.filter { it.isNotEmpty() }
            if (allowed.isNotEmpty() && state.currentActId !in allowed) {
                return "道具\"${prop.id}\"限在幕 ${allowed.joinToString(",")} 发放，当前幕是\"${state.currentActId}\""
            }
        }
        return null
    }

    private fun validateRevealClue(
        action: StoryDmAction,
        book: StoryBook,
        state: StoryState,
        seats: List<StorySeat>,
    ): String? {
        val clue = book.findClue(action.clueRef)
            ?: return "reveal_clue 线索不存在：${action.clueRef.ifBlank { "（未填写）" }}；可选线索：${book.clues.joinToString(", ") { it.id }}"
        val target = normalizeTarget(action.target.ifBlank { STORY_TARGET_ALL }, book, seats)
            ?: return "reveal_clue 的 target\"${action.target}\"无效"
        if (state.revealedClues.any { it.clueId == clue.id && it.to == target }) {
            return "线索\"${clue.id}\"已经透露给\"$target\"，不能重复透露"
        }
        return null
    }

    private fun validateRevealInfo(
        action: StoryDmAction,
        seats: List<StorySeat>,
    ): String? {
        val text = action.text.trim()
        if (text.isEmpty()) return "reveal_info 必须提供非空的 text"
        if (text.length > MAX_INFO_LENGTH) return "reveal_info 的 text 过长（${text.length} > $MAX_INFO_LENGTH）"
        if (action.target.isNotBlank()) {
            val target = normalizeTarget(action.target, book = null, seats = seats)
            if (target == null && action.target.trim() != STORY_TARGET_ALL) {
                return "reveal_info 的 target\"${action.target}\"无效；可选：$STORY_TARGET_ALL 或席位 id"
            }
        }
        return null
    }

    private fun validateAdvance(book: StoryBook, state: StoryState): String? {
        val acts = book.orderedActs()
        if (acts.isEmpty()) return "本书没有定义幕，无法推进"
        val index = acts.indexOfFirst { it.id == state.currentActId }
        if (index < 0) return "当前幕\"${state.currentActId}\"不存在"
        if (index == acts.lastIndex) {
            return if (book.endings.isEmpty()) {
                "已是最后一幕\"${acts.last().id}\"，请使用 finish 结束游戏"
            } else if (state.selectedEndingId.isNotBlank()) {
                "已是最后一幕\"${acts.last().id}\"，结局已选为\"${state.selectedEndingId}\"，请使用 finish 结束游戏"
            } else {
                "已是最后一幕\"${acts.last().id}\"，请先 choose_ending 选择结局，再用 finish 结束游戏"
            }
        }
        return null
    }

    private fun validateChooseEnding(action: StoryDmAction, book: StoryBook, state: StoryState): String? {
        if (book.endings.isEmpty()) return "本书没有定义结局，不能 choose_ending"
        val ending = book.findEnding(action.endingRef)
            ?: return "choose_ending 结局不存在：${action.endingRef.ifBlank { "（未填写）" }}；可选结局：${book.endings.joinToString(", ") { it.id }}"
        if (state.selectedEndingId.isNotBlank()) {
            return "结局已经选定为\"${state.selectedEndingId}\"，不能重复选择"
        }
        if (ending.id.isBlank()) return "结局 id 为空"
        return null
    }

    private fun validateFinish(book: StoryBook, state: StoryState): String? {
        if (book.endings.isNotEmpty() && state.selectedEndingId.isBlank()) {
            return "尚未选择结局：请先 choose_ending，再 finish（结局可选：${book.endings.joinToString(", ") { it.id }}）"
        }
        return null
    }

    /** 解析 DM 动作里用于翻页的角色 id（接受角色 id/名称、玩家席位 id）。 */
    fun resolveRoleId(target: String, book: StoryBook, seats: List<StorySeat>): String? {
        val t = target.trim()
        if (t.isEmpty()) return null
        book.roles.firstOrNull { it.id == t }?.let { return it.id }
        book.roles.firstOrNull { it.name == t }?.let { return it.id }
        seats.firstOrNull { it.id == t && it.roleId.isNotBlank() }?.let { return it.roleId }
        return null
    }

    /**
     * 规范化动作目标：all / 角色 id 或名称 / NPC id 或名称 / 席位 id（映射到其 roleId 或 npcId）。
     * book 为 null 时仅接受席位 id（用于 reveal_info）。
     */
    fun normalizeTarget(target: String, book: StoryBook?, seats: List<StorySeat>): String? {
        val t = target.trim()
        if (t.isEmpty()) return null
        if (t == STORY_TARGET_ALL) return STORY_TARGET_ALL
        if (book == null) {
            return seats.firstOrNull { it.id == t }?.id
        }
        book.roles.firstOrNull { it.id == t }?.let { return it.id }
        book.roles.firstOrNull { it.name == t }?.let { return it.id }
        book.npcs.firstOrNull { it.id == t }?.let { return it.id }
        book.npcs.firstOrNull { it.name == t }?.let { return it.id }
        seats.firstOrNull { it.id == t }?.let { seat ->
            if (seat.roleId.isNotBlank()) return seat.roleId
            if (seat.npcId.isNotBlank()) return seat.npcId
        }
        return null
    }

    private fun stripFence(text: String): String {
        if (!text.startsWith("```")) return text
        val withoutStart = text.removePrefix("```").let { rest ->
            val nl = rest.indexOf('\n')
            if (nl >= 0) rest.substring(nl + 1) else rest
        }
        val end = withoutStart.lastIndexOf("```")
        return if (end >= 0) withoutStart.substring(0, end).trim() else withoutStart.trim()
    }

    private fun StoryBook.roleExists(roleId: String): Boolean = roles.any { it.id == roleId }
}

/** release_prop 的可接受引用：propId 或 propName。 */
val StoryDmAction.propRef: String
    get() = propId.ifBlank { propName }

/** reveal_clue 的可接受引用：clueId 或 clueName。 */
val StoryDmAction.clueRef: String
    get() = clueId.ifBlank { clueName }

/** choose_ending 的可接受引用：endingId 或 endingName。 */
val StoryDmAction.endingRef: String
    get() = endingId.ifBlank { endingName }

/**
 * reveal_page 最终要翻的页码列表：
 * pages 优先；其次 page；否则 fromPage..toPage（fromPage 缺省为下一页），toPage 缺省等于 fromPage。
 */
val StoryDmAction.pageList: List<Int>
    get() {
        if (pages.isNotEmpty()) return pages
        if (page > 0) return listOf(page)
        val from = if (fromPage > 0) fromPage else 1
        val to = if (toPage > 0) toPage else from
        if (to < from) return emptyList()
        return (from..to).toList()
    }
