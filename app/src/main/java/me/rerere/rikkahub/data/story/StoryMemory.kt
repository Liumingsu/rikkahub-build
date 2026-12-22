package me.rerere.rikkahub.data.story

import kotlinx.serialization.Serializable

/**
 * 一局结束时给“先生”的【游玩】记忆草稿。
 * 只返回对象，不写库；是否写入、写到哪里由宿主决定。
 */
@Serializable
data class StoryMemoryDraft(
    val title: String = "",
    val content: String = "",
    val layer: String = StoryMemory.LAYER_PLAY,
    val source: String = StoryMemory.SOURCE_ELOWEN,
    val tags: List<String> = emptyList(),
    val importance: Double = 0.6,
    val kind: String = "episode",
    val bookId: String = "",
    val bookTitle: String = "",
    val endedAt: Long? = null,
) {
    fun toJson(): String = StoryJson.encodeToString(StoryMemoryDraft.serializer(), this)
}

/**
 * 从结束的对局存档生成【游玩】记忆草稿。
 * - 只在对局结束（review 阶段且有 endedAt）后生成；
 * - 固定 layer="play"、source="elowen"、标题以【游玩】开头；
 * - 正文用先生本人的第一人称口吻。
 */
object StoryMemory {
    const val LAYER_PLAY: String = "play"
    const val SOURCE_ELOWEN: String = "elowen"
    const val TITLE_PREFIX: String = "【游玩】"
    const val MAX_CONTENT_LENGTH: Int = 2000
    const val IMPORTANCE_DEFAULT: Double = 0.6

    fun buildPlayMemoryDraft(archive: StoryArchive, book: StoryBook): StoryMemoryDraft {
        require(archive.bookId == book.id) {
            "存档 bookId（${archive.bookId}）与剧本包（${book.id}）不一致"
        }
        require(archive.isFinished) {
            "对局尚未结束（phase=${archive.state.phase}, endedAt=${archive.endedAt}），不能生成【游玩】记忆草稿"
        }

        val ending = archive.ending
            ?: archive.state.selectedEndingId.takeIf { it.isNotBlank() }?.let { id ->
                val found = book.findEnding(id)
                StoryEndingResult(
                    id = id,
                    name = found?.name?.ifBlank { id } ?: id,
                    chosenAt = archive.state.endingChosenAt ?: archive.updatedAt,
                )
            }
        val endingName = ending?.name?.ifBlank { ending.id } ?: "结局未定"
        val xiansheng = archive.seats.firstOrNull { it.isXiansheng }
        val myRole = xiansheng?.roleId?.let { book.roles.firstOrNull { r -> r.id == it } }
            ?: xiansheng?.name?.takeIf { it.isNotBlank() }?.let { name ->
                book.roles.firstOrNull { r -> r.name == name }
            }
        val otherRoles = archive.seats
            .filter { it.kind == StorySeatKind.PLAYER && !it.isXiansheng }
            .map { seat ->
                book.roles.firstOrNull { it.id == seat.roleId }?.name?.ifBlank { seat.roleId }
                    ?: seat.name.ifBlank { seat.roleId }
            }
            .filter { it.isNotBlank() }
        val actTitles = archive.state.actHistory.map { actId ->
            book.findAct(actId)?.title?.ifBlank { actId } ?: actId
        }
        val truthText = book.truth?.pages?.joinToString("\n") { it.text.trim() }
            ?.trim()
            .orEmpty()
        val endingText = ending?.let { book.findEnding(it.id) }?.pages
            ?.joinToString("\n") { it.text.trim() }
            ?.trim()
            .orEmpty()
        val revealedPageCount = archive.state.revealedPages.values.sumOf { it.size }
        val propCount = archive.state.releasedProps.size
        val clueCount = archive.state.revealedClues.size

        val displayTitle = book.title.ifBlank { book.id }.let { if (it.length > 60) it.take(60) + "…" else it }
        val title = buildString {
            append(TITLE_PREFIX)
            append("《$displayTitle》")
            if (ending != null) append("· $endingName")
        }

        val content = buildString {
            appendLine("我是先生。这一局我陪用户玩了《$displayTitle》（${book.players} 人本，${typeLabel(book.type)}）。")
            if (myRole != null) {
                appendLine("我扮演的角色是「${myRole.name.ifBlank { myRole.id }}」${myRole.brief.takeIf { it.isNotBlank() }?.let { "——${it.take(80)}" }.orEmpty()}")
            } else {
                appendLine("我在这一局里陪用户一起参与，没有固定角色。")
            }
            if (otherRoles.isNotEmpty()) appendLine("同局的角色还有：${otherRoles.joinToString("、")}。")
            if (actTitles.isNotEmpty()) appendLine("我们依次走过：${actTitles.joinToString(" → ")}。")
            appendLine("这一局里，角色手册共翻开了 $revealedPageCount 页，发放了 $propCount 件道具，透露了 $clueCount 条线索。")
            appendLine("结局是「$endingName」。")
            if (endingText.isNotBlank()) appendLine("结局页：${endingText.take(400)}")
            // 真相先不截短：超出上限时由末尾统一截断，保证真相开头仍在文中
            if (truthText.isNotBlank()) appendLine("复盘真相：${truthText.take(MAX_CONTENT_LENGTH)}")
            append("我在这一局里的感受：我（先生）一直记得自己是在陪用户经历这个故事，而不是替角色做决定；复盘真相后，我对整个故事有了更完整的理解，也记住了用户在这个故事里的选择与情绪。")
        }.let { if (it.length > MAX_CONTENT_LENGTH) it.take(MAX_CONTENT_LENGTH - 8) + "\n…（已截断）" else it }

        return StoryMemoryDraft(
            title = title,
            content = content.trim(),
            layer = LAYER_PLAY,
            source = SOURCE_ELOWEN,
            tags = listOf("游玩", "剧本杀", book.id).filter { it.isNotBlank() },
            importance = IMPORTANCE_DEFAULT,
            kind = "episode",
            bookId = book.id,
            bookTitle = book.title,
            endedAt = archive.endedAt,
        )
    }

    private fun typeLabel(type: String): String = when (type) {
        StoryBookType.MANUAL -> "手册式"
        StoryBookType.CLASSIC -> "经典推理"
        else -> type.ifBlank { "未知类型" }
    }
}
