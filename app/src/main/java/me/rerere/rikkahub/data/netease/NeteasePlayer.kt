package me.rerere.rikkahub.data.netease

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.music.CredentialRedactor
import me.rerere.rikkahub.data.music.NeteaseAccountStore
import me.rerere.rikkahub.data.music.NeteaseClient as MusicNeteaseClient
import org.koin.core.context.GlobalContext

/**
 * 网易云试听。
 *
 * 优先用设置页里配置好的自建网易云 API（NeteaseCloudMusicApi 兼容）取播放地址（会带上 Cookie），
 * 拿不到再回退官方外链。两者都放不了时给出可读原因（没配 API / 要会员或版权限制 / 网络等）。
 * 播放统一设置 USAGE_MEDIA 的 AudioAttributes 并申请音频焦点，停止/出错/放完时释放焦点。
 */
object NeteasePlayer {
    private const val TAG = "NeteasePlayer"
    private const val SOURCE_API = "api"
    private const val SOURCE_OUTER = "outer"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var player: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var focusManager: AudioManager? = null

    /** 每次点播/停止都 +1；异步取地址回来时若已过期（用户又点了别的歌或停了）就丢弃。 */
    private var requestToken = 0L

    private var sourceLabel: String = SOURCE_OUTER

    private val _playingId = MutableStateFlow<String?>(null)
    val playingId: StateFlow<String?> = _playingId.asStateFlow()

    // 正在放的歌（还没有准备好、或放完/出错后会清掉），给「此刻在听」注入用
    private val _currentSong = MutableStateFlow<NeteaseSong?>(null)
    val currentSong: StateFlow<NeteaseSong?> = _currentSong.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun outerUrl(songId: String): String =
        "https://music.163.com/song/media/outer/url?id=$songId.mp3"

    /**
     * 旧入口：不传 Context 的调用方（点歌工具等）。
     * 能拿到应用 Context 就先走自建 API 取地址，拿不到再退回外链。
     */
    fun play(song: NeteaseSong) {
        val context = appContext()
        if (context != null) {
            scope.launch { resolveAndPlay(context, song) }
        } else {
            val token = ++requestToken
            startPlayback(
                context = null,
                song = song,
                url = outerUrl(song.id),
                source = SOURCE_OUTER,
                fallbackReason = "还没配置网易云 API（去音乐页「一起听歌」填地址和 Cookie）",
                token = token,
            )
        }
    }

    /**
     * 播放：优先通过已配置的自建网易云 API 取播放地址（带 Cookie），
     * 失败再回退官方外链。出错时 message 里是可读原因。
     */
    suspend fun play(context: Context, song: NeteaseSong) {
        resolveAndPlay(context.applicationContext, song)
    }

    /** 播放/停止切换：同一首正在放就停，否则播放。 */
    suspend fun toggle(context: Context, song: NeteaseSong) {
        if (_playingId.value == song.id) stop() else play(context, song)
    }

    fun toggle(song: NeteaseSong) {
        if (_playingId.value == song.id) stop() else play(song)
    }

    private suspend fun resolveAndPlay(context: Context, song: NeteaseSong) {
        val token = ++requestToken
        releaseCurrent()
        _playingId.value = null
        _currentSong.value = null
        _message.value = null

        val (apiUrl, fallbackReason) = withContext(Dispatchers.IO) {
            val account = NeteaseAccountStore.current(context)
            if (!account.isConfigured) {
                null to "还没配置网易云 API（去音乐页「一起听歌」填地址和 Cookie）"
            } else {
                val result = MusicNeteaseClient.songUrl(context, song.id)
                val url = result.getOrNull()
                if (url != null) {
                    url to null
                } else {
                    null to CredentialRedactor.redact(result.exceptionOrNull()?.message)
                        .ifBlank { "网易云 API 没给出播放地址" }
                }
            }
        }
        if (token != requestToken) return
        if (apiUrl != null) {
            startPlayback(context, song, apiUrl, SOURCE_API, null, token)
        } else {
            startPlayback(context, song, outerUrl(song.id), SOURCE_OUTER, fallbackReason, token)
        }
    }

