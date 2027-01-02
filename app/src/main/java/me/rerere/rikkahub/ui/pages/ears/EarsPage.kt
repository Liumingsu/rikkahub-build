package me.rerere.rikkahub.ui.pages.ears

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.rikkahub.data.ears.EarsAnalyzer
import me.rerere.rikkahub.data.ears.EarsResult
import me.rerere.rikkahub.data.ears.EarsSegment
import me.rerere.rikkahub.data.ears.EarsStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightCircularProgressIndicator
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 「语音分析」页：选一段本地声音，离线看时长、响度曲线、音高和语速。
 *
 * 不做语义识别；想估「每分钟多少字」可以把别处拿到的文字稿贴进来。
 * 全程只用本机解码和规则运算，不联网、不需要模型 key。
 *
 * @param initialSource 进来就分析的声音（绝对路径或 content:// 地址）；为空时等用户选。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EarsPage(initialSource: String? = null) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val startSource = remember(initialSource) { initialSource?.trim()?.takeIf { it.isNotEmpty() } }
    var analyzing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<EarsResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf(EarsStore.load(context).history) }
    var transcript by remember { mutableStateOf("") }
    var pendingSource by remember { mutableStateOf(startSource) }
    // 用递增的序号当 LaunchedEffect 的 key：只在用户发起新分析时重启，
    // 不会因为清空 pendingSource 或别的状态变化把正在跑的分析取消掉。
    var pendingNonce by remember { mutableStateOf(if (startSource != null) 1 else 0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingSource = uri.toString()
            pendingNonce += 1
        }
    }

    LaunchedEffect(pendingNonce) {
        val source = pendingSource ?: return@LaunchedEffect
        analyzing = true
        error = null
        result = null
        try {
            val analyzed = withContext(Dispatchers.IO) { EarsAnalyzer.analyze(context, source) }
            result = analyzed
            history = EarsStore.add(context, analyzed).history
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "这段声音听不了：可能是格式不支持，或者文件已经不在了。换一段语音试试。"
        } finally {
            analyzing = false
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("语音分析") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                EarsCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.FileAudio,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text("给小机一双耳朵", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "选一段语音或音频，离线看看它有多长、哪里响、音高和语速大概怎样。只在手机上算，不联网，也不需要模型 key。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MoonlightButton(
                        onClick = {
                            if (!analyzing) picker.launch(arrayOf("audio/*"))
                        },
                        enabled = !analyzing,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Mic01,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(if (result == null) "选一段声音" else "换一段声音")
                    }
                    Text(
                        "支持 WAV、MP3、M4A 等系统能解的格式；超过 5 分钟只分析前面 5 分钟。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (analyzing) {
                item {
                    EarsCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            MoonlightCircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                            Text("正在听这段声音……", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            error?.let { message ->
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            text = message,
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            result?.let { r ->
                item {
                    EarsCard {
                        Text(r.label, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        Text(
                            "时长 " + formatSeconds(r.durationMs) +
                                if (r.truncated) "（只听了前 5 分钟）" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (r.activeMs <= 0) {
                            Text(
                                "几乎没听到说话声：可能太安静、太短，或者全是静音。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        } else {
                            val percent = if (r.durationMs > 0) r.activeMs * 100 / r.durationMs else 0
                            Text(
                                "说话时间约 ${formatSeconds(r.activeMs)}（占 $percent%）",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "平均响度 ${formatDb(r.meanDb)}，峰值 ${formatDb(r.peakDb)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (r.envelope.isNotEmpty()) {
                    item {
                        EarsCard {
                            Text("响度曲线", style = MaterialTheme.typography.titleSmall)
                            EarsWaveform(envelope = r.envelope)
                            Text(
                                "每根柱子是一小段声音的平均响度，越高越响；竖轴只是相对大小，不是刻度。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (r.segments.isNotEmpty()) {
                    item {
                        EarsCard {
                            Text("六段能量走势（粗估）", style = MaterialTheme.typography.titleSmall)
                            EarsSegmentBars(segments = r.segments)
                            Text(
                                "把整段声音平均切成六段，每根柱子是一段的平均响度；越高越响。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (r.energyTrend.isNotBlank()) {
                                Text(
                                    "能量走势：${energyTrendWord(r.energyTrend)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (r.brightnessTrend.isNotBlank()) {
                                Text(
                                    "明亮度走势：${brightnessTrendWord(r.brightnessTrend)}$BRIGHTNESS_NOTE",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (r.soundKind.isNotBlank() || r.pauseLabel.isNotBlank() || r.intonationLabel.isNotBlank() || r.rhythmRegularityLabel.isNotBlank()) {
                    item {
                        EarsCard {
                            Text("音乐还是人声（粗判）", style = MaterialTheme.typography.titleSmall)
                            if (r.soundKind.isNotBlank()) {
                                Text(
                                    "${soundKindWord(r.soundKind)}（把握约 ${r.soundKindConfidence}%）",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (r.soundKindReason.isNotBlank()) {
                                    Text(
                                        r.soundKindReason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (r.bpm > 0) {
                                    Text(
                                        "节拍粗估约 ${r.bpm} BPM（明显程度 ${r.beatStrength}%）",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                } else {
                                    Text(
                                        "没听出稳定的节拍（没有稳定的重复鼓点）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (r.pauseLabel.isNotBlank()) {
                                Text(
                                    "停顿占 ${r.pauseRatioPercent}%：${pausePatternWord(r.pauseLabel)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (r.intonationLabel.isNotBlank()) {
                                Text(
                                    "语调起伏约 ${r.pitchRangeSemitones} 个半音：${intonationWord(r.intonationLabel)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (r.rhythmRegularityLabel.isNotBlank()) {
                                Text(
                                    "有声段落长短规律：${rhythmWord(r.rhythmRegularityLabel)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            Text(
                                "这里不判断情绪和说了什么；情绪需要专门的语音模型，和这些离线粗估不是一回事。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                item {
                    EarsCard {
                        Text("音高与节奏", style = MaterialTheme.typography.titleSmall)
                        if (r.activeMs > 0) {
                            if (r.pitchHz > 0) {
                                Text(
                                    "音高中位数约 ${r.pitchHz} Hz（约 ${noteName(r.pitchHz)}）",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (r.pitchLowHz > 0 && r.pitchHighHz > 0) {
                                    Text(
                                        "多数时间在 ${r.pitchLowHz}–${r.pitchHighHz} Hz 之间",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                Text(
                                    "没听出稳定的音高（可能是气声、噪声或环境音）",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (r.syllablesPerMinute > 0) {
                                Text(
                                    "语速粗估约 ${r.syllablesPerMinute} 音节/分钟（${syllableSpeedWord(r.syllablesPerMinute)}）",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            } else {
                                Text(
                                    "说话时间太短，估不出语速",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (r.pauseCount > 0) {
                                Text(
                                    "中间停了 ${r.pauseCount} 次，最长约 ${formatSeconds(r.longestPauseMs)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            } else {
                                Text(
                                    "中间没有明显停顿",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Text(
                                "没检测到说话段，所以不给音高和语速数字。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                EarsCard {
                    Text("有文字稿吗？（可选）", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "如果已经用语音转文字拿到了内容，可以贴在这里，顺便估一下每分钟说多少字。不贴也不影响上面的分析。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MoonlightOutlinedTextField(
                        value = transcript,
                        onValueChange = { transcript = it.take(4000) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 6,
                        placeholder = { Text("把转出来的文字贴在这里") },
                        shape = RoundedCornerShape(16.dp),
                    )
                    val chars = transcript.count { it.isLetterOrDigit() }
                    val current = result
                    if (chars > 0 && current != null && current.activeMs >= 500) {
                        val cpm = (chars * 60_000.0 / current.activeMs).roundToInt()
                        Text(
                            "按文字稿估算：约 $cpm 字/分钟（${charSpeedWord(cpm)}）",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else if (chars > 0) {
                        Text(
                            "先分析一段声音，再按文字稿估语速。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (history.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "最近分析",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        MoonlightTextButtonCompat(
                            onClick = {
                                EarsStore.clear(context)
                                history = emptyList()
                            },
                        ) {
                            Text("清空")
                        }
                    }
                }
                items(items = history.reversed().take(8)) { entry ->
                    EarsHistoryCard(item = entry, onClick = { result = entry })
                }
            }

            item {
                Text(
                    "离线粗算，数字仅供参考，不能当作医疗或情绪判断。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun EarsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun EarsHistoryCard(item: EarsResult, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatEarsTime(item.at),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val parts = ArrayList<String>()
            parts.add("时长 ${formatSeconds(item.durationMs)}")
            if (item.activeMs > 0) parts.add("说话 ${formatSeconds(item.activeMs)}")
            if (item.pitchHz > 0) parts.add("音高约 ${item.pitchHz} Hz")
            if (item.syllablesPerMinute > 0) parts.add("语速约 ${item.syllablesPerMinute} 音节/分钟")
            if (item.pauseCount > 0) parts.add("停顿 ${item.pauseCount} 次")
            if (item.soundKind.isNotBlank()) parts.add(soundKindWord(item.soundKind))
            if (item.bpm > 0) parts.add("约 ${item.bpm} BPM")
            Text(
                text = parts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EarsWaveform(envelope: List<Float>) {
    val barColor = MaterialTheme.colorScheme.primary
    val dimColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp),
    ) {
        val count = envelope.size
        if (count <= 0) return@Canvas
        val minHeight = 2.dp.toPx()
        val slot = size.width / count
        val barWidth = maxOf(1f, slot * 0.58f)
        val mid = size.height / 2f
        for (i in 0 until count) {
            val value = envelope[i].coerceIn(0f, 1f)
            val barHeight = maxOf(minHeight, value * size.height)
            val x = i * slot + (slot - barWidth) / 2f
            drawRoundRect(
                color = if (value > 0f) barColor else dimColor,
                topLeft = Offset(x, mid - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

private fun formatSeconds(ms: Int): String {
    if (ms <= 0) return "0 秒"
    val totalTenths = (ms + 50) / 100
    val totalSeconds = totalTenths / 10
    val tenths = totalTenths % 10
    if (totalSeconds >= 60) {
        val minutes = totalSeconds / 60
        val rest = totalSeconds % 60
        return if (rest > 0) "${minutes} 分 ${rest} 秒" else "${minutes} 分钟"
    }
    return if (tenths == 0) "${totalSeconds} 秒" else "${totalSeconds}.${tenths} 秒"
}

private fun formatDb(db: Float): String = "${db.roundToInt()} dB"

private fun formatEarsTime(at: Long): String {
    if (at <= 0L) return ""
    val dt = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    return "%d月%d日 %02d:%02d".format(dt.monthValue, dt.dayOfMonth, dt.hour, dt.minute)
}

private fun noteName(hz: Int): String {
    if (hz <= 0) return ""
    val midi = (69.0 + 12.0 * log2(hz / 440.0)).roundToInt()
    val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val name = names[((midi % 12) + 12) % 12]
    val octave = Math.floorDiv(midi, 12) - 1
    return "$name$octave"
}

private fun syllableSpeedWord(value: Int): String = when {
    value < 180 -> "偏慢"
    value > 340 -> "偏快"
    else -> "中等"
}

private fun charSpeedWord(value: Int): String = when {
    value < 200 -> "偏慢"
    value > 340 -> "偏快"
    else -> "中等"
}

private const val BRIGHTNESS_NOTE = "（用每秒过零次数近似，不是频谱质心，只当相对参考）"

@Composable
private fun EarsSegmentBars(segments: List<EarsSegment>) {
    val barColor = MaterialTheme.colorScheme.primary
    val weakColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp),
    ) {
        val count = segments.size
        if (count <= 0) return@Canvas
        val peak = segments.maxOfOrNull { it.meanDb } ?: -120f
        val floor = maxOf(peak - 30f, -80f)
        val span = maxOf(peak - floor, 1f)
        val minHeight = 3.dp.toPx()
        val slot = size.width / count
        val barWidth = maxOf(4f, slot * 0.55f)
        val bottom = size.height
        for (i in 0 until count) {
            val raw = ((segments[i].meanDb - floor) / span).coerceIn(0f, 1f)
            // 用平方根让小声段也看得见
            val value = kotlin.math.sqrt(raw)
            val barHeight = maxOf(minHeight, value * size.height)
            val x = i * slot + (slot - barWidth) / 2f
            drawRoundRect(
                color = if (raw > 0f) barColor else weakColor,
                topLeft = Offset(x, bottom - barHeight),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

private fun soundKindWord(kind: String): String = when (kind) {
    "music" -> "音乐"
    "voice" -> "人声"
    "mixed" -> "人声配伴奏"
    "solo" -> "纯乐器 / 环境音"
    else -> "还听不准"
}

private fun energyTrendWord(trend: String): String = when (trend) {
    "rising" -> "越来越响"
    "falling" -> "越来越轻"
    "flat" -> "前后差不多"
    else -> trend
}

private fun brightnessTrendWord(trend: String): String = when (trend) {
    "rising" -> "越来越亮"
    "falling" -> "越来越闷"
    "flat" -> "前后差不多"
    else -> trend
}

private fun pausePatternWord(label: String): String = when (label) {
    "frequent_pauses" -> "停顿偏多"
    "natural_pauses" -> "有正常停顿"
    "continuous" -> "基本连续"
    else -> label
}

private fun intonationWord(label: String): String = when (label) {
    "expressive" -> "起伏明显"
    "varied" -> "有高有低"
    "monotone" -> "比较平"
    else -> label
}

private fun rhythmWord(label: String): String = when (label) {
    "regular" -> "长短比较匀"
    "irregular" -> "长短不太匀"
    else -> label
}
