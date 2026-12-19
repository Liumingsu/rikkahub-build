package me.rerere.rikkahub.data.heartbeat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 什么时候该醒。 */
@Serializable
enum class SentinelType {
    /** 某个时间点醒一次 */
    ONCE,

    /** 每隔一段时间醒 */
    INTERVAL,

    /** 她多久没说话就醒 */
    CHAT_IDLE,

    /** 每天固定时刻醒，比如道晚安 */
    DAILY,
}

/**
 * 一条"什么时候来找她"的规则。
 *
 * [prompt] 是它自己写的：醒来时想说什么、要做什么。
 */
@Serializable
data class SentinelRule(
    val id: String = java.util.UUID.randomUUID().toString(),
    val name: String = "",
    /** 小图标，取值见 [SentinelIcons.choices] */
    val icon: String = "bell",
    val type: SentinelType = SentinelType.CHAT_IDLE,
    val prompt: String = "",
    val enabled: Boolean = true,

    /** ONCE：什么时刻（毫秒时间戳） */
    val dueAtMs: Long? = null,
    /** INTERVAL：间隔多长（毫秒） */
    val intervalMs: Long? = null,
    /** CHAT_IDLE：沉默多久算久（毫秒） */
    val thresholdMs: Long? = null,
    /** DAILY：每天几点，格式 HH:mm */
    val dailyAt: String? = null,

    /** 免打扰：这段时间不响，HH:mm */
    val quietStart: String? = null,
    val quietEnd: String? = null,

    /** 一天最多响几次 */
    val maxPerDay: Int = 3,
    /** 两次之间至少隔多久（毫秒） */
    val cooldownMs: Long = 30 * 60_000L,
    /** 到点时有多大概率真的响 */
    val probabilityPercent: Int = 100,

    val createdAtMs: Long = System.currentTimeMillis(),
    val lastFiredAtMs: Long? = null,
    /** 已响次数，按天重置，格式 yyyyMMdd -> 次数 */
    val firedByDay: Map<String, Int> = emptyMap(),
)

@Serializable
data class SentinelState(
    val rules: List<SentinelRule> = emptyList(),
    val masterEnabled: Boolean = false,
    /** 每次醒来的记录，最近 50 条 */
    val recentWakes: List<WakeRecord> = emptyList(),
    /** 每次"决定不打扰"的记录，最近 30 条 */
    val recentSkips: List<SkipRecord> = emptyList(),
    /** 她多久内算"正在聊天"，这期间不打扰 */
    val presenceWindowMinutes: Int = 5,
)

@Serializable
data class SkipRecord(
    val atMs: Long,
    val ruleName: String,
    val reason: String,
)

@Serializable
data class WakeRecord(
    val atMs: Long,
    val ruleName: String,
    val text: String,
    val delivered: Boolean = true,
)

internal val sentinelJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 哨兵可挑的小图标。存 key，界面和工具共用一份清单。 */
object SentinelIcons {
    val choices = listOf(
        "bell", "moon", "sun", "star", "heart", "clock",
        "home", "zap", "idea", "chat", "phone", "hand",
    )

    fun normalize(raw: String?): String =
        raw?.trim()?.lowercase()?.takeIf { it in choices } ?: "bell"

    fun label(raw: String?): String = when (normalize(raw)) {
        "bell" -> "铃铛"
        "moon" -> "月亮"
        "sun" -> "太阳"
        "star" -> "星星"
        "heart" -> "心"
        "clock" -> "钟"
        "home" -> "家"
        "zap" -> "闪电"
        "idea" -> "灯泡"
        "chat" -> "对话"
        "phone" -> "手机"
        "hand" -> "手"
        else -> "铃铛"
    }
}
