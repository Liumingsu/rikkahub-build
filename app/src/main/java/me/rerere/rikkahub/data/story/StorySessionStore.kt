package me.rerere.rikkahub.data.story

import android.content.Context
import kotlinx.serialization.Serializable
import java.io.File

/** 群聊里的一行话（kind: player=诉诉 / xiansheng=先生演的玩家 / other=其他 AI 席位 / dm=主持人 / system=系统提示）。 */
@Serializable
data class StoryChatLine(
    val kind: String = "system",
    val seatId: String = "",
    val name: String = "",
    val text: String = "",
    val at: Long = 0L,
)

/** 一局剧本杀的本地存档：引擎存档 + 群聊记录 + 座位映射。每个剧本只保留最近一局。 */
@Serializable
data class StorySessionRecord(
    val bookId: String = "",
    val archive: StoryArchive = StoryArchive(),
    val transcript: List<StoryChatLine> = emptyList(),
    val humanSeatId: String = "",
    val xianshengSeatId: String = "",
    val savedAt: Long = 0L,
)

object StorySessionStore {
    private fun dir(context: Context): File = File(context.filesDir, "story/sessions")

    private fun file(context: Context, bookId: String): File = File(dir(context), "$bookId.json")

    fun load(context: Context, bookId: String): StorySessionRecord? = runCatching {
        val f = file(context, bookId)
        if (!f.isFile) return null
        val rec = StoryJson.decodeFromString(StorySessionRecord.serializer(), f.readText(Charsets.UTF_8))
        rec.takeIf { it.bookId == bookId && it.archive.bookId == bookId }
    }.getOrNull()

    fun save(context: Context, record: StorySessionRecord) {
        runCatching {
            dir(context).mkdirs()
            val target = file(context, record.bookId)
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(StoryJson.encodeToString(StorySessionRecord.serializer(), record), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun delete(context: Context, bookId: String) {
        runCatching { file(context, bookId).delete() }
    }
}
