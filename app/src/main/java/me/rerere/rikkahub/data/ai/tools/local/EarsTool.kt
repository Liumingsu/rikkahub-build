package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ears.EarsResult
import me.rerere.rikkahub.data.ears.EarsState
import me.rerere.rikkahub.data.ears.EarsStore

/**
 * 「听声音」工具：只读本地最近的分析记录（filesDir/ears/state.json），不联网、不写文件。
 *
 * 在助手的本地工具里打开「听声音」后才提供；默认关闭。记录里的数字都是离线规则粗估，
 * 不做语义识别，也不做情绪判断。
 */
internal fun buildEarsTool(context: Context): Tool = Tool(
    name = "ears",
    description = """
        读取「听声音」页最近保存的本地分析记录（只读、不联网）：时长、说话段、响度、音高、语速、停顿，
        以及离线粗判的节拍（BPM）、声音类型（人声/音乐/混合）、六段能量走势、语调起伏等。
        先生问「刚才那段声音听着怎样」「最近听的声音摘要」时调用；limit 是返回最近几条（默认 3，最多 10），
        id 是指定某一条记录。这些数字都是离线规则粗估，不能当情绪/医疗/语义结论；没有记录时会返回中文提示。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "返回最近几条记录，默认 3，最多 10")
                })
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：只取这一条记录 id；不填则按时间倒序取最近几条")
                })
            },
        )
    },
    execute = {
        val args = it.jsonObject
        val limit = args["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 10) ?: 3
        val id = args["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val state = runCatching { EarsStore.load(context) }.getOrNull() ?: EarsState()
        val all = state.history.sortedByDescending { it.at }
        val picked = when {
            id.isNotEmpty() -> all.filter { it.id == id }
            else -> all.take(limit)
        }
        val payload = buildJsonObject {
            put("success", true)
            put("count", picked.size)
            put("total", all.size)
            put("note", "离线规则粗估，仅供参考；不做情绪/语义判断。")
            if (picked.isEmpty()) {
                put(
                    "message",
                    when {
                        all.isEmpty() -> "还没有听声音记录。先生可以在「听声音」页选一段声音分析，之后再来问我。"
                        id.isNotEmpty() -> "没有找到 id 为 $id 的听声音记录。"
                        else -> "没有符合条件的听声音记录。"
                    }
                )
            }
            put("records", buildJsonArray {
                for (r in picked) add(earsJson(r))
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun earsJson(r: EarsResult): JsonObject = buildJsonObject {
    put("id", r.id)
    put("label", r.label)
    put("at", r.at)
    put("duration_ms", r.durationMs)
    put("active_ms", r.activeMs)
    put("truncated", r.truncated)
    put("pitch_hz", r.pitchHz)
    put("pitch_low_hz", r.pitchLowHz)
    put("pitch_high_hz", r.pitchHighHz)
    put("syllables", r.syllables)
    put("syllables_per_minute", r.syllablesPerMinute)
    put("pause_count", r.pauseCount)
    put("longest_pause_ms", r.longestPauseMs)
    put("mean_db", r.meanDb)
    put("peak_db", r.peakDb)
    if (r.soundKind.isNotBlank()) {
        put("sound_kind", r.soundKind)
        put("sound_kind_confidence", r.soundKindConfidence)
        put("sound_kind_reason", r.soundKindReason)
    }
    if (r.bpm > 0) {
        put("bpm", r.bpm)
        put("beat_strength", r.beatStrength)
    }
    put("vocal_coverage_percent", r.vocalCoveragePercent)
    if (r.energyTrend.isNotBlank()) put("energy_trend", r.energyTrend)
    if (r.brightnessTrend.isNotBlank()) put("brightness_trend", r.brightnessTrend)
    if (r.pauseLabel.isNotBlank()) {
        put("pause_ratio_percent", r.pauseRatioPercent)
        put("pause_label", r.pauseLabel)
    }
    if (r.intonationLabel.isNotBlank()) {
        put("intonation_label", r.intonationLabel)
        put("pitch_range_semitones", r.pitchRangeSemitones)
    }
    if (r.energyDynamicRangeDb > 0f) put("energy_dynamic_range_db", r.energyDynamicRangeDb)
    if (r.rhythmRegularityLabel.isNotBlank()) put("rhythm_regularity_label", r.rhythmRegularityLabel)
    if (r.segments.isNotEmpty()) {
        put("segments", buildJsonArray {
            for (s in r.segments) {
                add(buildJsonObject {
                    put("start_ms", s.startMs)
                    put("end_ms", s.endMs)
                    put("mean_db", s.meanDb)
                    put("peak_db", s.peakDb)
                    put("brightness", s.brightness)
                })
            }
        })
    }
}
