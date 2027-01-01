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
import me.rerere.rikkahub.data.letter.LetterStore
import kotlin.uuid.Uuid

/**
 * 时间锁信件：先生可以在聊天里给她留一封「未来的信」。
 *
 * 只读写本地 filesDir/letters/state.json，没有网络；未到解锁时间她打不开。
 */
internal fun buildLetterTools(context: Context, assistantId: Uuid): List<Tool> = listOf(
    letterTool(context),
)

private fun letterTool(context: Context): Tool = Tool(
    name = "letter",
    description = """
        写一封「时间锁信件」，锁定到未来某个时间才能拆开；她会收到一封还没到日子的信，页面里能看到倒计时，但看不到正文。
        当她让你「给未来的她/我留一封信」「写一封明年才能拆的信」，或你想留下一句留给以后的话时调用。
        to 是收件人，只能是「诉诉」或「先生」；content 是信的内容，不能为空；title 是标题，可以不填。
        unlockAt 是哪天能拆，填 yyyy-MM-dd 或 yyyy-MM-dd HH:mm（本地时间，只填日期表示当天 0 点），必须晚于现在；不填默认 7 天后。
        不要编造她已经读过或已经拆开。
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("to", buildJsonObject {
                    put("type", "string")
                    put("description", "收件人，只能是「诉诉」或「先生」")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "信的标题，可不填")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "信的内容，不能为空")
                })
                put("unlockAt", buildJsonObject {
                    put("type", "string")
                    put("description", "哪天能拆：yyyy-MM-dd 或 yyyy-MM-dd HH:mm（本地时间）；不填默认 7 天后")
                })
            },
            required = listOf("to", "content"),
        )
    },
    execute = {
        val args = it.jsonObject
        val now = System.currentTimeMillis()
        val to = args["to"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = args["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val rawUnlockAt = args["unlockAt"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val parsedUnlockAt = if (rawUnlockAt.isEmpty()) null else LetterStore.parseUnlockAt(rawUnlockAt)

        val error: String? = when {
            to.isEmpty() -> "收件人不能为空，只能是「诉诉」或「先生」"
            to !in LetterStore.ALLOWED_PEOPLE -> "收件人只能是「诉诉」或「先生」，不能是「$to」"
            content.isEmpty() -> "信的内容不能为空"
            rawUnlockAt.isNotEmpty() && parsedUnlockAt == null ->
                "解锁时间格式不对，请用 yyyy-MM-dd 或 yyyy-MM-dd HH:mm（本地时间）"
            parsedUnlockAt != null && parsedUnlockAt <= now ->
                "解锁时间必须晚于现在（现在是 ${LetterStore.formatTime(now)}）"
            else -> null
        }
        if (error != null) {
            val payload = buildJsonObject {
                put("success", false)
                put("error", error)
            }
            return@Tool listOf(UIMessagePart.Text(payload.toString()))
        }

        val unlockAt = if (rawUnlockAt.isEmpty()) {
            LetterStore.defaultUnlockAt(now)
        } else {
            parsedUnlockAt ?: return@Tool listOf(
                UIMessagePart.Text("""{"success":false,"error":"解锁时间解析失败，请重试"}""")
            )
        }
        val letter = LetterStore.addLetter(
            context = context,
            assistantId = assistantId,
            from = "先生",
            to = to,
            title = title,
            content = content,
            unlockAt = unlockAt,
            now = now,
        ) ?: return@Tool listOf(
            UIMessagePart.Text("""{"success":false,"error":"信没写进去，请检查收件人、内容和时间"}""")
        )

        val payload = buildJsonObject {
            put("success", true)
            put("id", letter.id)
            put("from", letter.from)
            put("to", letter.to)
            put("title", letter.title)
            put("unlockAt", letter.unlockAt)
            put("unlockAtText", LetterStore.formatTime(letter.unlockAt))
            put("message", "信写好了，${LetterStore.formatTime(letter.unlockAt)} 才能拆开")
        }
        listOf(UIMessagePart.Text(payload.toString()))
    },
)
