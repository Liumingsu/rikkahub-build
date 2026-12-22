package me.rerere.rikkahub.ui.pages.asmr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.theme.CustomColors
import kotlin.math.roundToInt

private val TIMER_MINUTES = listOf(15, 30, 60)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AsmrPage() {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("助眠声") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        AsmrContent(modifier = Modifier.padding(padding))
    }
}

/**
 * 助眠声内容本体：不含顶部栏和返回键，供 [AsmrPage] 以及「音乐」页的切换容器复用。
 * 播放/停止/定时/音量逻辑保持原样；离开组合时会释放 AudioTrack（与原页面一致）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AsmrContent(modifier: Modifier = Modifier) {
    val synth = remember { AsmrSynth() }
    var playing by remember { mutableStateOf<AsmrSound?>(null) }
    var volume by remember { mutableStateOf(0.6f) }
    var timerMinutes by remember { mutableStateOf(30) }
    var remainingSeconds by remember { mutableStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }

    // 离开页面必须停掉并释放 AudioTrack
    DisposableEffect(Unit) {
        onDispose {
            synth.release()
        }
    }

    // 定时倒数：切换声音或改时长都会重新计时；到点自动停
    LaunchedEffect(playing, timerMinutes) {
        val current = playing ?: return@LaunchedEffect
        remainingSeconds = timerMinutes * 60L
        while (remainingSeconds > 0L) {
            delay(1000L)
            remainingSeconds -= 1L
        }
        if (playing == current) {
            synth.stop()
            playing = null
            remainingSeconds = 0L
            message = "时间到了，声音已经停了"
        }
    }

    val stopPlayback: () -> Unit = {
        synth.stop()
        playing = null
        remainingSeconds = 0L
    }

    val toggleSound: (AsmrSound) -> Unit = { sound ->
        if (playing == sound) {
            stopPlayback()
        } else {
            synth.setGain(volume)
            val started = synth.start(sound) { error ->
                // 创建/播放失败：中文提示，不崩
                message = error
                playing = null
                remainingSeconds = 0L
                synth.stop()
            }
            if (started) {
                playing = sound
                remainingSeconds = timerMinutes * 60L
                message = null
            } else {
                playing = null
                remainingSeconds = 0L
            }
        }
    }

    val countdownText = if (playing != null) {
        val total = remainingSeconds.coerceAtLeast(0L)
        "还有 ${total / 60} 分 ${total % 60} 秒自动停"
    } else {
        "到点自动停，不用再爬起来关"
    }
    val currentMessage = message

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            CardGroup(title = { Text("听点什么") }) {
                AsmrSound.entries.forEach { sound ->
                    item(
                        onClick = { toggleSound(sound) },
                        headlineContent = { Text(sound.label) },
                        supportingContent = { Text(sound.blurb) },
                        trailingContent = {
                            if (playing == sound) {
                                Text(
                                    "播放中",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            } else {
                                Text(
                                    "开始",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        },
                    )
                }
            }
        }

        item {
            CardGroup(title = { Text("声音大小") }) {
                formItem(
                    headlineContent = { Text("音量") },
                    trailingContent = { CardGroupValue("${(volume * 100).roundToInt()}%") },
                ) {
                    Slider(
                        value = volume,
                        onValueChange = { value ->
                            volume = value.coerceIn(0f, 1f)
                            synth.setGain(volume)
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        item {
            CardGroup(title = { Text("定时关闭") }) {
                formItem {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        TIMER_MINUTES.forEachIndexed { index, minutes ->
                            SegmentedButton(
                                selected = timerMinutes == minutes,
                                onClick = { timerMinutes = minutes },
                                shape = SegmentedButtonDefaults.itemShape(index, TIMER_MINUTES.size),
                            ) {
                                Text("$minutes 分钟")
                            }
                        }
                    }
                    Text(
                        countdownText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (currentMessage != null) {
            item {
                CardGroup {
                    item(
                        headlineContent = {
                            Text(currentMessage, color = MaterialTheme.colorScheme.error)
                        },
                    )
                }
            }
        }

        item {
            Text(
                "戴上耳机更舒服 · 声音在手机本地实时合成，不联网、不放录音",
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
