package me.rerere.rikkahub.data.music

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.HEARTBEAT_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.data.netease.NeteasePlayer
import java.io.File

/**
 * 一起听房间的本地持久状态（只存房间号和节流时间，不存任何秘密）。
 */
@Serializable
data class ListenTogetherRoom(
    val roomId: String = "",
    val inviterId: String = "",
    val acceptedAtMs: Long = 0L,
    val lastHeartbeatMs: Long = 0L,
    val lastSongSyncMs: Long = 0L,
    val lastSyncedSongId: String = "",
    val seenInviteIds: List<String> = emptyList(),
)

/**
 * 给界面和工具看的通知（邀请、进入、结束、错误），最多保留最新一条。
 */
data class ListenTogetherNotice(
    val kind: String,
    val title: String,
    val text: String,
    val atMs: Long,
)

data class ListenTogetherSessionStatus(
    val inRoom: Boolean = false,
    val roomId: String = "",
    val inviterId: String = "",
    val lastHeartbeatAtMs: Long = 0L,
    val heartbeatIntervalMs: Long = 12_000L,
    val songChangeMinIntervalMs: Long = 90_000L,
    val message: String = "",
)

/**
 * 一起听保活循环：
 * - 在房间里：按配置间隔发心跳（默认 12 秒，夹在 10~60 秒）；
 * - 正在放网易云歌曲且换歌了：立即同步一次，但两次换歌同步之间至少隔「最小间隔」（默认 90 秒）；
 * - 不在房间且打开「自动检查邀请」：每 15 秒看一次伙伴私信，发现一起听邀请卡片就通知/按开关自动进房；
 * - 心跳返回 488（对方关房）→ 清掉本地房间号并通知。
 *
 * 本地曲库的歌不会同步进网易云房间（没有网易云歌曲 id），此时心跳报 songId=0、未在播放。
 * 暂停时不会触发换歌同步；循环只读网易云播放器的状态，不会打断本地播放。
 */
internal object ListenTogetherSession {
    private const val DIR_NAME = "listen_together"
    private const val ROOM_FILE = "room.json"
    private const val NOTIFICATION_ID = 4111
    private const val INVITE_POLL_MS = 15_000L
    private const val MIN_SONG_SYNC_MS = 30_000L
    private const val MIN_HEARTBEAT_MS = 10_000L
    private const val MAX_HEARTBEAT_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var worker: Job? = null
    @Volatile
    private var lastInvitePollMs = 0L

    private val _notice = MutableStateFlow<ListenTogetherNotice?>(null)
    val notice: StateFlow<ListenTogetherNotice?> = _notice.asStateFlow()

    private val _status = MutableStateFlow(ListenTogetherSessionStatus())
    val status: StateFlow<ListenTogetherSessionStatus> = _status.asStateFlow()

