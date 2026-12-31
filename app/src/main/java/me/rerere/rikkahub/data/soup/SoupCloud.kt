package me.rerere.rikkahub.data.soup

import android.content.Context
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import java.io.File

/**
 * 云端海龟汤题库：/rest/soup/index → /rest/soup/pack?id=hgt。
 *
 * 拉回来的汤存一份在 filesDir/soup/cloud.json，下次直接读缓存；
 * 拉不到（没网/服务端抽风）就回落到内置的 8 道小题，页面照常能用。
 */
object SoupCloud {
    private const val CACHE_NAME = "cloud.json"
    private const val REFRESH_INTERVAL_MS = 60L * 60L * 1000L

    @Volatile
    private var lastRefreshAt = 0L

    private fun cacheFile(context: Context): File =
        File(context.applicationContext.filesDir, "soup/$CACHE_NAME").apply {
            parentFile?.mkdirs()
        }

    /** 同步读本地缓存并装进 [SoupCatalogue]（不进网络）。返回装了汤数。 */
    fun applyCached(context: Context): Int {
        val f = cacheFile(context)
        if (!f.exists()) return 0
        return runCatching {
            val list = soupJson.decodeFromString(ListSerializer(SoupPuzzle.serializer()), f.readText())
            SoupCatalogue.installCloud(list)
            list.size
        }.getOrDefault(0)
    }

    /**
     * 保证云端题库已加载：已有缓存且不到 1 小时就不联网；否则去云端拉一次。
     * 任何一步失败都只吞掉错误，返回当前可用题数（至少是内置题库的 8 道）。
     */
    suspend fun ensure(context: Context, force: Boolean = false): Int {
        val cached = applyCached(context)
        val fresh = System.currentTimeMillis() - lastRefreshAt < REFRESH_INTERVAL_MS
        if (!force && cached > 0 && fresh) return cached
        return refresh(context).getOrElse { cached }.let { if (it > 0) it else SoupCatalogue.puzzles.size }
    }

    /** 主动从云端刷新题库，成功就写缓存并替换。 */
    suspend fun refresh(context: Context): Result<Int> = runCatching {
        val index = MemoryCloudClient.soupIndexRaw()
        val packs = index["packs"] as? JsonArray ?: error("云端海龟汤索引格式不对")
        val pack = packs.mapNotNull { it as? JsonObject }.firstOrNull()
            ?: error("云端还没有海龟汤题库")
        val packId = pack["packId"]?.jsonPrimitive?.contentOrNull
            ?: pack["id"]?.jsonPrimitive?.contentOrNull
            ?: "hgt"
        val raw = MemoryCloudClient.soupPackRaw(packId)
        val puzzles = parsePack(raw)
        if (puzzles.isEmpty()) error("云端汤包是空的")
        SoupCatalogue.installCloud(puzzles)
        runCatching { cacheFile(context).writeText(soupJson.encodeToString(ListSerializer(SoupPuzzle.serializer()), puzzles)) }
        lastRefreshAt = System.currentTimeMillis()
        puzzles.size
    }

    /** 解析 /rest/soup/pack 的返回（puzzles 数组；兼容只有汤的旧格式）。字段缺省容错。 */
    fun parsePack(raw: JsonObject): List<SoupPuzzle> {
        val array = raw["puzzles"] as? JsonArray
            ?: raw["pack"]?.let { (it as? JsonObject)?.get("puzzles") as? JsonArray }
            ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            fun str(key: String): String = o[key]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val hints = (o["hints"] as? JsonArray)?.mapNotNull {
                (it.jsonPrimitive.contentOrNull)?.trim()?.takeIf { s -> s.isNotEmpty() }
            } ?: emptyList()
            val no = o["no"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: o["no"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() } ?: 0
            val id = str("id").ifBlank { if (no > 0) "hgt-$no" else "" }
            val title = str("title").ifBlank { if (no > 0) "第 $no 碗" else "没名字的汤" }
            if (id.isBlank() || str("surface").isBlank()) null else SoupPuzzle(
                id = id,
                title = title,
                difficulty = str("difficulty"),
                surface = str("surface"),
                solution = str("solution").ifBlank { "（这份汤底还没整理出来）" },
                hints = hints,
            )
        }
    }
}
