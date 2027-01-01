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
import me.rerere.rikkahub.data.heartbeat.HeartbeatTriggers
import me.rerere.rikkahub.data.heartbeat.HeartbeatStore
import me.rerere.rikkahub.data.heartbeat.SentinelEngine
import me.rerere.rikkahub.data.heartbeat.SentinelIcons
import me.rerere.rikkahub.data.heartbeat.SentinelRule
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.heartbeat.SentinelTicker
import me.rerere.rikkahub.data.heartbeat.SentinelType
import kotlin.uuid.Uuid

/**
 * 时间感 + 哨兵：让它知道现在几点、她走了多久，也能自己约"什么时候醒来"。
 */
internal fun buildSentinelTools(context: Context, assistantId: Uuid?): List<Tool> = listOf(
    timeNowTool(context, assistantId),
    sentinelCreateTool(context, assistantId),
    sentinelUpdateTool(context, assistantId),
    sentinelListTool(context, assistantId),
    sentinelCancelTool(context, assistantId),
    sentinelReturnInTool(context, assistantId),
    sentinelSenseTool(context, assistantId),
) +
    buildSentinelPatrolTools(context, assistantId)

private fun timeNowTool(context: Context, assistantId: Uuid?): Tool = Tool(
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
        val lastUser = assistantId?.let { HeartbeatStore.lastUserMessageAt(context, it) } ?: 0L
        val state = assistantId?.let { SentinelStore.load(context, it) } ?: me.rerere.rikkahub.data.heartbeat.SentinelState()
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

private fun sentinelCreateTool(context: Context, assistantId: Uuid?): Tool = Tool(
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
        `icon` is a small icon for the sentry: bell/moon/sun/star/heart/clock/home/zap/idea/chat/phone/hand.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "Short name, e.g. 晚安 or 问她吃饭没有")
                })
                put("icon", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        SentinelIcons.choices.forEach { add(JsonPrimitive(it)) }
                    })
                    put("description", "Optional small icon key")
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
                put("cooldown_minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "Minimum minutes between two wakes, default 30")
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
            icon = SentinelIcons.normalize(args["icon"]?.jsonPrimitive?.contentOrNull),
            type = type,
            prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
            dueAtMs = minutes?.let { now + it * 60_000L },
            intervalMs = interval?.let { it * 60_000L },
            thresholdMs = idle?.let { it * 60_000L },
            dailyAt = args["daily_at"]?.jsonPrimitive?.contentOrNull,
            quietStart = args["quiet_start"]?.jsonPrimitive?.contentOrNull,
            quietEnd = args["quiet_end"]?.jsonPrimitive?.contentOrNull,
            maxPerDay = args["max_per_day"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 3,
            cooldownMs = (args["cooldown_minutes"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 30L) * 60_000L,
            probabilityPercent = args["probability_percent"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 100,
        )
        assistantId?.let { SentinelStore.addRule(context, it, rule) }

        val payload = buildJsonObject {
            put("success", true)
            put("id", rule.id)
            put("name", rule.name)
            put("icon", rule.icon)
            put("message", "已排好：${rule.name}")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelListTool(context: Context, assistantId: Uuid?): Tool = Tool(
    name = "sentinel_list",
    description = "List your scheduled wake-ups (sentinel rules) with their state.",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val state = assistantId?.let { SentinelStore.load(context, it) } ?: me.rerere.rikkahub.data.heartbeat.SentinelState()
        val payload = buildJsonObject {
            put("success", true)
            put("master_enabled", state.masterEnabled)
            put("rules", buildJsonArray {
                state.rules.forEach { rule ->
                    add(
                        buildJsonObject {
                            put("id", rule.id)
                            put("name", rule.name)
                            put("icon", rule.icon)
                            put("type", rule.type.name.lowercase())
                            put("prompt", rule.prompt)
                            put("enabled", rule.enabled)
                            put("daily_at", rule.dailyAt.orEmpty())
                            put("minutes_from_now", rule.dueAtMs?.let { ((it - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0) })
                            put("fired_today", rule.firedByDay[SentinelStore.dayKey(System.currentTimeMillis())] ?: 0)
                        }
                    )
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/**
 * 改一条已有的哨兵：名字、图标、类型、时间、说什么、免打扰、上限、开关。
 * 只传要改的字段。
 */
private fun sentinelUpdateTool(context: Context, assistantId: Uuid?): Tool = Tool(
    name = "sentinel_update",
    description = """
        Change one of your sentries. Pass name_or_id plus only the fields you want to change.
        You can change name, icon, type (once/interval/idle/daily), the matching time fields,
        prompt (what you say when waking), quiet hours, daily limit, cooldown and enabled.
        icon: bell/moon/sun/star/heart/clock/home/zap/idea/chat/phone/hand.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("name_or_id", buildJsonObject {
                    put("type", "string")
                    put("description", "The sentry name or id")
                })
                put("name", buildJsonObject { put("type", "string") })
                put("icon", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        SentinelIcons.choices.forEach { add(JsonPrimitive(it)) }
                    })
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
                put("prompt", buildJsonObject { put("type", "string") })
                put("minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "For once: minutes from now")
                })
                put("interval_minutes", buildJsonObject { put("type", "integer") })
                put("idle_minutes", buildJsonObject { put("type", "integer") })
                put("daily_at", buildJsonObject { put("type", "string") })
                put("quiet_start", buildJsonObject { put("type", "string") })
                put("quiet_end", buildJsonObject { put("type", "string") })
                put("max_per_day", buildJsonObject { put("type", "integer") })
                put("cooldown_minutes", buildJsonObject { put("type", "integer") })
                put("probability_percent", buildJsonObject { put("type", "integer") })
                put("enabled", buildJsonObject { put("type", "boolean") })
            },
            required = listOf("name_or_id"),
        )
    },
    execute = {
        val args = it.jsonObject
        val key = args["name_or_id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val existing = assistantId?.let { SentinelStore.findRule(context, it, key) }
            ?: return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"没有找到这条哨兵：$key"}"""))
        fun str(name: String): String? = args[name]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() }
        fun num(name: String): Long? = args[name]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
        val type = when (str("type")?.lowercase()) {
            "once" -> SentinelType.ONCE
            "interval" -> SentinelType.INTERVAL
            "daily" -> SentinelType.DAILY
            "idle" -> SentinelType.CHAT_IDLE
            else -> existing.type
        }
        val now = System.currentTimeMillis()
        val rule = existing.copy(
            name = str("name") ?: existing.name,
            icon = str("icon")?.let { SentinelIcons.normalize(it) } ?: existing.icon,
            type = type,
            prompt = str("prompt") ?: existing.prompt,
            dueAtMs = when {
                type == SentinelType.ONCE && num("minutes") != null -> now + (num("minutes") ?: 0L) * 60_000L
                else -> existing.dueAtMs
            },
            intervalMs = num("interval_minutes")?.times(60_000L) ?: existing.intervalMs,
            thresholdMs = num("idle_minutes")?.times(60_000L) ?: existing.thresholdMs,
            dailyAt = str("daily_at") ?: existing.dailyAt,
            quietStart = str("quiet_start") ?: existing.quietStart,
            quietEnd = str("quiet_end") ?: existing.quietEnd,
            maxPerDay = num("max_per_day")?.toInt() ?: existing.maxPerDay,
            cooldownMs = num("cooldown_minutes")?.times(60_000L) ?: existing.cooldownMs,
            probabilityPercent = num("probability_percent")?.toInt() ?: existing.probabilityPercent,
            enabled = args["enabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: existing.enabled,
        )
        assistantId?.let { SentinelStore.replaceRule(context, it, rule) }
        val payload = buildJsonObject {
            put("success", true)
            put("id", rule.id)
            put("name", rule.name)
            put("icon", rule.icon)
            put("type", rule.type.name.lowercase())
            put("enabled", rule.enabled)
            put("message", "已改好：${rule.name}")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

/**
 * 哪些外面的事能叫醒他：查看或者开关某个由头。
 */
private fun sentinelSenseTool(context: Context, assistantId: Uuid?): Tool = Tool(
    name = "sentinel_sense",
    description = """
        See or change which outside events are allowed to wake you:
        unlock (she unlocked the phone), battery (battery low), charging (plugged in),
        open (opened Elowen), touch (touched the phone), ingress (an outside note comes in).
        Call with no arguments to list all; pass reason + enabled to switch one.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        HeartbeatTriggers.senses.forEach { add(JsonPrimitive(it)) }
                    })
                    put("description", "Which sense to change; omit to just list")
                })
                put("enabled", buildJsonObject {
                    put("type", "boolean")
                    put("description", "Turn it on or off")
                })
            },
        )
    },
    execute = {
        val args = it.jsonObject
        val reason = args["reason"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        val enabled = args["enabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
        if (reason != null && reason in HeartbeatTriggers.senses && enabled != null) {
            assistantId?.let { HeartbeatTriggers.setOn(context, it, reason, enabled) }
        }
        val state = assistantId?.let { SentinelStore.load(context, it) } ?: me.rerere.rikkahub.data.heartbeat.SentinelState()
        val payload = buildJsonObject {
            put("success", true)
            put("master_enabled", state.masterEnabled)
            put("senses", buildJsonArray {
                HeartbeatTriggers.senses.forEach { s ->
                    add(buildJsonObject {
                        put("reason", s)
                        put("label", HeartbeatTriggers.label(s))
                        put("enabled", assistantId?.let { HeartbeatTriggers.isOn(context, it, s) } ?: false)
                    })
                }
            })
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun sentinelCancelTool(context: Context, assistantId: Uuid?): Tool = Tool(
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
        assistantId?.let { SentinelStore.removeRule(context, it, key) }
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
private fun sentinelReturnInTool(context: Context, assistantId: Uuid?): Tool = Tool(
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
        assistantId?.let { SentinelStore.addRule(context, it, rule) }
        listOf(UIMessagePart.Text("""{"success":true,"id":"${rule.id}","in_minutes":$minutes}"""))
    },
)
