package me.rerere.rikkahub.data.story

import kotlinx.serialization.Serializable

/** 存档格式版本；结构不兼容时递增，并在读取处做兼容判断。 */
const val STORY_ARCHIVE_SCHEMA_VERSION: Int = 1

/** 一局结束时的结局结果。 */
@Serializable
data class StoryEndingResult(
    val id: String = "",
    val name: String = "",
    val chosenAt: Long = 0L,
)

/**
 * 一局完整存档。包含选角（seats）、幕次与状态、事件日志、已发道具/线索/信息、
 * 结局、模型分配、开始/结束/更新时间。可用 StoryArchiveCodec 序列化读回。
 */
@Serializable
data class StoryArchive(
    val schemaVersion: Int = STORY_ARCHIVE_SCHEMA_VERSION,
    val bookId: String = "",
    val bookTitle: String = "",
    val bookType: String = "",
    val bookVersion: Int = 2,
    val playerCount: Int = 0,
    val seats: List<StorySeat> = emptyList(),
    val modelAssignments: Map<String, StorySeatModel> = emptyMap(),
    val state: StoryState = StoryState(),
    val events: List<StoryEvent> = emptyList(),
    val ending: StoryEndingResult? = null,
    val startedAt: Long = 0L,
    val endedAt: Long? = null,
    val updatedAt: Long = 0L,
) {
    val isFinished: Boolean get() = endedAt != null && state.phase == StoryPhase.REVIEW
}

/** 存档 JSON 编解码。读取时忽略未知字段；版本高于当前支持版本时拒绝。 */
object StoryArchiveCodec {
    fun encode(archive: StoryArchive): String =
        StoryJson.encodeToString(StoryArchive.serializer(), archive)

    fun encodePretty(archive: StoryArchive): String =
        StoryJsonPretty.encodeToString(StoryArchive.serializer(), archive)

    fun decode(json: String): StoryArchive {
        val archive = StoryJson.decodeFromString(StoryArchive.serializer(), json)
        require(archive.schemaVersion <= STORY_ARCHIVE_SCHEMA_VERSION) {
            "存档版本 ${archive.schemaVersion} 高于当前支持的 $STORY_ARCHIVE_SCHEMA_VERSION，请升级引擎后再读取"
        }
        return archive
    }
}
