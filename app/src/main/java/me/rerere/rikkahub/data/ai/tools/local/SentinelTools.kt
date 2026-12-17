package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelRule
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.heartbeat.SentinelTicker
import me.rerere.rikkahub.data.heartbeat.SentinelType

/**
 * 时间感 + 哨兵：让它知道现在几点、她走了多久，也能自己约"什么时候醒来"。
 */
internal fun buildSentinelTools(context: Context): List<Tool> = listOf(
    timeNowTool(context),
    sentinelCreateTool(context),
    sentinelListTool(context),
    sentinelCancelTool(context),
    sentinelReturnInTool(context),
)

private fun timeNowTool(context: Context): Tool = Tool(
    name = "time_now",
    description = """
        Check the real current time and how long since the user last spoke to you.
        Call this before saying things like "you should sleep" or "it's been a while",
        so you are not guessing. Returns local time, weekday, minutes since her last message,
        and when you last woke up on your own.
    """.trimIndent().replace("\n", " "),
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val now = System.currentTimeMillis()
        val lastUser = HeartbeatStore.lastUserMessageAt(context)
        val state = SentinelStore.load(context)
        val lastWake = state.recentWakes.lastOrNull()?.atMs ?: 0L
        val payload = buildJsonObject {
            put("success", true)
            put("now", SentinelEngine.nowText(now))
            put("timestamp_ms", now)
            put("silence_since_user", if (lastUser > 0) SentinelEngine.durationText(now - lastUser) else "还没有记录")
            put("last_wake_ago", if (lastWake > 0) SentinelEngine.durationText(now - lastWake) else "还没有醒过")
            put("rules_enabled", state.masterEnabled)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelCreateTool(context: Context): Tool = Tool(
    name = "sentinel_create",
    description = """
        Schedule yourself to wake up later and reach out. Use it when the user asks you to
        remind them, to check on them later, or when you decide a specific moment matters
        (good night at 23:30, asking whether she ate at 13:00).
        type:
          - "once"    : wake after `minutes` from now
          - "interval": wake every `interval_minutes`
          - "idle"    : wake when she has been silent for `idle_minutes`
          - "daily"   : wake every day at `daily_at` like "23:30"
        `prompt` is what you want to say when you wake — write it as your own line to her.
        quiet_start/quiet_end ("23:30"/"07:30") keep it from waking her at night.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "Short name, e.g. 晚安 or 问她吃饭没有")
                })
                put("type", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("once"))
                        add(JsonPrimitive("interval"))
                        add(JsonPrimitive("idle"))
                        add(JsonPrimitive("daily"))
                    })
                })
                put("prompt", buildJsonObject {
                    put("type", "string")
                    put("description", "What you will say when you wake up")
                })
                put("minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "For once: minutes from now")
                })
                put("interval_minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "For interval: minutes between wakes")
                })
                put("idle_minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "For idle: how long she must be silent")
                })
                put("daily_at", buildJsonObject {
                    put("type", "string")
                    put("description", "For daily: HH:mm in local time")
                })
                put("quiet_start", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional quiet hours start, HH:mm")
                })
                put("quiet_end", buildJsonObject {
                    put("type", "string")
                    put("description", "Optional quiet hours end, HH:mm")
                })
                put("max_per_day", buildJsonObject {
                    put("type", "integer")
                    put("description", "How many times per day at most, default 3")
                })
                put("probability_percent", buildJsonObject {
                    put("type", "integer")
                    put("description", "Chance to actually fire, default 100")
                })
            },
            required = listOf("name", "type", "prompt"),
        )
    },
    execute = {
        val args = it.jsonObject
        val type = when (args["type"]?.jsonPrimitive?.contentOrNull) {
            "once" -> SentinelType.ONCE
            "interval" -> SentinelType.INTERVAL
            "daily" -> SentinelType.DAILY
            else -> SentinelType.CHAT_IDLE
        }
        val now = System.currentTimeMillis()
        val minutes = args["minutes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        val interval = args["interval_minutes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        val idle = args["idle_minutes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()

        val rule = SentinelRule(
            name = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
            type = type,
            prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
            dueAtMs = minutes?.let { now + it * 60_000L },
            intervalMs = interval?.let { it * 60_000L },
            thresholdMs = idle?.let { it * 60_000L },
            dailyAt = args["daily_at"]?.jsonPrimitive?.contentOrNull,
            quietStart = args["quiet_start"]?.jsonPrimitive?.contentOrNull,
            quietEnd = args["quiet_end"]?.jsonPrimitive?.contentOrNull,
            maxPerDay = args["max_per_day"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 3,
            probabilityPercent = args["probability_percent"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 100,
        )
        SentinelStore.addRule(context, rule)

        val payload = buildJsonObject {
            put("success", true)
            put("id", rule.id)
            put("name", rule.name)
            put("message", "已排好：${rule.name}")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelListTool(context: Context): Tool = Tool(
    name = "sentinel_list",
    description = "List your scheduled wake-ups (sentinel rules) with their state.",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val state = SentinelStore.load(context)
        val payload = buildJsonObject {
            put("success", true)
            put("master_enabled", state.masterEnabled)
            put("rules", buildJsonArray {
                state.rules.forEach { rule ->
                    add(
                        buildJsonObject {
                            put("id", rule.id)
                            put("name", rule.name)
                            put("type", rule.type.name.lowercase())
                            put("prompt", rule.prompt)
                            put("enabled", rule.enabled)
                            put("daily_at", rule.dailyAt.orEmpty())
                            put("fired_today", rule.firedByDay[SentinelStore.dayKey(System.currentTimeMillis())] ?: 0)
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelCancelTool(context: Context): Tool = Tool(
    name = "sentinel_cancel",
    description = "Cancel a scheduled wake-up by name or id.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("name_or_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The rule name or id")
                })
            },
            required = listOf("name_or_id"),
        )
    },
    execute = {
        val key = it.jsonObject["name_or_id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        SentinelStore.removeRule(context, key)
        val payload = buildJsonObject {
            put("success", true)
            put("removed", key)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/**
 * 话头提醒：聊到一半，约自己几分钟后回来接这个话题。
 */
private fun sentinelReturnInTool(context: Context): Tool = Tool(
    name = "sentinel_return_in",
    description = """
        Come back to this thread of conversation later. Use it when a topic is left hanging
        or when you said you would follow up (for example: "check whether she ate" in 40 minutes).
        Creates a one-shot wake-up named after the topic.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "Minutes from now to come back")
                })
                put("topic", buildJsonObject {
                    put("type", "string")
                    put("description", "Short name of the thread, e.g. 问她吃饭没有")
                })
                put("prompt", buildJsonObject {
                    put("type", "string")
                    put("description", "What you will say when you come back")
                })
            },
            required = listOf("minutes", "prompt"),
        )
    },
    execute = {
        val args = it.jsonObject
        val minutes = args["minutes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        if (minutes <= 0) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"minutes 需要大于 0"}"""))
        }
        val rule = SentinelRule(
            name = args["topic"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "话头" },
            type = SentinelType.ONCE,
            prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            dueAtMs = System.currentTimeMillis() + minutes * 60_000L,
            maxPerDay = 10,
            cooldownMs = 60_000L,
        )
        SentinelStore.addRule(context, rule)
        listOf(UIMessagePart.Text("""{"success":true,"id":"${rule.id}","in_minutes":$minutes}"""))
    },
)
