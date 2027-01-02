package me.rerere.rikkahub.ui.pages.music

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.rikkahub.Screen
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Pause
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.PlusSign
import me.rerere.rikkahub.data.music.MusicPlayer
import me.rerere.rikkahub.data.music.MusicStore
import me.rerere.rikkahub.data.music.Track
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.pages.asmr.AsmrContent
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilledIconButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat
import me.rerere.rikkahub.ui.components.moonlight.MoonlightModalBottomSheet
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSegmentedButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSlider
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private enum class MusicTab(val label: String) {
    MUSIC("音乐"),
    ASMR("助眠声"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navController = me.rerere.rikkahub.ui.context.LocalNavController.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var tab by remember { mutableStateOf(MusicTab.MUSIC) }
    val musicListState = rememberLazyListState()

    var state by remember { mutableStateOf(MusicStore.load(context)) }
    var message by remember { mutableStateOf("") }
    val nowPlaying by MusicPlayer.nowPlaying.collectAsState()
    val isPlaying by MusicPlayer.isPlaying.collectAsState()
    val error by MusicPlayer.lastError.collectAsState()

    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var openingPlaylist by remember { mutableStateOf<String?>(null) }
    var addingTrack by remember { mutableStateOf<Track?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun reload() {
        state = MusicStore.load(context)
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = displayName(context, uri)
            val result = withContext(Dispatchers.IO) {
                MusicStore.import(context, uri, name)
            }
            result.onSuccess {
                reload()
                message = "收进来了：${it.title}"
            }.onFailure {
                message = it.message ?: "导入失败"
            }
        }
    }

    val tracks = state.tracks
    val playlists = state.playlists

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            Column {
                LargeFlexibleTopAppBar(
                    title = { Text(tab.label) },
                    navigationIcon = { BackButton() },
                    scrollBehavior = scrollBehavior,
                    colors = MoonlightTopBarColors,
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
                ) {
                    MusicTab.entries.forEachIndexed { index, item ->
                        MoonlightSegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index, MusicTab.entries.size),
                            selected = tab == item,
                            onClick = { tab = item },
                        ) {
                            Text(item.label)
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (tab == MusicTab.MUSIC) {
                MoonlightExtendedFAB(
                    onClick = { picker.launch(arrayOf("audio/*")) },
                ) {
                    Text("导入歌曲")
                }
            }
        },
        containerColor = Color.Transparent,
    ) { padding ->
        if (tab == MusicTab.ASMR) {
            AsmrContent(
                modifier = Modifier.fillMaxSize().padding(padding),
            )
        } else {
            LazyColumn(
                state = musicListState,
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (message.isNotBlank()) {
                    item {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (error != null) {
                    item {
                        Text(
                            error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                // 播放器：一张唱片卡片，播放/暂停、上一首/下一首、进度都集中在这里
                if (nowPlaying != null) {
                    item {
                        val current = nowPlaying
                        if (current != null) {
                            NowPlayingCard(
                                track = current,
                                isPlaying = isPlaying,
                                onToggle = { MusicPlayer.toggle(context) },
                                onPrevious = { MusicPlayer.previous(context) },
                                onNext = { MusicPlayer.next(context) },
                            )
                        }
                    }
                } else if (tracks.isNotEmpty()) {
                    item {
                        NowPlayingIdleCard()
                    }
                }

                // 网易云
                item {
                    CardGroup(title = { Text("网易云") }) {
                        item(
                            onClick = { navController.navigate(Screen.Netease) },
                            leadingContent = { Icon(HugeIcons.MusicNote03, contentDescription = null) },
                            headlineContent = { Text("搜歌、看歌词、翻歌单") },
                            supportingContent = { Text("歌单和收藏都在云上，这里能搜能看") },
                            trailingContent = {
                                Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                        )
                    }
                }

                // 一起听歌
                item {
                    ListenTogetherSection()
                }

                // 歌单
                item {
                    CardGroup(title = { Text("歌单 · ${playlists.size} 个") }) {
                        item(
                            onClick = {
                                newName = ""
                                creating = true
                            },
                            leadingContent = { Icon(HugeIcons.Add01, contentDescription = null) },
                            headlineContent = { Text("新建歌单") },
                        )
                        playlists.keys.sorted().forEach { name ->
                            val count = playlists[name]?.size ?: 0
                            item(
                                onClick = { openingPlaylist = name },
                                leadingContent = { Icon(HugeIcons.MusicNote03, contentDescription = null) },
                                headlineContent = { Text(name) },
                                supportingContent = { Text("$count 首") },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        MoonlightTextButtonCompat(onClick = {
                                            renameText = name
                                            renaming = name
                                        }) { Text("改名") }
                                        MoonlightIconButtonCompat(onClick = {
                                            MusicStore.deletePlaylist(context, name)
                                            reload()
                                            message = "删掉了歌单「$name」，歌还在曲库里"
                                        }) {
                                            Icon(HugeIcons.Delete01, contentDescription = "删掉歌单")
                                        }
                                    }
                                },
                            )
                        }
                    }
                }

                if (tracks.isEmpty()) {
                    item {
                        CardGroup {
                            item(
                                headlineContent = { Text("曲库是空的") },
                                supportingContent = { Text("支持 mp3、m4a、flac、ogg、wav") },
                            )
                        }
                    }
                } else {
                    item {
                        CardGroup(title = { Text("曲库 · ${tracks.size} 首") }) {
                            tracks.forEach { track ->
                                val currentTrack = nowPlaying?.id == track.id
                                item(
                                    onClick = { MusicPlayer.play(context, track) },
                                    leadingContent = {
                                        if (currentTrack) {
                                            MusicEqBars(
                                                active = isPlaying,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        } else {
                                            Icon(HugeIcons.MusicNote03, contentDescription = null)
                                        }
                                    },
                                    headlineContent = {
                                        Text(
                                            track.title,
                                            color = if (currentTrack) MaterialTheme.colorScheme.primary
                                            else Color.Unspecified,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            buildString {
                                                if (track.artist.isNotBlank()) append(track.artist).append(" · ")
                                                append(durationText(track.durationMs).ifBlank { "时长未知" })
                                            }
                                        )
                                    },
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            MoonlightIconButtonCompat(onClick = { addingTrack = track }) {
                                                Icon(HugeIcons.PlusSign, contentDescription = "加入歌单")
                                            }
                                            MoonlightIconButtonCompat(onClick = {
                                                MusicStore.remove(context, track.id)
                                                reload()
                                            }) {
                                                Icon(HugeIcons.Delete01, contentDescription = "删掉")
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 新建歌单
    if (creating) {
        MoonlightAlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新建歌单") },
            text = {
                MoonlightOutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("名字") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        val ok = MusicStore.createPlaylist(context, newName)
                        creating = false
                        reload()
                        message = if (ok) "建好了：${newName.trim()}" else "这个名字有了，或者名字是空的"
                    },
                    enabled = newName.isNotBlank(),
                ) { Text("建") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { creating = false }) { Text("算了") } },
        )
    }

    // 改名
    renaming?.let { from ->
        MoonlightAlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("给「$from」改名") },
            text = {
                MoonlightOutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("新名字") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        val ok = MusicStore.renamePlaylist(context, from, renameText)
                        renaming = null
                        reload()
                        message = if (ok) "改好了" else "这个名字有了，或者没变"
                    },
                    enabled = renameText.isNotBlank(),
                ) { Text("改") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { renaming = null }) { Text("算了") } },
        )
    }

    // 把歌加进歌单
    addingTrack?.let { track ->
        val names = playlists.keys.sorted()
        MoonlightAlertDialog(
            onDismissRequest = { addingTrack = null },
            title = { Text("把「${track.title}」放进") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (names.isEmpty()) {
                        Text("还没有歌单，先建一个")
                    } else {
                        names.forEach { name ->
                            MoonlightTextButtonCompat(
                                onClick = {
                                    MusicStore.addToPlaylist(context, name, track.id)
                                    addingTrack = null
                                    reload()
                                    message = "放进「$name」了"
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(name, modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    addingTrack = null
                    newName = ""
                    creating = true
                }) { Text("新建一个") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { addingTrack = null }) { Text("算了") } },
        )
    }

    // 打开一个歌单
    openingPlaylist?.let { name ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val list = MusicStore.tracksOf(context, name)
        MoonlightModalBottomSheet(
            onDismissRequest = { openingPlaylist = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleMediumEmphasized)
                        Text("${list.size} 首 · 点一首就从它开始放", style = MaterialTheme.typography.bodySmall)
                    }
                    MoonlightTextButtonCompat(
                        onClick = {
                            MusicPlayer.playQueue(context, list)
                            openingPlaylist = null
                        },
                        enabled = list.isNotEmpty(),
                    ) { Text("播放全部") }
                }

                if (list.isEmpty()) {
                    Text("这个歌单还是空的。去曲库里点歌右边的 ＋ 加进来。")
                } else {
                    list.forEachIndexed { index, track ->
                        val currentTrack = nowPlaying?.id == track.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    color = if (currentTrack) MaterialTheme.colorScheme.secondaryContainer
                                    else Color.Transparent,
                                    shape = RoundedCornerShape(16.dp),
                                )
                                .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (currentTrack) {
                                MusicEqBars(
                                    active = isPlaying,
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
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (currentTrack) MaterialTheme.colorScheme.primary
                                    else Color.Unspecified,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = buildString {
                                        if (track.artist.isNotBlank()) append(track.artist).append(" · ")
                                        append(durationText(track.durationMs).ifBlank { "时长未知" })
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            MoonlightTextButtonCompat(onClick = {
                                MusicPlayer.playQueue(context, list, track)
                                openingPlaylist = null
                            }) { Text("放") }
                            MoonlightIconButtonCompat(onClick = {
                                MusicStore.removeFromPlaylist(context, name, track.id)
                                reload()
                            }) {
                                Icon(
                                    HugeIcons.Delete01,
                                    contentDescription = "从歌单移除",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「正在放」卡片：唱片会跟着播放转，进度可拖，播放/切歌都在手边。
 * 只读 MusicPlayer 已有的播放状态并调用已有的播放/切歌/拖动接口。
 */
@Composable
private fun NowPlayingCard(
    track: Track,
    isPlaying: Boolean,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    val durationMs = track.durationMs.coerceAtLeast(0L)
    var positionMs by remember(track.id) { mutableStateOf(0L) }
    var dragRatio by remember(track.id) { mutableStateOf<Float?>(null) }

    LaunchedEffect(track.id, isPlaying) {
        positionMs = MusicPlayer.currentPositionMs()
        while (isPlaying) {
            delay(500)
            positionMs = MusicPlayer.currentPositionMs()
        }
    }

    val progress = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else 0f
    val shownMs = dragRatio?.let { (it * durationMs).toLong() } ?: positionMs
    val shownProgress = dragRatio ?: progress
    val subtitle = buildString {
        if (track.artist.isNotBlank()) append(track.artist)
        if (durationMs > 0L) {
            if (isNotEmpty()) append(" · ")
            append(elapsedText(durationMs))
        }
        if (isEmpty()) append("本地曲库")
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MusicPulseDot(active = isPlaying, color = MaterialTheme.colorScheme.primary)
                Text(
                    text = if (isPlaying) "正在放" else "停着",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "本地曲库",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                MusicVinylDisc(playing = isPlaying, size = 68.dp)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (durationMs > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    MoonlightSlider(
                        value = shownProgress,
                        onValueChange = { dragRatio = it },
                        onValueChangeFinished = {
                            val target = dragRatio
                            if (target != null) MusicPlayer.seekTo((target * durationMs).toLong())
                            dragRatio = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(elapsedText(shownMs), style = MaterialTheme.typography.labelSmall)
                        Text(elapsedText(durationMs), style = MaterialTheme.typography.labelSmall)
                    }
                }
            } else {
                Text(
                    text = "这首歌没带时长，进度条先不画",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                MoonlightTextButtonCompat(
                    onClick = onPrevious,
                ) { Text("上一首") }
                MoonlightFilledIconButton(
                    onClick = onToggle,
                    modifier = Modifier.size(58.dp),
                ) {
                    Icon(
                        imageVector = if (isPlaying) HugeIcons.Pause else HugeIcons.Play,
                        contentDescription = if (isPlaying) "暂停" else "播放",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
                MoonlightTextButtonCompat(
                    onClick = onNext,
                ) { Text("下一首") }
            }
        }
    }
}

/** 还没放歌时的兜底卡片，告诉用户入口在哪。 */
@Composable
private fun NowPlayingIdleCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HugeIcons.MusicNote03, contentDescription = null, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("还没开始放", style = MaterialTheme.typography.titleSmallEmphasized)
                Text(
                    "点下面曲库里的歌，或者打开歌单点「播放全部」",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** 播放时呼吸的小圆点（停电时暗着）。 */
@Composable
private fun MusicPulseDot(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "music-pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "music-pulse-alpha",
    )
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color.copy(alpha = if (active) pulse else 0.35f), CircleShape),
    )
}

/** 黑胶唱片：播放时慢慢转，中间是曲库音符标签。 */
@Composable
private fun MusicVinylDisc(playing: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "music-vinyl")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "music-vinyl-angle",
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

/** 当前歌曲的三根跳动小柱，和歌单/曲库里的「正在放」对应。 */
@Composable
private fun MusicEqBars(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "music-eq")
    val h1 by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "music-eq-1",
    )
    val h2 by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse),
        label = "music-eq-2",
    )
    val h3 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(380), RepeatMode.Reverse),
        label = "music-eq-3",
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

/** 进度时间：0 也显示 0:00，和 durationText 的「时长未知返回空」区分开。 */
private fun elapsedText(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    return "%d:%02d".format(total / 60, total % 60)
}

private fun displayName(context: android.content.Context, uri: android.net.Uri): String {
    val resolver = context.contentResolver
    return runCatching {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "未命名"
}
