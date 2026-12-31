package me.rerere.rikkahub.data.astro

import kotlinx.serialization.Serializable

/**
 * 本机保存的「她的信息」：生日与星座都可以留空。
 * 两样都没填时按「通用」算，页面不会空白。
 */
@Serializable
data class AstroProfile(
    /** yyyy-MM-dd；空串表示没填 */
    val birthday: String = "",
    /** 手动指定的星座 id；空串表示按生日自动算 */
    val zodiacId: String = "",
)

/** 运势的一个维度，例如「感情」「财运」。score 是 1..5 颗星。 */
@Serializable
data class AstroDimension(
    val name: String,
    val score: Int = 3,
    val text: String,
)

/** 某一天的星盘卡片。source: local=本地模板，model=模型生成。 */
@Serializable
data class AstroFortune(
    /** 本地日期 yyyy-MM-dd */
    val date: String,
    /** 生效的星座 id；空串表示通用 */
    val zodiacId: String,
    val oneLiner: String,
    val dimensions: List<AstroDimension> = emptyList(),
    val luckyColor: String = "",
    val luckyNumber: Int = 0,
    val luckyItem: String = "",
    val source: String = SOURCE_LOCAL,
    val generatedAt: Long = 0L,
) {
    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_MODEL = "model"
    }
}

/** filesDir/astro/state.json 的结构。 */
@Serializable
data class AstroState(
    val profile: AstroProfile = AstroProfile(),
    val today: AstroFortune? = null,
    /**
     * 已经为哪一份运势自动试过模型：格式「日期|星座id」。
     * 用来保证「每天/每个星座只自动试一次」，失败后不反复发请求；手动点按钮仍可重试。
     */
    val modelAttemptedKey: String = "",
)
