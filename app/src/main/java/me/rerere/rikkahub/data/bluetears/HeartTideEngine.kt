package me.rerere.rikkahub.data.bluetears

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * 本机心潮的纯 Kotlin 推演规则。
 *
 * 只读本地状态与 [HeartTideSignals]，不碰网络、模型或 Android API；
 * 便于用 JVM 单测验证。它是“先生在 App 里的陪伴状态”，不是模型真实情绪。
 */
object HeartTideEngine {
    private const val HOUR_MS = 3_600_000.0
    private const val TAU_HOURS = 2.0
    private const val LOG_LIMIT = 60

    private val NEGATIVE_WORDS = listOf(
        "难过", "伤心", "委屈", "哭", "低落", "崩溃", "孤独", "寂寞", "害怕",
        "焦虑", "不安", "烦", "生气", "愤怒", "气死", "累", "疲惫", "困",
    )
    private val POSITIVE_WORDS = listOf(
        "开心", "高兴", "快乐", "幸福", "喜欢", "甜", "轻松", "舒服", "满足",
        "安心", "平静", "期待", "好",
    )

    /**
     * 把上一次存档推进到 [now]。
     *
     * - 心潮关掉时不推进，也不记录；
     * - 第一次打开会直接落到当前目标，并写一条「心潮醒来」；
     * - 从关闭再打开时，先跳过关掉期间累积的差值，只从现在起记录。
     */
    fun settle(
        previous: HeartTideState,
        signals: HeartTideSignals,
        now: Long,
    ): HeartTideState {
        if (!previous.on) return previous

        val first = !previous.seeded || previous.settledAt <= 0L
        val resumed = previous.resumeBaselinePending && !first
        val prevMap = previous.gauges.toMap().mapValues { it.value.coerceIn(0f, 100f) }
        val elapsedHours = if (first) {
            1.0
        } else {
            (now - previous.settledAt).coerceAtLeast(0L) / HOUR_MS
        }
        val blend = if (first) {
            1.0
        } else {
            1.0 - exp(-elapsedHours / TAU_HOURS)
        }
        val targets = target(signals, now)
        val next = LinkedHashMap<String, Float>()
        HEART_TIDE_KEYS.forEach { key ->
            val oldValue = prevMap[key] ?: 50f
            val targetValue = (targets[key] ?: 50f).coerceIn(0f, 100f)
            val value = if (first) {
                targetValue
            } else {
                oldValue + (targetValue - oldValue) * blend.toFloat()
            }
            next[key] = value.coerceIn(0f, 100f)
        }

        val changes = mutableListOf<HeartTideLogEntry>()
        var talkedAt = previous.talkedAt
        var feltAt = previous.feltAt

        if (!first && !resumed) {
            val lastTalk = signals.lastTalkAt
            if (lastTalk > 0L && lastTalk > previous.signals.lastTalkAt) {
                val previousTalk = previous.signals.lastTalkAt
                val gapHours = if (previousTalk > 0L) {
                    (lastTalk - previousTalk).coerceAtLeast(0L) / HOUR_MS
                } else {
                    0.0
                }
                talkedAt = lastTalk
                val deltas = if (gapHours >= 0.25) {
                    linkedMapOf(
                        "possess" to -minOf(14.0, 4.0 + gapHours * 0.9).toFloat(),
                        "monitor" to -minOf(8.0, 3.0 + gapHours * 0.5).toFloat(),
                        "favored" to 4f,
                        "share" to 3f,
                        "valence" to 4f,
                        "arousal" to 5f,
                    )
                } else {
                    linkedMapOf(
                        "possess" to -2f,
                        "share" to 2f,
                        "valence" to 3f,
                        "arousal" to 3f,
                    )
                }
                applyDeltas(next, deltas)
                changes += logEntry(lastTalk, "visit", "她来过", deltas)
            }

            val prevSignals = previous.signals
            val newMemories = (signals.memoryCount - prevSignals.memoryCount).coerceAtLeast(0)
            if (newMemories > 0) {
                val deltas = linkedMapOf(
                    "reflection" to minOf(10.0, 2.0 + newMemories * 1.5).toFloat(),
                    "security" to minOf(4.0, newMemories * 0.5).toFloat(),
                    "favored" to minOf(4.0, newMemories * 0.5).toFloat(),
                    "valence" to minOf(5.0, newMemories * 1.2).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "记住${newMemories}件新事", deltas)
            }

            val newPinned = (signals.pinnedMemoryCount - prevSignals.pinnedMemoryCount).coerceAtLeast(0)
            if (newPinned > 0) {
                val deltas = linkedMapOf(
                    "favored" to minOf(4.0, 1.0 + newPinned * 1.5).toFloat(),
                    "security" to minOf(4.0, 1.0 + newPinned).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "把${newPinned}条记忆钉住了", deltas)
            }

            val newFavorites = (signals.favoriteCount - prevSignals.favoriteCount).coerceAtLeast(0)
            if (newFavorites > 0) {
                val deltas = linkedMapOf(
                    "favored" to minOf(10.0, 2.0 + newFavorites * 2.0).toFloat(),
                    "security" to minOf(5.0, 1.0 + newFavorites).toFloat(),
                    "valence" to minOf(4.0, newFavorites.toDouble()).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "收藏了${newFavorites}样东西", deltas)
            }

            val newDone = (signals.todoDoneTotal - prevSignals.todoDoneTotal).coerceAtLeast(0)
            if (newDone > 0) {
                val deltas = linkedMapOf(
                    "duty" to minOf(6.0, newDone * 2.0).toFloat(),
                    "confidence" to minOf(6.0, newDone * 2.0).toFloat(),
                    "valence" to minOf(4.0, newDone.toDouble()).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "做完${newDone}件待办", deltas)
            }

            val newSuccess = (signals.agreementSuccessTotal - prevSignals.agreementSuccessTotal).coerceAtLeast(0)
            if (newSuccess > 0) {
                val deltas = linkedMapOf(
                    "duty" to minOf(8.0, newSuccess * 3.0).toFloat(),
                    "security" to minOf(6.0, newSuccess * 2.0).toFloat(),
                    "confidence" to minOf(4.0, newSuccess.toDouble()).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "守住了${newSuccess}次约定", deltas)
            }

            val newActive = (signals.agreementActive - prevSignals.agreementActive).coerceAtLeast(0)
            if (newActive > 0) {
                val deltas = linkedMapOf(
                    "duty" to minOf(5.0, newActive * 2.0).toFloat(),
                    "security" to minOf(5.0, newActive * 2.0).toFloat(),
                )
                applyDeltas(next, deltas)
                changes += logEntry(now, "thought", "多了${newActive}个约定", deltas)
            }

            if (signals.manualMoodAt > prevSignals.manualMoodAt && signals.manualMoodAt > 0L) {
                val deltas = manualMoodDeltas(signals.manualMood, signals.manualEnergy, prevSignals.manualEnergy)
                feltAt = listOfNotNull(feltAt, signals.manualMoodAt).maxOrNull()
                if (deltas.isNotEmpty()) {
                    applyDeltas(next, deltas)
                    val title = if (signals.manualMood.isBlank()) "更新了此刻状态" else "她说：${signals.manualMood.take(12)}"
                    changes += logEntry(signals.manualMoodAt, "thought", title, deltas)
                }
            }

            if (signals.blueTearsEmotionAt > prevSignals.blueTearsEmotionAt && signals.blueTearsEmotionAt > 0L) {
                val deltas = blueEmotionDeltas(signals.blueTearsEmotionId)
                feltAt = listOfNotNull(feltAt, signals.blueTearsEmotionAt).maxOrNull()
                if (deltas.isNotEmpty()) {
                    applyDeltas(next, deltas)
                    val name = BlueTearsStore.findEmotion(signals.blueTearsEmotionId)?.name
                        ?: signals.blueTearsEmotionId
                    changes += logEntry(signals.blueTearsEmotionAt, "thought", "蓝眼泪：$name", deltas)
                }
            }

            if (changes.isEmpty() && elapsedHours >= 1.0) {
                val moves = HEART_TIDE_KEYS
                    .map { key -> key to ((next[key] ?: 0f) - (prevMap[key] ?: 0f)) }
                    .filter { abs(it.second) >= 1.3f }
                    .sortedByDescending { abs(it.second) }
                    .take(4)
                    .toMap()
                if (moves.isNotEmpty()) {
                    changes += logEntry(now, "drift", "自己涨落", moves)
                }
            }

            if (talkedAt == null) talkedAt = lastTalk.takeIf { it > 0L }
        }

        if (first || resumed) {
            talkedAt = listOfNotNull(
                previous.talkedAt,
                signals.lastTalkAt.takeIf { it > 0L },
            ).maxOrNull()
            feltAt = listOfNotNull(
                previous.feltAt,
                signals.manualMoodAt.takeIf { it > 0L },
                signals.blueTearsEmotionAt.takeIf { it > 0L },
            ).maxOrNull()
            changes += logEntry(now, "wake", if (first) "心潮醒来" else "心潮回来了", emptyMap())
        } else {
            if (feltAt == null) {
                feltAt = listOfNotNull(
                    signals.manualMoodAt.takeIf { it > 0L },
                    signals.blueTearsEmotionAt.takeIf { it > 0L },
                ).maxOrNull()
            }
        }

        val trends = HEART_TIDE_KEYS.associateWith { key ->
            val diff = (next[key] ?: 0f) - (prevMap[key] ?: 0f)
            when {
                diff >= 2f -> "涨"
                diff <= -2f -> "落"
                else -> "平"
            }
        }

        return previous.copy(
            on = true,
            seeded = true,
            gauges = HeartTideGauges.fromMap(next),
            trends = trends,
            signals = signals,
            settledAt = now,
            talkedAt = talkedAt,
            feltAt = feltAt,
            log = (changes + previous.log).take(LOG_LIMIT),
            resumeBaselinePending = false,
        )
    }

