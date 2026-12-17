package me.rerere.rikkahub.widget

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalTime

/** 一档节目。[time] 是 24 小时制的 HH:mm。 */
data class RadioProgram(
    val time: String,
    val title: String,
)

/** 一个台：台名、频率、一句介绍、今天的节目单。 */
data class RadioStation(
    val id: String,
    val name: String,
    val frequency: String,
    val tagline: String,
    val programs: List<RadioProgram>,
)

/**
 * 收音机的本地存档与内置节目单。
 *
 * 桌面小组件用的是 RemoteViews，拿不到协程和 DataStore，所以这里只用 SharedPreferences；
 * 电台页和小组件读的是同一份，改台之后重开 App、重启手机都还在。
 */
object RadioWidgetStore {
    const val PREFS_NAME = "radio_widget"

    private const val KEY_STATION_INDEX = "station_index"
    private const val KEY_FAVORITE_IDS = "favorite_ids"

    /** 内置的四个台，对应小组件上的四个旋钮；节目单是示例，先让桌面有东西可看。 */
    val stations: List<RadioStation> = listOf(
        RadioStation(
            id = "wind",
            name = "晚风台",
            frequency = "88.7",
            tagline = "风从窗外过，慢慢说话",
            programs = listOf(
                RadioProgram("07:00", "早安，今天也要好好吃饭"),
                RadioProgram("14:00", "午后闲话 · 听众来信"),
                RadioProgram("21:00", "晚安曲 · 今天辛苦了"),
            ),
        ),
        RadioStation(
            id = "shellac",
            name = "旧唱片台",
            frequency = "96.3",
            tagline = "只放旧歌，沙沙的才好听",
            programs = listOf(
                RadioProgram("08:30", "唱片店开门"),
                RadioProgram("15:00", "老歌点播 · 点一首给从前的你"),
                RadioProgram("22:00", "夜半留声机"),
            ),
        ),
        RadioStation(
            id = "rain",
            name = "雨声台",
            frequency = "101.5",
            tagline = "一直下雨，一直有人在",
            programs = listOf(
                RadioProgram("06:00", "屋檐滴水"),
                RadioProgram("13:00", "雨天午睡 · 白噪音"),
                RadioProgram("23:00", "窗边雨 · 慢慢睡着"),
            ),
        ),
        RadioStation(
            id = "letter",
            name = "深夜信箱台",
            frequency = "107.9",
            tagline = "凌晨一点，念一封没寄出的信",
            programs = listOf(
                RadioProgram("09:00", "上午的信"),
                RadioProgram("16:00", "回信时间"),
                RadioProgram("23:00", "深夜信箱 · 念给你听"),
            ),
        ),
    )

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 上次听的台；存档缺失或越界都回落到第一个台。 */
    fun stationIndex(context: Context): Int {
        if (stations.isEmpty()) return 0
        val stored = prefs(context).getInt(KEY_STATION_INDEX, 0)
        return if (stored in stations.indices) stored else 0
    }

    fun station(context: Context): RadioStation? = stations.getOrNull(stationIndex(context))

    /** 记住当前台，返回落定后的下标（下标按台数取模，越界不崩）。 */
    fun select(context: Context, index: Int): Int {
        if (stations.isEmpty()) return 0
        val size = stations.size
        val safe = ((index % size) + size) % size
        prefs(context).edit().putInt(KEY_STATION_INDEX, safe).apply()
        return safe
    }

    fun favorites(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_FAVORITE_IDS, emptySet())?.toSet().orEmpty()

    /** 收藏 / 取消收藏，返回收藏之后的全集。 */
    fun toggleFavorite(context: Context, stationId: String): Set<String> {
        val current = favorites(context)
        val next = if (stationId in current) current - stationId else current + stationId
        prefs(context).edit().putStringSet(KEY_FAVORITE_IDS, next).apply()
        return next
    }

    /** 现在这个点该播第几个节目（按"最近一个已开始的"算）；节目单为空时返回 -1。 */
    fun currentProgramIndex(station: RadioStation, now: LocalTime = LocalTime.now()): Int {
        if (station.programs.isEmpty()) return -1
        val minutes = now.hour * 60 + now.minute
        var current = 0
        station.programs.forEachIndexed { index, program ->
            if (parseMinutes(program.time) <= minutes) current = index
        }
        return current
    }

    fun currentProgram(station: RadioStation?, now: LocalTime = LocalTime.now()): RadioProgram? {
        if (station == null) return null
        return station.programs.getOrNull(currentProgramIndex(station, now))
    }

    private fun parseMinutes(text: String): Int {
        val parts = text.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return hour * 60 + minute
    }
}
