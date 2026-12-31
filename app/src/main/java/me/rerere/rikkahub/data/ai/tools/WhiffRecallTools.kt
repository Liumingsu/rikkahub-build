package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.whiff.WhiffRecallLogStore
import kotlin.uuid.Uuid

/**
 * 自动回想的事后回看工具，对应 Continuity 里"自动召回要留日志、可事后查看"的原则。
 * 它只读当前会话本机的 whiff 留档，不会重新触发召回，也不会写记忆。
 */
fun buildWhiffRecallTools(
    context: Context,
    conversationId: Uuid,
): List<Tool> = listOf(catchWhiffTool(context, conversationId.toString()))

private fun catchWhiffTool(context: Context, conversationId: String) = Tool(
    name = "catch_whiff",
    description = "回看这个会话里最近几次系统自动附上的旧事（whiff）记录。刚开口前自己想起过什么、是不是旧事、有没有记错，可以用它对照；只读，不会重新搜索或写记忆。",
    parameters = {
        InputSchema.Obj(properties = buildJsonObject { })
    },
    execute = { _: JsonElement ->
        val text = if (conversationId.isBlank()) {
            "还没有可回看的自动回想记录。"
        } else {
            try {
                WhiffRecallLogStore.formatRecent(context.applicationContext, conversationId, limit = 3)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                "读取自动回想记录失败：${e.message ?: "未知错误"}"
            }
        }
        listOf(UIMessagePart.Text(text))
    },
)