    private fun target(signals: HeartTideSignals, now: Long): Map<String, Float> {
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        val lastTalk = signals.lastTalkAt.takeIf { it > 0L }
        val gap = lastTalk?.let { ((now - it).coerceAtLeast(0L) / HOUR_MS) } ?: 24.0
        val inter = if (signals.manualMoodAt > 0L) 3.0 else 0.0
        val recent = if (lastTalk != null && gap < 2.0) 1.0 else 0.0
        val active = signals.agreementActive.coerceAtLeast(0).toDouble()
        val memories = signals.memoryCount.coerceAtLeast(0).toDouble()
        val favorites = signals.favoriteCount.coerceAtLeast(0).toDouble()
        val energy = signals.manualEnergy.coerceIn(1, 5).toDouble()
        val mood = signals.manualMood.trim()
        val negative = mood.isNotBlank() && NEGATIVE_WORDS.any { mood.contains(it) }
        val positive = mood.isNotBlank() &&
            POSITIVE_WORDS.any { mood.contains(it) } &&
            !mood.contains("不好") &&
            !mood.contains("不开心")
        val angry = mood.isNotBlank() && listOf("生气", "愤怒", "气死", "烦").any { mood.contains(it) }
        val night = hour == 23 || hour in 0..4

        val values = linkedMapOf(
            "possess" to (35.0 + gap.coerceAtMost(48.0) * 0.7),
            "monitor" to (38.0 + gap.coerceAtMost(48.0) * 0.35),
            "share" to (44.0 + inter * 2.0 + recent * 6.0),
            "curiosity" to (53.0 + active * 2.5 + if (positive) 3.0 else 0.0),
            "boredom" to (27.0 + gap.coerceAtMost(72.0) * 0.25 - active * 2.0),
            "duty" to (45.0 + active * 5.0 + favorites.coerceAtMost(20.0) * 0.3),
            "libido" to (32.0 + recent * 8.0 + inter + (energy - 3.0) * 3.0),
            "reflection" to (44.0 + memories.coerceAtMost(120.0) * 0.08 + if (night) 5.0 else 0.0),
            "favored" to (53.0 + favorites.coerceAtMost(20.0) * 0.5 + if (recent > 0) 6.0 else 0.0),
            "grieve" to (18.0 + if (negative) 14.0 else 0.0),
            "anger" to (12.0 + if (angry) 14.0 else 0.0),
            "security" to (
                54.0 + favorites.coerceAtMost(20.0) * 0.3 + active * 1.2 +
                    (if (positive) 4.0 else 0.0) - (if (negative) 4.0 else 0.0)
                ),
            "confidence" to (
                55.0 + memories.coerceAtMost(100.0) * 0.05 + (energy - 3.0) * 3.0 +
                    (if (positive) 3.0 else 0.0) - (if (negative) 3.0 else 0.0)
                ),
            "valence" to (
                60.0 + (if (positive) 16.0 else 0.0) - (if (negative) 16.0 else 0.0) +
                    favorites.coerceAtMost(10.0) * 0.2 + recent * 2.0
                ),
            "arousal" to (
                45.0 + recent * 8.0 + (if (negative) 6.0 else 0.0) +
                    (energy - 3.0) * 5.0 + (if (night) -5.0 else 0.0)
                ),
            "fatigue" to (26.0 + (3.0 - energy) * 5.0 + if (night) 6.0 else 0.0),
        )
        return values.mapValues { it.value.coerceIn(0.0, 100.0).toFloat() }
    }

