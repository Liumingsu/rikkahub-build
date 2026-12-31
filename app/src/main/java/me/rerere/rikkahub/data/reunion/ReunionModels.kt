package me.rerere.rikkahub.data.reunion

import kotlinx.datetime.LocalDateTime

/** 旧导出时间戳一般是 UTC/带偏移的 ISO；转成本地时间，让消息时间戳与原时刻对齐。 */
fun parseReunionTimestamp(raw: String): LocalDateTime? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    runCatching {
        val instant = java.time.Instant.parse(s)
        val ld = java.time.LocalDateTime.ofInstant(instant, java.time.ZoneId.systemDefault())
        return LocalDateTime(ld.year, ld.monthValue, ld.dayOfMonth, ld.hour, ld.minute, ld.second)
    }
    runCatching {
        val odt = java.time.OffsetDateTime.parse(s)
        val ld = odt.atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime()
        return LocalDateTime(ld.year, ld.monthValue, ld.dayOfMonth, ld.hour, ld.minute, ld.second)
    }
    runCatching {
        val ld = java.time.LocalDateTime.parse(s.replace(' ', 'T'))
        return LocalDateTime(ld.year, ld.monthValue, ld.dayOfMonth, ld.hour, ld.minute, ld.second)
    }
    return null
}

/**
 * 重逢档案：一份被导入的旧对话，原文只读保存在独立的 reunion.db。
 * assistantId / character 与现有记忆库同一套身份，始终按助手隔离。
 */
data class ReunionArchive(
    val id: String,
    val assistantId: String,
    val character: String,
    val title: String,
    val sourceId: String,
    val sourceName: String,
    val schema: String,
    val exportedAt: String,
    val importedAt: Long,
    val messageCount: Int,
    val stage: String,
    val progress: Int,
    val progressTotal: Int,
    val statusMessage: String,
    val conversationId: String?,
    val finalMemory: String,
    val finalModel: String,
    val enabled: Boolean,
) {
    val isBusy: Boolean get() = stage in BUSY_STAGES
    val isReady: Boolean get() = stage == ReunionStore.STAGE_READY

    companion object {
        val BUSY_STAGES = setOf(
            ReunionStore.STAGE_CHUNKING,
            ReunionStore.STAGE_INDEXING,
            ReunionStore.STAGE_SUMMARIZING,
        )
    }
}

data class ReunionRound(
    val orderIndex: Int,
    val seq: Int,
    val role: String,
    val timestamp: String,
    val content: String,
    val thinking: String,
    val toolCalls: String,
)

data class ReunionMessage(
    val id: Long,
    val archiveId: String,
    val orderIndex: Int,
    val seq: Int,
    val role: String,
    val timestamp: String,
    val content: String,
    val thinking: String,
    val toolCalls: String,
) {
    val isUser: Boolean get() = role == "user"
    val roleLabel: String get() = if (isUser) "诉诉" else "先生"
}

/**
 * 重逢对话顶部只读历史的一页：按时间从早到晚排列，[hasMore] 表示还有更早的消息。
 */
data class ReunionHistoryPage(
    val messages: List<ReunionMessage>,
    val hasMore: Boolean,
)

data class ReunionChunk(
    val archiveId: String,
    val idx: Int,
    val firstSeq: Int,
    val lastSeq: Int,
    val day: String,
    val text: String,
    val hasVector: Boolean,
)

data class ReunionSummary(
    val archiveId: String,
    val kind: String,
    val seqStart: Int,
    val seqEnd: Int,
    val content: String,
    val createdAt: Long,
    val modelName: String,
) {
    companion object {
        /** 滚动压缩记忆：每次按真实上下文阈值生成的一段第一人称连续记忆。 */
        const val KIND_ROLLING = "rolling"
        /** 旧版一次性章节/总记忆，仅用于兼容已经存在的旧档案。 */
        const val KIND_CHAPTER = "chapter"
        const val KIND_FINAL = "final"
    }
}

class ReunionImportException(message: String) : Exception(message)
