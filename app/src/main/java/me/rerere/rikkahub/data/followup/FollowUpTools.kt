package me.rerere.rikkahub.data.followup

import android.content.Context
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
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import java.time.ZoneId
import kotlin.uuid.Uuid

/**
 * 先生自己用的「待续清单」工具。
 *
 * 只在主动跟进开关打开时由 LocalTools 注册；工具函数里再检查一次，避免中途关掉开关后
 * 这一轮仍然能写清单。
 */
internal fun buildFollowUpTools(context: Context, conversationId: String, assistantId: Uuid): List<Tool> = listOf(
    followUpAddTool(context, conversationId),
    followUpListTool(context),
    followUpDoneTool(context),
    followUpCancelTool(context),
)

private fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull }.getOrNull()

private fun JsonObject.int(key: String): Int? =
    runCatching { (this[key] as? JsonPrimitive)?.intOrNull }.getOrNull()

private fun errorPayload(message: String): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject {
        put("success", false)
        put("error", message)
    }.toString()))

private fun statusLabel(status: FollowUpStatus): String = when (status) {
    FollowUpStatus.PENDING -> "待续"
    FollowUpStatus.DONE -> "已完成"
    FollowUpStatus.CANCELLED -> "已取消"
    FollowUpStatus.STOPPED -> "已停止"
}

private fun itemJson(item: FollowUpItem): JsonObject = buildJsonObject {
    put("id", item.id)
    put("title", item.title)
    put("question", item.question)
    put("quote", item.quote)
    put("conversationId", item.conversationId)
    put("status", item.status.name.lowercase())
    put("statusLabel", statusLabel(item.status))
    put("attempts", item.attempts)
    put("maxAttempts", FollowUpPlanner.MAX_ATTEMPTS)
    put("nextDueAt", item.nextDueAt)
    put("nextDueText", if (item.nextDueAt > 0L) FollowUpPlanner.formatDateTime(item.nextDueAt) else "")
    put("createdAt", item.createdAt)
    put("lastAskedAt", item.lastAskedAt)
    put("closedAt", item.closedAt)
    put("closeNote", item.closeNote)
    put("lastError", item.lastError)
}

private fun followUpAddTool(context: Context, conversationId: String): Tool = Tool(
    name = "follow_up_add",
    description = """
        往「待续清单」里记一件以后要回来问的事。
        什么时候用：她聊到还没结果、还要等消息的事（比如等面试结果、等快递、等复查报告），
        或她明确说「你之后记得问我」时。别把每句闲聊都记成待续；一次只记一件事。
        记下后到点会自动回到当前这个对话，你以自己的身份再问她一次；最多回来问 3 次，或者她让你别再提就取消。
        time 是本地时间「yyyy-MM-dd HH:mm」，必须晚于现在至少一分钟；不填默认明天 10:00 左右。
        自动回来问一天最多一次，还会受她的「主动消息」总开关、静默时段和每日上限约束。
        记完在回话里自然告诉她你记着了、大概什么时候会再问，不要只报一句「已添加」。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("question", buildJsonObject {
                    put("type", "string")
                    put("description", "你到时候想回来问她什么，写成一句具体的问话，最多 800 字")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "可选短标题（40 字内），如「面试结果」「复查报告」；不填会从 question 里取")
                })
                put("quote", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：她当时说的原话或上下文，最多 500 字，方便未来的你想起是什么事")
                })
                put("time", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：本地时间 yyyy-MM-dd HH:mm，也接受 yyyy-MM-dd / ISO / 毫秒；必须晚于现在至少一分钟，不填默认明天 10:00")
                })
            },
            required = listOf("question"),
        )
    },
    execute = execute@{ args ->
        if (!FollowUpStore.isEnabled(context, assistantId)) return@execute errorPayload("她还没打开「主动跟进」")
        val params = args.jsonObject
        val question = params.str("question").orEmpty().trim()
        if (question.isBlank()) return@execute errorPayload("缺少要跟进的事（question）")
        if (question.length > FollowUpStore.MAX_QUESTION_LENGTH) {
            return@execute errorPayload("要跟进的事太长了，最多 ${FollowUpStore.MAX_QUESTION_LENGTH} 字")
        }
        val conv = conversationId.trim()
        if (conv.isBlank()) return@execute errorPayload("当前没有可绑定的对话，没法之后回来问")
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val dueAt = FollowUpPlanner.parseDueTime(params.str("time"), now, zone)
            ?: return@execute errorPayload("跟进时间看不懂或已经过去了。请用本地时间 yyyy-MM-dd HH:mm，并晚于现在至少一分钟；不填则默认明天 10:00。")
        val quote = params.str("quote").orEmpty().trim().take(FollowUpStore.MAX_QUOTE_LENGTH)
        val title = FollowUpPlanner.normalizeTitle(params.str("title"), question)
        val duplicate = FollowUpStore.pending(context, assistantId).firstOrNull {
            it.conversationId == conv && it.question == question
        }
        if (duplicate != null) {
            return@execute listOf(UIMessagePart.Text(buildJsonObject {
                put("success", false)
                put("alreadyExists", true)
                put("error", "这件事已经在待续清单里了")
                put("item", itemJson(duplicate))
            }.toString()))
        }
        val item = FollowUpStore.add(
            context = context,
            assistantId = assistantId,
            question = question,
            quote = quote,
            title = title,
            conversationId = conv,
            dueAt = dueAt,
            now = now,
        ) ?: return@execute errorPayload("待续清单已经满了（最多 ${FollowUpStore.MAX_ITEMS} 条），先完成或取消一些")
        FollowUpScheduler.reschedule(context, assistantId)
        listOf(UIMessagePart.Text(buildJsonObject {
            put("success", true)
            put("item", itemJson(item))
            put("note", "已放进待续清单。到点前不会打扰她；到时会回这个会话，最多回来问 ${FollowUpPlanner.MAX_ATTEMPTS} 次。")
        }.toString()))
    },
)

private fun followUpListTool(context: Context): Tool = Tool(
    name = "follow_up_list",
    description = """
        查看「待续清单」。默认只看还没结束的待续（pending）；也可以看全部，或已经完成/取消的。
        想知道自己答应过她之后要问什么、下次什么时候问、已经问过几次，就用这个工具；
        返回里带每条事项的 id，完成或取消时要用。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("status", buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(listOf("pending", "all", "done", "cancelled", "stopped").map { JsonPrimitive(it) }))
                    put("description", "默认 pending；all=全部；也可只看 done / cancelled / stopped")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "最多返回几条，默认 20，范围 1–50")
                })
            },
        )
    },
    execute = execute@{ args ->
        if (!FollowUpStore.isEnabled(context, assistantId)) return@execute errorPayload("她还没打开「主动跟进」")
        val params = args.jsonObject
        val status = params.str("status").orEmpty().trim().lowercase().ifBlank { "pending" }
        if (status !in setOf("pending", "all", "done", "cancelled", "stopped")) {
            return@execute errorPayload("status 只能是 pending / all / done / cancelled / stopped")
        }
        val limit = (params.int("limit") ?: 20).coerceIn(1, 50)
        val all = FollowUpStore.load(context, assistantId).items
        val filtered = all.filter { status == "all" || it.status.name.lowercase() == status }
        val sorted = filtered.sortedWith(
            compareBy<FollowUpItem> {
                if (it.status == FollowUpStatus.PENDING) it.nextDueAt else Long.MAX_VALUE
            }.thenByDescending { it.closedAt }
        )
        val items = sorted.take(limit)
        listOf(UIMessagePart.Text(buildJsonObject {
            put("success", true)
            put("status", status)
            put("total", filtered.size)
            put("shown", items.size)
            put("items", JsonArray(items.map { itemJson(it) }))
        }.toString()))
    },
)

