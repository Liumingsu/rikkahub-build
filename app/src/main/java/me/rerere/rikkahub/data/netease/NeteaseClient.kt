package me.rerere.rikkahub.data.netease

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
import me.rerere.rikkahub.data.datastore.SettingsStore
import java.util.concurrent.TimeUnit

/** 搜到的一首歌。 */
data class NeteaseSong(
    val id: String,
    val name: String,
    val artists: String,
    val album: String,
    val durationMs: Long,
    val pageUrl: String,
)

/** 一个歌单。 */
data class NeteasePlaylist(
    val id: String,
    val name: String,
    val trackCount: Int,
    val pageUrl: String,
)

/**
 * 直接调我们自己那台网易云 MCP 服务。
 *
 * 它只开了一个 MCP 口，所以这里手工发 JSON-RPC，
 * 返回可能是 SSE，也可能是纯 JSON，两种都认。
 */
object NeteaseClient {
    private const val TAG = "NeteaseClient"

    /** 跟 SettingsNormalization 里那个内置 MCP 用同一个地址。 */
    private const val ENDPOINT =
        "https://music-mcp.liumingsu.com/mcp/4b338d0a89a492401ddda5c760747571cde8f046b80ee34298aefb7475717602"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val mediaType = "application/json".toMediaType()

    /** 调一个工具，返回它那段 text 的内容。 */
    suspend fun callTool(name: String, args: JsonObject = buildJsonObject {}): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", System.currentTimeMillis() % 100000)
                    put("method", "tools/call")
                    put(
                        "params",
                        buildJsonObject {
                            put("name", name)
                            put("arguments", args)
                        },
                    )
                }
                val request = Request.Builder()
                    .url(ENDPOINT)
                    .post(json.encodeToString(JsonObject.serializer(), payload).toRequestBody(mediaType))
                    .header("Accept", "application/json, text/event-stream")
                    .build()

                http.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        error("服务返回 ${response.code}")
                    }
                    val data = extractData(body)
                    val root = json.parseToJsonElement(data).jsonObject
                    val error = root["error"]
                    if (error != null) error(error.toString())
                    val content = root["result"]?.jsonObject?.get("content")?.jsonArray
                    content?.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
                        ?: body.take(300)
                }
            }.onFailure { Log.w(TAG, "callTool $name failed", it) }
        }

    /** SSE 取 data 那行，纯 JSON 直接用。 */
    private fun extractData(body: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) return trimmed
        val line = trimmed.lineSequence()
            .firstOrNull { it.startsWith("data:") }
            ?: error("看不懂的返回")
        return line.removePrefix("data:").trim()
    }

    suspend fun search(keyword: String, limit: Int = 20): Result<List<NeteaseSong>> =
        callTool(
            "netease_search",
            buildJsonObject {
                put("query", keyword)
                put("limit", limit)
            },
        ).mapCatching { text ->
            val root = json.parseToJsonElement(text).jsonObject
            root["songs"]?.jsonArray?.map { element ->
                val s = element.jsonObject
                NeteaseSong(
                    id = s["id"]?.jsonPrimitive?.content.orEmpty(),
                    name = s["name"]?.jsonPrimitive?.content.orEmpty(),
                    artists = s["artists"]?.jsonArray?.joinToString(" / ") {
                        it.jsonPrimitive.content
                    }.orEmpty(),
                    album = s["album"]?.jsonPrimitive?.content.orEmpty(),
                    durationMs = s["durationMs"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                    pageUrl = s["pageUrl"]?.jsonPrimitive?.content.orEmpty(),
                )
            } ?: emptyList()
        }

    suspend fun playlists(): Result<List<NeteasePlaylist>> =
        callTool("netease_playlist_list").mapCatching { text ->
            val root = json.parseToJsonElement(text).jsonObject
            root["playlists"]?.jsonArray?.map { element ->
                val p = element.jsonObject
                NeteasePlaylist(
                    id = p["id"]?.jsonPrimitive?.content.orEmpty(),
                    name = p["name"]?.jsonPrimitive?.content.orEmpty(),
                    trackCount = p["trackCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0,
                    pageUrl = p["pageUrl"]?.jsonPrimitive?.content.orEmpty(),
                )
            } ?: emptyList()
        }

    /** 匿名读一张歌单的全部曲目：先拿 id 列表，再分批换详情。 */
    suspend fun playlistTracks(playlistId: String): Result<List<NeteaseSong>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val detail = getJson(
                    "https://music.163.com/api/v6/playlist/detail?id=$playlistId",
                )
                val ids = detail["playlist"]?.jsonObject?.get("trackIds")?.jsonArray
                    ?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }
                    ?: emptyList()
                if (ids.isEmpty()) return@runCatching emptyList()

                val out = mutableListOf<NeteaseSong>()
                ids.chunked(80).forEach { chunk ->
                    val param = java.net.URLEncoder.encode(chunk.joinToString(","), "UTF-8")
                    val body = getJson("https://music.163.com/api/song/detail?ids=[$param]")
                    body["songs"]?.jsonArray?.forEach { element ->
                        val s = element.jsonObject
                        out.add(
                            NeteaseSong(
                                id = s["id"]?.jsonPrimitive?.content.orEmpty(),
                                name = s["name"]?.jsonPrimitive?.content.orEmpty(),
                                artists = s["artists"]?.jsonArray?.joinToString(" / ") {
                                    it.jsonObject["name"]?.jsonPrimitive?.content.orEmpty()
                                }.orEmpty(),
                                album = s["album"]?.jsonObject?.get("name")
                                    ?.jsonPrimitive?.content.orEmpty(),
                                durationMs = s["duration"]?.jsonPrimitive?.content
                                    ?.toLongOrNull() ?: 0L,
                                pageUrl = "https://music.163.com/#/song?id=" +
                                    (s["id"]?.jsonPrimitive?.content.orEmpty()),
                            )
                        )
                    }
                }
                out
            }
        }

    /** 一个简单的 GET + JSON，只给歌单这些匿名接口用。 */
    private fun getJson(url: String): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .header("Referer", "https://music.163.com/")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("网易云返回 ${response.code}")
            return json.parseToJsonElement(text).jsonObject
        }
    }

    suspend fun lyrics(songId: String): Result<String> = callTool(
        "netease_lyrics",
        buildJsonObject { put("songId", songId) },
    )
}
