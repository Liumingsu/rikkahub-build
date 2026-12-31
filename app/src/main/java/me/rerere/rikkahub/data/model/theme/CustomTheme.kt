package me.rerere.rikkahub.data.model.theme

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** 数据层默认主题 ID，对应内置 Sakura 主题。 */
const val DEFAULT_THEME_ID = "sakura"

@Serializable
data class CustomTheme(
    val id: String = Uuid.random().toString(),
    val name: String = "",
    val primaryColorArgb: Long = 0xFF6750A4,
    val secondaryColorArgb: Long? = null,
    val tertiaryColorArgb: Long? = null,
)
