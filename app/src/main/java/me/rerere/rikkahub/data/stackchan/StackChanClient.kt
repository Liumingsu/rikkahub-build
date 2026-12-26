package me.rerere.rikkahub.data.stackchan

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** 一台在线的 StackChan。 */
data class StackChanDevice(
    val deviceId: String = "",
    val tools: List<String> = emptyList(),
)

/**
 * 跟我们的 StackChan 服务器说话。
 *
 * 服务器地址可以在设置里改，默认是现在这台。
 */
object StackChanClient {
    var baseUrl: String = "http://62.234.190.204:8003"

    /** 服务器要的口令，对不上会被拒（401） */
    var deviceToken: String = "sc-ctl-752a3988d6bb22743f2e451e2692d311"

    private val json = Json { ignoreUnknownKeys = true }

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** 现在有哪些设备在线。 */
    suspend fun devices(): Result<List<StackChanDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/device/status")
                .header("X-Device-Token", deviceToken)
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                val arr: JsonArray = root["devices"]?.jsonArray ?: JsonArray(emptyList())
                arr.map { item ->
                    val o = item.jsonObject
                    StackChanDevice(
                        deviceId = o["device_id"]?.jsonPrimitive?.content.orEmpty(),
                        tools = o["tools"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
                    )
                }
            }
        }
    }

    /** 调一个设备上的工具。 */
    suspend fun call(tool: String, args: JsonObject = buildJsonObject { }): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = buildJsonObject {
                    put("tool", tool)
                    put("args", args)
                }
                val req = Request.Builder()
                    .url("$baseUrl/device/call")
                    .header("X-Device-Token", deviceToken)
                    .post(payload.toString().toRequestBody(jsonType))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val root = json.parseToJsonElement(body).jsonObject
                    val ok = root["ok"]?.jsonPrimitive?.content == "true"
                    if (!ok) {
                        throw IllegalStateException(
                            root["error"]?.jsonPrimitive?.content ?: "调用失败"
                        )
                    }
                    root["result"]?.jsonPrimitive?.content.orEmpty()
                }
            }
        }

    // ---- 常用的几条，写得顺手一点 ----

    suspend fun head(yaw: Int, pitch: Int = 0, speed: Int = 150): Result<String> =
        call(
            "self.robot.set_head_angles",
            buildJsonObject {
                put("yaw", yaw)
                put("pitch", pitch)
                put("speed", speed)
            },
        )

    suspend fun led(r: Int, g: Int, b: Int): Result<String> =
        call(
            "self.robot.set_led_color",
            buildJsonObject {
                put("red", r)
                put("green", g)
                put("blue", b)
            },
        )

    suspend fun brightness(value: Int): Result<String> =
        call("self.screen.set_brightness", buildJsonObject { put("brightness", value) })

    suspend fun volume(value: Int): Result<String> =
        call("self.audio_speaker.set_volume", buildJsonObject { put("volume", value) })

    suspend fun takePhoto(question: String = "你看到了什么"): Result<String> =
        call("self.camera.take_photo", buildJsonObject { put("question", question) })
}
