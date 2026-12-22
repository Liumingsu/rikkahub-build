package me.rerere.rikkahub.data.moments

import android.content.Context
import android.net.Uri
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一条朋友圈。author 是 "me"（诉诉/她）或 "him"（先生）；images 是相对 filesDir 的路径。 */
@Serializable
data class MomentPost(
    val id: String = Uuid.random().toString(),
    val author: String = "me",
    val text: String = "",
    val images: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val likes: Int = 0,
    val likedByMe: Boolean = false,
)

@Serializable
data class MomentsState(
    val posts: List<MomentPost> = emptyList(),
)

internal val momentsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 朋友圈存在本地：filesDir/moments/state.json，图片放在 filesDir/moments/images/。
 *
 * 页面和聊天里的工具共用这一份。文件缺失或损坏就当空的，不崩；坏档先另存最近两份 .bad 再回落默认值。
 */
object MomentsStore {
    const val AUTHOR_ME = "me"
    const val AUTHOR_HIM = "him"
    const val MAX_POSTS = 300
    const val MAX_TEXT_LENGTH = 500
    const val MAX_IMAGES = 4

    private const val FILE_NAME = "state.json"
    private const val IMAGE_DIR = "moments/images"
    private const val IMAGE_PREFIX = "$IMAGE_DIR/"

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "moments/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    private fun imagesDir(context: Context): File =
        File(context.applicationContext.filesDir, IMAGE_DIR).apply { mkdirs() }

    @Synchronized
    fun load(context: Context): MomentsState {
        val f = file(context)
        if (!f.exists()) return MomentsState()
        return runCatching {
            momentsJson.decodeFromString<MomentsState>(f.readText())
        }.getOrElse {
            // 损坏的存档先另存一份（最多留最近两份），再回落为空
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            MomentsState()
        }
    }

    @Synchronized
    fun save(context: Context, state: MomentsState) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(momentsJson.encodeToString(state.copy(posts = state.posts.takeLast(MAX_POSTS))))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /**
     * 发一条。author 只能是 me/him；文字和图片都为空时不写。
     * images 只接受 moments/images/ 下的相对路径（防止工具或旧档带进任意路径）。
     */
    @Synchronized
    fun addPost(
        context: Context,
        author: String,
        text: String,
        images: List<String> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): MomentPost? {
        if (author != AUTHOR_ME && author != AUTHOR_HIM) return null
        val cleanText = text.trim().take(MAX_TEXT_LENGTH)
        val cleanImages = images
            .map { it.trim() }
            .filter { it.startsWith(IMAGE_PREFIX) && !it.contains("..") }
            .distinct()
            .take(MAX_IMAGES)
        if (cleanText.isEmpty() && cleanImages.isEmpty()) return null
        val post = MomentPost(
            author = author,
            text = cleanText,
            images = cleanImages,
            createdAt = now,
        )
        val state = load(context)
        save(context, state.copy(posts = state.posts + post))
        return post
    }

    /** 点亮/取消赞，只动本地这一份；找不到返回 null。 */
    @Synchronized
    fun toggleLike(context: Context, id: String): MomentPost? {
        val state = load(context)
        val target = state.posts.firstOrNull { it.id == id } ?: return null
        val liked = !target.likedByMe
        val updated = target.copy(
            likedByMe = liked,
            likes = if (liked) target.likes + 1 else (target.likes - 1).coerceAtLeast(0),
        )
        save(context, state.copy(posts = state.posts.map { if (it.id == id) updated else it }))
        return updated
    }

    /**
     * 把系统选图 Uri 复制进 filesDir/moments/images/，返回相对 filesDir 的路径；失败返回 null。
     * 只接受图片，先写 .tmp 再重命名。
     */
    @Synchronized
    fun importImage(context: Context, uri: Uri): String? {
        return runCatching {
            val resolver = context.applicationContext.contentResolver
            val mime = resolver.getType(uri)?.lowercase()
            if (mime == null || !mime.startsWith("image/")) return null
            val ext = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                else -> "jpg"
            }
            val dir = imagesDir(context)
            val name = "${Uuid.random()}.$ext"
            val tmp = File(dir, "$name.tmp")
            val target = File(dir, name)
            val copied = resolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
                true
            } ?: false
            if (!copied) {
                tmp.delete()
                return null
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return null
                }
            }
            "$IMAGE_PREFIX$name"
        }.getOrNull()
    }
}
