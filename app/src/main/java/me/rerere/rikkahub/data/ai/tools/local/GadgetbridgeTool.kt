/*
 * Emyth
 * 衍生自 RikkaHub (https://github.com/rikkahub/rikkahub)，原作者 RE
 * 本项目基于 GNU AGPL v3 开源，详见根目录 LICENSE 文件
 */

package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.gadgetbridge.HealthSource
import me.rerere.rikkahub.data.health.HealthLoadResult
import me.rerere.rikkahub.data.health.HealthRepository

internal fun buildHealthTool(context: Context): Tool = Tool(
    name = "get_health_data",
    needsApproval = { false },
    description = "Get health and fitness data from the source selected in Elowen's Health page. " +
        "Automatic mode prefers Health Connect (system health data sharing) and falls back to the legacy " +
        "Gadgetbridge database when Health Connect is not authorized. Returns step count, heart rate, sleep data, " +
        "blood oxygen, stress, and calories. Health Connect needs read permissions granted in the Health page; " +
        "the legacy source needs storage permission and Gadgetbridge auto-export.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                putJsonObject("data_type") {
                    put("type", "string")
                    put(
                        "description",
                        "Type of health data to retrieve: 'all' (default), 'steps', 'heart_rate', 'sleep', 'daily_summary'"
                    )
                    put("enum", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("all"))
                        add(kotlinx.serialization.json.JsonPrimitive("steps"))
                        add(kotlinx.serialization.json.JsonPrimitive("heart_rate"))
                        add(kotlinx.serialization.json.JsonPrimitive("sleep"))
                        add(kotlinx.serialization.json.JsonPrimitive("daily_summary"))
                    })
                }
            }
        )
    },
    execute = { args ->
        val params = args.jsonObject
        val dataType = params["data_type"]?.jsonPrimitive?.content ?: "all"

        try {
            val health = HealthRepository.load(context)
            val activeSource = health.activeSource
            if (activeSource == null) {
                return@Tool listOf(UIMessagePart.Text(
                    buildJsonObject {
                        put("success", false)
                        put("error", unavailableMessage(health))
                        put("selected_source", sourceCode(health.selectedSource))
                        put("health_connect_available", health.healthConnectAvailable)
                        put("health_connect_granted", health.healthConnectGrantedCount)
                    }.toString()
                ))
            }
            if (health.error != null) {
                return@Tool listOf(UIMessagePart.Text(
                    buildJsonObject {
                        put("success", false)
                        put("error", health.error)
                        put("source", sourceCode(activeSource))
                    }.toString()
                ))
            }

            val data = health.data
            val source = sourceCode(activeSource)
            val result = when (dataType) {
                "steps" -> {
                    buildJsonObject {
                        put("success", true)
                        put("data_type", "steps")
                        put("source", source)
                        put("today_steps", data.todaySteps)
                        put("weekly_summaries", kotlinx.serialization.json.buildJsonArray {
                            data.dailySummaries7.forEach { s ->
                                add(buildJsonObject {
                                    put("date", s.date.toString())
                                    put("steps", s.steps)
                                    put("calories", s.calories ?: 0)
                                })
                            }
                        })
                    }.toString()
                }
                "heart_rate" -> {
                    buildJsonObject {
                        put("success", true)
                        put("data_type", "heart_rate")
                        put("source", source)
                        put("current_heart_rate", data.currentHeartRate ?: 0)
                        put("daily_summaries", kotlinx.serialization.json.buildJsonArray {
                            data.dailySummaries7.forEach { s ->
                                add(buildJsonObject {
                                    put("date", s.date.toString())
                                    put("hr_max", s.hrMax ?: 0)
                                    put("hr_min", s.hrMin ?: 0)
                                    put("hr_avg", s.hrAvg ?: 0)
                                    put("hr_resting", s.hrResting ?: 0)
                                })
                            }
                        })
                    }.toString()
                }
                "sleep" -> {
                    val sleepSummaries = data.sleepSummaries.take(3)
                    buildJsonObject {
                        put("success", true)
                        put("data_type", "sleep")
                        put("source", source)
                        put("recent_sleep_list", buildSleepSessionList(sleepSummaries))
                    }.toString()
                }
                "daily_summary" -> {
                    buildJsonObject {
                        put("success", true)
                        put("data_type", "daily_summary")
                        put("source", source)
                        put("summaries", kotlinx.serialization.json.buildJsonArray {
                            data.dailySummaries7.forEach { s ->
                                add(buildJsonObject {
                                    put("date", s.date.toString())
                                    put("steps", s.steps)
                                    put("calories", s.calories ?: 0)
                                    put("hr_max", s.hrMax ?: 0)
                                    put("hr_min", s.hrMin ?: 0)
                                    put("hr_avg", s.hrAvg ?: 0)
                                    put("hr_resting", s.hrResting ?: 0)
                                    put("stress_avg", s.stressAvg ?: 0)
                                    put("spo2_avg", s.spo2Avg ?: 0)
                                })
                            }
                        })
                    }.toString()
                }
                else -> {
                    // "all" - return combined data
                    buildJsonObject {
                        put("success", true)
                        put("data_type", "all")
                        put("source", source)
                        // Current status
                        put("current_heart_rate", data.currentHeartRate ?: 0)
                        put("current_spo2", data.latestSpo2 ?: 0)
                        put("current_stress", data.latestStress ?: 0)
                        // Today's summary
                        put("today_steps", data.todaySteps)
                        put("today_calories", data.todayCalories ?: 0)
                        // Sleep data
                        put("recent_sleep_list", buildSleepSessionList(data.sleepSummaries.take(3)))
                        // Weekly summaries
                        put("weekly_summaries", kotlinx.serialization.json.buildJsonArray {
                            data.dailySummaries7.forEach { s ->
                                add(buildJsonObject {
                                    put("date", s.date.toString())
                                    put("steps", s.steps)
                                    put("calories", s.calories ?: 0)
                                    put("hr_max", s.hrMax ?: 0)
                                    put("hr_min", s.hrMin ?: 0)
                                    put("hr_avg", s.hrAvg ?: 0)
                                    put("stress_avg", s.stressAvg ?: 0)
                                    put("spo2_avg", s.spo2Avg ?: 0)
                                })
                            }
                        })
                    }.toString()
                }
            }

            listOf(UIMessagePart.Text(result))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            listOf(UIMessagePart.Text(
                buildJsonObject {
                    put("success", false)
                    put("error", e.message ?: "Unknown error reading health data")
                }.toString()
            ))
        }
    }
)

