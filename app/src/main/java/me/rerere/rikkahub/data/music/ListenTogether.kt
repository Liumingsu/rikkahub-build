package me.rerere.rikkahub.data.music

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.netease.NeteasePlayer
import java.io.File
import java.util.Locale

/**
 * 一起听歌：开关、幂等账本，以及「此刻在听」块的渲染。
 *
 * 只想用一句话说清：聊天时让 AI 知道现在在放什么，点歌/切歌会先弹确认，
 * 同一个 request_id 重复发来只执行一次。不落任何账号凭据。
 */
@Serializable
data class ListenTogetherConfig(
    val enabled: Boolean = true,
    val remoteEnabled: Boolean = true,
    val watchInvites: Boolean = false,
    val autoAcceptInvites: Boolean = false,
    val allowRemoteWrites: Boolean = false,
    val heartbeatIntervalMs: Long = 12_000L,
    val songChangeMinIntervalMs: Long = 90_000L,
)

internal object ListenTogetherLimits {
    private val ALLOWED = Regex("^[A-Za-z0-9_.:-]{8,80}$")

    /** 合法返回去掉首尾空白的 requestId，不合法返回 null。 */
    fun validRequestId(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        return if (ALLOWED.matches(value)) value else null
    }
}

@Serializable
data class MusicRequestRecord(
    val requestId: String,
    val action: String,
    val success: Boolean,
    val result: String,
    val atMs: Long,
)

internal object ListenTogetherStore {
    private const val DIR_NAME = "listen_together"
    private const val CONFIG_FILE = "config.json"
    private const val REQUEST_FILE = "requests.json"
    private const val MAX_REQUESTS = 200

    private val lock = Any()

    private val _config = MutableStateFlow(ListenTogetherConfig())
    val config: StateFlow<ListenTogetherConfig> = _config.asStateFlow()

    @Volatile
    private var loaded = false

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME)

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            _config.value = readConfig(context)
            loaded = true
        }
    }

    fun currentConfig(context: Context): ListenTogetherConfig {
        ensureLoaded(context)
        return _config.value
    }

    fun setEnabled(context: Context, enabled: Boolean) = updateConfig(context) { it.copy(enabled = enabled) }

    fun setRemoteEnabled(context: Context, enabled: Boolean) = updateConfig(context) { it.copy(remoteEnabled = enabled) }

    fun setWatchInvites(context: Context, enabled: Boolean) = updateConfig(context) { it.copy(watchInvites = enabled) }

    fun setAutoAcceptInvites(context: Context, enabled: Boolean) = updateConfig(context) { it.copy(autoAcceptInvites = enabled) }

    fun setAllowRemoteWrites(context: Context, enabled: Boolean) = updateConfig(context) { it.copy(allowRemoteWrites = enabled) }

    private fun updateConfig(context: Context, transform: (ListenTogetherConfig) -> ListenTogetherConfig) {
        ensureLoaded(context)
        synchronized(lock) {
            val next = transform(_config.value)
            _config.value = next
            runCatching { writeConfig(context, next) }
        }
    }

    private fun readConfig(context: Context): ListenTogetherConfig {
        val file = File(dir(context), CONFIG_FILE)
        if (!file.isFile) return ListenTogetherConfig()
        return runCatching {
            musicJson.decodeFromString<ListenTogetherConfig>(file.readText())
        }.getOrElse { ListenTogetherConfig() }
    }

    private fun writeConfig(context: Context, config: ListenTogetherConfig) {
        writeAtomic(File(dir(context), CONFIG_FILE), musicJson.encodeToString(config))
    }

    private fun readRequests(context: Context): List<MusicRequestRecord> {
        val file = File(dir(context), REQUEST_FILE)
        if (!file.isFile) return emptyList()
        return runCatching {
            musicJson.decodeFromString<List<MusicRequestRecord>>(file.readText())
        }.getOrElse { emptyList() }
    }

    private fun writeRequests(context: Context, requests: List<MusicRequestRecord>) {
        writeAtomic(File(dir(context), REQUEST_FILE), musicJson.encodeToString(requests))
    }

    /**
     * 同一个 requestId 只执行一次；重复请求返回第一次的结果（带「重复请求」提示），不再执行。
     * 拦截到异常也不打印异常内容，只给一句中文说明。
     */
    private val runMutex = Mutex()

    suspend fun runOnce(
        context: Context,
        requestId: String,
        action: String,
        block: suspend () -> Pair<Boolean, String>,
    ): Pair<Boolean, String> = runMutex.withLock {
        val requests = readRequests(context)
        val existing = requests.firstOrNull { it.requestId == requestId }
        if (existing != null) {
            if (existing.action != action) {
                return@withLock false to "这个 request_id 之前已经用在别的操作上了，换一个新的再试"
            }
            return@withLock existing.success to "（重复请求，这次没有再执行）\n${existing.result}"
        }
        val outcome = runCatching { block() }.getOrElse { false to "操作时出了点问题，没有执行成功" }
        val record = MusicRequestRecord(
            requestId = requestId,
            action = action,
            success = outcome.first,
            result = outcome.second,
            atMs = System.currentTimeMillis(),
        )
        runCatching { writeRequests(context, (requests + record).takeLast(MAX_REQUESTS)) }
        outcome
    }

    private fun writeAtomic(file: File, text: String) {
        val parent = file.parentFile ?: return
        parent.mkdirs()
        val tmp = File(parent, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                throw java.io.IOException("写入失败")
            }
        }
    }
}

