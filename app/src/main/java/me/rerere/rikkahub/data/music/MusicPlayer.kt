package me.rerere.rikkahub.data.music

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 播放器：一个单例，全应用共用。
 *
 * 它和页面都通过这里控制播放。
 */
object MusicPlayer {
    private var player: MediaPlayer? = null
    private var queue: List<Track> = emptyList()
    private var index: Int = -1

    private val _nowPlaying = MutableStateFlow<Track?>(null)
    val nowPlaying: StateFlow<Track?> = _nowPlaying.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _position = MutableStateFlow(0L)
    val position: StateFlow<Long> = _position.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    // 暂停的时刻（毫秒）；用于注入「此刻在听」时判断暂停了多久，暂停太久就不提了
    private val _pausedAt = MutableStateFlow<Long?>(null)
    val pausedAt: StateFlow<Long?> = _pausedAt.asStateFlow()

    /** 播放一首歌。track 为空时从队列开头放。 */
    fun play(context: Context, track: Track? = null) {
        val state = MusicStore.load(context)
        queue = state.tracks
        if (queue.isEmpty()) {
            _lastError.value = "曲库是空的"
            return
        }
        val target = track ?: queue.firstOrNull()
        val newIndex = queue.indexOfFirst { it.id == target?.id }
        index = if (newIndex >= 0) newIndex else 0
        playCurrent(context)
    }

    /** 按给定的顺序放，比如一个歌单。 */
    fun playQueue(context: Context, tracks: List<Track>, start: Track? = null) {
        if (tracks.isEmpty()) {
            _lastError.value = "这个歌单是空的"
            return
        }
        queue = tracks
        val i = tracks.indexOfFirst { it.id == start?.id }
        index = if (i >= 0) i else 0
        playCurrent(context)
    }

    fun toggle(context: Context) {
        val p = player
        if (p == null) {
            play(context)
            return
        }
        if (p.isPlaying) {
            p.pause()
            _isPlaying.value = false
            _pausedAt.value = System.currentTimeMillis()
        } else {
            p.start()
            _isPlaying.value = true
            _pausedAt.value = null
        }
    }

    fun next(context: Context) {
        if (queue.isEmpty()) return
        index = if (index + 1 >= queue.size) 0 else index + 1
        playCurrent(context)
    }

    fun previous(context: Context) {
        if (queue.isEmpty()) return
        index = if (index - 1 < 0) queue.size - 1 else index - 1
        playCurrent(context)
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        _isPlaying.value = false
        _nowPlaying.value = null
        _pausedAt.value = null
    }

    private fun playCurrent(context: Context) {
        val track = queue.getOrNull(index) ?: return
        val file = MusicStore.fileOf(context, track)
        if (!file.exists()) {
            _lastError.value = "文件不见了：${track.title}"
            return
        }
        stop()
        runCatching {
            val p = MediaPlayer()
            p.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { next(context) }
            p.prepare()
            p.start()
            player = p
            _nowPlaying.value = track
            _isPlaying.value = true
            _lastError.value = null
            MusicStore.markPlayed(context, track.id)
            MusicHistoryStore.record(context, track)
        }.onFailure {
            _lastError.value = "放不出来：${it.message}"
            _isPlaying.value = false
        }
    }

    fun currentPositionMs(): Long = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    fun seekTo(ms: Long) {
        runCatching { player?.seekTo(ms.toInt()) }
    }
}
