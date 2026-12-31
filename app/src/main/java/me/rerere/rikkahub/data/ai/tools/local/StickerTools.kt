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
import me.rerere.rikkahub.data.sticker.StickerStore

/**
 * 发图工具：让先生从本地表情库里挑一张发出去。
 *
 * 本地优先、零模型：只按名字/标签检索，不调用任何模型，也不需要联网。
 * 结果直接返回 UIMessagePart.Image，聊天页会按普通图片气泡显示。
 */
internal fun buildSendStickerTool(context: Context): Tool = Tool(
    name = "send_sticker",
    description = """
        当你想用一张表情包回应她时使用：发个表情、发张图、斗图、摸摸头、晚安、比心。
        只能从本地表情库里挑图（她导入的表情）；图片由系统直接显示，你不要复述表情内容。
        如果你不清楚库里有什么，可以先把 query/tag 留空——工具会自己挑一张用得最少的，
        找不到时会把库里现有的名字列给你，你再决定下一次怎么挑。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "想找的表情名字或标签关键词，比如「开心」「抱抱」「猫」。不确定就留空")
                })
                put("tag", buildJsonObject {
                    put("type", "string")
                    put("description", "只按标签精确挑，比如「晚安」。不确定就留空")
                })
            },
        )
    },
    execute = { args ->
        val obj = args.jsonObject
        val query = obj["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val tag = obj["tag"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        runCatching {
            val sticker = StickerStore.pickSticker(
                context = context,
                query = query.ifEmpty { null },
                tag = tag.ifEmpty { null },
            )
            if (sticker == null) {
                val all = StickerStore.state().value.stickers
                val hint = when {
                    all.isEmpty() -> "表情库还是空的，发不了图。可以先去 首页 → 表情包 导入几张。"
                    else -> {
                        val keyword = listOf(query, tag).filter { it.isNotEmpty() }.joinToString(" ")
                        val names = all.map { it.name }.distinct().take(20).joinToString("、")
                        "表情库里没有找到" + (if (keyword.isEmpty()) "" else "和「$keyword」有关的") +
                            "表情。现在有的：$names"
                    }
                }
                listOf(UIMessagePart.Text(hint))
            } else {
                val file = StickerStore.originalFile(context, sticker)
                if (!file.exists()) {
                    listOf(UIMessagePart.Text("表情「${sticker.name}」的原图文件不见了，这张可能坏了。"))
                } else {
                    runCatching { StickerStore.recordUse(context, sticker.id) }
                    listOf(
                        UIMessagePart.Image(url = file.toURI().toString()),
                        UIMessagePart.Text("发了一张表情：${sticker.name}"),
                    )
                }
            }
        }.getOrElse { e ->
            listOf(UIMessagePart.Text("发图没成功：" + (e.message ?: "未知错误")))
        }
    },
)
