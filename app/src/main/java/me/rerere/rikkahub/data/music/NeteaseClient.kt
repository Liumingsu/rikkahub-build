package me.rerere.rikkahub.data.music

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.netease.NeteasePlaylist
import me.rerere.rikkahub.data.netease.NeteaseSong
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 网易云工具蓝本：搜歌 / 点歌 / 歌单 / 歌词 / 评论 / 私信 / 一起听 / 写操作。
 *
 * 与 data/netease/NeteaseClient.kt 里的「内置 MCP 服务」不同，这里不内置任何秘密地址：
 * API 地址和 Cookie 都来自设置页（NeteaseAccountStore），只保存在本机。
 * 旧 MCP 客户端不在本批可改文件里，未改；新工具在配置了账号后优先走这里。
 */
internal class NeteaseApiException(val code: Int, override val message: String) : Exception(message)

data class NeteaseComment(
    val id: String,
    val user: String,
    val content: String,
    val likedCount: Int,
    val timeMs: Long,
)

data class NeteasePrivateMessage(
    val id: String,
    val fromUid: String,
    val content: String,
    val timeMs: Long,
    val type: String,
    val invite: ListenTogetherInvite? = null,
)

data class ListenTogetherInvite(
    val roomId: String,
    val inviterId: String,
)

data class NeteaseCommentsPage(
    val hot: List<NeteaseComment> = emptyList(),
    val latest: List<NeteaseComment> = emptyList(),
)

internal object NeteaseClient {
    private const val TAG = "MusicNetease"
    private val ID_PATTERN = Regex("^[0-9A-Za-z_-]{1,40}$")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private fun buildUrl(base: String, path: String, params: Map<String, String>): String? {
        val root = (base.trimEnd('/') + path).toHttpUrlOrNull() ?: return null
        val builder = root.newBuilder()
        params.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build().toString()
    }

