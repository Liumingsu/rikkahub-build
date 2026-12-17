package me.rerere.rikkahub.data.schedule

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart

/**
 * 助手可用的「给未来的指令」工具：定一条、看列表、取消。
 * 和待办工具一样始终可用，不占设置的开关（接线见 docs/报告.md）。
 */
internal fun buildFutureInstructionTools(context: Context): List<Tool> = listOf(
    futureInstructionCreateTool(context),
    futureInstructionListTool(context),
    futureInstructionCancelTool(context),
)

private fun futureInstructionCreateTool(context: Context): Tool = Tool(
    name = "future_instruction_create",
    description = """
        定一条「给未来的指令」：到指定时刻，把 instruction 这句话交给助手（就是未来的你自己）。
        等她到了那个时间会看到这条指令并接话；如果那时找不到会话，会弹通知提醒。
        时间用本地时间「yyyy-MM-dd HH:mm」（如 2026-12-17 09:00）；只写日期按当天 09:00 算。
        也接受带时区的 ISO 时间或毫秒时间戳。时间必须晚于现在。
        instruction 写你到时要对自己说的指令，比如「问问她今天面试怎么样」。
        定完在回话里说一句定在什么时候、到时说什么，别只报一句「已添加」。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("instruction", buildJsonObject {
                    put("type", "string")
                    put("description", "到时交给助手的那句话，一句话或一小段，最多 500 字")
                })
                put("time", buildJsonObject {
                    put("type", "string")
                    put("description", "触发时刻，本地时间 yyyy-MM-dd HH:mm；也接受 yyyy-MM-dd（按当天 09:00）、带时区 ISO、毫秒时间戳")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "可选标题，短一点，如「面试之后」；不填就用「给未来的指令」")
                })
            },
            required = listOf("instruction", "time"),
        )
    },
    execute = { args ->
        val params = args.jsonObject
        val instruction = params["instruction"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val timeRaw = params["time"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = params["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val triggerAt = if (timeRaw.isNotBlank()) FutureInstructionStore.parseTriggerTime(timeRaw) else null

        if (instruction.isBlank()) {
            errorPayload("指令内容是空的")
        } else if (timeRaw.isBlank()) {
            errorPayload("没给时间，请用 yyyy-MM-dd HH:mm")
        } else if (triggerAt == null) {
            errorPayload("看不懂时间「$timeRaw」，请用 yyyy-MM-dd HH:mm（本地时间）")
        } else {
            val problem = FutureInstructionStore.validate(instruction, triggerAt)
            if (problem != null) {
                errorPayload(problem)
            } else {
                val item = FutureInstructionStore.create(
                    context = context,
                    instruction = instruction,
                    triggerAt = triggerAt,
                    title = title,
                )
                if (item == null) {
                    errorPayload("没能记下这条指令")
                } else {
                    val payload = buildJsonObject {
                        put("success", true)
                        put("id", item.id)
                        put("title", item.title.ifBlank { "给未来的指令" })
                        put("instruction", item.instruction)
                        put("trigger_at", FutureInstructionStore.formatTrigger(item.triggerAt))
                        put("status", FutureInstructionStore.statusLabel(item.status))
                    }
                    listOf(UIMessagePart.Text(payload.toString()))
                }
            }
        }
    },
)

private fun futureInstructionListTool(context: Context): Tool = Tool(
    name = "future_instruction_list",
    description = "看她定下的「给未来的指令」（包括还没触发的和最近触发/取消的）。要取消或避免重复定时，先看一眼。id 用方括号里的前八位。",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val items = FutureInstructionStore.all(context)
        if (items.isEmpty()) {
            listOf(UIMessagePart.Text("还没有定下给未来的指令。"))
        } else {
            val text = buildString {
                append("给未来的指令：\n")
                items.sortedWith(
                    compareBy(
                        { it.status != FutureInstructionStatus.PENDING },
                        { it.triggerAt },
                    )
                ).forEach { item ->
                    append("  [").append(item.id.take(8)).append("] ")
                    append(FutureInstructionStore.formatTrigger(item.triggerAt)).append(' ')
                    append(FutureInstructionStore.statusLabel(item.status)).append(' ')
                    append(item.title.ifBlank { "给未来的指令" }).append("：").append(item.instruction)
                    if (item.status == FutureInstructionStatus.FIRED) {
                        append("（").append(FutureInstructionStore.deliveryLabel(item.delivery)).append("）")
                    }
                    append('\n')
                }
            }
            listOf(UIMessagePart.Text(text))
        }
    },
)

private fun futureInstructionCancelTool(context: Context): Tool = Tool(
    name = "future_instruction_cancel",
    description = "取消一条还没触发的「给未来的指令」。id 用 future_instruction_list 里方括号里的前八位（或完整 id）。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "指令 id 的前八位或完整 id")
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
            val pending = FutureInstructionStore.all(context)
                .filter { it.status == FutureInstructionStatus.PENDING }
            val matches = pending.filter { item ->
                item.id == raw || (raw.length >= 6 && item.id.startsWith(raw))
            }
            when {
                matches.isEmpty() -> errorPayload("没找到这条还没触发的指令")
                matches.size > 1 -> errorPayload("匹配到多条还没触发的指令，请给更长的 id")
                else -> {
                    val hit = matches.first()
                    val ok = FutureInstructionStore.cancel(context, hit.id)
                    val payload = buildJsonObject {
                        put("success", ok)
                        if (ok) {
                            put("cancelled", hit.title.ifBlank { "给未来的指令" })
                            put("id", hit.id)
                        } else {
                            put("error", "这条指令已经不等着触发了")
                        }
                    }
                    listOf(UIMessagePart.Text(payload.toString()))
                }
            }
        }
    },
)

private fun errorPayload(message: String): List<UIMessagePart> {
    val payload = buildJsonObject {
        put("success", false)
        put("error", message)
    }
    return listOf(UIMessagePart.Text(payload.toString()))
}
