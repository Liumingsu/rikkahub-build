package me.rerere.rikkahub.data.corner

import me.rerere.rikkahub.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class CornerNote(
    val id: Int = 0,
    val owner: String = "me",
    val content: String = "",
    val createdAt: Long = 0L,
)

@Serializable
private data class ListResp(val ok: Boolean = false, val notes: List<CornerNote> = emptyList())

@Serializable
private data class WriteResp(val ok: Boolean = false, val note: CornerNote? = null, val error: String? = null)

@Serializable
private data class WriteReq(val owner: String, val content: String)

/** 小角落：跟小手机共用同一份数据，他写的也在里面。 */
object CornerClient {
    private const val BASE = "http://123.56.13.235:8802"
    private val TOKEN = BuildConfig.CORNER_TOKEN

    private val client = OkHttpClient()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun list(owner: String = "all", limit: Int = 50): List<CornerNote> {
        val req = Request.Builder()
            .url("$BASE/corner/list?owner=$owner&limit=$limit")
            .header("X-Corner-Token", TOKEN)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return json.decodeFromString<ListResp>(body).notes
        }
    }

    fun write(content: String, owner: String = "me"): CornerNote {
        val payload = json.encodeToString(WriteReq(owner, content))
        val req = Request.Builder()
            .url("$BASE/corner/write")
            .header("X-Corner-Token", TOKEN)
            .post(payload.toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val parsed = runCatching { json.decodeFromString<WriteResp>(body) }.getOrNull()
            if (parsed != null && parsed.ok && parsed.note != null) return parsed.note
            error(parsed?.error ?: "写入失败")
        }
    }
}
