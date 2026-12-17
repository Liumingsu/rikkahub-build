package me.rerere.rikkahub.data.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Track(
    val id: String = java.util.UUID.randomUUID().toString(),
    val title: String = "",
    val artist: String = "",
    val fileName: String = "",
    val durationMs: Long = 0,
    val addedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class MusicState(
    val tracks: List<Track> = emptyList(),
    val playlists: Map<String, List<String>> = emptyMap(),
    val lastPlayedId: String? = null,
)

internal val musicJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