    private fun startPlayback(
        context: Context?,
        song: NeteaseSong,
        url: String,
        source: String,
        fallbackReason: String?,
        token: Long,
    ) {
        if (token != requestToken) return
        releaseCurrent()
        _message.value = null
        sourceLabel = source

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val mp = MediaPlayer()
        player = mp
        runCatching {
            mp.setAudioAttributes(attributes)
            requestAudioFocus(context, attributes, mp)
            if (context != null) {
                mp.setDataSource(
                    context,
                    Uri.parse(url),
                    mapOf(
                        "User-Agent" to "Mozilla/5.0",
                        "Referer" to "https://music.163.com/",
                    ),
                )
            } else {
                mp.setDataSource(url)
            }
            mp.setOnPreparedListener { prepared ->
                if (player !== prepared) return@setOnPreparedListener
                val started = runCatching { prepared.start() }.isSuccess
                if (!started) {
                    _message.value = buildErrorMessage(null, null, source, fallbackReason)
                    _playingId.value = null
                    _currentSong.value = null
                    releaseCurrent()
                    return@setOnPreparedListener
                }
                _playingId.value = song.id
                _currentSong.value = song
                _message.value = null
            }
            mp.setOnCompletionListener { finished ->
                if (player === finished) {
                    _playingId.value = null
                    _currentSong.value = null
                    releaseCurrent()
                }
            }
            mp.setOnErrorListener { failed, what, extra ->
                Log.w(TAG, "playback error source=$source what=$what extra=$extra")
                if (player === failed) {
                    _message.value = buildErrorMessage(what, extra, source, fallbackReason)
                    _playingId.value = null
                    _currentSong.value = null
                    releaseCurrent()
                }
                true
            }
            mp.prepareAsync()
        }.onFailure { error ->
            Log.w(
                TAG,
                "prepare failed source=$source: ${CredentialRedactor.redact(error.message)}",
            )
            _message.value = buildErrorMessage(null, null, source, fallbackReason)
            _playingId.value = null
            _currentSong.value = null
            releaseCurrent()
        }
    }

    private fun requestAudioFocus(
        context: Context?,
        attributes: AudioAttributes,
        player: MediaPlayer,
    ) {
        val app = context ?: return
        val manager = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> stop()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> runCatching { player.pause() }
                    AudioManager.AUDIOFOCUS_GAIN -> runCatching {
                        if (NeteasePlayer.player === player && !player.isPlaying) player.start()
                    }
                }
            }
            .build()
        focusManager = manager
        focusRequest = request
        val granted = runCatching {
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            Log.w(TAG, "audio focus not granted; try playing anyway")
        }
    }

    private fun buildErrorMessage(
        what: Int?,
        extra: Int?,
        source: String,
        fallbackReason: String?,
    ): String {
        val detail = when {
            what == MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "系统播放器出错了"
            extra == MediaPlayer.MEDIA_ERROR_IO -> "网络连不上或播放地址打不开"
            extra == MediaPlayer.MEDIA_ERROR_MALFORMED -> "拿到的不是能播的音频"
            extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED -> "这个音频格式放不了"
            extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT -> "加载超时了"
            else -> "播放器没能放出来"
        }
        val suffix = when {
            source == SOURCE_API ->
                "（用的是自建网易云 API 给的地址；如果一直放不了，可能这首歌要会员/有版权限制，或者 Cookie 过期了）"
            !fallbackReason.isNullOrBlank() ->
                "。$fallbackReason；官方外链也没能放，这首歌多半只在会员里或受版权限制"
            else -> "。这首歌没拿到可播放的地址（多数会员/版权曲需要自建网易云 API + Cookie）"
        }
        return "放不了：$detail$suffix"
    }

    fun stop() {
        requestToken++
        releaseCurrent()
        _playingId.value = null
        _currentSong.value = null
    }

    fun currentPositionMs(): Long =
        runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    private fun releaseCurrent() {
        val current = player
        player = null
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        val request = focusRequest
        focusRequest = null
        val manager = focusManager
        focusManager = null
        if (request != null && manager != null) {
            runCatching { manager.abandonAudioFocusRequest(request) }
        }
    }

    private fun appContext(): Context? =
        runCatching { GlobalContext.get().get<Context>() }.getOrNull()?.applicationContext
}