private fun followUpDoneTool(context: Context): Tool = Tool(
    name = "follow_up_done",
    description = """
        把待续清单里的一件事标成已经完成：她后来说结果出来了、事情解决了，或她自己说已经处理好了。
        一定要是真有了结果或她明确说不用再问；自动回来问了一次不算回答。id 可以先 follow_up_list 查。
        成功后这件事不会再自动回来问。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "待续事项 id（来自 follow_up_add 或 follow_up_list）")
                })
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：简短记下结果，最多 300 字")
                })
            },
            required = listOf("id"),
        )
    },
    execute = execute@{ args ->
        if (!FollowUpStore.isEnabled(context, assistantId)) return@execute errorPayload("她还没打开「主动跟进」")
        val params = args.jsonObject
        val id = params.str("id").orEmpty().trim()
        if (id.isBlank()) return@execute errorPayload("缺少待续事项 id")
        val note = params.str("note").orEmpty().trim().take(300)
        val item = FollowUpStore.complete(context, assistantId, id, note)
        if (item == null) return@execute errorPayload("待续清单里没有这个 id")
        if (item.status != FollowUpStatus.DONE) {
            return@execute errorPayload("这件事已经是「${statusLabel(item.status)}」，没有改动")
        }
        FollowUpScheduler.reschedule(context, assistantId)
        listOf(UIMessagePart.Text(buildJsonObject {
            put("success", true)
            put("item", itemJson(item))
            put("note", "标成完成了，以后不会再为这件事回来问。")
        }.toString()))
    },
)

private fun followUpCancelTool(context: Context): Tool = Tool(
    name = "follow_up_cancel",
    description = """
        取消待续清单里的一件事：她明确说「别再提了」「不用问了」，或者这件事本来就不该再续。
        取消后不会自动回来问，也不会再出现在待续里。id 可以先 follow_up_list 查。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "待续事项 id（来自 follow_up_add 或 follow_up_list）")
                })
                put("reason", buildJsonObject {
                    put("type", "string")
                    put("description", "可选：为什么不再提，最多 300 字")
                })
            },
            required = listOf("id"),
        )
    },
    execute = execute@{ args ->
        if (!FollowUpStore.isEnabled(context, assistantId)) return@execute errorPayload("她还没打开「主动跟进」")
        val params = args.jsonObject
        val id = params.str("id").orEmpty().trim()
        if (id.isBlank()) return@execute errorPayload("缺少待续事项 id")
        val reason = params.str("reason").orEmpty().trim().take(300)
        val item = FollowUpStore.cancel(context, assistantId, id, reason)
        if (item == null) return@execute errorPayload("待续清单里没有这个 id")
        if (item.status != FollowUpStatus.CANCELLED) {
            return@execute errorPayload("这件事已经是「${statusLabel(item.status)}」，没有改动")
        }
        FollowUpScheduler.reschedule(context, assistantId)
        listOf(UIMessagePart.Text(buildJsonObject {
            put("success", true)
            put("item", itemJson(item))
            put("note", "取消了，以后不会再为这件事回来问。")
        }.toString()))
    },
)
