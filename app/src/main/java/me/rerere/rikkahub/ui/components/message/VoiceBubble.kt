package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.PauseCircle
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.rikkahub.data.voice.VoiceTonePresets
import me.rerere.rikkahub.data.voice.VoiceToneStore

@Composable
internal fun VoiceBubble(
    url: String,
    english: String,
    chinese: String,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    val navController = LocalNavController.current
    var playing by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
    var showText by remember { mutableStateOf(false) }
    var toneId by remember(url) { mutableStateOf(VoiceToneStore.toneFor(context, url).id) }
    var showTones by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            me.rerere.rikkahub.data.voice.VoiceBubbleMaker.release(player)
            player = null
        }
    }
    Column {
        Row(
            modifier = Modifier
                .clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .combinedClickable(
                    onClick = {
                        me.rerere.rikkahub.data.voice.VoiceBubbleMaker.togglePlay(
                            path = url,
                            player = player,
                            onReleased = { p ->
                                player = p
                                playing = p != null
                            },
                            context = context,
                            toneId = toneId,
                        )
                    },
                    onLongClick = {
                        val added = me.rerere.rikkahub.data.voice.VoiceFavoriteStore.add(
                            context = context,
                            sourcePath = url,
                            english = english,
                            chinese = chinese,
                            toneId = toneId,
                        )
                        toaster.show(message = if (added) "收藏了" else "这条已经收藏过")
                    },
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (playing) HugeIcons.PauseCircle else HugeIcons.PlayCircle,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                if (playing) "正在播放" else "语音",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                "转文字",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable { showText = !showText }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            // 语气小标签：点开可换 18 种语气，只影响这条语音的播放参数
            Box {
                Text(
                    VoiceTonePresets.find(toneId).name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable { showTones = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                DropdownMenu(expanded = showTones, onDismissRequest = { showTones = false }) {
                    VoiceTonePresets.all.forEach { tone ->
                        DropdownMenuItem(
                            text = { Text("${tone.name} · ${tone.description}") },
                            onClick = {
                                toneId = tone.id
                                VoiceToneStore.assign(context, url, tone.id)
                                showTones = false
                            },
                        )
                    }
                }
            }
        }
        if (showText) {
            Text(
                "听听看",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable { navController.navigate(Screen.Ears(source = url)) }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        if (showText) {
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (english.isNotBlank()) {
                    Text(english, style = MaterialTheme.typography.bodyMedium)
                }
                if (chinese.isNotBlank()) {
                    Text(
                        chinese,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
