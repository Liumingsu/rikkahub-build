package me.rerere.rikkahub.data.sticker

/**
 * 可选视觉打标接口。
 *
 * 表情库默认「本地优先、零模型」：导入时不调用任何模型，标签由用户自己填。
 * 以后想接视觉模型，实现本接口并在应用启动时 Register 一次即可；
 * 表情详情页会在有可用打标器时显示「让它帮我想标签」按钮。
 */
interface StickerTagger {
    /**
     * 给一张表情图建议几个中文标签。
     *
     * @param imageBytes 原图字节（PNG/JPG/GIF/WEBP）
     * @param mimeType 原图 MIME
     * @return 建议的标签；失败或没有把握时返回空列表
     */
    suspend fun suggestTags(imageBytes: ByteArray, mimeType: String): List<String>
}

/** 打标器的注册表：不注册就是零模型。 */
object StickerTaggers {
    @Volatile
    private var tagger: StickerTagger? = null

    fun register(tagger: StickerTagger?) {
        this.tagger = tagger
    }

    fun current(): StickerTagger? = tagger
}