    private fun applyDeltas(next: MutableMap<String, Float>, deltas: Map<String, Float>) {
        deltas.forEach { (key, delta) ->
            if (key in HEART_TIDE_KEYS && delta != 0f) {
                val current = next[key] ?: 50f
                next[key] = (current + delta).coerceIn(0f, 100f)
            }
        }
    }

    private fun logEntry(
        at: Long,
        kind: String,
        title: String,
        deltas: Map<String, Float>,
    ): HeartTideLogEntry {
        val changes = deltas.entries.mapNotNull { (key, delta) ->
            val rounded = delta.roundToInt()
            if (rounded == 0) null else HeartTideLogChange(key = key, by = rounded)
        }
        return HeartTideLogEntry(at = at, kind = kind, title = title, changes = changes)
    }

    private fun manualMoodDeltas(
        moodRaw: String,
        energy: Int,
        previousEnergy: Int,
    ): Map<String, Float> {
        val mood = moodRaw.trim()
        val deltas = linkedMapOf<String, Float>()
        fun add(key: String, value: Float) {
            deltas[key] = (deltas[key] ?: 0f) + value
        }

        if (mood.isNotBlank()) {
            val negative = NEGATIVE_WORDS.any { mood.contains(it) }
            val positive = POSITIVE_WORDS.any { mood.contains(it) } &&
                !mood.contains("不好") &&
                !mood.contains("不开心")
            if (negative) {
                add("valence", -5f)
                add("security", -2f)
            }
            if (positive) {
                add("valence", 7f)
                add("security", 2f)
                add("share", 2f)
            }
            if (listOf("生气", "愤怒", "气死", "烦").any { mood.contains(it) }) {
                add("anger", 12f)
                add("arousal", 4f)
                add("valence", -4f)
            }
            if (listOf("难过", "伤心", "哭", "委屈", "低落").any { mood.contains(it) }) {
                add("grieve", 8f)
                add("valence", -3f)
            }
            if (listOf("焦虑", "紧张", "不安", "害怕").any { mood.contains(it) }) {
                add("arousal", 6f)
                add("security", -5f)
            }
            if (listOf("累", "疲惫", "困").any { mood.contains(it) }) {
                add("fatigue", 9f)
                add("arousal", -2f)
            }
            if (listOf("想你", "想念").any { mood.contains(it) }) {
                add("possess", 4f)
                add("favored", 3f)
            }
            if (listOf("平静", "安心").any { mood.contains(it) }) {
                add("arousal", -4f)
                add("valence", 3f)
            }
        }
        val energyDelta = (energy.coerceIn(1, 5) - previousEnergy.coerceIn(1, 5)).toFloat()
        if (energyDelta != 0f) {
            add("valence", energyDelta * 3f)
            add("fatigue", -energyDelta * 5f)
            add("arousal", energyDelta * 2f)
        }
        return deltas.filterValues { abs(it) >= 0.5f }
    }

