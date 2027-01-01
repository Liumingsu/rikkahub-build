package me.rerere.rikkahub.data.schedule

import android.content.Context
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import java.time.LocalDate
import java.time.ZoneId

/**
 * 助手可用的「给未来的指令 / 约定」工具：定一条、看列表、取消。
 * 和待办工具一样始终可用，不占设置的开关（接线见 docs/报告.md）。
 *
 * #074 起 `future_instruction_create` 支持 repeat=once（旧行为）/daily/interval：
 * 约定会在每次触发时回到创建时的原会话、由原助手执行，并按 allowed_tools 白名单装配工具。
 */
internal fun buildFutureInstructionTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    futureInstructionCreateTool(context, assistantId),
    futureInstructionListTool(context, assistantId),
    futureInstructionCancelTool(context, assistantId),
)

private fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull }.getOrNull()

private fun JsonObject.int(key: String): Int? =
    runCatching { (this[key] as? JsonPrimitive)?.intOrNull }.getOrNull()

private fun futureInstructionCreateTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "future_instruction_create",
    description = """
        定一条「给未来的指令」（一次性）或「约定」（反复触发）：到点时把 instruction 这句话交给助手（就是未来的你自己）。
        默认 repeat=once：到 time 指定的时刻执行一次，会把话写进当前会话；找不到会话时弹通知提醒。
        想反复提醒（如每天提醒吃药、每隔几小时喝水）就设 repeat=daily 或 interval：
          - daily：每天在 start_date（不填=今天）起、本地时间 time（HH:mm）触发；可填 end_date、max_executions。
          - interval：从 start_date+time 起每 interval_minutes 分钟触发一次（每 N 小时就换算成 N*60 分钟）。
          - 约定每次触发都回到你创建它时的原会话、由原助手执行，不会跑到别的会话去。
          - allowed_tools：不填 = 全部工具可用；填 [] = 这次一个工具都不给；填工具名数组（如 ["calendar_query","notify_user"]）= 只允许这些工具。
          - quiet_start / quiet_end：这条约定额外的静默时段（HH:mm，跨午夜可以）；留空只跟随全局静默。
          - expiry_action：到期（到 end_date 或次数用完）后 pause（默认，停用可手动恢复）或 cancel。
          - 约定还会受全局「主动消息总开关 / 静默时段 / 每日上限」约束；被静默或到上限的那次记为跳过，不消耗执行次数。
          一次性时间用本地时间「yyyy-MM-dd HH:mm」（如 2026-12-17 09:00）；只写日期按当天 09:00 算；
          也接受带时区 ISO 或毫秒时间戳，必须晚于现在。周期约定请用 time="HH:mm" 加 start_date="yyyy-MM-dd"。
          instruction 写你到时要对自己说的指令，比如「问问她今天面试怎么样」。
          定完在回话里说一句定在什么时候、重复规则、到时说什么，别只报一句「已添加」。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("instruction", buildJsonObject {
                    put("type", "string")
                    put("description", "到时要交给助手的那句话，最多 500 字")
                })
                put("time", buildJsonObject {
                    put("type", "string")
                    put("description", "一次性：本地 yyyy-MM-dd HH:mm（也接受 yyyy-MM-dd、带时区 ISO、毫秒时间戳）；daily/interval：HH:mm")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "可选标题，短一点，如「面试之后」「每天吃药」；不填就用「给未来的指令」或「约定」")
                })
                put("repeat", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArrayOf("once", "daily", "interval"))
                    put("description", "重复方式，默认 once")
                })
                put("start_date", buildJsonObject {
                    put("type", "string")
                    put("description", "daily/interval 的开始日期 yyyy-MM-dd；不填=今天。一次性不用填")
                })
                put("end_date", buildJsonObject {
                    put("type", "string")
                    put("description", "可选结束日期 yyyy-MM-dd（含当天）；过了这天的触发点不再执行，按 expiry_action 停用")
                })
                put("interval_minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "仅 interval 用：每隔多少分钟一次，1–10080；每 N 小时填 N*60。不填默认 60")
                })
                put("max_executions", buildJsonObject {
                    put("type", "integer")
                    put("description", "可选最多执行多少次（成功或失败才算一次；跳过不算）；次数用完后按 expiry_action 停用")
                })
                put("quiet_start", buildJsonObject {
                    put("type", "string")
                    put("description", "可选本约定额外的静默开始 HH:mm（如 23:00），需与 quiet_end 成对")
                })
                put("quiet_end", buildJsonObject {
                    put("type", "string")
                    put("description", "可选本约定额外的静默结束 HH:mm（如 07:00）")
                })
                put("expiry_action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArrayOf("pause", "cancel"))
                    put("description", "到期动作：pause=停用保留可恢复（默认），cancel=直接取消")
                })
                put("allowed_tools", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "约定触发时允许使用的工具名白名单；不填=不限制全部工具；[]=一个都不给；填写则只装配这些工具")
                })
            },
            required = listOf("instruction", "time"),
        )
    },
    execute = execute@{ args ->
        val params = args.jsonObject
        val instruction = params.str("instruction").orEmpty().trim()
        val timeRaw = params.str("time").orEmpty().trim()
        val title = params.str("title").orEmpty().trim()
        val repeatRaw = params.str("repeat")?.trim()?.lowercase().orEmpty().ifBlank { "once" }
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()

        if (instruction.isBlank()) return@execute errorPayload("指令内容是空的")
        if (timeRaw.isBlank()) return@execute errorPayload("没给时间：一次性用 yyyy-MM-dd HH:mm；周期约定用 HH:mm")

        when (repeatRaw) {
            "once" -> {
                val triggerAt = FutureInstructionStore.parseTriggerTime(timeRaw, zone)
                if (triggerAt == null) {
                    errorPayload("看不懂时间「$timeRaw」，请用 yyyy-MM-dd HH:mm（本地时间）")
                } else {
                    val problem = FutureInstructionStore.validate(instruction, triggerAt, now)
                    if (problem != null) {
                        errorPayload(problem)
                    } else {
                        // 一次性指令按所属助手 UUID 归属，触发时只投递到该助手的会话。
                        val item = FutureInstructionStore.create(
                            assistantId = assistantId.toString(),
                            context = context,
                            instruction = instruction,
                            triggerAt = triggerAt,
                            title = title,
                            now = now,
                        )
                        if (item == null) {
                            errorPayload("没能记下这条指令")
                        } else {
                            val payload = buildJsonObject {
                                put("success", true)
                                put("id", item.id)
                                put("kind", "once")
                                put("title", FutureInstructionStore.titleOf(item))
                                put("instruction", item.instruction)
                                put("trigger_at", FutureInstructionStore.formatTrigger(item.triggerAt, zone))
                                put("status", FutureInstructionStore.statusLabel(item))
                            }
                            listOf(UIMessagePart.Text(payload.toString()))
                        }
                    }
                }
            }

            "daily", "interval" -> {
                val repeat = if (repeatRaw == "daily") AgreementRepeat.DAILY else AgreementRepeat.INTERVAL
                val timeMinutes = AgreementSchedule.parseTimeOfDay(timeRaw)
                if (timeMinutes == null) {
                    errorPayload("周期约定的 time 请用 HH:mm，比如 09:00；你给的是「$timeRaw」")
                } else {
                    val startDateRaw = params.str("start_date")?.trim().orEmpty()
                    val startDate = if (startDateRaw.isBlank()) LocalDate.now(zone) else AgreementSchedule.parseDate(startDateRaw)
                    val endDateRaw = params.str("end_date")?.trim().orEmpty()
                    val intervalMinutes = if (repeat == AgreementRepeat.DAILY) {
                        AgreementSchedule.DAY_MINUTES
                    } else {
                        params.int("interval_minutes") ?: 60
                    }
                    val quietStart = params.str("quiet_start")?.trim().orEmpty()
                    val quietEnd = params.str("quiet_end")?.trim().orEmpty()
                    val expiryRaw = params.str("expiry_action")?.trim()?.lowercase().orEmpty().ifBlank { "pause" }
                    val allowedTools: List<String>? = when (val el = params["allowed_tools"]) {
                        null, is JsonNull -> null
                        is JsonArray -> el.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull?.trim() }.getOrNull() }
                            .filter { it.isNotBlank() }.distinct()
                        else -> return@execute errorPayload("allowed_tools 要是工具名数组；不限制就别传这个字段")
                    }
                    when {
                        startDate == null -> errorPayload("看不懂开始日期「$startDateRaw」，请用 yyyy-MM-dd")
                        endDateRaw.isNotBlank() && AgreementSchedule.parseDate(endDateRaw) == null ->
                            errorPayload("看不懂结束日期「$endDateRaw」，请用 yyyy-MM-dd")
                        expiryRaw !in setOf("pause", "cancel") -> errorPayload("expiry_action 只能是 pause 或 cancel")
                        repeat == AgreementRepeat.INTERVAL &&
                            (params.int("interval_minutes") ?: 60) !in AgreementSchedule.MIN_INTERVAL_MINUTES..AgreementSchedule.MAX_INTERVAL_MINUTES ->
                            errorPayload("interval_minutes 要在 1–10080 之间（每 N 小时 = N*60 分钟）")
                        else -> {
                            val rule = AgreementRule(
                                repeat = repeat,
                                startDate = startDate.toString(),
                                timeOfDayMinutes = timeMinutes,
                                intervalMinutes = intervalMinutes,
                                endDate = endDateRaw.ifBlank { null },
                                maxExecutions = params.int("max_executions"),
                                quietStart = quietStart,
                                quietEnd = quietEnd,
                                expiryAction = if (expiryRaw == "cancel") AgreementExpiry.CANCEL else AgreementExpiry.PAUSE,
                                allowedTools = allowedTools,
                            )
                            val problem = FutureInstructionStore.validateAgreement(instruction, title, rule, now = now, zone = zone)
                            if (problem != null) {
                                errorPayload(problem)
                            } else {
                                val origin = runCatching {
                                    AgreementOriginResolver.resolve(context, assistantId = assistantId)
                                }.getOrNull()
                                if (origin == null) {
                                    errorPayload("现在找不到当前会话，没法把约定绑到原会话和原助手；请先打开一个会话再试")
                                } else {
                                    val item = FutureInstructionStore.createAgreement(
                                        context = context,
                                        instruction = instruction,
                                        title = title,
                                        rule = rule,
                                        origin = origin,
                                        now = now,
                                        zone = zone,
                                    )
                                    if (item == null) {
                                        errorPayload("没能记下这条约定")
                                    } else {
                                        val payload = buildJsonObject {
                                            put("success", true)
                                            put("id", item.id)
                                            put("kind", "agreement")
                                            put("title", FutureInstructionStore.titleOf(item))
                                            put("instruction", item.instruction)
                                            put("rule", FutureInstructionStore.ruleSummary(rule))
                                            put("next_trigger_at", FutureInstructionStore.formatTrigger(item.nextTriggerAt ?: item.triggerAt, zone))
                                            put("allowed_tools", if (allowedTools == null) "all" else allowedTools.joinToString(","))
                                            put("conversation_id", origin.conversationId)
                                            put("assistant_id", origin.assistantId ?: "")
                                            put("note", "每次触发回到原会话、由原助手执行；可在「日程与未来的话」里暂停/恢复/立即执行/编辑/取消")
                                        }
                                        listOf(UIMessagePart.Text(payload.toString()))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            else -> errorPayload("repeat 只能是 once、daily、interval")
        }
    },
)

private fun futureInstructionListTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "future_instruction_list",
    description = "看定下的「给未来的指令」和「约定」（包括等待中、已暂停、最近触发/取消的）。要取消、编辑或避免重复定时，先看一眼。id 用方括号里的前八位。",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val items = FutureInstructionStore.all(context, assistantId)
        if (items.isEmpty()) {
            listOf(UIMessagePart.Text("还没有定下给未来的指令或约定。"))
        } else {
            val now = System.currentTimeMillis()
            val text = buildString {
                append("给未来的指令与约定：\n")
                items.sortedWith(
                    compareBy(
                        { it.status != FutureInstructionStatus.PENDING && it.status != FutureInstructionStatus.PAUSED },
                        { it.nextTriggerAt ?: it.triggerAt },
                    )
                ).forEach { item ->
                    append("  [").append(item.id.take(8)).append("] ")
                    if (item.isAgreement) {
                        append("约定 ")
                        if (item.status == FutureInstructionStatus.PENDING) {
                            append("下次 ").append(FutureInstructionStore.formatTrigger(item.nextTriggerAt ?: item.triggerAt)).append(' ')
                        } else {
                            append(FutureInstructionStore.statusLabel(item)).append(' ')
                        }
                        append(FutureInstructionStore.titleOf(item)).append("：").append(item.instruction)
                        item.agreement?.let { rule ->
                            append("（").append(FutureInstructionStore.ruleSummary(rule))
                            append("；已执行 ").append(item.executions).append(" 次")
                            append("，成功 ").append(item.successCount)
                            append(" / 跳过 ").append(item.skippedCount)
                            append(" / 失败 ").append(item.failureCount).append(" 次")
                            append("；工具=")
                            append(
                                when (val tools = rule.allowedTools) {
                                    null -> "全部"
                                    else -> if (tools.isEmpty()) "全部禁用" else tools.joinToString(",")
                                }
                            )
                            append("）")
                        }
                        item.lastRunStatus?.let { status ->
                            append(" 最近一次：").append(FutureInstructionStore.runStatusLabel(status))
                            item.lastRunReason?.takeIf { it.isNotBlank() }?.let { append("（").append(it).append("）") }
                        }
                    } else {
                        append(FutureInstructionStore.formatTrigger(item.triggerAt)).append(' ')
                        append(FutureInstructionStore.statusLabel(item.status)).append(' ')
                        append(FutureInstructionStore.titleOf(item)).append("：").append(item.instruction)
                        if (item.status == FutureInstructionStatus.FIRED) {
                            append("（").append(FutureInstructionStore.deliveryLabel(item.delivery)).append("）")
                        }
                    }
                    if (item.isAgreement && item.status == FutureInstructionStatus.PAUSED) {
                        val canResume = item.agreement?.let { AgreementSchedule.canResume(it, item.executions, now) } == true
                        append(if (canResume) " [可恢复]" else " [已过期或用完，不能恢复]")
                    }
                    append('\n')
                }
            }
            listOf(UIMessagePart.Text(text))
        }
    },
)

private fun futureInstructionCancelTool(context: Context, assistantId: Uuid): Tool = Tool(
    name = "future_instruction_cancel",
    description = "取消一条还没结束的「给未来的指令」或「约定」（等待中或已暂停都可以；一次性已触发的取消不了）。id 用 future_instruction_list 里方括号里的前八位（或完整 id）。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "指令/约定 id 的前八位或完整 id")
                })
            },
            required = listOf("id"),
        )
    },
    execute = { args ->
        val raw = args.jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (raw.isBlank()) {
            errorPayload("没给 id")
        } else {
            val candidates = FutureInstructionStore.all(context, assistantId).filter {
                it.status == FutureInstructionStatus.PENDING ||
                    (it.status == FutureInstructionStatus.PAUSED && it.agreement != null)
            }
            val matches = candidates.filter { item ->
                item.id == raw || (raw.length >= 6 && item.id.startsWith(raw))
            }
            when {
                matches.isEmpty() -> errorPayload("没找到这条还没结束的指令或约定")
                matches.size > 1 -> errorPayload("匹配到多条还没结束的指令/约定，请给更长的 id")
                else -> {
                    val hit = matches.first()
                    val ok = FutureInstructionStore.cancel(context, assistantId, hit.id)
                    val payload = buildJsonObject {
                        put("success", ok)
                        if (ok) {
                            put("cancelled", FutureInstructionStore.titleOf(hit))
                            put("id", hit.id)
                            put("kind", if (hit.isAgreement) "agreement" else "once")
                        } else {
                            put("error", "这条指令/约定已经不等着触发了")
                        }
                    }
                    listOf(UIMessagePart.Text(payload.toString()))
                }
            }
        }
    },
)

private fun buildJsonArrayOf(vararg values: String) = kotlinx.serialization.json.buildJsonArray {
    values.forEach { add(JsonPrimitive(it)) }
}

private fun errorPayload(message: String): List<UIMessagePart> {
    val payload = buildJsonObject {
        put("success", false)
        put("error", message)
    }
    return listOf(UIMessagePart.Text(payload.toString()))
}
