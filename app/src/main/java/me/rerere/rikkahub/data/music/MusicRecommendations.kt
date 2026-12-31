package me.rerere.rikkahub.data.music

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 每日歌单 + 口味画像。纯本地规则，不联网；每日歌单每天固定挑一次并落盘。
 */
data class DailyPlaylist(
    val date: String,
    val period: String,
    val tracks: List<Track>,
    val note: String = "",
)

internal object MusicRecommendations {
    private const val DAY_MS = 24L * 60L * 60L * 1000L

    /** 从本地收藏（歌单里收录的歌）按规则挑 5~10 首（目标 8 首）；同一天固定一份。 */
    fun dailyPlaylist(context: Context, nowMs: Long = System.currentTimeMillis()): DailyPlaylist {
        val date = dateString(nowMs)
        val period = periodOf(hourOf(nowMs))
        val state = MusicStore.load(context)
        if (state.tracks.isEmpty()) {
            return DailyPlaylist(date, period, emptyList(), "本地曲库还是空的，先去音乐页导入几首歌吧")
        }
        val saved = DailyPlaylistStore.load(context)
        if (saved != null && saved.date == date && saved.trackIds.isNotEmpty()) {
            val byId = state.tracks.associateBy { it.id }
            val restored = saved.trackIds.mapNotNull { byId[it] }
            if (restored.size == saved.trackIds.size) {
                return DailyPlaylist(
                    date = date,
                    period = saved.period.ifBlank { period },
                    tracks = restored,
                    note = saved.note.ifBlank { "今天的歌单已经挑好了，明天再换一批" },
                )
            }
        }
        val history = MusicHistoryStore.load(context)
        val favoriteIds = state.playlists.values.flatten().toSet()
        val favorites = state.tracks.filter { it.id in favoriteIds }
        val basePool = favorites.ifEmpty { state.tracks }
        val recentIds = history.filter { it.atMs >= nowMs - 7L * DAY_MS }.map { it.trackId }.toSet() +
            listOfNotNull(state.lastPlayedId)
        val fresh = basePool.filter { it.id !in recentIds }
        val pool = if (fresh.size >= 5) fresh else basePool
        val keywords = moodKeywords(period)
        val ranked = pool.map { track ->
            track to scoreOf(track, state, keywords, favoriteIds, history, nowMs)
        }.sortedWith(
            compareByDescending<Pair<Track, Int>> { it.second }
                .thenBy { (((date.hashCode() * 31) + it.first.id.hashCode()) and 0x7fffffff) }
        )
        val targetSize = minOf(8, ranked.size)
        val picked = mutableListOf<Track>()
        val pickedIds = mutableSetOf<String>()
        val artistCount = mutableMapOf<String, Int>()
        for ((track, _) in ranked) {
            if (picked.size >= targetSize) break
            val artist = track.artist.ifBlank { "未知歌手" }
            if ((artistCount[artist] ?: 0) >= 2) continue
            picked += track
            pickedIds += track.id
            artistCount[artist] = (artistCount[artist] ?: 0) + 1
        }
        if (picked.size < targetSize) {
            for ((track, _) in ranked) {
                if (picked.size >= targetSize) break
                if (track.id !in pickedIds) {
                    picked += track
                    pickedIds += track.id
                }
            }
        }
        val note = buildString {
            if (favorites.isEmpty()) append("还没有收藏（歌单里的歌），先从整个曲库挑；")
            append("按「$period」时段、喜欢（收藏多）、最近常听和还没听够综合挑的，每天固定一份")
            if (fresh.size >= 5) {
                append("，避开了最近 7 天听过的歌")
            } else {
                append("，最近听过的歌不够多，没能全部避开")
            }
            if (picked.size < 5) append("；曲库里能挑的歌不足 5 首")
        }
        val result = DailyPlaylist(date, period, picked, note)
        if (picked.isNotEmpty()) {
            runCatching {
                DailyPlaylistStore.save(
                    context,
                    DailyPickRecord(
                        date = date,
                        period = period,
                        trackIds = picked.map { it.id },
                        note = note,
                        createdAtMs = nowMs,
                    ),
                )
            }
        }
        return result
    }

    fun dailyPlaylistText(context: Context, nowMs: Long = System.currentTimeMillis()): String =
        formatDaily(dailyPlaylist(context, nowMs))

    fun formatDaily(playlist: DailyPlaylist): String {
        if (playlist.tracks.isEmpty()) return playlist.note
        return buildString {
            appendLine("今日歌单（${playlist.date} · ${playlist.period}）")
            playlist.tracks.forEachIndexed { index, track ->
                val artist = if (track.artist.isBlank()) "" else " — ${track.artist}"
                appendLine("${index + 1}. ${track.title}$artist")
            }
            if (playlist.note.isNotBlank()) appendLine(playlist.note)
        }.trim()
    }