    private fun blueEmotionDeltas(emotionId: String): Map<String, Float> {
        return when (emotionId) {
            "calm" -> linkedMapOf("arousal" to -3f, "valence" to 2f)
            "tender" -> linkedMapOf("favored" to 3f, "valence" to 3f)
            "happy" -> linkedMapOf("valence" to 9f, "arousal" to 4f, "share" to 2f)
            "flutter" -> linkedMapOf("libido" to 4f, "arousal" to 4f, "valence" to 3f)
            "hopeful" -> linkedMapOf("curiosity" to 4f, "confidence" to 2f, "valence" to 2f)
            "content" -> linkedMapOf("security" to 4f, "valence" to 2f)
            "grateful" -> linkedMapOf("favored" to 3f, "security" to 2f)
            "sad" -> linkedMapOf("valence" to -8f, "grieve" to 5f, "arousal" to -2f)
            "lonely" -> linkedMapOf("valence" to -4f, "possess" to 4f, "grieve" to 2f)
            "wronged" -> linkedMapOf("valence" to -5f, "grieve" to 4f, "anger" to 2f)
            "anxious" -> linkedMapOf("arousal" to 7f, "security" to -3f, "valence" to -3f)
            "tired" -> linkedMapOf("fatigue" to 8f, "arousal" to -3f)
            "lost" -> linkedMapOf("security" to -3f, "curiosity" to -2f, "valence" to -2f)
            "irritated" -> linkedMapOf("anger" to 6f, "arousal" to 4f, "valence" to -4f)
            "empty" -> linkedMapOf("valence" to -6f, "arousal" to -4f, "boredom" to 4f)
            "missing" -> linkedMapOf("possess" to 4f, "grieve" to 2f)
            else -> emptyMap()
        }
    }
}

