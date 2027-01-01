package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.todo.TodoStore
import me.rerere.rikkahub.data.todo.describe
import kotlin.uuid.Uuid

/** 待办：她能加，它也能加。 */
internal fun buildTodoTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    todoAddTool(context),
    todoListTool(context),
    todoDoneTool(context),
)

private fun todoAddTool(context: Context): Tool = Tool(
    name = "todo_add",
    description = """
        往她的待办列表里加一条。她让你记着什么事、或者你想提醒她某件事的时候用。
        remind_in_minutes：多少分钟之后提醒她；不填就是纯待办，不响。
        加完在回话里说一句你放进了什么，别只报一句「已添加」。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "要做的事，一句话，别写太长")
                })
                put("note", buildJsonObject {
                    put("type", "string")
                    put("description", "补充说明，可空")
                })
                put("remind_in_minutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "多少分钟后提醒；不填或 0 表示不提醒")
                })
            },
            required = listOf("title"),
        )
    },
    execute = {
        val args = it.jsonObject
        val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (title.isBlank()) {
            return@Tool listOf(UIMessagePart.Text("""{"success":false,"error":"标题是空的"}"""))
        }
        val note = args["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val minutes = args["remind_in_minutes"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val dueAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else null

        val item = TodoStore.add(context, assistantId, title = title, note = note, dueAt = dueAt, createdBy = "him")
        val payload = buildJsonObject {
            put("success", true)
            put("item", item.describe())
            put("reminder", dueAt != null)
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)

private fun todoListTool(context: Context): Tool = Tool(
    name = "todo_list",
    description = "看她现在的待办和提醒。加东西之前先看一眼，别重复加。",
    parameters = { InputSchema.Obj(properties = buildJsonObject { }) },
    execute = {
        val items = TodoStore.items(assistantId).value
        val text = if (items.isEmpty()) {
            "她的待办是空的。"
        } else {
            buildString {
                append("待办和提醒：\n")
                items.forEach { append("  ").append(it.describe()).append('\n') }
            }
        }
        listOf(UIMessagePart.Text(text))
    },
)

private fun todoDoneTool(context: Context): Tool = Tool(
    name = "todo_done",
    description = "把某条待办标成做完。id 用 todo_list 里方括号里的六位。",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "待办 id 的前六位")
                })
            },
            required = listOf("id"),
        )
    },
    execute = {
        val raw = it.jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val hit = TodoStore.items(assistantId).value.firstOrNull { it.id.startsWith(raw) }
        if (hit == null) {
            listOf(UIMessagePart.Text("""{"success":false,"error":"没找到这一条"}"""))
        } else {
            if (!hit.done) TodoStore.toggleDone(context, assistantId, hit.id)
            listOf(UIMessagePart.Text("""{"success":true,"done":"${hit.title}"}"""))
        }
    },
)
