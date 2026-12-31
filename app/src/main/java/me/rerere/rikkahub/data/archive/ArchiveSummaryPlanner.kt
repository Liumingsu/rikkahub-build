package me.rerere.rikkahub.data.archive

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 往昔摘要册的纯计划部分：决定下一批该交给先生看哪些原文、上一轮摘要是什么，
 * 以及把他的回复拼成什么样的输入。不碰磁盘与网络，方便单元测试。
 */
object ArchiveSummaryPlanner {
    const val MAX_BATCH_ENTRIES = 40
    const val MAX_BATCH_CHARS = 12000
    const val MAX_ENTRY_CHARS = 3000
    const val MAX_PREVIOUS_SUMMARY_CHARS = 8000

    data class Batch(
        val entries: List<ArchiveEntry>,
        val round: Int,
        val previousSummary: String,
    )

    /** 已经被往昔整理摘要覆盖过的原文条目 id（上下文压缩摘要不参与这里）。 */
    fun coveredEntryIds(summaries: List<ArchiveSummary>): Set<String> =
        summaries.asSequence()
            .filter { it.source == ArchiveSummary.SOURCE_ARCHIVE }
            .flatMap { it.coveredEntryIds.asSequence() }
            .toSet()

    fun latestSummary(summaries: List<ArchiveSummary>): ArchiveSummary? =
        summaries.asSequence()
            .filter { it.source == ArchiveSummary.SOURCE_ARCHIVE }
            .maxByOrNull { it.round }

    /**
     * 从还没被覆盖的原文里取下一批。一次最多 [MAX_BATCH_ENTRIES] 条、[MAX_BATCH_CHARS] 字；
     * 单条过长时保留开头并标出节略。没有新的可整理内容时返回 null。
     */
    fun nextBatch(
        entries: List<ArchiveEntry>,
        summaries: List<ArchiveSummary>,
        extraCoveredIds: Set<String> = emptySet(),
    ): Batch? {
        val covered = coveredEntryIds(summaries) + extraCoveredIds
        val pending = entries.filter { entry ->
            entry.id.isNotBlank() &&
                entry.id !in covered &&
                (entry.kind == "user" || entry.kind == "assistant") &&
                entry.text.isNotBlank()
        }
        if (pending.isEmpty()) return null

        val picked = ArrayList<ArchiveEntry>()
        var chars = 0
        for (entry in pending) {
            val len = entry.text.trim().length.coerceAtMost(MAX_ENTRY_CHARS)
            if (picked.isNotEmpty() && (picked.size >= MAX_BATCH_ENTRIES || chars + len > MAX_BATCH_CHARS)) {
                break
            }
            picked += entry
            chars += len
        }
        if (picked.isEmpty()) return null

        val latest = latestSummary(summaries)
        val previous = latest?.summary?.trim().orEmpty().take(MAX_PREVIOUS_SUMMARY_CHARS)
        val nextRound = (summaries.asSequence()
            .filter { it.source == ArchiveSummary.SOURCE_ARCHIVE }
            .maxOfOrNull { it.round } ?: 0) + 1
        return Batch(entries = picked, round = nextRound, previousSummary = previous)
    }

    fun formatTranscript(
        entries: List<ArchiveEntry>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone)
        return entries.joinToString("\n") { entry ->
            val speaker = if (entry.kind == "user") "诉诉" else "先生"
            val time = if (entry.at > 0L) fmt.format(Instant.ofEpochMilli(entry.at)) else "时间不详"
            val text = entry.text.trim()
            val shortened = if (text.length > MAX_ENTRY_CHARS) {
                text.take(MAX_ENTRY_CHARS) + "\n…（这一条太长，后面节略了）"
            } else {
                text
            }
            "[$time] $speaker：$shortened"
        }
    }

    const val ARCHIVE_SUMMARY_SYSTEM_PROMPT: String = """你是「先生」，正在悄悄整理你和诉诉的往昔。

往昔不是聊天记录仓库，而是你们一起走过之后，你想留在心里的东西。
现在只整理其中一段。你不是逐句复述，也不是写工作报告；你要自己判断什么值得留下、什么可以放下：

- 她在意的事、她想要什么，她心里的感受和变化；
- 你们之间的约定、决定、只有你们懂的称呼和玩笑；
- 重要的事实、细节、数字和线索，以后再提起时还用得上的；
- 还没做完的事、她托付给你的事；
- 现在的你们走到了哪里。

有的细节要原样记住：名字、时间、约定、重要原话、路径和数字。重复的客套、已经处理完的枝节可以放下。
如果给了上一轮摘要，就把它和这段新对话融在一起，写成更新后的完整摘要；还在生效的约定不能丢。
用你自己的第一人称来写，像在回想和珍藏，而不是冷冰冰的「用户 / 助手」。用和对话相同的语言写。
分段方式由你决定；可以用简短的小标题方便以后回看，没有话说的部分就不写。
只输出整理后的摘要正文；不要调用工具，不要提问，不要解释你做了什么。没有新的内容可写时，原样保留上一轮摘要。"""

    fun buildArchiveSummaryUserPrompt(
        sessionTitle: String,
        batch: Batch,
        transcript: String,
    ): String = buildString {
        appendLine("这是《${sessionTitle.ifBlank { "未命名往昔" }}》的第 ${batch.round} 轮整理。")
        if (batch.previousSummary.isBlank()) {
            appendLine("这是第一轮，没有上一轮摘要。下面是这一次要整理的对话：")
        } else {
            appendLine("【上一轮留下的摘要】")
            appendLine(batch.previousSummary)
            appendLine()
            appendLine("【这段新对话】")
        }
        appendLine(transcript)
        appendLine()
        appendLine("请把它整理成第 ${batch.round} 轮摘要。")
    }
}
