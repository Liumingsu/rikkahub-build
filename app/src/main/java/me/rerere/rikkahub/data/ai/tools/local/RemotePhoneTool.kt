package me.rerere.rikkahub.data.ai.tools.local

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.phoneuse.PhoneKey
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

const val REMOTE_PHONE_TOOL_NAME = "remote_phone"

private const val REMOTE_GRID = 1000
private val REMOTE_ACTIONS = listOf(
    "observe", "screenshot", "tap", "long_press", "swipe", "scroll",
    "type", "press", "open_app", "list_apps", "wait",
)

internal fun buildRemotePhoneTool(
    settingsStore: SettingsStore,
    saveScreenshot: (ByteArray) -> String,
): Tool {
    return Tool(
        name = REMOTE_PHONE_TOOL_NAME,
        description = """
            Operate the user's spare Android phone (a separate device, not this phone): read its screen, tap,
            swipe, type and open apps over the local network.
            Workflow: open_app (or press home) first, then observe to get the on-screen elements, then act.
            Every action that changes the screen returns the new element list, so you rarely need to call observe again.
            Prefer targeting elements by their index from the latest element list; indexes are only valid for that list.
            Coordinates are on a $REMOTE_GRID x $REMOTE_GRID grid: (0,0) is the top-left of the screen and
            ($REMOTE_GRID,$REMOTE_GRID) the bottom-right, in both the element list and screenshots.
            Use screenshot only when the element list is not enough (images, canvas, games, custom views).
            The Elowen app on the spare phone itself cannot be operated; leave it with open_app or press home before acting.
            Payment and banking apps are blocked: you cannot open, read or operate them. If a task ends up in one,
            press back or home and tell the user to finish that step themselves.
            Stop and ask the user before irreversible steps such as paying, sending messages or deleting data,
            unless they already told you to do exactly that.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("action", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { REMOTE_ACTIONS.forEach { add(it) } })
                        put(
                            "description",
                            "observe: list on-screen elements. screenshot: capture the screen as an image. " +
                                "tap / long_press: on 'element' or at 'x','y'. " +
                                "swipe: drag from 'x','y' to 'to_x','to_y'. " +
                                "scroll: scroll the content in 'direction', optionally inside 'element'. " +
                                "type: replace the text of an input field ('element', or the focused field) with 'text'. " +
                                "press: press 'key'. open_app: launch an app by 'app' (name or package). " +
                                "list_apps: list installed apps. wait: wait 'seconds' for loading."
                        )
                    })
                    put("element", buildJsonObject {
                        put("type", "integer")
                        put("description", "Element index from the latest element list")
                    })
                    put("x", buildJsonObject { put("type", "number"); put("description", "0-$REMOTE_GRID") })
                    put("y", buildJsonObject { put("type", "number"); put("description", "0-$REMOTE_GRID") })
                    put("to_x", buildJsonObject { put("type", "number"); put("description", "0-$REMOTE_GRID, swipe end") })
                    put("to_y", buildJsonObject { put("type", "number"); put("description", "0-$REMOTE_GRID, swipe end") })
                    put("direction", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { listOf("up", "down", "left", "right").forEach { add(it) } })
                        put("description", "For scroll: 'down' reveals content further down the page")
                    })
                    put("text", buildJsonObject { put("type", "string"); put("description", "Text for type") })
                    put("submit", buildJsonObject {
                        put("type", "boolean")
                        put("description", "For type: press enter afterwards (search, send)")
                    })
                    put("key", buildJsonObject {
                        put("type", "string")
                        put("enum", buildJsonArray { PhoneKey.entries.forEach { add(it.name.lowercase()) } })
                    })
                    put("app", buildJsonObject {
                        put("type", "string")
                        put("description", "App name or package name for open_app")
                    })
                    put("seconds", buildJsonObject { put("type", "number"); put("description", "For wait, up to 10") })
                },
                required = listOf("action"),
            )
        },
        execute = { params ->
            runRemotePhone(settingsStore, saveScreenshot, params.jsonObject)
        },
    )
}

private suspend fun runRemotePhone(
    settingsStore: SettingsStore,
    saveScreenshot: (ByteArray) -> String,
    params: JsonObject,
): List<UIMessagePart> {
    val settings = settingsStore.settingsFlow.value
    val rawUrl = settings.remotePhoneTargetUrl.trim().trimEnd('/')
    val token = settings.remotePhoneClientToken.trim()
    if (rawUrl.isBlank() || token.isBlank()) {
        error("备用手机还没配置。请告诉诉诉：打开 设置 → 备用手机，在「远控端」填好备用机的地址和令牌（在备用机的那一页能复制）。")
    }
    val base = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "http://$rawUrl"
    val body = withContext(Dispatchers.IO) {
        try {
            val conn = (URL("$base/phone/tool").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                conn.outputStream.use { it.write(params.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code == 401) error("备用手机拒绝了连接：令牌不对。请把备用机页面上的令牌复制到主手机 设置 → 备用手机。")
                if (code !in 200..299) error("备用手机返回了错误（HTTP $code）：${text.take(300)}")
                text
            } finally {
                conn.disconnect()
            }
        } catch (e: IOException) {
            error("连不上备用手机（$base）：请确认备用机开着 Elowen、打开了「备用手机·被控端」，并且两台手机在同一个 Wi-Fi / 热点里。(${e.message})")
        }
    }
    val obj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrElse {
        error("备用手机返回了无法识别的内容：${body.take(200)}")
    }
    obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { error(it) }
    val parts = mutableListOf<UIMessagePart>()
    obj["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { parts.add(UIMessagePart.Text(it)) }
    obj["imageBase64"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { b64 ->
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        parts.add(UIMessagePart.Image(url = saveScreenshot(bytes)))
    }
    if (parts.isEmpty()) error("备用手机没有返回内容")
    return parts
}
