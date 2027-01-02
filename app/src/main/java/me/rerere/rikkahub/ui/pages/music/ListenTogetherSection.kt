package me.rerere.rikkahub.ui.pages.music

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert01
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.rikkahub.data.music.ListenTogetherSession
import me.rerere.rikkahub.data.music.ListenTogetherSessionStatus
import me.rerere.rikkahub.data.music.ListenTogetherStore
import me.rerere.rikkahub.data.music.MusicPlayer
import me.rerere.rikkahub.data.music.MusicRecommendations
import me.rerere.rikkahub.data.music.NeteaseAccountStore
import me.rerere.rikkahub.data.music.Track
import me.rerere.rikkahub.data.netease.NeteasePlayer
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 音乐页里的「一起听歌」设置区：开关 + 网易云账号（只存本机）+ 今日歌单。
 * 放在 MusicPage 的 LazyColumn 里一个 item 中。
 */
@Composable
fun ListenTogetherSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by ListenTogetherStore.config.collectAsState()
    val account by NeteaseAccountStore.config.collectAsState()
    val notice by ListenTogetherSession.notice.collectAsState()
    val status by ListenTogetherSession.status.collectAsState()
    val localNow by MusicPlayer.nowPlaying.collectAsState()
    val localPlaying by MusicPlayer.isPlaying.collectAsState()
    val neteaseNow by NeteasePlayer.currentSong.collectAsState()
    val neteasePlayingId by NeteasePlayer.playingId.collectAsState()

    // 房间号落盘，冷启动时 status 可能还是空的；读一次磁盘快照再显示。
    var roomStatus by remember { mutableStateOf<ListenTogetherSessionStatus?>(null) }
    LaunchedEffect(status) {
        roomStatus = withContext(Dispatchers.IO) {
            ListenTogetherSession.snapshot(context)
        }
    }
    val listen = roomStatus ?: status

    var dialogText by remember { mutableStateOf<String?>(null) }
    var dailyTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    var apiBase by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var uid by remember { mutableStateOf("") }
    var partnerUid by remember { mutableStateOf("") }
    var accountMessage by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ListenTogetherStore.ensureLoaded(context)
            NeteaseAccountStore.ensureLoaded(context)
            ListenTogetherSession.start(context)
        }
    }
    LaunchedEffect(account.apiBase) { apiBase = account.apiBase }
    LaunchedEffect(account.uid) { uid = account.uid }
    LaunchedEffect(account.partnerUid) { partnerUid = account.partnerUid }

    val localTrack = localNow
    val neteaseTrack = neteaseNow
    val nowLine = when {
        localTrack != null -> buildString {
            append("本地曲库 · ").append(localTrack.title)
            if (localTrack.artist.isNotBlank()) append(" — ").append(localTrack.artist)
            append(if (localPlaying) "（正在放）" else "（停着）")
        }
        neteaseTrack != null && neteasePlayingId != null -> buildString {
            append("网易云 · ").append(neteaseTrack.name)
            if (neteaseTrack.artists.isNotBlank()) append(" — ").append(neteaseTrack.artists)
            append("（正在放）")
        }
        else -> "现在没在放歌"
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        notice?.let { current ->
            val noticeIcon = when (current.kind) {
                "error" -> HugeIcons.Alert01
                "invite" -> HugeIcons.Message01
                else -> HugeIcons.MusicNote03
            }
            val noticeLabel = when (current.kind) {
                "invite" -> "收到邀请"
                "error" -> "出了点状况"
                "end" -> "房间结束"
                else -> "提醒"
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = noticeIcon,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = noticeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(text = current.title, style = MaterialTheme.typography.titleSmallEmphasized)
                    Text(text = current.text, style = MaterialTheme.typography.bodyMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        MoonlightTextButtonCompat(onClick = { ListenTogetherSession.dismissNotice() }) {
                            Text("知道了")
                        }
                    }
                }
            }
        }

        // 一起听状态 + 「此刻在听」预览：把 AI 那边会看到的音乐状态摆到明面上
        TogetherStatusCard(
            inRoom = listen.inRoom,
            roomId = listen.roomId,
            inviterId = listen.inviterId,
            lastHeartbeatAtMs = listen.lastHeartbeatAtMs,
            heartbeatIntervalMs = listen.heartbeatIntervalMs,
            message = listen.message,
            enabled = config.enabled,
            nowLine = nowLine,
        )

        CardGroup(title = { Text("一起听歌") }) {
            switchItem(
                checked = config.enabled,
                onCheckedChange = { checked ->
                    scope.launch(Dispatchers.IO) { ListenTogetherStore.setEnabled(context, checked) }
                },
                headlineContent = { Text("让 AI 知道此刻在听") },
                supportingContent = { Text("把正在放的歌和进度作为聊天背景，只临时使用、不保存") },
            )
            switchItem(
                checked = config.remoteEnabled,
                onCheckedChange = { checked ->
                    scope.launch(Dispatchers.IO) { ListenTogetherStore.setRemoteEnabled(context, checked) }
                },
                headlineContent = { Text("允许访问网易云") },
                supportingContent = { Text("搜歌、歌单、歌词、评论和私信；没网或没登录时会提示，不影响本地曲库") },
            )
            switchItem(
                checked = config.watchInvites,
                onCheckedChange = { checked ->
                    scope.launch(Dispatchers.IO) { ListenTogetherStore.setWatchInvites(context, checked) }
                },
                headlineContent = { Text("自动检查一起听邀请") },
                supportingContent = { Text("需要先填好伙伴 UID 和 Cookie；定时看伙伴私信里的邀请卡片，默认不开") },
            )
            switchItem(
                checked = config.autoAcceptInvites,
                onCheckedChange = { checked ->
                    scope.launch(Dispatchers.IO) { ListenTogetherStore.setAutoAcceptInvites(context, checked) }
                },
                headlineContent = { Text("收到邀请自动进房") },
                supportingContent = { Text("只接受已设置的伙伴 UID 发来的邀请；默认关闭，打开后自动同意并开始心跳") },
            )
            switchItem(
                checked = config.allowRemoteWrites,
                onCheckedChange = { checked ->
                    scope.launch(Dispatchers.IO) { ListenTogetherStore.setAllowRemoteWrites(context, checked) }
                },
                headlineContent = { Text("允许 AI 修改网易云") },
                supportingContent = { Text("改歌单、发评论；默认关闭，每次执行前仍会弹确认") },
            )
            formItem(
                headlineContent = { Text("网易云账号（只存本机）") },
                supportingContent = {
                    Text("填本机或局域网里的网易云 API 服务地址和 Cookie；Cookie 只存本机私有文件、不写进日志。只留空 Cookie 时不改已保存的值")
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoonlightOutlinedTextField(
                        value = apiBase,
                        onValueChange = { apiBase = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API 地址（如 http://192.168.1.10:3001）") },
                    )
                    MoonlightOutlinedTextField(
                        value = cookie,
                        onValueChange = { cookie = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = {
                            Text(
                                if (account.cookie.isBlank()) "网易云 Cookie（MUSIC_U=...）"
                                else "网易云 Cookie（已保存，留空不改）",
                            )
                        },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    MoonlightOutlinedTextField(
                        value = uid,
                        onValueChange = { uid = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("我的网易云 UID") },
                    )
                    MoonlightOutlinedTextField(
                        value = partnerUid,
                        onValueChange = { partnerUid = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("伙伴 UID（一起听邀请 / 私信读取对象）") },
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        MoonlightTextButtonCompat(
                            onClick = {
                                val base = NeteaseAccountStore.normalizeApiBase(apiBase)
                                if (base == null) {
                                    accountMessage = "API 地址要以 http:// 或 https:// 开头"
                                    return@MoonlightTextButtonCompat
                                }
                                accountMessage = ""
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        NeteaseAccountStore.update(context) { old ->
                                            old.copy(
                                                apiBase = base,
                                                cookie = cookie.trim().ifBlank { old.cookie },
                                                uid = uid.trim(),
                                                partnerUid = partnerUid.trim(),
                                            )
                                        }
                                    }
                                    if (result.isSuccess) {
                                        cookie = ""
                                        accountMessage = "已保存在本机（仅本人可读，不写日志）"
                                    } else {
                                        accountMessage = result.exceptionOrNull()?.message
                                            ?.takeIf { it.isNotBlank() }
                                            ?: "保存失败，请稍后再试"
                                    }
                                }
                            },
                        ) {
                            Text("保存账号")
                        }
                        MoonlightTextButtonCompat(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        NeteaseAccountStore.clearCookie(context)
                                    }
                                    cookie = ""
                                    accountMessage = "已清除本机保存的 Cookie"
                                }
                            },
                        ) {
                            Text("清除 Cookie")
                        }
                    }
                    if (accountMessage.isNotBlank()) {
                        Text(
                            text = accountMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item(
                onClick = {
                    if (!loading) {
                        loading = true
                        scope.launch {
                            val result = runCatching {
                                withContext(Dispatchers.IO) {
                                    val playlist = MusicRecommendations.dailyPlaylist(context)
                                    playlist to MusicRecommendations.formatDaily(playlist)
                                }
                            }
                            result.onSuccess { (playlist, text) ->
                                dialogText = text
                                dailyTracks = playlist.tracks
                            }.onFailure {
                                dialogText = "今天没挑出歌，稍后再试一次吧"
                                dailyTracks = emptyList()
                            }
                            loading = false
                        }
                    }
                },
                headlineContent = { Text(if (loading) "正在挑歌…" else "今日歌单") },
                supportingContent = {
                    Text("从收藏里挑 5~10 首：喜欢、最近常听、还没听够；每天固定一份")
                },
            )
        }
    }

    dialogText?.let { content ->
        MoonlightAlertDialog(
            onDismissRequest = {
                dialogText = null
                dailyTracks = emptyList()
            },
            confirmButton = {
                Row {
                    if (dailyTracks.isNotEmpty()) {
                        MoonlightTextButtonCompat(
                            onClick = {
                                val tracks = dailyTracks
                                dialogText = null
                                dailyTracks = emptyList()
                                scope.launch(Dispatchers.IO) {
                                    MusicPlayer.playQueue(context, tracks)
                                }
                            },
                        ) {
                            Text("播放今日歌单")
                        }
                    }
                    MoonlightTextButtonCompat(
                        onClick = {
                            dialogText = null
                            dailyTracks = emptyList()
                        },
                    ) {
                        Text("知道了")
                    }
                }
            },
            title = { Text("今日歌单") },
            text = { Text(content) },
        )
    }
}

