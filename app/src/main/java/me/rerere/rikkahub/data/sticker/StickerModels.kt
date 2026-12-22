package me.rerere.rikkahub.data.sticker

import kotlinx.serialization.Serializable

/**
 * 本地表情包里的一张表情。
 *
 * 图片本体存在 filesDir/stickers/originals/，缩略图存在 filesDir/stickers/thumbs/，
 * 这张表只记录元数据，统一写在 filesDir/stickers/index.json。
 */
@Serializable
data class Sticker(
    /** 用内容 sha256 当主键，天然去重 */
    val id: String,
    val sha256: String,
    /** originals/ 里的文件名，形如 <sha256>.png */
    val fileName: String,
    /** thumbs/ 里的文件名；没有缩略图时回退到原图 */
    val thumbFileName: String? = null,
    /** 展示给她的名字，默认取导入时的文件名 */
    val name: String,
    val tags: List<String> = emptyList(),
    val width: Int = 0,
    val height: Int = 0,
    val mime: String = "image/png",
    val sizeBytes: Long = 0L,
    val createdAt: Long = 0L,
    val useCount: Int = 0,
    val lastUsedAt: Long = 0L,
)

@Serializable
data class StickerIndex(
    val version: Int = 1,
    val stickers: List<Sticker> = emptyList(),
)

/** 一次导入的结果：新增 / 已有（按 sha256 去重） / 失败。 */
sealed interface StickerImportResult {
    data class Added(val sticker: Sticker) : StickerImportResult
    data class Duplicate(val sticker: Sticker) : StickerImportResult
    data class Failed(val reason: String) : StickerImportResult
}

/** 统一的标签清洗：逗号/顿号/空格/# 都算分隔符，去重保序。 */
fun normalizeStickerTags(raw: List<String>): List<String> {
    val separators = charArrayOf(',', '，', '、', '/', ';', '；', ' ', '\n', '\t')
    return raw
        .flatMap { it.split(*separators) }
        .map { it.trim().trimStart('#').trim() }
        .filter { it.isNotEmpty() }
        .map { if (it.length > 24) it.take(24) else it }
        .distinctBy { it.lowercase() }
        .take(20)
}

/** 搜索匹配：名字、标签、原始文件名任一包含关键词即可。 */
fun Sticker.matchesQuery(query: String): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    return name.lowercase().contains(q) ||
        tags.any { it.lowercase().contains(q) } ||
        fileName.lowercase().contains(q)
}