private fun sourceCode(source: HealthSource?): String = when (source) {
    HealthSource.HEALTH_CONNECT -> "health_connect"
    HealthSource.GADGETBRIDGE -> "gadgetbridge"
    else -> "none"
}

private fun unavailableMessage(result: HealthLoadResult): String = when {
    result.selectedSource == HealthSource.HEALTH_CONNECT && !result.healthConnectAvailable ->
        "Health Connect is not available on this device. Select Automatic or the legacy Gadgetbridge source in Elowen's Health page."
    result.selectedSource == HealthSource.HEALTH_CONNECT ->
        "Health Connect permission is not granted. Open Elowen's Health page and tap Authorize Health Connect."
    result.selectedSource == HealthSource.GADGETBRIDGE && !result.storagePermissionGranted ->
        "Storage permission is required to read the legacy Gadgetbridge database. Open Elowen's Health page to grant it."
    result.selectedSource == HealthSource.GADGETBRIDGE ->
        "Gadgetbridge database not found. Enable auto-export in Gadgetbridge or switch to Health Connect in Elowen's Health page."
    result.healthConnectAvailable ->
        "No health data source is available. Open Elowen's Health page and authorize Health Connect, or enable Gadgetbridge export."
    !result.storagePermissionGranted ->
        "Health Connect is not available and the legacy Gadgetbridge database needs storage permission. Open Elowen's Health page to grant it."
    else ->
        "No health data source is available: Health Connect is unavailable and no Gadgetbridge database was found."
}

/**
 * 将睡眠摘要列表构建为 JSON 数组。
 * 每条包含：type（"nap" 或 "sleep"）、start、end、total_minutes、duration_text，
 * 非小憩额外加 deep_sleep_minutes、light_sleep_minutes、rem_sleep_minutes。
 */
private fun buildSleepSessionList(
    sleepSummaries: List<me.rerere.rikkahub.data.gadgetbridge.SleepSummary>,
): kotlinx.serialization.json.JsonArray {
    val sdf = SimpleDateFormat("M/d HH:mm", Locale.getDefault())
    return kotlinx.serialization.json.buildJsonArray {
        sleepSummaries.forEach { summary ->
            add(buildJsonObject {
                put("type", if (summary.isNap) "nap" else "sleep")
                put("start", sdf.format(Date(summary.timestamp)))
                put("end", sdf.format(Date(summary.wakeupTime)))
                put("total_minutes", summary.totalDuration)
                val hours = summary.totalDuration / 60
                val mins = summary.totalDuration % 60
                put("duration_text", "${hours}h ${mins}min")
                if (!summary.isNap) {
                    put("deep_sleep_minutes", summary.deepSleep)
                    put("light_sleep_minutes", summary.lightSleep)
                    put("rem_sleep_minutes", summary.remSleep)
                }
            })
        }
    }
}
