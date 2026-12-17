package me.rerere.rikkahub.data.soup

import android.content.Context
import java.io.File

/** 玩过的记录存在本地。 */
object SoupStore {
    private const val FILE_NAME = "records.json"
    private const val MAX_QUESTION_NOTES = 20
    private const val MAX_NOTE_LENGTH = 200

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "soup/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context): SoupState {
        val f = file(context)
        if (!f.exists()) return SoupState()
        return runCatching {
            soupJson.decodeFromString<SoupState>(f.readText())
        }.getOrElse { SoupState() }
    }

    @Synchronized
    fun save(context: Context, state: SoupState) {
        runCatching { file(context).writeText(soupJson.encodeToString(state)) }
    }

    fun record(context: Context, record: SoupRecord) {
        val state = load(context)
        val now = System.currentTimeMillis()
        val current = state.current
        val nextCurrent = if (current != null && current.puzzleId == record.puzzleId) {
            current.copy(
                questionCount = maxOf(current.questionCount, record.questions),
                updatedAt = now,
            )
        } else {
            current
        }
        save(
            context,
            state.copy(
                records = (state.records.filterNot { it.puzzleId == record.puzzleId } + record)
                    .takeLast(200),
                current = nextCurrent,
            ),
        )
    }

    fun addQuestion(context: Context, puzzleId: String, note: String? = null) {
        val state = load(context)
        val now = System.currentTimeMillis()
        val existing = state.records.firstOrNull { it.puzzleId == puzzleId }
        val updated = (existing ?: SoupRecord(puzzleId = puzzleId)).copy(
            questions = (existing?.questions ?: 0) + 1,
        )
        val cleanNote = note?.trim()?.take(MAX_NOTE_LENGTH)?.takeIf { it.isNotEmpty() }
        val current = state.current
        val nextCurrent = if (current != null && current.puzzleId == puzzleId) {
            current.copy(
                questionCount = current.questionCount + 1,
                updatedAt = now,
                notes = (current.notes + listOfNotNull(cleanNote)).takeLast(MAX_QUESTION_NOTES),
            )
        } else {
            // 换到另一道题上在问，就把续局跟着切过去，免得卡片指着旧题
            SoupCurrent(
                puzzleId = puzzleId,
                title = SoupCatalogue.find(puzzleId)?.title.orEmpty(),
                startedAt = now,
                updatedAt = now,
                questionCount = updated.questions,
                notes = listOfNotNull(cleanNote),
            )
        }
        save(
            context,
            state.copy(
                records = state.records.filterNot { it.puzzleId == puzzleId } + updated,
                current = nextCurrent,
            ),
        )
    }

    /** 开一碗：同一道题接着开不重置已问的句数，换题才从头记。 */
    fun startCurrent(context: Context, puzzle: SoupPuzzle) {
        val state = load(context)
        val now = System.currentTimeMillis()
        val old = state.current
        val next = if (old != null && old.puzzleId == puzzle.id) {
            old.copy(title = puzzle.title, updatedAt = now)
        } else {
            SoupCurrent(
                puzzleId = puzzle.id,
                title = puzzle.title,
                startedAt = now,
                updatedAt = now,
            )
        }
        save(context, state.copy(current = next))
    }

    /** 直接写一份续局；题号空/传 null 当清掉处理，字段一律裁到上限。 */
    fun saveCurrent(context: Context, current: SoupCurrent?) {
        if (current == null || current.puzzleId.isBlank()) {
            clearCurrent(context)
            return
        }
        val state = load(context)
        val now = System.currentTimeMillis()
        save(
            context,
            state.copy(
                current = current.copy(
                    questionCount = current.questionCount.coerceAtLeast(0),
                    startedAt = current.startedAt.takeIf { it > 0L } ?: now,
                    updatedAt = now,
                    notes = current.notes
                        .map { it.trim().take(MAX_NOTE_LENGTH) }
                        .filter { it.isNotEmpty() }
                        .takeLast(MAX_QUESTION_NOTES),
                ),
            ),
        )
    }

    /** 清掉没猜完的那碗。传了 puzzleId 就只清这一题，不误伤别的题。 */
    fun clearCurrent(context: Context, puzzleId: String? = null) {
        val state = load(context)
        val current = state.current ?: return
        if (puzzleId != null && current.puzzleId != puzzleId) return
        save(context, state.copy(current = null))
    }
}