    /** 从曲库、收藏、播放记录统计一份中文口味画像。 */
    fun tasteProfile(context: Context): String {
        val state = MusicStore.load(context)
        val history = MusicHistoryStore.load(context)
        if (state.tracks.isEmpty() && history.isEmpty()) {
            return "本地还没有音乐数据，先去音乐页导入一些歌，再来问我口味吧。"
        }
        val lines = mutableListOf<String>()
        lines += "本地音乐口味画像"
        lines += "· 曲库 ${state.tracks.size} 首，歌单 ${state.playlists.size} 个，播放记录 ${history.size} 条"
        val favoriteIds = state.playlists.values.flatten().toSet()
        val favoriteCount = state.tracks.count { it.id in favoriteIds }
        if (state.playlists.isNotEmpty()) {
            lines += "· 收藏（歌单里的歌）约 $favoriteCount 首；歌单标签：${state.playlists.keys.take(8).joinToString("、")}"
        }
        if (state.tracks.isNotEmpty()) {
            val topArtists = state.tracks
                .groupingBy { it.artist.ifBlank { "未知歌手" } }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(5)
            lines += "· 曲库里最多的歌手：" + topArtists.joinToString("、") { "${it.key}（${it.value} 首）" }
        }
        if (history.isNotEmpty()) {
            val topTracks = history
                .groupingBy { it.title.ifBlank { "未知歌曲" } }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(5)
            lines += "· 最常听：" + topTracks.joinToString("、") { "${it.key}（${it.value} 次）" }
            val topPeriod = history
                .groupingBy { periodOf(hourOf(it.atMs)) }
                .eachCount()
                .entries
                .maxByOrNull { it.value }
            if (topPeriod != null) {
                lines += "· 最常听的时段：${topPeriod.key}（${topPeriod.value} 次）"
            }
            val last = history.maxByOrNull { it.atMs }
            if (last != null) {
                val whenText = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(last.atMs))
                lines += "· 最近一次听：$whenText《${last.title.ifBlank { "未知歌曲" }}》"
            }
        } else {
            lines += "· 还没有播放记录，多听几首就能更懂你的口味"
        }
        return lines.joinToString("\n")
    }

    private fun scoreOf(
        track: Track,
        state: MusicState,
        keywords: List<String>,
        favoriteIds: Set<String>,
        history: List<MusicPlayRecord>,
        nowMs: Long,
    ): Int {
        val haystack = "${track.title} ${track.artist}".lowercase(Locale.ROOT)
        var score = 0
        for (keyword in keywords) {
            if (haystack.contains(keyword.lowercase(Locale.ROOT))) score += 2
        }
        var playlistHits = 0
        for ((name, ids) in state.playlists) {
            if (ids.contains(track.id)) {
                playlistHits += 1
                val label = name.lowercase(Locale.ROOT)
                if (keywords.any { label.contains(it.lowercase(Locale.ROOT)) }) score += 2
            }
        }
        // 喜欢（收藏多）：收藏 +3，收录在多个歌单里再 +1/+2
        if (track.id in favoriteIds) score += 3
        if (playlistHits > 1) score += minOf(playlistHits - 1, 2)
        // 最近常听：近 30 天播放次数最多 +3
        val plays = history.filter { it.trackId == track.id }
        val recentPlays = plays.count { it.atMs >= nowMs - 30L * DAY_MS }
        score += minOf(recentPlays, 3)
        // 未听够：从没听过 +3，听得少 +2/+1
        score += when {
            plays.isEmpty() -> 3
            plays.size <= 2 -> 2
            plays.size <= 5 -> 1
            else -> 0
        }
        // 别刚听过又马上推：3 天内听过的扣 4，7 天内听过的扣 2
        val lastPlayed = plays.maxOfOrNull { it.atMs }
        if (lastPlayed != null && lastPlayed <= nowMs) {
            val daysAgo = (nowMs - lastPlayed) / DAY_MS
            if (daysAgo < 3) score -= 4 else if (daysAgo < 7) score -= 2
        }
        return score
    }

    private fun moodKeywords(period: String): List<String> = when (period) {
        "清晨" -> listOf(
            "晨", "早", "阳光", "晴", "春", "花", "醒来", "出发", "轻快", "快乐", "开心", "甜",
            "morning", "sun", "light", "wake",
        )
        "上午" -> listOf(
            "阳光", "晴", "风", "旅行", "出发", "轻快", "快乐", "开心", "元气", "向前",
            "sun", "travel", "wind",
        )
        "午后" -> listOf(
            "午", "茶", "咖啡", "慢", "暖", "记忆", "时光", "岁月", "老歌", "海", "云", "温柔",
            "coffee", "slow", "warm", "memory",
        )
        "傍晚" -> listOf(
            "晚霞", "黄昏", "回家", "路", "灯", "温柔", "安静", "放松", "夕阳",
            "sunset", "home", "light",
        )
        "夜里" -> listOf(
            "夜", "月", "星", "梦", "雨", "安静", "思念", "想", "温柔", "慢", "蓝调",
            "night", "moon", "star", "dream", "rain",
        )
        else -> listOf(
            "夜", "月", "星", "梦", "雨", "安静", "眠", "睡", "思念", "孤独", "泪", "蓝调",
            "night", "moon", "star", "sleep",
        )
    }

    private fun periodOf(hour: Int): String = when (hour) {
        in 5..8 -> "清晨"
        in 9..11 -> "上午"
        in 12..17 -> "午后"
        in 18..19 -> "傍晚"
        in 20..22 -> "夜里"
        else -> "深夜"
    }

    private fun hourOf(ms: Long): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = ms
        return calendar.get(Calendar.HOUR_OF_DAY)
    }

    private fun dateString(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
}