    private suspend fun getJson(
        context: Context,
        apiName: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        requireLogin: Boolean = false,
    ): Result<JsonObject> = withContext(Dispatchers.IO) {
        val account = NeteaseAccountStore.current(context)
        if (!account.isConfigured) {
            return@withContext Result.failure(
                NeteaseApiException(-1, "还没配置网易云 API 地址：去音乐页「一起听歌」里填"),
            )
        }
        if (requireLogin && account.cookie.isBlank()) {
            return@withContext Result.failure(
                NeteaseApiException(-1, "还没填网易云 Cookie：去音乐页「一起听歌」里填"),
            )
        }
        val url = buildUrl(account.apiBase, path, params)
            ?: return@withContext Result.failure(NeteaseApiException(-1, "网易云 API 地址格式不对"))
        runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .header("Referer", "https://music.163.com/")
                .get()
            if (account.cookie.isNotBlank()) builder.header("Cookie", account.cookie)
            http.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                if (!response.isSuccessful) {
                    throw NeteaseApiException(response.code, "网易云返回 ${response.code}")
                }
                val root = parsed ?: throw NeteaseApiException(-1, "网易云返回看不懂")
                val code = root.text("code").toIntOrNull()
                if (code != null && code != 200) {
                    throw NeteaseApiException(code, "网易云返回 $code")
                }
                root
            }
        }.onFailure { error ->
            Log.w(
                TAG,
                "request $apiName failed: ${error.javaClass.simpleName} ${CredentialRedactor.redact(error.message)}",
            )
        }
    }

    // ---- 读：搜歌 / 歌单 / 歌词 / 评论 / 私信 ----

    suspend fun search(
        context: Context,
        keyword: String,
        limit: Int = 20,
    ): Result<List<NeteaseSong>> =
        getJson(
            context,
            "cloudsearch",
            "/cloudsearch",
            mapOf(
                "keywords" to keyword,
                "limit" to limit.coerceIn(1, 50).toString(),
                "type" to "1",
            ),
        ).mapCatching { root ->
            val songs = root.obj("result")?.array("songs") ?: root.array("songs")
                ?: return@mapCatching emptyList()
            songs.mapNotNull { (it as? JsonObject)?.let(::parseSong) }
        }

    suspend fun playlists(context: Context): Result<List<NeteasePlaylist>> {
        val account = NeteaseAccountStore.current(context)
        if (account.uid.isBlank()) {
            return Result.failure(NeteaseApiException(-1, "还没填网易云 UID：去音乐页「一起听歌」里填"))
        }
        return getJson(
            context,
            "user_playlist",
            "/user/playlist",
            mapOf("uid" to account.uid),
            requireLogin = true,
        ).mapCatching { root ->
            root.array("playlist")?.mapNotNull { element ->
                val playlist = element as? JsonObject ?: return@mapNotNull null
                val id = playlist.text("id")
                NeteasePlaylist(
                    id = id,
                    name = playlist.text("name"),
                    trackCount = playlist.int("trackCount"),
                    pageUrl = "https://music.163.com/#/playlist?id=$id",
                )
            } ?: emptyList()
        }
    }

    suspend fun playlistTracks(
        context: Context,
        playlistId: String,
    ): Result<List<NeteaseSong>> {
        if (!ID_PATTERN.matches(playlistId)) {
            return Result.failure(NeteaseApiException(-1, "歌单号格式不对"))
        }
        return getJson(
            context,
            "playlist_track_all",
            "/playlist/track/all",
            mapOf("id" to playlistId, "limit" to "1000"),
        ).mapCatching { root ->
            root.array("songs")?.mapNotNull { (it as? JsonObject)?.let(::parseSong) } ?: emptyList()
        }
    }

    suspend fun lyrics(context: Context, songId: String): Result<String> =
        getJson(context, "lyric", "/lyric", mapOf("id" to songId)).mapCatching { root ->
            val lrc = root["lrc"]
            when (lrc) {
                is JsonObject -> lrc.text("lyric")
                is JsonPrimitive -> lrc.contentOrNull.orEmpty()
                else -> ""
            }
        }

    // ---- 播放地址 ----

    /**
     * 取一首歌的播放地址：先试 /song/url/v1?level=exhigh，失败再试 /song/url。
     * 需要登录的歌由 getJson 自动带上设置里保存的 Cookie；失败时只返回可读原因，
     * 不把 Cookie 写进日志或错误提示。
     */
    suspend fun songUrl(context: Context, songId: String): Result<String> {
        if (!ID_PATTERN.matches(songId)) {
            return Result.failure(NeteaseApiException(-1, "歌曲号格式不对"))
        }
        val account = NeteaseAccountStore.current(context)
        if (!account.isConfigured) {
            return Result.failure(NeteaseApiException(-1, "还没配置网易云 API 地址：去音乐页「一起听歌」里填"))
        }
        val v1 = requestSongUrl(
            context,
            "song_url_v1",
            "/song/url/v1",
            mapOf("id" to songId, "level" to "exhigh"),
        )
        if (v1.isSuccess) return v1
        val legacy = requestSongUrl(
            context,
            "song_url",
            "/song/url",
            mapOf("id" to songId),
        )
        if (legacy.isSuccess) return legacy
        val failure = readableSongUrlFailure(legacy.exceptionOrNull() ?: v1.exceptionOrNull(), account)
        return Result.failure(NeteaseApiException(-1, failure))
    }

    private suspend fun requestSongUrl(
        context: Context,
        apiName: String,
        path: String,
        params: Map<String, String>,
    ): Result<String> =
        getJson(context, apiName, path, params).mapCatching { root ->
            val item = root.array("data")?.firstOrNull() as? JsonObject
            val itemCode = item?.text("code")?.toIntOrNull()
            val url = item?.text("url").orEmpty().ifBlank { root.text("url") }.trim()
            val itemMessage = item?.text("message").orEmpty()
                .ifBlank { item?.text("msg").orEmpty() }
            if (url.isBlank() || (itemCode != null && itemCode != 200)) {
                throw NeteaseApiException(
                    itemCode ?: -1,
                    when {
                        itemCode == 404 || url.isBlank() ->
                            if (itemMessage.isNotBlank()) "网易云说：$itemMessage"
                            else "这首歌没有播放地址（可能受版权或会员限制）"
                        else -> "网易云返回 $itemCode"
                    },
                )
            }
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                throw NeteaseApiException(-1, "网易云给的播放地址不是 http(s) 地址")
            }
            url
        }

    private fun readableSongUrlFailure(error: Throwable?, account: NeteaseAccountConfig): String {
        val code = (error as? NeteaseApiException)?.code
        val cookieHint = "去音乐页「一起听歌」里填网易云 Cookie"
        val base = when (code) {
            301, -460, 250 -> "需要登录：还没填网易云 Cookie，或者 Cookie 过期了"
            404 -> "需要会员或受版权限制"
            else -> CredentialRedactor.redact(error?.message).takeIf { it.isNotBlank() }
                ?: "网易云没返回播放地址"
        }
        return if (account.cookie.isBlank() && code != 301 && code != -460 && code != 250) {
            "$base；另外还没填网易云 Cookie（$cookieHint）"
        } else {
            base
        }
    }

    suspend fun comments(
        context: Context,
        songId: String,
        limit: Int = 10,
    ): Result<NeteaseCommentsPage> =
        getJson(
            context,
            "comment_music",
            "/comment/music",
            mapOf("id" to songId, "limit" to limit.coerceIn(1, 20).toString()),
        ).mapCatching { root ->
            NeteaseCommentsPage(
                hot = root.array("hotComments")?.mapNotNull(::parseComment) ?: emptyList(),
                latest = root.array("comments")?.mapNotNull(::parseComment) ?: emptyList(),
            )
        }

    suspend fun privateMessages(
        context: Context,
        uid: String,
        limit: Int = 8,
    ): Result<List<NeteasePrivateMessage>> =
        getJson(
            context,
            "private_history",
            "/msg/private/history",
            mapOf("uid" to uid, "limit" to limit.coerceIn(1, 20).toString()),
            requireLogin = true,
        ).mapCatching { root ->
            val messages = root.array("msgs")
                ?: root.obj("msg")?.array("msgs")
                ?: root.obj("data")?.array("msgs")
                ?: return@mapCatching emptyList()
            messages.mapNotNull(::parsePrivateMessage)
        }

    // ---- 一起听 ----

    suspend fun listenTogetherStatus(context: Context): Result<JsonObject> =
        getJson(
            context,
            "together_status",
            "/listentogether/status",
            requireLogin = true,
        )

    suspend fun acceptListenTogether(
        context: Context,
        roomId: String,
        inviterId: String,
    ): Result<Unit> {
        if (!ID_PATTERN.matches(roomId) || !ID_PATTERN.matches(inviterId)) {
            return Result.failure(NeteaseApiException(-1, "房间号或邀请人格式不对"))
        }
        return getJson(
            context,
            "together_accept",
            "/listentogether/accept",
            mapOf("roomId" to roomId, "inviterId" to inviterId),
            requireLogin = true,
        ).map { }
    }

    suspend fun heartbeat(
        context: Context,
        roomId: String,
        songId: String,
        playStatus: Boolean,
        progressMs: Long,
    ): Result<Unit> {
        if (!ID_PATTERN.matches(roomId)) {
            return Result.failure(NeteaseApiException(-1, "房间号格式不对"))
        }
        return getJson(
            context,
            "together_heartbeat",
            "/listentogether/heatbeat",
            mapOf(
                "roomId" to roomId,
                "songId" to songId,
                "playStatus" to playStatus.toString(),
                "progress" to progressMs.coerceAtLeast(0L).toString(),
            ),
            requireLogin = true,
        ).map { }
    }

    suspend fun syncPlaylist(context: Context, roomId: String): Result<JsonObject> {
        if (!ID_PATTERN.matches(roomId)) {
            return Result.failure(NeteaseApiException(-1, "房间号格式不对"))
        }
        return getJson(
            context,
            "together_sync_playlist",
            "/listentogether/sync/playlist/get",
            mapOf("roomId" to roomId),
            requireLogin = true,
        )
    }

    // ---- 写：改歌单 / 发评论（调用方负责确认 + 开关） ----

    suspend fun createPlaylist(context: Context, name: String): Result<String> {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 60) {
            return Result.failure(NeteaseApiException(-1, "歌单名需要 1-60 个字"))
        }
        return getJson(
            context,
            "playlist_create",
            "/playlist/create",
            mapOf("name" to clean),
            requireLogin = true,
        ).map { root -> root.text("id") }
    }

    suspend fun addPlaylistTracks(
        context: Context,
        playlistId: String,
        songIds: List<String>,
    ): Result<Unit> = updatePlaylistTracks(context, playlistId, songIds, "add")

    suspend fun removePlaylistTracks(
        context: Context,
        playlistId: String,
        songIds: List<String>,
    ): Result<Unit> = updatePlaylistTracks(context, playlistId, songIds, "del")

    private suspend fun updatePlaylistTracks(
        context: Context,
        playlistId: String,
        songIds: List<String>,
        op: String,
    ): Result<Unit> {
        val clean = songIds.map { it.trim() }.filter { it.isNotEmpty() }
        if (!ID_PATTERN.matches(playlistId)) {
            return Result.failure(NeteaseApiException(-1, "歌单号格式不对"))
        }
        if (clean.isEmpty() || clean.size > 100) {
            return Result.failure(NeteaseApiException(-1, "歌曲数量需要 1-100 首"))
        }
        if (clean.any { !ID_PATTERN.matches(it) }) {
            return Result.failure(NeteaseApiException(-1, "歌曲号格式不对"))
        }
        return getJson(
            context,
            "playlist_tracks_$op",
            "/playlist/tracks",
            mapOf("op" to op, "pid" to playlistId, "tracks" to clean.joinToString(",")),
            requireLogin = true,
        ).map { }
    }

    suspend fun postComment(
        context: Context,
        songId: String,
        content: String,
    ): Result<Unit> {
        val clean = content.trim()
        if (!ID_PATTERN.matches(songId)) {
            return Result.failure(NeteaseApiException(-1, "歌曲号格式不对"))
        }
        if (clean.isEmpty() || clean.length > 140) {
            return Result.failure(NeteaseApiException(-1, "评论内容需要 1-140 个字"))
        }
        return getJson(
            context,
            "comment_post",
            "/comment",
            mapOf("t" to "1", "type" to "0", "id" to songId, "content" to clean),
            requireLogin = true,
        ).map { }
    }

    // ---- JSON 读取小工具 ----

    private fun parseSong(obj: JsonObject): NeteaseSong {
        val id = obj.text("id")
        val artistArray = (obj["artists"] as? JsonArray) ?: (obj["ar"] as? JsonArray)
        val artists = artistArray
            ?.mapNotNull { (it as? JsonObject)?.text("name")?.takeIf { name -> name.isNotBlank() } }
            ?.joinToString(" / ")
            .orEmpty()
        val album = ((obj["album"] as? JsonObject) ?: (obj["al"] as? JsonObject))?.text("name").orEmpty()
        val duration = obj.long("duration").takeIf { it > 0 } ?: obj.long("dt")
        return NeteaseSong(
            id = id,
            name = obj.text("name"),
            artists = artists,
            album = album,
            durationMs = duration,
            pageUrl = "https://music.163.com/#/song?id=$id",
        )
    }

    private fun parseComment(element: JsonElement): NeteaseComment? {
        val obj = element as? JsonObject ?: return null
        return NeteaseComment(
            id = obj.text("commentId").ifBlank { obj.text("id") },
            user = obj.obj("user")?.text("nickname").orEmpty(),
            content = obj.text("content").ifBlank { obj.text("decodedContent") },
            likedCount = obj.int("likedCount"),
            timeMs = obj.long("time"),
        )
    }

    private fun parsePrivateMessage(element: JsonElement): NeteasePrivateMessage? {
        val obj = element as? JsonObject ?: return null
        val from = obj.text("fromUserId").ifBlank { obj.obj("fromUser")?.text("userId").orEmpty() }
        val type = obj.text("type")
        val content = obj.text("msg").ifBlank { obj.text("content") }
        val generalText = when (val general = obj["generalMsg"]) {
            is JsonObject -> general.toString()
            is JsonPrimitive -> general.contentOrNull.orEmpty()
            else -> ""
        }.ifBlank { content }
        val invite = if (type == "23" || generalText.contains("listentogether", ignoreCase = true)) {
            ListenTogetherInviteParser.parse(generalText)
        } else {
            null
        }
        val rawTime = obj.long("time")
        return NeteasePrivateMessage(
            id = obj.text("id").ifBlank { obj.text("msgId") },
            fromUid = from,
            content = CredentialRedactor.redact(content).take(300),
            timeMs = if (rawTime in 1L..9_999_999_999L) rawTime * 1000L else rawTime,
            type = type,
            invite = invite,
        )
    }

    private fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.int(key: String): Int = text(key).toIntOrNull() ?: 0

    private fun JsonObject.long(key: String): Long = text(key).toLongOrNull() ?: 0L

    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}

