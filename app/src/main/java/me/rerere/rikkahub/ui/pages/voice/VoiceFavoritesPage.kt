package me.rerere.rikkahub.ui.pages.voice

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker
import me.rerere.rikkahub.data.voice.VoiceFavorite
import me.rerere.rikkahub.data.voice.VoiceFavoriteStore
import me.rerere.rikkahub.data.voice.VoiceTonePresets
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightIconButtonCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceFavoritesPage() {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var items by remember { mutableStateOf(VoiceFavoriteStore.list(context)) }
    var playing by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    var playingId by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        onDispose {
            VoiceBubbleMaker.release(playing)
            playing = null
        }
    }

    fun play(favorite: VoiceFavorite) {
        val file = VoiceFavoriteStore.fileOf(context, favorite)
        VoiceBubbleMaker.togglePlay(
            path = file.absolutePath,
            player = playing,
            onReleased = { p ->
                playing = p
                playingId = if (p != null) favorite.id else ""
            },
            context = context,
            toneId = favorite.toneId.ifBlank { null },
        )
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("语音条收藏") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        if (items.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("还没有收藏", style = MaterialTheme.typography.titleMedium)
                Text(
                    "长按聊天里的语音条，就能收进来",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@MoonlightPageScaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                CardGroup(title = { Text("收藏的语音") }) {
                    items.forEach { favorite ->
                        val tone = VoiceTonePresets.find(favorite.toneId)
                        item(
                            onClick = { play(favorite) },
                            leadingContent = {
                                Icon(
                                    HugeIcons.PlayCircle,
                                    contentDescription = null,
                                    tint = if (playingId == favorite.id) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            headlineContent = {
                                Text(favorite.english.ifBlank { favorite.fileName })
                            },
                            supportingContent = {
                                Text(
                                    "语气：${tone.name} · " +
                                        favorite.chinese.ifBlank { "没有译文" }
                                )
                            },
                            trailingContent = {
                                MoonlightIconButtonCompat(onClick = {
                                    VoiceFavoriteStore.remove(context, favorite.id)
                                    items = VoiceFavoriteStore.list(context)
                                }) {
                                    Icon(HugeIcons.Delete01, contentDescription = "删除")
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
