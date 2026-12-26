package me.rerere.rikkahub.data.music

import android.content.Context
import java.io.File

/**
 * 曲库：音频文件复制进应用目录，索引存一个 JSON。
 */
object MusicStore {
    private const val INDEX = "index.json"
    private const val MAX_TOTAL_BYTES = 512L * 1024 * 1024

    fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "music").apply { mkdirs() }

    private fun indexFile(context: Context) = File(dir(context), INDEX)

    @Synchronized
    fun load(context: Context): MusicState {
        val f = indexFile(context)
        if (!f.exists()) return MusicState()
        return runCatching {
            musicJson.decodeFromString<MusicState>(f.readText())
        }.getOrElse { MusicState() }
    }

    @Synchronized
    fun save(context: Context, state: MusicState) {
        runCatching { indexFile(context).writeText(musicJson.encodeToString(state)) }
    }

    // ---------- 歌单 ----------

    /** 建一个空歌单。重名就不动，返回是否新建成功。 */
    @Synchronized
    fun createPlaylist(context: Context, name: String): Boolean {
        val clean = name.trim()
        if (clean.isEmpty()) return false
        val state = load(context)
        if (state.playlists.containsKey(clean)) return false
        save(context, state.copy(playlists = state.playlists + (clean to emptyList())))
        return true
    }

    @Synchronized
    fun deletePlaylist(context: Context, name: String) {
        val state = load(context)
        save(context, state.copy(playlists = state.playlists - name))
    }

    /** 改名。新名字已经被占了就不动，返回 false。 */
    @Synchronized
    fun renamePlaylist(context: Context, from: String, to: String): Boolean {
        val clean = to.trim()
        if (clean.isEmpty() || clean == from) return false
        val state = load(context)
        if (state.playlists.containsKey(clean)) return false
        val moved = state.playlists[from] ?: return false
        val next = state.playlists.toMutableMap()
        next.remove(from)
        next[clean] = moved
        save(context, state.copy(playlists = next))
        return true
    }

    @Synchronized
    fun addToPlaylist(context: Context, name: String, trackId: String) {
        val state = load(context)
        val current = state.playlists[name] ?: return
        if (current.contains(trackId)) return
        save(context, state.copy(playlists = state.playlists + (name to (current + trackId))))
    }

    @Synchronized
    fun removeFromPlaylist(context: Context, name: String, trackId: String) {
        val state = load(context)
        val current = state.playlists[name] ?: return
        save(context, state.copy(playlists = state.playlists + (name to current.filterNot { it == trackId })))
    }

    /** 按歌单里记的顺序，把还在曲库里的歌取出来。 */
    fun tracksOf(context: Context, name: String): List<Track> {
        val state = load(context)
        val ids = state.playlists[name] ?: return emptyList()
        val byId = state.tracks.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    fun usedBytes(context: Context): Long =
        dir(context).listFiles()?.filter { it.extension != "json" }?.sumOf { it.length() } ?: 0L

    fun fileOf(context: Context, track: Track): File = File(dir(context), track.fileName)

    /** 导入一首：把文件复制进来，顺便读出时长。 */
    fun import(
        context: Context,
        uri: android.net.Uri,
        title: String,
    ): Result<Track> {
        val resolver = context.contentResolver
        val size = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (size > 0 && usedBytes(context) + size > MAX_TOTAL_BYTES) {
            return Result.failure(IllegalStateException("曲库满了（上限 512 MB）"))
        }

        val ext = title.substringAfterLast('.', "mp3").lowercase().ifBlank { "mp3" }
        val track = Track(title = title.substringBeforeLast('.').ifBlank { "未命名" })
        val target = File(dir(context), "${track.id}.$ext")

        return runCatching {
            resolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("打不开这个文件")

            val duration = runCatching {
                android.media.MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(target.absolutePath)
                    retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                }
            }.getOrDefault(0L)

            val ready = track.copy(fileName = target.name, durationMs = duration)
            val state = load(context)
            save(context, state.copy(tracks = state.tracks + ready))
            ready
        }
    }

    fun remove(context: Context, id: String) {
        val state = load(context)
        state.tracks.firstOrNull { it.id == id }?.let { track ->
            runCatching { fileOf(context, track).delete() }
        }
        save(
            context,
            state.copy(
                tracks = state.tracks.filterNot { it.id == id },
                playlists = state.playlists.mapValues { (_, ids) -> ids.filterNot { it == id } },
            ),
        )
    }

    fun markPlayed(context: Context, id: String) {
        val state = load(context)
        save(context, state.copy(lastPlayedId = id))
    }
}
