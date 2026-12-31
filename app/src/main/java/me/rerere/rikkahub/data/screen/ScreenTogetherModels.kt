package me.rerere.rikkahub.data.screen

import kotlinx.serialization.Serializable

/**
 * 一次「一起看屏幕」留下的记录。
 *
 * [imagePath] 是相对 filesDir 的路径；图片本身放在 filesDir/screen/captures/ 下。
 */
@Serializable
data class ScreenTogetherRecord(
    val id: String,
    val createdAt: Long,
    val summary: String = "",
    val imagePath: String? = null,
    val savedToMemory: Boolean = false,
    val memoryPath: String? = null,
)

@Serializable
data class ScreenTogetherState(
    val version: Int = 1,
    val records: List<ScreenTogetherRecord> = emptyList(),
)
