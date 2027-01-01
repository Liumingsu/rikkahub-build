package me.rerere.rikkahub.data.moments

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import android.net.Uri
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 朋友圈下的一条评论。
 *
 * author 是 "me"（诉诉）或 "him"（先生）；replyTo 为空表示直接评论动态，
 * 非空时是同一动态里另一条评论的 id（楼中楼）。
 */
@Serializable
data class MomentComment(
    val id: String = Uuid.random().toString(),
    val author: String = "me",
    val text: String = "",
    val replyTo: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * 一条朋友圈。author 是 "me"（诉诉/她）或 "him"（先生）；images 是相对 filesDir 的路径。
 *
 * 点赞按 actor 记录在 likedBy 里（只允许 me/him，每人最多一次）。
 * legacyLikes 是旧版整数 likes 迁移时无法归属到具体 actor 的余量；总赞数 = legacyLikes + likedBy.size。
 */
@Serializable
data class MomentPost(
    val id: String = Uuid.random().toString(),
    val author: String = "me",
    val text: String = "",
    val images: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val likedBy: Set<String> = emptySet(),
    val legacyLikes: Int = 0,
    val comments: List<MomentComment> = emptyList(),
) {
    /** 展示与对外返回的总赞数：旧数据余量 + 当前 actor 的点赞数。 */
    val likeCount: Int get() = legacyLikes + likedBy.size

    fun isLikedBy(actor: String): Boolean = actor in likedBy
}

@Serializable
data class MomentsState(
    val posts: List<MomentPost> = emptyList(),
)

/** 写操作结果：带稳定的错误代码，页面用 message 提示，工具把 message 交给模型。 */
sealed class MomentOutcome<out T> {
    data class Success<T>(val value: T) : MomentOutcome<T>()
    data class Failure(val code: String, val message: String) : MomentOutcome<Nothing>()
}

/**
 * 旧版本（likes 还是整数、没有 likedBy/comments）以及新版本共用的读档 DTO。
 * 全部字段可空，缺失/新增字段都能解；旧档的 likes/likedByMe 由 migrate() 迁移。
 */
@Serializable
private data class StoredMomentComment(
    val id: String? = null,
    val author: String? = null,
    val text: String? = null,
    val replyTo: String? = null,
    val createdAt: Long? = null,
)

@Serializable
private data class StoredMomentPost(
    val id: String? = null,
    val author: String? = null,
    val text: String? = null,
    val images: List<String>? = null,
    val createdAt: Long? = null,
    // 旧版字段：likes 是整数、likedByMe 是布尔。新版本不再写这两个键，只写 likedBy/legacyLikes。
    val likes: Int? = null,
    val likedByMe: Boolean? = null,
    // 新版字段
    val likedBy: List<String>? = null,
    val legacyLikes: Int? = null,
    val comments: List<StoredMomentComment>? = null,
)

@Serializable
private data class StoredMomentsState(
    val posts: List<StoredMomentPost>? = null,
)

internal val momentsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 朋友圈存在本地：filesDir/moments/state.json，图片放在 filesDir/moments/images/。
 *
 * 页面和聊天里的工具共用这一份。只读写本机文件，不联网、不写长期记忆。
 * 文件缺失或损坏就当空的，不崩；坏档先另存最近两份 .bad 再回落默认值。
 *
 * 读档时会把旧版整数点赞迁移成按 actor 的集合（见 migrate），内存里立即生效；
 * 下一次任意写操作会把整份状态按新格式落盘。旧档的展示总赞数保持不变：
 *   - likedByMe=true -> likedBy 含 "me"
 *   - 旧 likes 中扣掉已归属的 1 个后，剩余部分记入 legacyLikes
 * 例：旧 {likes=3, likedByMe=true} -> likedBy=["me"], legacyLikes=2, likeCount=3
 *     旧 {likes=1, likedByMe=false} -> likedBy=[], legacyLikes=1, likeCount=1
 */
object MomentsStore {
    const val AUTHOR_ME = "me"
    const val AUTHOR_HIM = "him"
    const val MAX_POSTS = 300
    const val MAX_TEXT_LENGTH = 500
    const val MAX_IMAGES = 4
    const val MAX_COMMENT_LENGTH = 200
    const val MAX_COMMENTS_PER_POST = 100

    private const val FILE_NAME = "state.json"
    private const val IMAGE_DIR = "moments/images"

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "moments/$FILE_NAME")

    private fun imagePrefix(context: Context, assistantId: Uuid): String =
        LegacyOwnerStore.current(context).relativeDataPath(assistantId, IMAGE_DIR) + "/"

    private fun imagesDir(context: Context, assistantId: Uuid): File =
        File(context.applicationContext.filesDir, imagePrefix(context, assistantId)).apply { mkdirs() }

    private fun normalizeActor(value: String?): String? = when (value?.trim()) {
        AUTHOR_ME -> AUTHOR_ME
        AUTHOR_HIM -> AUTHOR_HIM
        else -> null
    }

    private fun sanitizeImages(images: List<String>?, prefix: String): List<String> = images.orEmpty()
        .map { it.trim() }
        .filter { it.startsWith(prefix) && !it.contains("..") && !it.contains('\\') }
        .distinct()
        .take(MAX_IMAGES)

    /** 旧档评论迁移：补全/去重 id、丢掉无效作者与空评论、截断超长文本、把失效的 replyTo 降级为直接评论。 */
    private fun migrateComments(raw: List<StoredMomentComment>?, now: Long): List<MomentComment> {
        val usedIds = mutableSetOf<String>()
        val idByOriginal = mutableMapOf<String, String>()
        val stage = mutableListOf<Pair<MomentComment, String?>>()

        for (item in raw.orEmpty()) {
            if (stage.size >= MAX_COMMENTS_PER_POST) break
            val author = normalizeActor(item.author) ?: continue
            val text = item.text.orEmpty().trim().take(MAX_COMMENT_LENGTH)
            if (text.isEmpty()) continue
            val originalId = item.id?.trim().orEmpty()
            val id = if (originalId.isNotEmpty() && usedIds.add(originalId)) {
                originalId
            } else {
                Uuid.random().toString().also { usedIds.add(it) }
            }
            if (originalId.isNotEmpty() && originalId !in idByOriginal) {
                idByOriginal[originalId] = id
            }
            val comment = MomentComment(
                id = id,
                author = author,
                text = text,
                replyTo = null,
                createdAt = item.createdAt?.takeIf { it > 0L } ?: now,
            )
            stage.add(comment to item.replyTo?.trim()?.takeIf { it.isNotEmpty() })
        }

        // 第二遍再连回复关系，这样回复目标即使排在后面也能找到；找不到的目标降级为直接评论。
        val migrated = stage.map { (comment, originalReplyTo) ->
            val targetId = originalReplyTo?.let { idByOriginal[it] }
            if (targetId == null || targetId == comment.id) {
                comment
            } else {
                comment.copy(replyTo = targetId)
            }
        }

        // 第三遍：旧档或手改档可能藏着回复环（A 回复 B、B 又回复 A）。
        // 每层楼保留最早出现的那条为根，把环上最早的一条断开成直接评论，其余顺链回到它。
        val indexById = migrated.withIndex().associate { (index, comment) -> comment.id to index }
        val parentById = migrated.associate { comment -> comment.id to comment.replyTo }.toMutableMap()
        for (comment in migrated) {
            val seen = mutableListOf<String>()
            var current: String? = comment.id
            while (current != null) {
                val cycleAt = seen.indexOf(current)
                if (cycleAt >= 0) {
                    val cycle = seen.subList(cycleAt, seen.size)
                    val root = cycle.minByOrNull { indexById[it] ?: Int.MAX_VALUE } ?: comment.id
                    parentById[root] = null
                    break
                }
                seen.add(current)
                current = parentById[current]
            }
        }
        return migrated.map { comment ->
            val targetId = parentById[comment.id]
            if (targetId == null || targetId == comment.id) {
                comment.copy(replyTo = null)
            } else {
                comment.copy(replyTo = targetId)
            }
        }
    }

    private fun migrate(raw: StoredMomentsState, prefix: String): MomentsState {
        val now = System.currentTimeMillis()
        val seenPostIds = mutableSetOf<String>()
        val posts = raw.posts.orEmpty().map { stored ->
            val author = normalizeActor(stored.author) ?: AUTHOR_ME
            val rawId = stored.id?.trim().orEmpty()
            val id = if (rawId.isNotEmpty() && seenPostIds.add(rawId)) {
                rawId
            } else {
                Uuid.random().toString().also { seenPostIds.add(it) }
            }

            val likedBy: Set<String>
            val legacyLikes: Int
            if (stored.likedBy != null) {
                // 新格式：likedBy 明确存在（哪怕空数组）就以它为准。
                likedBy = stored.likedBy
                    .mapNotNull { normalizeActor(it) }
                    .distinct()
                    .take(2)
                    .toSet()
                legacyLikes = (stored.legacyLikes ?: 0).coerceAtLeast(0)
            } else {
                // 旧格式：只有整数 likes 与布尔 likedByMe。
                val oldLikes = (stored.likes ?: 0).coerceAtLeast(0)
                val meLiked = stored.likedByMe == true
                likedBy = if (meLiked) setOf(AUTHOR_ME) else emptySet()
                legacyLikes = if (meLiked) (oldLikes - 1).coerceAtLeast(0) else oldLikes
            }

            MomentPost(
                id = id,
                author = author,
                text = stored.text.orEmpty().trim().take(MAX_TEXT_LENGTH),
                images = sanitizeImages(stored.images, prefix),
                createdAt = stored.createdAt?.takeIf { it > 0L } ?: now,
                likedBy = likedBy,
                legacyLikes = legacyLikes,
                comments = migrateComments(stored.comments, now),
            )
        }.takeLast(MAX_POSTS)
        return MomentsState(posts = posts)
    }

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): MomentsState {
        val f = file(context, assistantId)
        if (!f.exists()) return MomentsState()
        return runCatching {
            val raw = momentsJson.decodeFromString<StoredMomentsState>(f.readText())
            migrate(raw, imagePrefix(context, assistantId))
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

    /** 写盘成功返回 true；调用方据此决定是否向页面/模型报告成功。 */
    @Synchronized
    private fun save(context: Context,
        assistantId: Uuid, state: MomentsState): Boolean = runCatching {
        val target = file(context, assistantId)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(momentsJson.encodeToString(state.copy(posts = state.posts.takeLast(MAX_POSTS))))
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return false
            }
        }
        true
    }.getOrDefault(false)

    /**
     * 发一条。author 只能是 me/him；文字和图片都为空时不写。
     * images 只接受 moments/images/ 下的相对路径（防止工具或旧档带进任意路径）。
     */
    @Synchronized
    fun addPost(
        context: Context,
        assistantId: Uuid,
        author: String,
        text: String,
        images: List<String> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): MomentPost? {
        val who = normalizeActor(author) ?: return null
        val cleanText = text.trim().take(MAX_TEXT_LENGTH)
        val cleanImages = sanitizeImages(images, imagePrefix(context, assistantId))
        if (cleanText.isEmpty() && cleanImages.isEmpty()) return null
        val post = MomentPost(
            author = who,
            text = cleanText,
            images = cleanImages,
            createdAt = now,
        )
        val state = load(context, assistantId)
        if (!save(context, assistantId, state.copy(posts = state.posts + post))) return null
        return post
    }

    /**
     * 按 actor 设置赞：liked=true 点赞，false 取消；同一 actor 重复操作幂等。
     * actor 只能是 me/him；找不到动态、actor 非法或写盘失败返回 Failure。
     */
    @Synchronized
    fun setLike(
        context: Context,
        assistantId: Uuid,
        id: String,
        actor: String,
        liked: Boolean,
    ): MomentOutcome<MomentPost> {
        val who = normalizeActor(actor)
            ?: return MomentOutcome.Failure("invalid_actor", "不知道是谁在点赞")
        val state = load(context, assistantId)
        val target = state.posts.firstOrNull { it.id == id }
            ?: return MomentOutcome.Failure("not_found", "这条朋友圈已经找不到了")
        if ((who in target.likedBy) == liked) {
            return MomentOutcome.Success(target)
        }
        val updated = target.copy(
            likedBy = if (liked) target.likedBy + who else target.likedBy - who,
        )
        val saved = save(context, assistantId, state.copy(posts = state.posts.map { if (it.id == id) updated else it }))
        return if (saved) {
            MomentOutcome.Success(updated)
        } else {
            MomentOutcome.Failure("save_failed", "没保存成功，请稍后再试")
        }
    }

    /** 点亮/取消赞，只动本地这一份；找不到或写盘失败返回 null。页面默认以诉诉（me）的身份操作。 */
    @Synchronized
    fun toggleLike(
        context: Context,
        assistantId: Uuid,
        id: String,
        actor: String = AUTHOR_ME,
    ): MomentPost? {
        val who = normalizeActor(actor) ?: return null
        val state = load(context, assistantId)
        val target = state.posts.firstOrNull { it.id == id } ?: return null
        val updated = target.copy(
            likedBy = if (who in target.likedBy) target.likedBy - who else target.likedBy + who,
        )
        if (!save(context, assistantId, state.copy(posts = state.posts.map { if (it.id == id) updated else it }))) {
            return null
        }
        return updated
    }

    /**
     * 给一条动态加评论；replyTo 非空时必须是这条动态下已经存在的评论 id（不能回复不存在的楼）。
     * 文本不能为空、不能超过 MAX_COMMENT_LENGTH；每条动态最多 MAX_COMMENTS_PER_POST 条评论。
     */
    @Synchronized
    fun addComment(
        context: Context,
        assistantId: Uuid,
        postId: String,
        author: String,
        text: String,
        replyTo: String? = null,
        now: Long = System.currentTimeMillis(),
    ): MomentOutcome<MomentComment> {
        val who = normalizeActor(author)
            ?: return MomentOutcome.Failure("invalid_actor", "不知道是谁在评论")
        val state = load(context, assistantId)
        val post = state.posts.firstOrNull { it.id == postId }
            ?: return MomentOutcome.Failure("not_found", "这条朋友圈已经找不到了")
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return MomentOutcome.Failure("empty_comment", "评论不能为空")
        }
        if (cleanText.length > MAX_COMMENT_LENGTH) {
            return MomentOutcome.Failure("too_long", "评论最多 $MAX_COMMENT_LENGTH 字，请精简一下")
        }
        if (post.comments.size >= MAX_COMMENTS_PER_POST) {
            return MomentOutcome.Failure(
                "comments_full",
                "这条朋友圈的评论已经满了（最多 $MAX_COMMENTS_PER_POST 条）",
            )
        }
        val targetId = replyTo?.trim()?.takeIf { it.isNotEmpty() }
        if (targetId != null && post.comments.none { it.id == targetId }) {
            return MomentOutcome.Failure("reply_not_found", "要回复的那条评论已经不在了")
        }
        val comment = MomentComment(
            author = who,
            text = cleanText,
            replyTo = targetId,
            createdAt = now,
        )
        val updated = post.copy(comments = post.comments + comment)
        val saved = save(context, assistantId, state.copy(posts = state.posts.map { if (it.id == postId) updated else it }))
        return if (saved) {
            MomentOutcome.Success(comment)
        } else {
            MomentOutcome.Failure("save_failed", "没保存成功，请稍后再试")
        }
    }

    /**
     * 删除一条动态（连同它下面的评论）。
     *
     * 权限：诉诉（me，宿主/设备主人）可以删任意一条；先生（him）只能删 author 也是 him 的动态。
     * 成功保存后再尽力清理不再被引用的本地图片；保存失败时不动原动态和图片。
     */
    @Synchronized
    fun deletePost(
        context: Context,
        assistantId: Uuid,
        id: String,
        actor: String,
    ): MomentOutcome<MomentPost> {
        val who = normalizeActor(actor)
            ?: return MomentOutcome.Failure("invalid_actor", "不知道是谁在删除")
        val state = load(context, assistantId)
        val target = state.posts.firstOrNull { it.id == id }
            ?: return MomentOutcome.Failure("not_found", "这条朋友圈已经找不到了")
        if (who != AUTHOR_ME && target.author != who) {
            return MomentOutcome.Failure("forbidden", "只能删除自己发布的动态")
        }
        val remaining = state.posts.filterNot { it.id == id }
        if (!save(context, assistantId, state.copy(posts = remaining))) {
            return MomentOutcome.Failure("save_failed", "没保存成功，请稍后再试")
        }
        val stillUsed = remaining.flatMap { it.images }.toSet()
        target.images.filter { it !in stillUsed }.forEach { rel ->
            runCatching { File(context.applicationContext.filesDir, rel).delete() }
        }
        return MomentOutcome.Success(target)
    }

    /**
     * 把系统选图 Uri 复制进 filesDir/moments/images/，返回相对 filesDir 的路径；失败返回 null。
     * 只接受图片，先写 .tmp 再重命名。工具不接收任意路径，只有宿主的选图流程会调用这里。
     */
    @Synchronized
    fun importImage(context: Context,
        assistantId: Uuid, uri: Uri): String? {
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
            val dir = imagesDir(context, assistantId)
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
            "${imagePrefix(context, assistantId)}$name"
        }.getOrNull()
    }
}