    private fun roomFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), ROOM_FILE)

    fun room(context: Context): ListenTogetherRoom =
        SafeMusicFiles.readJsonOrNull(roomFile(context), ListenTogetherRoom.serializer())
            ?: ListenTogetherRoom()

    private fun writeRoom(context: Context, room: ListenTogetherRoom) {
        runCatching {
            SafeMusicFiles.writeAtomic(
                roomFile(context),
                musicJson.encodeToString(ListenTogetherRoom.serializer(), room),
                ownerOnly = true,
            )
        }
    }

    fun dismissNotice() {
        _notice.value = null
    }

    /** 幂等启动；没有配置账号时也会常驻轻量循环，配置好了自动开始工作。 */
    fun start(context: Context) {
        synchronized(lock) {
            if (worker?.isActive == true) return
            val app = context.applicationContext
            worker = scope.launch {
                try {
                    loop(app)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    pushStatus("一起听保活停了，稍后自动再试")
                }
            }
        }
    }

    private suspend fun loop(context: Context) {
        while (true) {
            try {
                val cfg = ListenTogetherStore.currentConfig(context)
                val account = NeteaseAccountStore.current(context)
                val room = room(context)
                if (room.roomId.isNotBlank()) {
                    heartbeatIfNeeded(context, cfg)
                    if (room(context).roomId.isNotBlank()) {
                        syncSongIfNeeded(context, cfg)
                    }
                } else if (cfg.watchInvites && account.canReadPrivate) {
                    val now = System.currentTimeMillis()
                    if (now - lastInvitePollMs >= INVITE_POLL_MS) {
                        lastInvitePollMs = now
                        pollInvites(context, cfg, account)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pushStatus("一起听保活遇到点问题，稍后自动再试")
            }
            delay(1_000L)
        }
    }

    private suspend fun heartbeatIfNeeded(context: Context, cfg: ListenTogetherConfig) {
        val room = room(context)
        if (room.roomId.isBlank()) return
        val interval = cfg.heartbeatIntervalMs.coerceIn(MIN_HEARTBEAT_MS, MAX_HEARTBEAT_MS)
        val now = System.currentTimeMillis()
        if (now - room.lastHeartbeatMs < interval) return
        writeRoom(context, room.copy(lastHeartbeatMs = now))

        val songId = NeteasePlayer.playingId.value
        val playing = songId != null
        val result = NeteaseClient.heartbeat(
            context = context,
            roomId = room.roomId,
            songId = songId ?: "0",
            playStatus = playing,
            progressMs = if (playing) NeteasePlayer.currentPositionMs() else 0L,
        )
        result.onSuccess {
            _status.value = ListenTogetherSessionStatus(
                inRoom = true,
                roomId = room.roomId,
                inviterId = room.inviterId,
                lastHeartbeatAtMs = now,
                heartbeatIntervalMs = interval,
                songChangeMinIntervalMs = cfg.songChangeMinIntervalMs.coerceAtLeast(MIN_SONG_SYNC_MS),
                message = if (playing) "正在一起听（心跳正常）" else "在房间里（心跳正常，当前没在放网易云歌曲）",
            )
        }.onFailure { error ->
            handleFailure(context, error)
        }
    }

    private suspend fun syncSongIfNeeded(context: Context, cfg: ListenTogetherConfig) {
        val room = room(context)
        if (room.roomId.isBlank()) return
        val songId = NeteasePlayer.playingId.value ?: return
        if (songId == room.lastSyncedSongId) return
        val interval = cfg.songChangeMinIntervalMs.coerceAtLeast(MIN_SONG_SYNC_MS)
        val now = System.currentTimeMillis()
        if (now - room.lastSongSyncMs < interval) return
        writeRoom(context, room.copy(lastSongSyncMs = now, lastSyncedSongId = songId))
        val result = NeteaseClient.heartbeat(
            context = context,
            roomId = room.roomId,
            songId = songId,
            playStatus = true,
            progressMs = NeteasePlayer.currentPositionMs(),
        )
        result.onFailure { error ->
            handleFailure(context, error)
        }
    }

    private suspend fun pollInvites(
        context: Context,
        cfg: ListenTogetherConfig,
        account: NeteaseAccountConfig,
    ) {
        val result = NeteaseClient.privateMessages(context, account.partnerUid, 8)
        result.onSuccess { messages ->
            val room = room(context)
            val fresh = messages.mapNotNull { message ->
                val invite = message.invite ?: return@mapNotNull null
                if (message.id.isBlank() || message.id in room.seenInviteIds) {
                    return@mapNotNull null
                }
                message to invite
            }
            if (fresh.isEmpty()) return@onSuccess
            val seen = (room.seenInviteIds + fresh.map { it.first.id }).distinct().takeLast(50)
            writeRoom(context, room.copy(seenInviteIds = seen))
            val (_, invite) = fresh.last()
            if (invite.inviterId != account.partnerUid) {
                notify(
                    context,
                    kind = "invite",
                    title = "收到一起听邀请",
                    text = "邀请人不是已设置的伙伴，没有自动接受。房间 ${invite.roomId}",
                    system = true,
                )
                return@onSuccess
            }
            if (cfg.autoAcceptInvites) {
                if (room.roomId.isBlank()) {
                    accept(context, invite)
                }
            } else {
                notify(
                    context,
                    kind = "invite",
                    title = "收到一起听邀请",
                    text = "TA 邀请你一起听歌（房间 ${invite.roomId}）。在音乐页或让 AI 确认后就能进房间",
                    system = true,
                )
            }
        }.onFailure { error ->
            pushStatus("检查一起听邀请失败：${friendly(error)}")
        }
    }

    /**
     * 接受一起听邀请。会先确认邀请人就是设置里的伙伴 UID；成功后开始心跳。
     * 这是写操作，是否执行由工具层（审批 + confirm）或界面/自动进房开关决定。
     */
    suspend fun accept(context: Context, invite: ListenTogetherInvite): Result<Unit> {
        val app = context.applicationContext
        val account = NeteaseAccountStore.current(app)
        if (!account.canReadPrivate) {
            return Result.failure(
                NeteaseApiException(-1, "要先在音乐页「一起听歌」里填好网易云 API 地址、Cookie、UID 和伙伴 UID"),
            )
        }
        if (invite.inviterId != account.partnerUid) {
            return Result.failure(NeteaseApiException(-1, "这个邀请不是已设置的伙伴发来的，没有接受"))
        }
        val existing = room(app)
        if (existing.roomId == invite.roomId) {
            start(app)
            return Result.success(Unit)
        }
        val result = NeteaseClient.acceptListenTogether(app, invite.roomId, invite.inviterId)
        result.onSuccess {
            writeRoom(
                app,
                existing.copy(
                    roomId = invite.roomId,
                    inviterId = invite.inviterId,
                    acceptedAtMs = System.currentTimeMillis(),
                    lastHeartbeatMs = 0L,
                    lastSongSyncMs = 0L,
                    lastSyncedSongId = "",
                ),
            )
            notify(
                app,
                kind = "invite",
                title = "已进入一起听",
                text = "房间 ${invite.roomId}，会自动保持心跳；对方关房后会提醒你",
                system = false,
            )
            pushStatus("已进入一起听房间，正在保活")
            start(app)
        }.onFailure { error ->
            notify(app, kind = "error", title = "没能进入一起听房间", text = friendly(error), system = false)
        }
        return result
    }

    /** 手动退出一起听：清本地房间号，心跳随之停止。 */
    fun leave(context: Context) {
        endRoom(context, "已退出一起听", "心跳已经停了，本地房间号也清掉了")
    }

    private fun endRoom(context: Context, title: String, text: String) {
        val app = context.applicationContext
        val current = room(app)
        writeRoom(
            app,
            current.copy(
                roomId = "",
                inviterId = "",
                acceptedAtMs = 0L,
                lastHeartbeatMs = 0L,
                lastSongSyncMs = 0L,
                lastSyncedSongId = "",
            ),
        )
        _status.value = _status.value.copy(
            inRoom = false,
            roomId = "",
            inviterId = "",
            lastHeartbeatAtMs = 0L,
            message = "$title：$text",
        )
        notify(app, kind = "end", title = title, text = text, system = true)
    }

    private suspend fun handleFailure(context: Context, error: Throwable) {
        if (error is NeteaseApiException && error.code == 488) {
            endRoom(context, "一起听已结束", "对方把房间关了（488）")
        } else {
            pushStatus("心跳没成功，稍后自动重试：${friendly(error)}")
        }
    }

    private fun friendly(error: Throwable): String =
        if (error is NeteaseApiException && error.message.isNotBlank()) {
            error.message
        } else {
            "可能没网或网易云登录失效"
        }

    /** 给工具/界面的一份状态快照，房间信息以磁盘为准（防止冷启动后状态滞后）。 */
    fun snapshot(context: Context): ListenTogetherSessionStatus {
        val room = room(context)
        return _status.value.copy(
            inRoom = room.roomId.isNotBlank(),
            roomId = room.roomId,
            inviterId = room.inviterId,
            lastHeartbeatAtMs = room.lastHeartbeatMs,
        )
    }

    private fun pushStatus(message: String) {
        _status.value = _status.value.copy(message = message)
    }

    private fun notify(context: Context, kind: String, title: String, text: String, system: Boolean) {
        val app = context.applicationContext
        _notice.value = ListenTogetherNotice(
            kind = kind,
            title = title,
            text = text,
            atMs = System.currentTimeMillis(),
        )
        if (!system) return
        runCatching {
            val manager = NotificationManagerCompat.from(app)
            if (!manager.areNotificationsEnabled()) return@runCatching
            val notification = NotificationCompat.Builder(app, HEARTBEAT_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .build()
            manager.notify(NOTIFICATION_ID, notification)
        }
    }
}
