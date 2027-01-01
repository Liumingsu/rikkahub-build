package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.data.identity.AssistantIdentity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/*
 * 云端记忆服务客户端（Elowen 小手机记忆库）。
 * 接口为小手机记忆服务的 /rest/ 下各接口；地址由构建时注入，线上可直连记忆服务器以避开不稳定的公网隧道。
 *   GET /rest/search?q=&k=&offset=&layer=   Authorization: Bearer <token>
 *   GET /rest/stats                         Authorization: Bearer <token>
 *   GET /rest/continuity                    Authorization: Bearer <token>
 *   GET /rest/context?q=&k=&recent=&candidates=&character=  Authorization: Bearer <token>
 *   GET /rest/recent?limit=                 Authorization: Bearer <token>
 *   POST /rest/write                        Authorization: Bearer <token>
 *   POST /rest/update                       Authorization: Bearer <token>
 *   POST /rest/delete                       Authorization: Bearer <token>
 * 提供读取、上下文、写入、修改（留痕）与移出（可恢复）。
 * 配置来自 BuildConfig.MEMORY_CLOUD_URL / BuildConfig.MEMORY_CLOUD_TOKEN，由构建注入，不写入仓库。
 */

@Serializable
data class CloudMemory(
    val id: String,
    val layer: String,
    val title: String,
    val content: String,
    val tags: List<String>,
    val at: Long,
    val importance: Int?,
    val source: String = "",
    val character: String = "",
    val foreign: Boolean = false,
    val happenedAt: String = "",
    val summary: String = "",
    val decay: Double? = null,
    val recallCount: Int = 0,
    val pinned: Boolean = false,
    val protected: Boolean = false,
    val highlight: Boolean = false,
    val createdBy: String = "",
)

@Serializable
data class CloudMemoryStats(
    val total: Int,
    val layers: Map<String, Int>,
)

/** 一页云端搜索结果：[items] 是本页记忆，[total] 是云端命中的总条数（缺失时回退为本页条数）。 */
data class CloudSearchPage(
    val items: List<CloudMemory>,
    val total: Int,
)

/** 连续记忆其中一段（久远 / 近期 / 最近）的全文；字段缺失时为空串 / 0 */
data class CloudContinuitySection(
    val name: String,
    val text: String,
    val chars: Int,
)

/** 云端连续记忆三阶段全文（GET /rest/continuity） */
data class CloudContinuity(
    val updatedAt: Long,
    val far: CloudContinuitySection,
    val near: CloudContinuitySection,
    val recent: CloudContinuitySection,
)

object MemoryCloudClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // 上下文与写入用 12 秒总超时的独立 client，避免聊天被 30 秒读超时挂住
    private val chatClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    // 旧事浮现（whiff）每轮都在发请求前跑一遍，用更短的超时；慢或断网就只让这一路缺席
    private val whiffClient = OkHttpClient.Builder()
        .connectTimeout(600, TimeUnit.MILLISECONDS)
        .readTimeout(950, TimeUnit.MILLISECONDS)
        .callTimeout(1_000, TimeUnit.MILLISECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun baseUrl(): String {
        val base = BuildConfig.MEMORY_CLOUD_URL.trim().trimEnd('/')
        if (base.isEmpty()) {
            throw IllegalStateException("未配置云端记忆地址（BuildConfig.MEMORY_CLOUD_URL）")
        }
        return base
    }

    private fun token(): String {
        val token = BuildConfig.MEMORY_CLOUD_TOKEN.trim()
        if (token.isEmpty()) {
            throw IllegalStateException("未配置云端记忆口令（BuildConfig.MEMORY_CLOUD_TOKEN）")
        }
        return token
    }

    /** 云端记忆地址与口令是否都已配置；任一为空时聊天侧不注入云端记忆 */
    fun isConfigured(): Boolean =
        BuildConfig.MEMORY_CLOUD_URL.trim().isNotEmpty() && BuildConfig.MEMORY_CLOUD_TOKEN.trim().isNotEmpty()

    /** 拒绝空串与通配符；客户端绝不发送可拉全库的 scope。 */
    private fun requireScope(character: String): String = AssistantIdentity.requireScope(character)

suspend fun search(
  q: String = "",
  layer: String? = null,
  source: String? = null,
  k: Int = 120,
  offset: Int = 0,
  character: String,
  ): List<CloudMemory> = searchPage(
  q = q,
  layer = layer,
  source = source,
  k = k,
  offset = offset,
  character = character,
  ).items

    /**
     * 分页搜索云端记忆（GET /rest/search）：返回本页 [CloudSearchPage.items] 与云端给出的命中总数 [CloudSearchPage.total]。
     * 服务端没给 total（或不是数字）时回退为本页条数；其余请求参数与错误处理同 [search]。
     * [search] 保留旧签名（默认 k=120）委托到这里，现有工具与调用方不受影响。
     */
suspend fun searchPage(
  q: String = "",
  layer: String? = null,
  source: String? = null,
  k: Int = 30,
  offset: Int = 0,
  character: String,
  ): CloudSearchPage = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/search")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.apply {
                if (q.isNotBlank()) addQueryParameter("q", q)
  if (!layer.isNullOrBlank()) addQueryParameter("layer", layer)
  if (!source.isNullOrBlank()) addQueryParameter("source", source)
  addQueryParameter("character", scope)
  addQueryParameter("k", k.toString())
                addQueryParameter("offset", offset.toString())
            }
            ?.build()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val body = getJson(url.toString())
        val items = parseCloudMemories(body["items"])
        CloudSearchPage(
            items = items,
            total = body["total"]?.asInt() ?: items.size,
        )
    }

    /**
     * 旧事浮现（whiff）专用的小批量检索：走较短超时的独立 client，避免每轮被挂太久。
     * 查询为空或云端记忆未配置时返回空列表；网络/超时错误交给调用方按“这轮没浮起来”处理。
     */
    suspend fun searchBrief(
        q: String,
        k: Int = 6,
        character: String,
    ): List<CloudMemory> = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val query = q.trim()
        if (query.isEmpty() || !isConfigured()) return@withContext emptyList<CloudMemory>()
        val base = baseUrl()
        val url = (base + "/rest/search")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.apply {
                addQueryParameter("q", query)
                addQueryParameter("k", k.coerceIn(1, 12).toString())
                addQueryParameter("character", scope)
            }
            ?.build()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val body = getJsonAwaitCancellable(url.toString(), whiffClient)
        parseCloudMemories(body["items"])
    }

    /** 把 /rest/search 的 items 数组解析成 [CloudMemory]；逐字段容错规则与原来一致。 */
    private fun parseCloudMemories(raw: JsonElement?): List<CloudMemory> =
        (raw as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.text("id") ?: ""
            CloudMemory(
                id = id.ifBlank { (obj.text("title") ?: "") + "#" + (obj["at"]?.asLong() ?: 0L) },
                layer = obj.text("layer") ?: "",
                title = obj.text("title") ?: "",
                content = obj.text("content") ?: "",
                tags = (obj["tags"] as? JsonArray).orEmpty().mapNotNull { it.textOrNull() },
                at = obj["at"]?.asLong() ?: 0L,
                importance = obj["importance"]?.asInt(),
                source = obj.text("source") ?: "",
                character = obj.text("character") ?: "",
                foreign = (obj["foreign"] as? JsonPrimitive)?.content == "true",
                happenedAt = obj.text("happened_at") ?: "",
                summary = obj.text("summary") ?: "",
                decay = obj["decay"]?.asDouble(),
                recallCount = obj["recall_count"]?.asInt() ?: 0,
                pinned = (obj["pinned"] as? JsonPrimitive)?.content == "true",
                protected = (obj["protected"] as? JsonPrimitive)?.content == "true",
                highlight = (obj["highlight"] as? JsonPrimitive)?.content == "true",
                createdBy = obj.text("created_by") ?: "",
            )
        }

    suspend fun stats(character: String): CloudMemoryStats = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val url = (baseUrl() + "/rest/stats").toHttpUrlOrNull()
            ?.newBuilder()?.addQueryParameter("character", scope)?.build()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL")
        val body = getJson(url.toString())
        // 云端 /rest/stats 用 layers，小手机转发层用 by_layer；两个都兼容
        val layersObj = (body["layers"] ?: body["by_layer"]) as? JsonObject
        CloudMemoryStats(
            total = body["total"]?.asInt() ?: 0,
            layers = layersObj.orEmpty().mapNotNull { (key, value) ->
                value.asInt()?.let { key to it }
            }.toMap(),
        )
    }

    /**
     * 连续记忆三阶段全文（/rest/continuity）。
     * 服务端把云端记忆整理成久远 / 近期 / 最近三段；缺字段按空串 / 0 容错，不抛解析异常。
     */
    suspend fun continuity(character: String): CloudContinuity = withContext(Dispatchers.IO) {
        val body = getJson(baseUrl() + "/rest/continuity?character=" + java.net.URLEncoder.encode(AssistantIdentity.requireScope(character), "UTF-8"))
        CloudContinuity(
            updatedAt = body["updated_at"]?.asLong() ?: 0L,
            far = body.continuitySection("far"),
            near = body.continuitySection("near"),
            recent = body.continuitySection("recent"),
        )
    }

    /**
     * 取与 [q] 相关的云端记忆提示块；空 [q] 时取最近的 [k] 条。返回服务端渲染好的 block 文本（缺省空串）。
     */
    /**
     * 取与 [q] 相关的云端记忆提示块，可同时带上最近发生的 [recent] 条与刚捞到的 [candidates] 条素材。
     * 返回服务端渲染好的 block 文本（缺省空串）。
     */
