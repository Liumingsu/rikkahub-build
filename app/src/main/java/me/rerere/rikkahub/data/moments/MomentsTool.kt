package me.rerere.rikkahub.data.moments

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
 * 朋友圈：先生可以在聊天里发一条朋友圈动态。
 *
 * 只写本地 filesDir/moments/state.json，没有网络；一次调用最多发一条，不记账。
 */
internal fun buildMomentsTools(context: Context): List<Tool> = listOf(
    momentPostTool(context),
)

private fun momentPostTool(context: Context): Tool = Tool(
    name = "moment_post",
    description = """
        发一条朋友圈动态（只有她和先生可见，显示在 App 的「朋友圈」时间线里）。
        当她让你「发一条朋友圈」「发个动态」，或你想让她在时间线里看到你此刻想说的话时调用。
        text 是这条动态的正文，不能为空，最多 ${MomentsStore.MAX_TEXT_LENGTH} 字（超出会截断）；一次只发一条，不要一次调用写多条，也不要重复发同样的内容。
        发完只说明已经发到朋友圈，不要编造她看过或点赞了。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("description", "这条朋友圈的正文，不能为空，最多 ${MomentsStore.MAX_TEXT_LENGTH} 字")
                })
            },
            required = listOf("text"),
        )
    },
    execute = {
        val text = it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (text.isEmpty()) {
            val payload = buildJsonObject {
                put("success", false)
                put("error", "朋友圈正文不能为空")
            }
            return@Tool listOf(UIMessagePart.Text(payload.toString()))
        }
        val post = MomentsStore.addPost(
            context = context,
            author = MomentsStore.AUTHOR_HIM,
            text = text,
        )
        val payload = buildJsonObject {
            if (post == null) {
                put("success", false)
                put("error", "没保存成功，请稍后再试")
            } else {
                put("success", true)
                put("id", post.id)
                put("message", "已发到朋友圈")
            }
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
