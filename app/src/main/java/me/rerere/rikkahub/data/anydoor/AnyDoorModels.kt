package me.rerere.rikkahub.data.anydoor

import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * 「任意门」里用户用一句话生成的一个本地小应用。
 * 列表信息存在 filesDir/anydoor/state.json；网页正文单独存在 filesDir/anydoor/<id>.html。
 */
@Serializable
data class AnyDoorApp(
    val id: String = Uuid.random().toString(),
    val title: String = "",
    val prompt: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
)

@Serializable
data class AnyDoorState(
    val apps: List<AnyDoorApp> = emptyList(),
)