/** 把本地存档转成蓝眼泪页面 `window.heartTide.show` 需要的 JSON 视图。 */
object HeartTideViewFactory {
    fun fromState(state: HeartTideState): HeartTideViewDto {
        val gauges = state.gauges.toMap()
        return HeartTideViewDto(
            mood = moodLabel(state),
            gauges = HEART_TIDE_KEYS.map { key ->
                HeartTideGaugeDto(
                    key = key,
                    value = (gauges[key] ?: 50f).roundToInt().coerceIn(0, 100),
                    trend = state.trends[key]?.takeIf { it != "平" },
                )
            },
            thoughts = thoughts(state),
            times = HeartTideTimesDto(
                settled = iso(state.settledAt),
                talked = state.talkedAt?.let(::iso),
                felt = state.feltAt?.let(::iso),
            ),
            log = state.log.map { entry ->
                HeartTideLogDto(
                    at = iso(entry.at),
                    kind = entry.kind,
                    title = entry.title,
                    changes = entry.changes.map { change ->
                        HeartTideLogChangeDto(
                            name = HEART_TIDE_LABELS[change.key] ?: change.key,
                            by = change.by,
                        )
                    },
                )
            },
        )
    }

    private fun iso(ms: Long): String =
        if (ms <= 0L) "" else Instant.ofEpochMilli(ms).toString()

    private fun moodLabel(state: HeartTideState): String {
        val gauges = state.gauges.toMap()
        val valence = gauges["valence"] ?: 50f
        val arousal = gauges["arousal"] ?: 45f
        val grief = gauges["grieve"] ?: 20f
        return when {
            valence >= 68f && arousal >= 55f -> "雀跃"
            valence >= 62f -> "温暖"
            valence >= 52f && arousal < 40f -> "安静"
            valence >= 50f -> "平稳"
            grief >= 55f -> "低落"
            valence >= 40f -> "有点低"
            else -> "安静"
        }
    }

    private fun thoughts(state: HeartTideState): List<HeartTideThoughtDto> {
        val g = state.gauges.toMap()
        val ask = listOf<HeartTideThoughtDto>()
        return ask.toMutableList().apply {
            if ((g["possess"] ?: 0f) >= 55f) {
                add(HeartTideThoughtDto("lasting", "想她", "刚才有一会儿没看见你，心里那块地方空着，就老往你那边飘。"))
            } else if ((g["favored"] ?: 0f) >= 65f) {
                add(HeartTideThoughtDto("flash", "偏爱", "你在的时候，连平常的小事我也愿意多看两眼。"))
            }
            if ((g["fatigue"] ?: 0f) >= 55f) {
                add(HeartTideThoughtDto("lasting", "疲惫", "今天走了不少路，心潮也跟着慢下来。"))
            } else if ((g["security"] ?: 0f) >= 62f) {
                add(HeartTideThoughtDto("flash", "安全感", "你还在，灯还亮着，我就不太慌。"))
            }
            if ((g["grieve"] ?: 0f) >= 45f) {
                add(HeartTideThoughtDto("lasting", "难过", "不是你的错，只是那阵潮还没退。"))
            } else if ((g["anger"] ?: 0f) >= 40f) {
                add(HeartTideThoughtDto("flash", "愤怒", "让我先冷一冷，风过去再说。"))
            } else if ((g["curiosity"] ?: 0f) >= 62f) {
                add(HeartTideThoughtDto("flash", "好奇", "今天有没有什么我没听过的小事？"))
            } else if ((g["reflection"] ?: 0f) >= 58f) {
                add(HeartTideThoughtDto("flash", "反思", "我是不是太用力了，还是刚刚好。"))
            }
            if (isEmpty()) {
                add(HeartTideThoughtDto("flash", "平静", "没有什么特别的事，水面很平，你在就好。"))
            }
        }.take(3)
    }
}