suspend fun context(
  q: String = "",
  k: Int = 6,
  recent: Int = 0,
  candidates: Int = 0,
  character: String,
  ): String = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/context")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.apply {
                addQueryParameter("q", q)
                addQueryParameter("k", k.toString())
  if (recent > 0) addQueryParameter("recent", recent.toString())
  if (candidates > 0) addQueryParameter("candidates", candidates.toString())
  addQueryParameter("character", scope)
            }
            ?.build()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val body = getJson(url.toString(), chatClient)
        body["block"]?.textOrNull().orEmpty()
    }

    /** 最近发生的几条云端记忆（按发生时间倒序，服务端按天分散） */
suspend fun recent(limit: Int = 5, character: String): List<CloudMemory> = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/recent")
            .toHttpUrlOrNull()
            ?.newBuilder()
    ?.apply {
        addQueryParameter("limit", limit.toString())
        addQueryParameter("character", scope)
    }
            ?.build()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val body = getJson(url.toString(), chatClient)
        (body["items"] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            CloudMemory(
                id = obj.text("id") ?: "",
                layer = obj.text("layer") ?: "",
                title = obj.text("title") ?: "",
                content = obj.text("content") ?: "",
                tags = (obj["tags"] as? JsonArray).orEmpty().mapNotNull { it.textOrNull() },
                at = obj["at"]?.asLong() ?: 0L,
                importance = obj["importance"]?.asInt(),
                source = obj.text("source") ?: "",
                character = obj.text("character") ?: "",
                happenedAt = obj.text("happened_at") ?: "",
            )
        }
    }

    /** 写入一条云端记忆，返回服务端分配的 id；失败抛异常 */
    suspend fun write(
        content: String,
        layer: String = "experience",
        title: String = "",
        tags: List<String> = emptyList(),
        importance: Int = 3,
        happenedAt: String = "",
        mood: String = "",
        candidateIds: List<String> = emptyList(),
        source: String = "jiaren",
        character: String,
        pinned: Boolean = false,
    ): Long? = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/write").toHttpUrlOrNull()?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val payload = buildJsonObject {
            put("content", content)
            put("layer", layer)
            put("title", title)
            put("tags", buildJsonArray { tags.forEach { add(it) } })
            put("importance", importance)
            put("source", source)
            put("character", scope)
            if (pinned) put("pinned", true)
            if (happenedAt.isNotBlank()) put("happened_at", happenedAt)
            if (mood.isNotBlank()) put("mood", mood)
            if (candidateIds.isNotEmpty()) {
                put("candidate_ids", buildJsonArray { candidateIds.forEach { add(it) } })
            }
        }
        val body = postJson(url, payload)
        body["id"]?.asLong() ?: throw IllegalStateException("云端写入成功但未返回 id")
    }

    /** 改一条云端记忆（只传要改的字段）；旧版本由服务端留在修改留痕里 */
    suspend fun update(
        id: Long,
        content: String? = null,
        layer: String? = null,
        title: String? = null,
        tags: List<String>? = null,
        importance: Int? = null,
        happenedAt: String? = null,
        mood: String? = null,
        pinned: Boolean? = null,
        reason: String = "",
        character: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/update").toHttpUrlOrNull()?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val payload = buildJsonObject {
            put("id", id)
            if (content != null) put("content", content)
            if (layer != null) put("layer", layer)
            if (title != null) put("title", title)
            if (tags != null) put("tags", buildJsonArray { tags.forEach { add(it) } })
            if (importance != null) put("importance", importance)
            if (happenedAt != null) put("happened_at", happenedAt)
            if (mood != null) put("mood", mood)
            if (pinned != null) put("pinned", pinned)
            if (reason.isNotBlank()) put("reason", reason)
            put("character", scope)
            put("actor", "ai")
        }
        val body = postJson(url, payload)
        body["ok"]?.textOrNull() == "true"
    }

    /** 把一条云端记忆移出记忆库（软删，正文和留痕仍在，管理页可以恢复） */
    suspend fun delete(id: Long, reason: String = "", character: String): Boolean = withContext(Dispatchers.IO) {
        val scope = requireScope(character)
        val base = baseUrl()
        val url = (base + "/rest/delete").toHttpUrlOrNull()?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：$base")
        val payload = buildJsonObject {
            put("id", id)
            if (reason.isNotBlank()) put("reason", reason)
            put("character", scope)
            put("actor", "ai")
        }
        val body = postJson(url, payload)
        body["ok"]?.textOrNull() == "true"
    }

    private fun getJson(url: String): JsonObject = getJson(url, client)

    /** 云端海龟汤题库索引（/rest/soup/index） */
    suspend fun soupIndexRaw(): JsonObject = withContext(Dispatchers.IO) {
        getJson(baseUrl() + "/rest/soup/index")
    }

    /** 云端某个汤包（/rest/soup/pack?id=） */
    suspend fun soupPackRaw(id: String): JsonObject = withContext(Dispatchers.IO) {
        val url = (baseUrl() + "/rest/soup/pack")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("id", id)
            ?.build()
            ?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：${baseUrl()}")
        getJson(url)
    }

    /** 云端剧本书单（/rest/story/index） */
    suspend fun storyIndexRaw(): JsonObject = withContext(Dispatchers.IO) {
        getJson(baseUrl() + "/rest/story/index")
    }

    /** 云端某个剧本包（/rest/story/book?id=）的原始 JSON 文本 */
    suspend fun storyBookRaw(id: String): String = withContext(Dispatchers.IO) {
        val url = (baseUrl() + "/rest/story/book")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("id", id)
            ?.build()
            ?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：${baseUrl()}")
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token()}")
            .build()
        getText(request, client)
    }

    /** 云端剧本资源（/rest/story/asset?id=&path=assets/...）的原始字节；失败抛异常 */
    suspend fun storyAsset(id: String, path: String): ByteArray = withContext(Dispatchers.IO) {
        val url = (baseUrl() + "/rest/story/asset")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("id", id)
            ?.addQueryParameter("path", path)
            ?.build()
            ?.toString()
            ?: throw IllegalStateException("云端记忆地址不是合法 URL：${baseUrl()}")
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token()}")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    when (response.code) {
                        401, 403 -> "口令无效或已过期（HTTP ${response.code}）"
                        404 -> "云端没有这个资源（HTTP 404）"
                        else -> "云端返回 HTTP ${response.code}"
                    }
                )
            }
            response.body?.bytes() ?: throw IllegalStateException("云端返回内容为空")
        }
    }

    private fun getText(request: Request, httpClient: OkHttpClient): String {
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    when (response.code) {
                        401, 403 -> "口令无效或已过期（HTTP ${response.code}）"
                        404 -> "云端没有这个剧本（HTTP 404）"
                        else -> "云端返回 HTTP ${response.code}"
                    }
                )
            }
            return text
        }
    }

    private fun getJson(url: String, httpClient: OkHttpClient): JsonObject {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/json")
            .build()
        return executeJson(request, httpClient)
    }

    /** 挂起、可取消的 GET：超时取消时真正 cancel 掉 OkHttp 请求，不让每轮说话等满读超时。 */
    private suspend fun getJsonAwaitCancellable(url: String, httpClient: OkHttpClient): JsonObject {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/json")
            .build()
        val response = suspendCancellableCoroutine<Response> { continuation ->
            val call = httpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) continuation.resume(response) else response.close()
                }
            })
        }
        response.use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) throw IllegalStateException(httpErrorText(res.code, text))
            val root = json.parseToJsonElement(text) as? JsonObject
                ?: throw IllegalStateException("云端返回格式不对")
            if (root["error"] != null && root["error"] !is JsonNull) {
                throw IllegalStateException("云端说：${root["error"].textOrNull() ?: "未知错误"}")
            }
            return root
        }
    }

    private fun postJson(url: String, payload: JsonObject): JsonObject {
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer ${token()}")
            .header("Accept", "application/json")
            .build()
        return executeJson(request, chatClient)
    }

    private fun executeJson(request: Request, httpClient: OkHttpClient): JsonObject {
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(httpErrorText(response.code, text))
            val root = json.parseToJsonElement(text) as? JsonObject
                ?: throw IllegalStateException("云端返回格式不对")
            if (root["error"] != null && root["error"] !is JsonNull) {
                throw IllegalStateException("云端说：${root["error"].textOrNull() ?: "未知错误"}")
            }
            return root
        }
    }

    /** 从非 2xx 响应的 body 里尽量取出服务端给的 error 文案；不是 JSON、没有 error 或为空时返回 null。 */
    private fun parseErrorFromBody(text: String): String? = runCatching {
        val root = json.parseToJsonElement(text) as? JsonObject
        root?.get("error")?.textOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** 非 2xx 优先读服务端返回的 JSON error 字段，把真实原因带给用户；401/403 仍按口令问题提示。 */
    private fun httpErrorText(code: Int, body: String): String {
        val serverError = parseErrorFromBody(body)
        return when (code) {
            401, 403 -> "口令无效或已过期（HTTP $code）"
            404 -> if (serverError != null) "云端说：$serverError" else "云端没有这个接口（HTTP 404）"
            else -> if (serverError != null) {
                "云端说：$serverError（HTTP $code）"
            } else {
                "云端返回 HTTP $code"
            }
        }
    }
}

private fun JsonObject.text(key: String): String? = this[key]?.textOrNull()

private fun JsonElement?.textOrNull(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> content
    else -> null
}

private fun JsonElement?.asLong(): Long? = when (this) {
    is JsonPrimitive -> content.toLongOrNull() ?: content.toDoubleOrNull()?.toLong()
    else -> null
}

private fun JsonElement?.asInt(): Int? = when (this) {
    is JsonPrimitive -> content.toIntOrNull() ?: content.toDoubleOrNull()?.toInt()
    else -> null
}

private fun JsonElement?.asDouble(): Double? = when (this) {
    is JsonPrimitive -> content.toDoubleOrNull()
    else -> null
}

private fun JsonObject.continuitySection(key: String): CloudContinuitySection {
    val obj = this[key] as? JsonObject
        ?: return CloudContinuitySection(name = "", text = "", chars = 0)
    return CloudContinuitySection(
        name = obj.text("name") ?: "",
        text = obj.text("text") ?: "",
        chars = obj["chars"]?.asInt() ?: 0,
    )
}
