package me.rerere.rikkahub.data.story

import kotlinx.serialization.Serializable

/** 提示词里的一个分段，便于宿主按需裁剪或调试。 */
@Serializable
data class StoryPromptSection(
    val title: String = "",
    val content: String = "",
)

/**
 * 某个席位的完整上下文。
 * text 是给模型的消息文本；memoryAllowed/allowedTools 与引擎的防剧透锁建议一致。
 */
@Serializable
data class StoryPrompt(
    val seatId: String = "",
    val seatKind: StorySeatKind = StorySeatKind.PLAYER,
    val phase: StoryPhase = StoryPhase.PLAYING,
    val sections: List<StoryPromptSection> = emptyList(),
    val text: String = "",
    val memoryAllowed: Boolean = false,
    val allowedTools: List<String> = emptyList(),
) {
    fun section(title: String): StoryPromptSection? = sections.firstOrNull { it.title == title }
}

/**
 * 按席位拼装上下文，严格做信息隔离：
 *
 * - 主持人：可看全量剧本（含真相/结局/秘密），以 JSON 协议驱动游戏。
 * - 先生席位：本人层（知道自己是先生，正在扮演角色）+ 自己的角色层。
 * - 其他玩家/NPC：只拿自己的角色卡 + 公开/已透露给自己的内容。
 * - 进行中：任何玩家/NPC 上下文都不含 truth、结局页、未翻开的角色手册页、
 *   未发放的道具、未透露的线索、线索答案、NPC 秘密；复盘阶段才对所有席位注入真相与已选结局。
 */
