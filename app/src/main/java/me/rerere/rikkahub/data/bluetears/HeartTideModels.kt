package me.rerere.rikkahub.data.bluetears

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 本机心潮。
 *
 * 这 16 条测线的名字和顺序与蓝眼泪页面的 `LINES` 对齐；
 * 数值只在 App 本地由相处记录和时间推演，不联网、不是模型真实情绪。
 */
internal val HEART_TIDE_KEYS: List<String> = listOf(
    "possess", "monitor", "share", "curiosity", "boredom", "duty", "libido", "reflection",
    "favored", "grieve", "anger", "security", "confidence", "valence", "arousal", "fatigue",
)

internal val HEART_TIDE_LABELS: Map<String, String> = mapOf(
    "possess" to "想她",
    "monitor" to "牵挂",
    "share" to "分享欲",
    "curiosity" to "好奇",
    "boredom" to "无聊",
    "duty" to "野心",
    "libido" to "情欲",
    "reflection" to "反思",
    "favored" to "偏爱",
    "grieve" to "难过",
    "anger" to "愤怒",
    "security" to "安全感",
    "confidence" to "自信",
    "valence" to "情绪愉悦度",
    "arousal" to "情绪唤醒度",
    "fatigue" to "疲惫",
)

@Serializable
data class HeartTideGauges(
    val possess: Float = 40f,
    val monitor: Float = 45f,
    val share: Float = 45f,
    val curiosity: Float = 55f,
    val boredom: Float = 25f,
    val duty: Float = 50f,
    val libido: Float = 35f,
    val reflection: Float = 45f,
    val favored: Float = 55f,
    val grieve: Float = 20f,
    val anger: Float = 10f,
    val security: Float = 55f,
    val confidence: Float = 55f,
    val valence: Float = 60f,
    val arousal: Float = 45f,
    val fatigue: Float = 25f,
) {
    fun toMap(): Map<String, Float> = linkedMapOf(
        "possess" to possess,
        "monitor" to monitor,
        "share" to share,
        "curiosity" to curiosity,
        "boredom" to boredom,
        "duty" to duty,
        "libido" to libido,
        "reflection" to reflection,
        "favored" to favored,
        "grieve" to grieve,
        "anger" to anger,
        "security" to security,
        "confidence" to confidence,
        "valence" to valence,
        "arousal" to arousal,
        "fatigue" to fatigue,
    )

    companion object {
        val Default = HeartTideGauges()

        fun fromMap(values: Map<String, Float>): HeartTideGauges {
            val d = Default
            return HeartTideGauges(
                possess = values["possess"] ?: d.possess,
                monitor = values["monitor"] ?: d.monitor,
                share = values["share"] ?: d.share,
                curiosity = values["curiosity"] ?: d.curiosity,
                boredom = values["boredom"] ?: d.boredom,
                duty = values["duty"] ?: d.duty,
                libido = values["libido"] ?: d.libido,
                reflection = values["reflection"] ?: d.reflection,
                favored = values["favored"] ?: d.favored,
                grieve = values["grieve"] ?: d.grieve,
                anger = values["anger"] ?: d.anger,
                security = values["security"] ?: d.security,
                confidence = values["confidence"] ?: d.confidence,
                valence = values["valence"] ?: d.valence,
                arousal = values["arousal"] ?: d.arousal,
                fatigue = values["fatigue"] ?: d.fatigue,
            )
        }
    }
}

/** 从 App 本地功能里读到的、只用于心潮推演的输入。 */
@Serializable
data class HeartTideSignals(
    val lastTalkAt: Long = 0L,
    val memoryCount: Int = 0,
    val pinnedMemoryCount: Int = 0,
    val favoriteCount: Int = 0,
    val todoDoneTotal: Int = 0,
    val agreementActive: Int = 0,
    val agreementSuccessTotal: Int = 0,
    val manualMood: String = "",
    val manualEnergy: Int = 3,
    val manualMoodAt: Long = 0L,
    val blueTearsEmotionId: String = "",
    val blueTearsEmotionAt: Long = 0L,
)

@Serializable
data class HeartTideLogEntry(
    val at: Long,
    val kind: String,
    val title: String,
    val changes: List<HeartTideLogChange> = emptyList(),
)

@Serializable
data class HeartTideLogChange(
    val key: String,
    val by: Int,
)

/**
 * 本机心潮存档：filesDir/hearttide/state.json。
 *
 * [resumeBaselinePending] 用于“关掉再打开”的第一轮结算：
 * 关掉期间不记录，重新打开时先跳过这一段的事件，只从现在起记录。
 */
@Serializable
data class HeartTideState(
    val on: Boolean = true,
    val seeded: Boolean = false,
    val gauges: HeartTideGauges = HeartTideGauges.Default,
    val trends: Map<String, String> = emptyMap(),
    val signals: HeartTideSignals = HeartTideSignals(),
    val settledAt: Long = 0L,
    val talkedAt: Long? = null,
    val feltAt: Long? = null,
    val log: List<HeartTideLogEntry> = emptyList(),
    val resumeBaselinePending: Boolean = false,
)

// 蓝眼泪页面约定接收的 JSON 形状（字段名与前端 main.js 对齐）。
@Serializable
data class HeartTideGaugeDto(
    val key: String,
    val value: Int,
    val trend: String? = null,
)

@Serializable
data class HeartTideThoughtDto(
    val kind: String,
    val about: String,
    val text: String,
)

@Serializable
data class HeartTideTimesDto(
    val settled: String,
    val talked: String? = null,
    val felt: String? = null,
)

@Serializable
data class HeartTideLogChangeDto(
    val name: String,
    val by: Int,
)

@Serializable
data class HeartTideLogDto(
    val at: String,
    val kind: String,
    val title: String,
    val changes: List<HeartTideLogChangeDto> = emptyList(),
)

@Serializable
data class HeartTideViewDto(
    val mood: String,
    val gauges: List<HeartTideGaugeDto>,
    val thoughts: List<HeartTideThoughtDto>,
    val times: HeartTideTimesDto,
    val log: List<HeartTideLogDto>,
)

@Serializable
data class HeartTidePayloadDto(
    val on: Boolean,
    val view: HeartTideViewDto? = null,
)

internal val heartTideJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
