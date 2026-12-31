package me.rerere.rikkahub.data.music

import android.content.Context
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 播放历史（本地曲库）。供「每日歌单」避开最近听过、口味画像统计用。
 * 坏文件按空历史处理，不覆盖原文件。
 */
@Serializable
data class MusicPlayRecord(
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val atMs: Long,
    val source: String = "local",
)

internal object MusicHistoryStore {
    private const val DIR_NAME = "music"
    private const val FILE_NAME = "listen_together_history.json"
    private const val MAX_RECORDS = 500

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun load(context: Context): List<MusicPlayRecord> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            musicJson.decodeFromString<List<MusicPlayRecord>>(f.readText())
        }.getOrElse { emptyList() }
    }

    @Synchronized
    fun record(context: Context, track: Track) {
        val current = load(context)
        val next = (current + MusicPlayRecord(
            trackId = track.id,
            title = track.title,
            artist = track.artist,
            atMs = System.currentTimeMillis(),
        )).takeLast(MAX_RECORDS)
        runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, FILE_NAME + ".tmp")
            tmp.writeText(musicJson.encodeToString(next))
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }
}