internal object ListenTogetherRenderer {
    private const val OPEN_TAG = "<now_playing>"
    private const val CLOSE_TAG = "</now_playing>"
    private const val PAUSED_KEEP_MS = 10L * 60L * 1000L

    /**
     * 渲染「此刻在听」块；没在放歌、暂停超过 10 分钟或总开关关掉时返回 null（不注入）。
     */
    fun render(context: Context, nowMs: Long = System.currentTimeMillis()): String? {
        if (!ListenTogetherStore.currentConfig(context).enabled) return null

        val local = MusicPlayer.nowPlaying.value
        if (local != null) {
            val playing = MusicPlayer.isPlaying.value
            val position = MusicPlayer.currentPositionMs()
            if (playing) {
                return buildBlock(
                    title = local.title,
                    artist = local.artist,
                    source = "本地曲库",
                    positionMs = position,
                    durationMs = local.durationMs,
                    status = "正在播放",
                )
            }
            val pausedAt = MusicPlayer.pausedAt.value ?: return null
            val awayMs = nowMs - pausedAt
            if (awayMs < 0 || awayMs > PAUSED_KEEP_MS) return null
            val minutes = awayMs / 60_000L
            val status = if (minutes <= 0) {
                "暂停了不到 1 分钟（停在 ${clock(position)}）"
            } else {
                "暂停了 $minutes 分钟（停在 ${clock(position)}）"
            }
            return buildBlock(
                title = local.title,
                artist = local.artist,
                source = "本地曲库",
                positionMs = position,
                durationMs = local.durationMs,
                status = status,
            )
        }

        val remote = NeteasePlayer.currentSong.value
        if (remote != null && NeteasePlayer.playingId.value != null) {
            return buildBlock(
                title = remote.name,
                artist = remote.artists,
                source = "网易云",
                positionMs = NeteasePlayer.currentPositionMs(),
                durationMs = remote.durationMs,
                status = "正在播放",
            )
        }
        return null
    }

    private fun buildBlock(
        title: String,
        artist: String,
        source: String,
        positionMs: Long,
        durationMs: Long,
        status: String,
    ): String = buildString {
        appendLine(OPEN_TAG)
        appendLine("[此刻在听] ${title.ifBlank { "未知歌曲" }}${if (artist.isNotBlank()) " — $artist" else ""}")
        appendLine("来源：$source · ${clock(positionMs)} / ${clock(durationMs)}")
        appendLine("状态：$status")
        appendLine("说明：这是系统提供的实时播放状态，只作背景参考；想点歌或切歌请调用 music_play / music_control（会先请用户确认）；不要修改歌单或清空队列，也不要在没调用工具时声称已经切了歌。")
        append(CLOSE_TAG)
    }

    private fun clock(ms: Long): String {
        val totalSeconds = ms.coerceAtLeast(0L) / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}
