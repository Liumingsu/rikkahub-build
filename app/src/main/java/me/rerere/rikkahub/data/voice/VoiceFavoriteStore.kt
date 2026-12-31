package me.rerere.rikkahub.data.voice

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 收藏的一条语音。文件复制到收藏目录，避免原消息被删就没了。 */
@Serializable
data class VoiceFavorite(
    val id: String = java.util.UUID.randomUUID().toString(),
    val fileName: String,
    val english: String = "",
    val chinese: String = "",
    val savedAtMs: Long = System.currentTimeMillis(),
    /** 收藏时这条语音用的语气；老收藏没有这个字段，按默认语气算 */
    val toneId: String = "",
)

object VoiceFavoriteStore {
    private const val FILE_NAME = "voice_favorites.json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "voice_favorites").apply { mkdirs() }

    private fun indexFile(context: Context) = File(dir(context), FILE_NAME)

    @Synchronized
    fun list(context: Context): List<VoiceFavorite> {
        val f = indexFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<VoiceFavorite>>(f.readText())
        }.getOrElse { emptyList() }
    }

    @Synchronized
    fun save(context: Context, items: List<VoiceFavorite>) {
        runCatching { indexFile(context).writeText(json.encodeToString(items)) }
    }

    /** 收藏一条：把音频文件复制进来，再登记。重复收藏同一份会返回 false。 */
    fun add(
        context: Context,
        sourcePath: String,
        english: String,
        chinese: String,
        toneId: String = "",
    ): Boolean {
        val src = File(sourcePath.removePrefix("file://").removePrefix("file:"))
        if (!src.exists()) return false

        val items = list(context)
        if (items.any { it.english == english && it.chinese == chinese }) return false

        // 没传语气就从这条语音的记录里查，再没有就回默认
        val tone = toneId.ifBlank { VoiceToneStore.toneFor(context, sourcePath).id }
        val target = File(dir(context), "fav_${System.currentTimeMillis()}.${src.extension.ifBlank { "mp3" }}")
        runCatching { src.copyTo(target, overwrite = true) }.onFailure { return false }

        save(
            context,
            items + VoiceFavorite(
                fileName = target.name,
                english = english,
                chinese = chinese,
                toneId = tone,
            ),
        )
        return true
    }

    fun fileOf(context: Context, favorite: VoiceFavorite): File = File(dir(context), favorite.fileName)

    fun remove(context: Context, id: String) {
        val items = list(context)
        items.firstOrNull { it.id == id }?.let { fav ->
            runCatching { fileOf(context, fav).delete() }
        }
        save(context, items.filterNot { it.id == id })
    }
}