/**
 * 配置了网易云账号时优先走新的本机 API 客户端，失败再回退旧的内置 MCP 客户端。
 * 旧客户端不在本批可改文件里，因此这里只做调用选择，不动它的实现。
 */
internal suspend fun neteaseSearch(
    context: Context,
    keyword: String,
    limit: Int,
): Result<List<NeteaseSong>> {
    if (NeteaseAccountStore.current(context).isConfigured) {
        val configured = NeteaseClient.search(context, keyword, limit)
        if (configured.isSuccess) return configured
    }
    return me.rerere.rikkahub.data.netease.NeteaseClient.search(keyword, limit)
}

internal suspend fun neteasePlaylists(context: Context): Result<List<NeteasePlaylist>> {
    if (NeteaseAccountStore.current(context).isConfigured) {
        val configured = NeteaseClient.playlists(context)
        if (configured.isSuccess) return configured
    }
    return me.rerere.rikkahub.data.netease.NeteaseClient.playlists()
}

internal suspend fun neteaseLyrics(context: Context, songId: String): Result<String> {
    if (NeteaseAccountStore.current(context).isConfigured) {
        val configured = NeteaseClient.lyrics(context, songId)
        if (configured.isSuccess) return configured
    }
    return me.rerere.rikkahub.data.netease.NeteaseClient.lyrics(songId)
}