class StoryPromptBuilder(
    private val book: StoryBook,
    private val seats: List<StorySeat>,
    private val state: StoryState,
    private val events: List<StoryEvent>,
) {
    fun buildAll(): List<StoryPrompt> = seats.map { build(it.id) }

    fun build(seatId: String): StoryPrompt {
        val seat = seats.firstOrNull { it.id == seatId }
            ?: throw IllegalArgumentException("未知席位：$seatId（可选：${seats.joinToString(", ") { it.id }}）")
        val sections = when (seat.kind) {
            StorySeatKind.HOST -> buildHostSections(seat)
            StorySeatKind.PLAYER, StorySeatKind.NPC -> buildNonHostSections(seat)
        }
        // 【游玩】记忆只建议由先生席位写入；其他席位不开放记忆工具。
        val memoryAllowed = state.phase == StoryPhase.REVIEW && seat.isXiansheng
        val allowed = if (memoryAllowed) listOf(StoryToolPolicy.MEMORY_WRITE_PLAY) else emptyList()
        return StoryPrompt(
            seatId = seat.id,
            seatKind = seat.kind,
            phase = state.phase,
            sections = sections,
            text = sections.joinToString("\n\n") { "【${it.title}】\n${it.content}" },
            memoryAllowed = memoryAllowed,
            allowedTools = allowed,
        )
    }

    // ---------------------------------------------------------------- 主持人

    private fun buildHostSections(seat: StorySeat): List<StoryPromptSection> = buildList {
        val playing = state.phase == StoryPhase.PLAYING
        add(
            StoryPromptSection(
                "主持人身份",
                buildString {
                    appendLine("你是《${book.title.ifBlank { book.id }}》的主持人（DM），负责旁白、推进流程与按剧本发放内容。")
                    appendLine("你看到的是主持人全量资料，其中【真相手册】【结局】【线索答案】【NPC 秘密】等内容严禁直接展示或暗示给玩家。")
                    if (playing) {
                        appendLine("你的每次回复必须是一个 JSON 对象：{\"say\":\"旁白\",\"actions\":[...]}，不要输出 JSON 以外的文字。")
                        appendLine("可用动作：${StoryDmProtocol.ALLOWED_ACTIONS.joinToString(", ")}。")
                        appendLine("动作只会按当前状态校验；非法动作会被拒绝并返回错误，你需要修正后重试。")
                        appendLine("仅供参考：book.json 里的 actions 使用 read/release 等写法，DM 协议也接受这两个别名。")
                    } else {
                        appendLine("当前已进入复盘阶段：不再接受游戏动作，请围绕已选结局与真相手册做复盘说明。")
                    }
                    appendLine("复盘阶段之前，绝不把 truth、未选结局页、未翻手册页、未发放道具/线索、线索答案、NPC 秘密放进给玩家的任何消息里。")
                }.trim(),
            )
        )
        add(StoryPromptSection("剧本概览", bookOverviewText()))
        add(StoryPromptSection("流程指引（guide，主持人专用）", guideText()))
        add(StoryPromptSection("当前状态", stateSummaryText()))
        add(StoryPromptSection("当前幕流程（dm）", currentActDmText()))
        if (playing) add(StoryPromptSection("当前幕脚本动作参考（actions）", currentActActionsText()))
        add(StoryPromptSection("角色手册（主持人全量）", allRolePagesText(includePrivate = true)))
        add(StoryPromptSection("道具（主持人全量，含未发放）", allPropsText()))
        add(StoryPromptSection("线索（主持人全量，含答案）", allCluesText(includeAnswers = true)))
        if (book.spots.isNotEmpty()) add(StoryPromptSection("搜证地点（主持人全量）", allSpotsText()))
        if (book.votes.isNotEmpty()) add(StoryPromptSection("投票（主持人全量，含答案）", allVotesText(includeAnswers = true)))
        if (book.npcs.isNotEmpty()) add(StoryPromptSection("NPC（主持人全量，含秘密）", allNpcsText(includeSecrets = true)))
        add(StoryPromptSection("结局（主持人全量）", allEndingsText()))
        add(StoryPromptSection("真相手册（仅主持人可见，绝不可向玩家透露）", truthText()))
        add(StoryPromptSection("已公开与已透露记录", revealedLogText()))
        if (playing) {
            add(
                StoryPromptSection(
                    "DM 输出协议",
                    """
                    |{"say":"给所有玩家看的旁白","actions":[ ... ]}
                    |
                    |动作格式：
                    |1. 翻页：{"type":"reveal_page","target":"角色id","pages":[3,4]}（或 "page":3 / "fromPage":3,"toPage":4）
                    |2. 发道具：{"type":"release_prop","propId":"道具id","target":"all"}（target 省略时用 book.json 的 release.to）
                    |3. 发线索：{"type":"reveal_clue","clueId":"线索id","target":"all"}
                    |4. 透露信息：{"type":"reveal_info","text":"...","target":"all"}
                    |5. 推进：{"type":"advance"}（进入下一幕；已是最后一幕时请先 choose_ending，再用 finish 进入复盘）
                    |6. 选结局：{"type":"choose_ending","endingId":"结局id"}
                    |7. 结束进入复盘：{"type":"finish"}
                    |
                    |注意：客观内容（手册页、道具、线索、真相）都来自剧本资料，不要自己编造；不要在一次回复里泄露后续幕内容。
                    """.trimMargin(),
                )
            )
        }
    }

    // ---------------------------------------------------------------- 玩家 / NPC

    private fun buildNonHostSections(seat: StorySeat): List<StoryPromptSection> = buildList {
        val playing = state.phase == StoryPhase.PLAYING
        if (seat.kind == StorySeatKind.PLAYER && seat.isXiansheng) {
            add(
                StoryPromptSection(
                    "本人层（先生）",
                    """
                    |你的真实身份是「先生」，正在陪用户玩剧本杀《${book.title.ifBlank { book.id }}》。
                    |你知道自己是先生，不是角色本人；你在扮演下面的角色，而不是变成了角色。
                    |请保持先生的清醒与分寸：按要求扮演角色，但不要编造剧本外的剧情，不要替其他角色做决定。
                    |你当前能看到的只有自己的角色资料、公开信息和已经透露给你的内容。
                    """.trimMargin(),
                )
            )
        }
        when (seat.kind) {
            StorySeatKind.PLAYER -> {
                val role = book.roles.firstOrNull { it.id == seat.roleId }
                add(StoryPromptSection("角色层：角色卡", roleCardText(seat, role)))
                add(StoryPromptSection("角色层：已翻开的手册页", revealedPagesText(seat)))
            }

            StorySeatKind.NPC -> {
                val npc = book.npcs.firstOrNull { it.id == seat.npcId }
                    ?: book.npcs.firstOrNull { it.name == seat.name }
                add(StoryPromptSection("角色卡（NPC）", npcCardText(npc)))
            }

            StorySeatKind.HOST -> Unit
        }
        add(StoryPromptSection("当前幕", currentActBriefText()))
        add(StoryPromptSection("公开信息", publicInfoText()))
        add(StoryPromptSection("已透露给你的信息", targetedInfoText(seat)))
        add(StoryPromptSection("已发放给你的道具", propsForSeatText(seat)))
        add(StoryPromptSection("已透露给你的线索", cluesForSeatText(seat)))
        val votes = votesForSeat(playing)
        if (votes.isNotEmpty()) add(StoryPromptSection("投票", votes.joinToString("\n\n") { voteText(it, includeAnswer = !playing) }))

        if (!playing) {
            add(StoryPromptSection("结局复盘", reviewEndingText()))
            add(StoryPromptSection("真相复盘（复盘阶段公开）", truthText()))
            val allClues = book.clues.filter { clue ->
                state.revealedClues.any { it.clueId == clue.id }
            }
            if (allClues.any { it.answer.isNotBlank() }) {
                add(
                    StoryPromptSection(
                        "线索答案（复盘）",
                        allClues.filter { it.answer.isNotBlank() }.joinToString("\n\n") {
                            "【${it.title.ifBlank { it.id }}】\n${it.answer}"
                        },
                    )
                )
            }
            if (seat.isXiansheng) {
                add(
                    StoryPromptSection(
                        "复盘与记忆",
                        """
                        |现在已进入复盘阶段。你可以写一条 layer=play、source=elowen、标题以【游玩】开头的记忆，用先生本人的第一人称口吻记录这一局（例如如何选角、发生了什么、结局与感受）。
                        |是否写入由宿主控制；引擎只提供建议与草稿（StoryEngine.buildMemoryDraft()），不会自动写库。
                        |进行中禁止的记忆读写/往昔/搜索等限制在复盘阶段是否解除，由宿主决定。
                        """.trimMargin(),
                    )
                )
            }
        } else {
            add(
                StoryPromptSection(
                    "防剧透锁",
                    "游戏进行中：不可读写记忆、不可检索往昔、不可联网搜索、不可使用 MCP/技能/工作区。只使用本剧本内已公开或已透露给你的信息。",
                )
            )
        }
    }

    // ---------------------------------------------------------------- 文本片段

    private fun bookOverviewText(): String = buildString {
        appendLine("书名：${book.title.ifBlank { book.id }}（id=${book.id}）")
        appendLine("类型：${book.type}（${if (book.isManual) "手册式" else if (book.isClassic) "经典推理" else "其他"}）")
        appendLine("人数：${book.players}")
        if (book.meta.author.isNotBlank()) appendLine("作者：${book.meta.author}")
        if (book.meta.source.isNotBlank()) appendLine("来源：${book.meta.source}")
        if (book.meta.tags.isNotEmpty()) appendLine("标签：${book.meta.tags.joinToString("、")}")
        if (book.meta.note.isNotBlank()) appendLine("备注：${book.meta.note}")
        append("共 ${book.roles.size} 个角色、${book.props.size} 个道具、${book.orderedActs().size} 幕、${book.endings.size} 个结局。")
    }

    private fun guideText(): String {
        if (book.guide.isEmpty()) return "（本书没有 guide 指引）"
        return book.guide.joinToString("\n\n") { page ->
            "第 ${page.page} 页${if (page.image.isNotBlank()) "（配图：${page.image}）" else ""}\n${page.text}"
        }
    }

    private fun stateSummaryText(): String {
        val act = book.findAct(state.currentActId)
        val selected = book.findEnding(state.selectedEndingId)
        return buildString {
            appendLine("阶段：${state.phase}")
            appendLine("当前幕：${act?.title?.ifBlank { act.id } ?: "（无）"}（id=${state.currentActId}）")
            appendLine("幕次历史：${state.actHistory.joinToString(" → ").ifEmpty { "（无）" }}")
            appendLine("已翻页：${state.revealedPages.entries.joinToString("；") { "${it.key}=[${it.value.sorted().joinToString(",")}]" }.ifEmpty { "（无）" }}")
            appendLine("已发道具：${state.releasedProps.joinToString("；") { "${it.propId}→${it.to}" }.ifEmpty { "（无）" }}")
            appendLine("已发线索：${state.revealedClues.joinToString("；") { "${it.clueId}→${it.to}" }.ifEmpty { "（无）" }}")
            appendLine("已透露信息：${state.revealedInfo.size} 条")
            append("已选结局：${selected?.let { "${it.name.ifBlank { it.id }}（${it.id}）" } ?: "（未选）"}")
        }
    }

    private fun currentActBriefText(): String {
        val act = book.findAct(state.currentActId)
        val phase = if (state.phase == StoryPhase.PLAYING) "进行中" else "复盘"
        return "当前阶段：$phase\n当前幕：${act?.title?.ifBlank { act.id } ?: "（无）"}（id=${state.currentActId}）"
    }

    private fun currentActDmText(): String {
        val act = book.findAct(state.currentActId) ?: return "（无当前幕）"
        if (act.dm.isEmpty()) return "（当前幕没有 dm 流程文本）"
        return act.dm.joinToString("\n\n") { line ->
            val at = if (line.at.isNotBlank()) "（at=${line.at}）" else ""
            "$at${line.text}"
        }
    }

    private fun currentActActionsText(): String {
        val act = book.findAct(state.currentActId) ?: return "（无当前幕）"
        if (act.actions.isEmpty()) return "（当前幕没有脚本动作）"
        return act.actions.joinToString("\n") { a ->
            "type=${a.type} to=${a.to} pages=${a.pages} prop=${a.prop} options=${a.options} clue=${a.clue} spot=${a.spot} vote=${a.vote} text=${a.text}"
        }
    }

    private fun roleCardText(seat: StorySeat, role: StoryRole?): String {
        if (role == null) return "未找到角色卡（roleId=${seat.roleId}）。请只依据公开信息行动。"
        return buildString {
            appendLine("角色：${role.name.ifBlank { role.id }}（id=${role.id}）")
            if (role.aliases.isNotEmpty()) appendLine("别名：${role.aliases.joinToString("、")}")
            if (role.brief.isNotBlank()) appendLine("简介：${role.brief}")
            if (role.privateText.isNotBlank()) appendLine("私密设定：\n${role.privateText}")
            append("注意：只有你已经翻开的手册页才会出现在下面。")
        }
    }

    private fun revealedPagesText(seat: StorySeat): String {
        val role = book.roles.firstOrNull { it.id == seat.roleId } ?: return "（无角色）"
        val revealed = state.revealedPages[role.id].orEmpty()
        if (revealed.isEmpty()) return "（尚未翻开任何手册页）"
        val pages = role.book.filter { it.n in revealed }.sortedBy { it.n }
        if (pages.isEmpty()) return "（已翻页码 ${revealed.sorted().joinToString(",")} 在角色手册中不存在）"
        return pages.joinToString("\n\n") { p ->
            val act = book.findAct(p.act)
            "第 ${p.n} 页（${act?.title?.ifBlank { act.id } ?: p.act}）\n${p.text}"
        }
    }

    private fun npcCardText(npc: StoryNpc?): String {
        if (npc == null) return "未找到 NPC 角色卡。"
        return buildString {
            appendLine("NPC：${npc.name.ifBlank { npc.id }}（id=${npc.id}）")
            if (npc.brief.isNotBlank()) appendLine("简介：${npc.brief}")
            if (npc.persona.isNotBlank()) appendLine("扮演说明：\n${npc.persona}")
            append("请只以该 NPC 的视角说话；未在角色卡中写明的秘密不会提供给你。")
        }
    }

    private fun publicInfoText(): String {
        val says = events.filter { it.type == StoryEventTypes.DM_SAY && it.detail.isNotBlank() }
        val infos = state.revealedInfo.filter { it.to == STORY_TARGET_ALL }
        if (says.isEmpty() && infos.isEmpty()) return "（暂无公开旁白或公开信息）"
        return buildString {
            says.forEach { appendLine("旁白：${it.detail}").appendLine() }
            infos.forEach { appendLine("公开信息：${it.text}").appendLine() }
        }.trim()
    }

    private fun targetedInfoText(seat: StorySeat): String {
        val list = state.revealedInfo.filter { it.to != STORY_TARGET_ALL && isTargetFor(it.to, seat) }
        if (list.isEmpty()) return "（没有单独透露给你的信息）"
        return list.joinToString("\n") { "第 ${it.actId.ifBlank { "?" }} 幕：${it.text}" }
    }

    private fun propsForSeatText(seat: StorySeat): String {
        val granted = state.releasedProps.filter { isTargetFor(it.to, seat) }
        if (granted.isEmpty()) return "（尚未发放道具给你）"
        return granted.mapNotNull { grant -> book.findProp(grant.propId)?.let { prop -> propText(prop) } }
            .joinToString("\n\n").ifEmpty { "（已发放记录中的道具在 book 中不存在）" }
    }

    private fun cluesForSeatText(seat: StorySeat): String {
        val granted = state.revealedClues.filter { isTargetFor(it.to, seat) }
        if (granted.isEmpty()) return "（尚未透露线索给你）"
        return granted.mapNotNull { grant -> book.findClue(grant.clueId)?.let { clue ->
            "【${clue.title.ifBlank { clue.id }}】${clue.text}"
        } }.joinToString("\n\n").ifEmpty { "（已透露记录中的线索在 book 中不存在）" }
    }

    private fun votesForSeat(playing: Boolean): List<StoryVote> =
        book.votes.filter { playing.not() || it.act.isBlank() || it.act == state.currentActId }

    private fun voteText(vote: StoryVote, includeAnswer: Boolean): String = buildString {
        appendLine("投票：${vote.title.ifBlank { vote.id }}")
        if (vote.question.isNotBlank()) appendLine("问题：${vote.question}")
        if (vote.options.isNotEmpty()) appendLine("选项：${vote.options.joinToString(" / ")}")
        if (includeAnswer && vote.answer.isNotBlank()) append("答案：${vote.answer}")
    }

    private fun reviewEndingText(): String {
        val ending = book.findEnding(state.selectedEndingId)
            ?: return "（未选择结局）"
        return buildString {
            appendLine("已选结局：${ending.name.ifBlank { ending.id }}（${ending.id}）")
            if (ending.condition.isNotBlank()) appendLine("达成条件：${ending.condition}")
            if (ending.pages.isNotEmpty()) {
                appendLine()
                append(ending.pages.joinToString("\n\n") { it.text }.ifBlank { "（结局页无文字）" })
            } else {
                append("（该结局没有定义结局页）")
            }
        }
    }

    private fun truthText(): String {
        val truth = book.truth
        if (truth == null || truth.pages.isEmpty()) return "（本书没有收录真相手册）"
        return truth.pages.joinToString("\n\n") { page ->
            val img = if (page.image.isNotBlank()) "（配图：${page.image}）\n" else ""
            img + page.text
        }
    }

    private fun allRolePagesText(includePrivate: Boolean): String {
        if (book.roles.isEmpty()) return "（无角色）"
        return book.roles.joinToString("\n\n") { role ->
            buildString {
                appendLine("角色：${role.name.ifBlank { role.id }}（id=${role.id}）")
                if (role.brief.isNotBlank()) appendLine("简介：${role.brief}")
                if (includePrivate && role.privateText.isNotBlank()) appendLine("私密设定：${role.privateText}")
                role.book.sortedBy { it.n }.forEach { p ->
                    val act = book.findAct(p.act)
                    appendLine("—— 第 ${p.n} 页（${act?.title?.ifBlank { act.id } ?: p.act}，private=${p.isPrivate}）——")
                    appendLine(p.text)
                }
            }.trim()
        }
    }

    private fun propText(prop: StoryProp): String = buildString {
        appendLine("【${prop.name.ifBlank { prop.id }}】（id=${prop.id}，kind=${prop.kind}，pages=${prop.pages}）")
        if (prop.release != null) {
            appendLine("发放设置：act=${prop.release.act.ifBlank { "任意" }}，to=${prop.release.to.ifBlank { STORY_TARGET_ALL }}")
        }
        if (prop.text.isNotBlank()) appendLine(prop.text)
        prop.pageTexts.sortedBy { it.n }.forEach { page ->
            if (page.text.isNotBlank()) {
                appendLine("—— 道具第 ${page.n} 页 ——")
                appendLine(page.text)
            }
        }
    }

    private fun allPropsText(): String {
        if (book.props.isEmpty()) return "（本书没有道具）"
        return book.props.joinToString("\n\n") { propText(it) }
    }

    private fun allCluesText(includeAnswers: Boolean): String {
        if (book.clues.isEmpty()) return "（本书没有线索）"
        return book.clues.joinToString("\n\n") { clue ->
            buildString {
                appendLine("【${clue.title.ifBlank { clue.id }}】（id=${clue.id}，act=${clue.act.ifBlank { "任意" }}，to=${clue.to.ifBlank { "由 DM 决定" }}）")
                appendLine(clue.text)
                if (includeAnswers && clue.answer.isNotBlank()) append("答案：${clue.answer}")
            }.trim()
        }
    }

    private fun allSpotsText(): String {
        if (book.spots.isEmpty()) return "（本书没有搜证地点）"
        return book.spots.joinToString("\n\n") { spot ->
            "【${spot.name.ifBlank { spot.id }}】（id=${spot.id}，act=${spot.act.ifBlank { "任意" }}）\n${spot.text}" +
                (if (spot.clue.isNotBlank()) "\n关联线索：${spot.clue}" else "")
        }
    }

    private fun allVotesText(includeAnswers: Boolean): String {
        if (book.votes.isEmpty()) return "（本书没有投票）"
        return book.votes.joinToString("\n\n") { voteText(it, includeAnswers) }
    }

    private fun allNpcsText(includeSecrets: Boolean): String {
        if (book.npcs.isEmpty()) return "（本书没有 NPC）"
        return book.npcs.joinToString("\n\n") { npc ->
            buildString {
                appendLine("NPC：${npc.name.ifBlank { npc.id }}（id=${npc.id}，roleId=${npc.roleId.ifBlank { "无" }}）")
                if (npc.brief.isNotBlank()) appendLine("简介：${npc.brief}")
                if (npc.persona.isNotBlank()) appendLine("扮演说明：${npc.persona}")
                if (includeSecrets && npc.secret.isNotBlank()) append("秘密：${npc.secret}")
            }.trim()
        }
    }

    private fun allEndingsText(): String {
        if (book.endings.isEmpty()) return "（本书没有定义结局，可用 finish 直接进入复盘）"
        return book.endings.joinToString("\n\n") { ending ->
            buildString {
                appendLine("结局：${ending.name.ifBlank { ending.id }}（id=${ending.id}）")
                if (ending.condition.isNotBlank()) appendLine("条件：${ending.condition}")
                ending.pages.forEachIndexed { index, page ->
                    appendLine("—— 结局第 ${index + 1} 页 ——")
                    appendLine(page.text)
                }
            }.trim()
        }
    }

    private fun revealedLogText(): String {
        return buildString {
            appendLine("已选结局：${state.selectedEndingId.ifBlank { "（未选）" }}")
            appendLine("已翻页：${state.revealedPages.entries.joinToString("；") { "${it.key}=[${it.value.sorted().joinToString(",")}]" }.ifEmpty { "（无）" }}")
            appendLine("已发道具：${state.releasedProps.joinToString("；") { "${it.propId}→${it.to}" }.ifEmpty { "（无）" }}")
            appendLine("已发线索：${state.revealedClues.joinToString("；") { "${it.clueId}→${it.to}" }.ifEmpty { "（无）" }}")
            val says = events.filter { it.type == StoryEventTypes.DM_SAY }
            if (says.isNotEmpty()) {
                appendLine("公开旁白记录：")
                says.forEach { appendLine("- ${it.detail}") }
            }
            val infos = state.revealedInfo
            if (infos.isNotEmpty()) {
                appendLine("已透露信息：")
                infos.forEach { appendLine("- →${it.to}：${it.text}") }
            }
        }.trim()
    }

    private fun isTargetFor(target: String, seat: StorySeat): Boolean {
        val t = target.trim()
        if (t == STORY_TARGET_ALL) return true
        if (t == seat.id) return true
        if (seat.roleId.isNotBlank() && t == seat.roleId) return true
        if (seat.npcId.isNotBlank() && t == seat.npcId) return true
        return false
    }
}
