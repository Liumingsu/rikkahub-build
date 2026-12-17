package me.rerere.rikkahub.data.music

import android.content.Context
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 「每日一挑」的落盘记录：一天只挑一次，同一天再打开或再问 AI 都得到同一份歌单。
 */
@Serializable
data class DailyPickRecord(
    val date: String,
    val period: String = "",
    val trackIds: List<String> = emptyList(),
    val note: String = "",
    val createdAtMs: Long = 0L,
)

internal object DailyPlaylistStore {
    private const val DIR_NAME = "music"
    private const val FILE_NAME = "daily_pick.json"

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun load(context: Context): DailyPickRecord? =
        SafeMusicFiles.readJsonOrNull(file(context), DailyPickRecord.serializer())

    fun save(context: Context, record: DailyPickRecord) {
        SafeMusicFiles.writeAtomic(
            file(context),
            musicJson.encodeToString(DailyPickRecord.serializer(), record),
            ownerOnly = true,
        )
    }
}
