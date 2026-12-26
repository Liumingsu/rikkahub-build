package me.rerere.rikkahub.ui.pages.netease

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Pause
import me.rerere.hugeicons.stroke.PauseCircle
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.music.NeteaseAccountStore
import me.rerere.rikkahub.data.netease.NeteaseClient
import me.rerere.rikkahub.data.netease.NeteasePlayer
import me.rerere.rikkahub.data.netease.NeteasePlaylist
import me.rerere.rikkahub.data.netease.NeteaseSong
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeteasePage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navController = LocalNavController.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val account by remember(context) {
        NeteaseAccountStore.current(context)
        NeteaseAccountStore.config
    }.collectAsState()

    var keyword by remember { mutableStateOf("") }
    var songs by remember { mutableStateOf<List<NeteaseSong>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<NeteasePlaylist>>(emptyList()) }
    var message by remember { mutableStateOf("搜一首试试") }
    var busy by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<NeteaseSong?>(null) }
    var lyrics by remember { mutableStateOf<String?>(null) }
    var lyricsError by remember { mutableStateOf<String?>(null) }
    val playingId by NeteasePlayer.playingId.collectAsState()
    val playNote by NeteasePlayer.message.collectAsState()
    val currentSong by NeteasePlayer.currentSong.collectAsState()
    var openPlaylist by remember { mutableStateOf<NeteasePlaylist?>(null) }
    var plSongs by remember { mutableStateOf<List<NeteaseSong>>(emptyList()) }
    var plLoading by remember { mutableStateOf(false) }

    fun loadPlaylists() {
        scope.launch {
            NeteaseClient.playlists().onSuccess { playlists = it }
        }
    }

    fun openSong(song: NeteaseSong) {
        opened = song
        lyrics = null
        lyricsError = null
        scope.launch {
            NeteaseClient.lyrics(song.id)
                .onSuccess { lyrics = it }
                .onFailure {
                    lyricsError = it.message?.takeIf { text -> text.isNotBlank() } ?: "歌词没拿到"
                }
        }
    }

    LaunchedEffect(Unit) { loadPlaylists() }

    fun doSearch() {
        val q = keyword.trim()
        if (q.isEmpty()) return
        busy = true
        message = "在找……"
        scope.launch {
            NeteaseClient.search(q).onSuccess {
                songs = it
                message = if (it.isEmpty()) "没找到" else "找到 ${it.size} 首"
            }.onFailure {
                message = it.message ?: "搜不了"
            }
            busy = false
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("网易云") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("歌名、歌手、歌词") },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                    )
                    IconButton(onClick = { doSearch() }, enabled = !busy) {
                        Icon(HugeIcons.Search01, contentDescription = "搜")
                    }
                }
            }

            if (!account.isConfigured) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "还没配置网易云 API 和 Cookie，只能试听少数免费歌。去「音乐 → 一起听歌」填地址和 Cookie 才能正常听。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = { navController.navigate(Screen.Music) }) {
                                    Text(
                                        text = "去音乐页填",
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    playNote ?: message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (playNote != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 迷你播放条：正在试听的歌，不在眼前也能看到、点开看歌词
            currentSong?.let { playing ->
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            NeteaseEqBars(
                                active = true,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "正在听 · 网易云",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = playing.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { openSong(playing) }) { Text("看歌词") }
                        }
                    }
                }
            }

            if (songs.isNotEmpty()) {
                item {
                    CardGroup(title = { Text("搜到的") }) {
                        songs.forEach { song ->
                            val isCurrent = playingId == song.id
                            item(
                                onClick = { openSong(song) },
                                leadingContent = {
                                    if (isCurrent) {
                                        NeteaseEqBars(
                                            active = true,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    } else {
                                        Icon(HugeIcons.MusicNote03, contentDescription = null)
                                    }
                                },
                                headlineContent = {
                                    Text(
                                        song.name,
                                        color = if (isCurrent) MaterialTheme.colorScheme.primary
                                        else Color.Unspecified,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        buildString {
                                            append(song.artists)
                                            if (song.album.isNotBlank()) append(" · ").append(song.album)
                                            durationText(song.durationMs).takeIf { it.isNotBlank() }
                                                ?.let { append(" · ").append(it) }
                                        }
                                    )
                                },
                                trailingContent = {
                                    IconButton(onClick = {
                                        scope.launch { NeteasePlayer.toggle(context, song) }
                                    }) {
                                        Icon(
                                            if (isCurrent) HugeIcons.PauseCircle
                                            else HugeIcons.PlayCircle,
                                            contentDescription = "放",
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text("我的歌单 · ${playlists.size} 个") }) {
                    if (playlists.isEmpty()) {
                        item(
                            headlineContent = { Text("还没读到") },
                            supportingContent = { Text("点了下面那个可以重试") },
                        )
                    } else {
                        playlists.forEach { p ->
                            item(
                                onClick = {
                                    openPlaylist = p
                                    plSongs = emptyList()
                                    plLoading = true
                                    scope.launch {
                                        NeteaseClient.playlistTracks(p.id).onSuccess {
                                            plSongs = it
                                        }.onFailure {
                                            message = it.message ?: "这张歌单读不出来"
                                        }
                                        plLoading = false
                                    }
                                },
                                leadingContent = {
                                    Icon(HugeIcons.MusicNote03, contentDescription = null)
                                },
                                headlineContent = { Text(p.name) },
                                supportingContent = { Text("${p.trackCount} 首") },
                            )
                        }
                    }
                }
            }

            item {
                CardGroup {
                    item(
                        onClick = { loadPlaylists() },
                        headlineContent = { Text("重新读一次歌单") },
                    )
                    item(
                        headlineContent = { Text("点歌单能直接看曲目") },
                        supportingContent = {
                            Text("少数免费曲能试听；多数会员/版权曲要先在音乐页「一起听歌」填好网易云 API 和 Cookie")
                        },
                    )
                }
            }
        }
    }

    openPlaylist?.let { p ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var togglingSongId by remember(p.id) { mutableStateOf<String?>(null) }
        ModalBottomSheet(onDismissRequest = { openPlaylist = null }, sheetState = sheetState) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleMediumEmphasized)
                        Text(
                            if (plLoading) "正在读……" else "${plSongs.size} / ${p.trackCount} 首",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = { openUrl(context, p.pageUrl) }) { Text("网易云") }
                }

                if (togglingSongId != null) {
                    Text(
                        text = "正在找播放地址…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    val note = playNote
                    if (note != null) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                if (!plLoading && plSongs.isEmpty()) {
                    Text("这张歌单没读到曲目，可能是空的或者只有会员曲。")
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(plSongs.size) { index ->
                        val song = plSongs[index]
                        val isCurrent = playingId == song.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer
                                    else Color.Transparent,
                                    shape = RoundedCornerShape(16.dp),
                                )
                                .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (isCurrent) {
                                NeteaseEqBars(
                                    active = true,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Text(
                                    text = (index + 1).toString().padStart(2, '0'),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary
                                    else Color.Unspecified,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = song.artists + " · " + durationText(song.durationMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (togglingSongId == null) {
                                        scope.launch {
                                            togglingSongId = song.id
                                            try {
                                                NeteasePlayer.toggle(context, song)
                                            } finally {
                                                togglingSongId = null
                                            }
                                        }
                                    }
                                },
                                enabled = togglingSongId == null,
                            ) {
                                Icon(
                                    if (isCurrent) HugeIcons.PauseCircle
                                    else HugeIcons.PlayCircle,
                                    contentDescription = "放",
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    opened?.let { song ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val isPlayingNow = playingId == song.id
        var toggling by remember(song.id) { mutableStateOf(false) }
        var positionMs by remember(song.id) { mutableStateOf(0L) }
        LaunchedEffect(song.id, isPlayingNow) {
            positionMs = NeteasePlayer.currentPositionMs()
            while (isPlayingNow) {
                delay(500)
                positionMs = NeteasePlayer.currentPositionMs()
            }
        }
        val lyricLines = remember(lyrics) { parseLyrics(lyrics.orEmpty()) }
        val totalMs = song.durationMs.coerceAtLeast(0L)
        val progress = if (totalMs > 0L) {
            (positionMs.toFloat() / totalMs).coerceIn(0f, 1f)
        } else 0f
        val currentLyric = if (isPlayingNow) {
            lyricLines.indexOfLast { it.timeMs != null && it.timeMs <= positionMs }
        } else -1

        ModalBottomSheet(
            onDismissRequest = { opened = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                MaterialTheme.colorScheme.surface,
                            ),
                        ),
                    ),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 头顶：唱片 + 歌名/歌手，像一张正在转的唱片卡片
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        NeteaseVinylDisc(playing = isPlayingNow, size = 64.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.name,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(song.artists)
                                    if (song.album.isNotBlank()) append(" · ").append(song.album)
                                    if (song.durationMs > 0L) append(" · ").append(durationText(song.durationMs))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { opened = null }) { Text("收起") }
                    }

                    if (totalMs > 0L) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .background(
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                        shape = CircleShape,
                                    ),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(progress)
                                        .height(4.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = CircleShape,
                                        ),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = neteaseElapsed(positionMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = neteaseElapsed(totalMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    // 歌词：一行一行躺好，正在唱的那行亮起来并跟着走
                    Text("歌词", style = MaterialTheme.typography.labelLarge)
                    when {
                        lyrics == null && lyricsError != null -> Text(
                            text = "歌词没拿到：$lyricsError",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        lyrics == null -> Text(
                            text = "歌词还在路上…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        lyricLines.isEmpty() -> Text(
                            text = "这首歌没有歌词，或者是纯音乐",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> {
                            val lyricState = rememberLazyListState()
                            LaunchedEffect(currentLyric, lyricLines.size) {
                                if (currentLyric >= 0) {
                                    lyricState.animateScrollToItem((currentLyric - 1).coerceAtLeast(0))
                                }
                            }
                            LazyColumn(
                                state = lyricState,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(lyricLines.size) { index ->
                                    val line = lyricLines[index]
                                    val active = index == currentLyric
                                    Text(
                                        text = line.text,
                                        style = if (active) MaterialTheme.typography.titleMediumEmphasized
                                        else MaterialTheme.typography.bodyMedium,
                                        color = if (active) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }

                    // 主按钮：大圆钮，试听/停止
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                if (!toggling) {
                                    scope.launch {
                                        toggling = true
                                        try {
                                            NeteasePlayer.toggle(context, song)
                                        } finally {
                                            toggling = false
                                        }
                                    }
                                }
                            },
                            enabled = !toggling,
                            modifier = Modifier
                                .size(60.dp)
                                .background(
                                    color = if (toggling) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    shape = CircleShape,
                                ),
                        ) {
                            Icon(
                                imageVector = if (isPlayingNow) HugeIcons.Pause else HugeIcons.Play,
                                contentDescription = if (isPlayingNow) "停止试听" else "试听",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    val note = playNote
                    when {
                        toggling -> Text(
                            text = "正在找播放地址…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                        note != null -> Text(
                            text = note,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                        else -> Text(
                            text = if (isPlayingNow) "正在放（网易云试听）" else "点一下试听；多数会员/版权曲要先在音乐页「一起听歌」配好网易云 API 和 Cookie",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        TextButton(onClick = { openUrl(context, song.pageUrl) }) { Text("在网易云里打开") }
                    }
                }
            }
        }
    }
}

/** 一首歌的歌词行；timeMs 为空表示纯文本歌词（不带时间轴）。 */
private data class LyricLine(val timeMs: Long?, val text: String)

private val lyricTimeTag = Regex("""\[(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?\]""")

/**
 * 把 LRC 歌词拆成逐行：认 [mm:ss]、[mm:ss.xx]、[mm:ss:xx] 这些常见写法，
 * 没带时间轴的纯文本歌词原样逐行保留；[ar:..] 这类标签丢掉。
 */
private fun parseLyrics(raw: String): List<LyricLine> {
    if (raw.isBlank()) return emptyList()
    val timed = mutableListOf<LyricLine>()
    val plain = mutableListOf<LyricLine>()
    raw.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach
        val tags = lyricTimeTag.findAll(line).toList()
        if (tags.isEmpty()) {
            val isMeta = line.startsWith("[") && line.endsWith("]") && line.contains(":")
            if (!isMeta) plain += LyricLine(null, line)
            return@forEach
        }
        val content = lyricTimeTag.replace(line, "").trim()
        if (content.isEmpty()) return@forEach
        tags.forEach { match ->
            val minutes = match.groupValues[1].toLongOrNull() ?: 0L
            val seconds = match.groupValues[2].toLongOrNull() ?: 0L
            val fraction = match.groupValues[3]
            val millis = when (fraction.length) {
                1 -> (fraction.toLongOrNull() ?: 0L) * 100L
                2 -> (fraction.toLongOrNull() ?: 0L) * 10L
                3 -> fraction.toLongOrNull() ?: 0L
                else -> 0L
            }
            timed += LyricLine(minutes * 60_000L + seconds * 1_000L + millis, content)
        }
    }
    return if (timed.isNotEmpty()) timed.sortedBy { it.timeMs ?: 0L } else plain
}

@Composable
private fun NeteaseVinylDisc(playing: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "netease-vinyl")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "netease-vinyl-angle",
    )
    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = if (playing) angle else 0f }
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.inverseSurface,
                        MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.82f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size * 0.44f)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.MusicNote03,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(size * 0.24f),
            )
        }
    }
}

@Composable
private fun NeteaseEqBars(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "netease-eq")
    val h1 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "netease-eq-1",
    )
    val h2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse),
        label = "netease-eq-2",
    )
    val h3 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(380), RepeatMode.Reverse),
        label = "netease-eq-3",
    )
    val bars = if (active) listOf(h1, h2, h3) else listOf(0.35f, 0.6f, 0.35f)
    Row(
        modifier = Modifier.size(width = 18.dp, height = 18.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        bars.forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight(fraction)
                    .background(color, RoundedCornerShape(2.dp)),
            )
        }
    }
}

private fun durationText(ms: Long): String {
    if (ms <= 0) return ""
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

/** 试听进度从 0 开始也要显示 0:00。 */
private fun neteaseElapsed(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

private fun openUrl(context: android.content.Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