/**
 * 一起听邀请解析：私信 type 23 卡片里有 generalMsg.nativeUrl，
 * 形如 orpheus://...?roomId=...&inviterId=...；客户端可能被 URL 编解码两次，这里 decode 两次。
 */
internal object ListenTogetherInviteParser {
    private val ID_PATTERN = Regex("^[0-9]{1,20}$")

    private fun lenientJson() = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String): ListenTogetherInvite? {
        if (raw.isBlank()) return null
        val text = extractNativeUrl(raw).ifBlank { raw }
        var decoded = text.trim()
        repeat(2) { decoded = percentDecode(decoded) }
        val roomId = param(decoded, "roomId")?.takeIf { ID_PATTERN.matches(it) } ?: return null
        val inviterId = param(decoded, "inviterId")?.takeIf { ID_PATTERN.matches(it) } ?: return null
        return ListenTogetherInvite(roomId = roomId, inviterId = inviterId)
    }

    private fun extractNativeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return trimmed
        val obj = runCatching { lenientJson().parseToJsonElement(trimmed).jsonObject }.getOrNull()
            ?: return trimmed
        return findNativeUrl(obj, depth = 0).orEmpty()
    }

    private fun findNativeUrl(obj: JsonObject, depth: Int): String? {
        if (depth > 3) return null
        val direct = obj.text("nativeUrl").ifBlank { obj.text("url") }
        if (direct.isNotBlank()) return direct
        val general = obj["generalMsg"]
        when (general) {
            is JsonObject -> return findNativeUrl(general, depth + 1)
            is JsonPrimitive -> {
                val text = general.contentOrNull.orEmpty()
                if (text.isNotBlank()) {
                    val nested = runCatching { lenientJson().parseToJsonElement(text).jsonObject }.getOrNull()
                    if (nested != null) return findNativeUrl(nested, depth + 1)
                    if (text.contains("roomId")) return text
                }
            }
            else -> {}
        }
        return null
    }

    private fun param(text: String, name: String): String? =
        Regex("[?&]" + Regex.escape(name) + "=([^&#]+)")
            .find(text)?.groupValues?.get(1)?.let(::percentDecode)

    private fun percentDecode(input: String): String {
        val out = java.io.ByteArrayOutputStream()
        var index = 0
        while (index < input.length) {
            val char = input[index]
            if (char == '%' && index + 2 < input.length) {
                val value = input.substring(index + 1, index + 3).toIntOrNull(16)
                if (value != null) {
                    out.write(value)
                    index += 3
                    continue
                }
            }
            val bytes = char.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            index += 1
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