/**
 * 一起听状态卡片：在不在房间、房间号、心跳时间，以及「此刻在听」预览。
 * 数据全部来自 ListenTogetherSession 已有的快照和 MusicPlayer/NeteasePlayer 已有的状态流。
 */
@Composable
private fun TogetherStatusCard(
    inRoom: Boolean,
    roomId: String,
    inviterId: String,
    lastHeartbeatAtMs: Long,
    heartbeatIntervalMs: Long,
    message: String,
    enabled: Boolean,
    nowLine: String,
) {
    val intervalMs = heartbeatIntervalMs.coerceAtLeast(1L)
    val heartbeatLine = when {
        !inRoom -> message.ifBlank { "还没进房；收到邀请并接受后会开始心跳" }
        lastHeartbeatAtMs <= 0L -> "在房间里，还没发过心跳，稍后会自动补上"
        else -> {
            val ageMs = System.currentTimeMillis() - lastHeartbeatAtMs
            if (ageMs > intervalMs * 3) {
                "最近一次心跳 ${togetherClock(lastHeartbeatAtMs)}，可能断网或登录失效，正在重试"
            } else {
                "最近心跳 ${togetherClock(lastHeartbeatAtMs)}，每 ${intervalMs / 1000L} 秒自动发一次"
            }
        }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TogetherPulseDot(
                    active = inRoom,
                    color = MaterialTheme.colorScheme.primary,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (inRoom) "一起听 · 在房间里" else "一起听 · 不在房间",
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                    Text(
                        text = if (inRoom) {
                            buildString {
                                append("房间 ").append(roomId)
                                if (inviterId.isNotBlank()) append(" · 发起人 ").append(inviterId)
                            }
                        } else {
                            "收到邀请并接受后，房间号会显示在这里"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .height(1.dp)
                    .background(
                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(1.dp),
                    ),
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "此刻在听",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(
                        text = if (enabled) "已对 AI 开放" else "已关闭",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = nowLine,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = if (enabled) {
                        "正在放的歌会临时给 AI 当聊天背景；暂停超过 10 分钟就不给了"
                    } else {
                        "开关关着，AI 看不到你在听什么"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.75f),
                )
            }

            Text(
                text = heartbeatLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f),
            )
            if (inRoom && message.isNotBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun TogetherPulseDot(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "together-pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1300),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "together-pulse-alpha",
    )
    Box(
        modifier = Modifier
            .padding(top = 4.dp)
            .size(10.dp)
            .background(color.copy(alpha = if (active) pulse else 0.35f), CircleShape),
    )
}

private fun togetherClock(ms: Long): String {
    return java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(ms))
}
