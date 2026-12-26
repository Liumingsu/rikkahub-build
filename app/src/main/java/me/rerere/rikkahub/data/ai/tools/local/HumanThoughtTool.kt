package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart

/**
 * 人类思考链的开关状态。
 *
 * 两层：人类先授权，AI 才能在授权范围内打开或关掉输入模式。
 * 授权和模式都按助手分开存。
 */
object HumanThoughtStore {
    private const val PREF = "human_thought"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isAuthorized(context: Context, assistantId: String): Boolean =
        prefs(context).getBoolean("auth_$assistantId", false)

    fun setAuthorized(context: Context, assistantId: String, value: Boolean) {
        prefs(context).edit().putBoolean("auth_$assistantId", value).apply()
        // 收回授权时顺手把模式也关掉，免得留个开着但没权管的开关
        if (!value) setEnabled(context, assistantId, false)
    }

    fun isEnabled(context: Context, assistantId: String): Boolean =
        prefs(context).getBoolean("on_$assistantId", false)

    fun setEnabled(context: Context, assistantId: String, value: Boolean) {
        prefs(context).edit().putBoolean("on_$assistantId", value).apply()
    }
}

private const val TOOL_NAME = "human_thought"

/**
 * 让 AI 自己开关「人类思考链」的输入模式。
 *
 * 没被授权就只能查状态，改不了。
 */
fun buildHumanThoughtTool(
    context: Context,
    assistantId: () -> String,
): Tool = Tool(
    name = TOOL_NAME,
    description = """
        人类思考链：让她的一条消息分成「思考链」和「正文」两栏，
        思考链是她心里那些没直接说出口的话，你能读到，但那是她单独写给你的。

        动作：
        - status：看她这台设备上这个功能现在什么状态
        - enable：打开双栏输入，打开了她的输入框会多一个「思考链」入口
        - disable：关掉，恢复成普通输入

        只有她先在助手设置里授权，你才能开关。她没授权时这个工具只会回一条拒绝。
        别自己主动开，等她说想用的时候再开。
    """.trimIndent(),
    parameters = {
        me.rerere.ai.core.InputSchema.Obj(
            properties = buildJsonObject {
                put(
                    "action",
                    buildJsonObject {
                        put("type", "string")
                        put(
                            "enum",
                            kotlinx.serialization.json.buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("status"))
                                add(kotlinx.serialization.json.JsonPrimitive("enable"))
                                add(kotlinx.serialization.json.JsonPrimitive("disable"))
                            },
                        )
                        put("description", "要做的动作")
                    },
                )
            },
            required = listOf("action"),
        )
    },
    execute = { raw ->
        val input = raw as? JsonObject ?: JsonObject(emptyMap())
        val id = assistantId()
        val authorized = HumanThoughtStore.isAuthorized(context, id)
        val action = input["action"]?.jsonPrimitive?.contentOrNullSafe() ?: "status"

        val result = buildJsonObject {
            put("ok", authorized || action == "status")
            put("authorized", authorized)
            when {
                action == "status" -> put("enabled", HumanThoughtStore.isEnabled(context, id))
                !authorized -> {
                    put("enabled", false)
                    put("error", "人类还没授权。让她去「助手设置 → 本地工具 → 允许 AI 开启人类思考链」打开。")
                }
                action == "enable" -> {
                    HumanThoughtStore.setEnabled(context, id, true)
                    put("enabled", true)
                }
                action == "disable" -> {
                    HumanThoughtStore.setEnabled(context, id, false)
                    put("enabled", false)
                }
                else -> {
                    put("enabled", HumanThoughtStore.isEnabled(context, id))
                    put("error", "不认识的 action")
                }
            }
        }
        listOf(UIMessagePart.Text(result.toString()))
    },
)

private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
    runCatching { content }.getOrNull()
