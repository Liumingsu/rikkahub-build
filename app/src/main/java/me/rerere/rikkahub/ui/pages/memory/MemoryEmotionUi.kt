package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.archive.EmotionTagger
import me.rerere.rikkahub.data.memory.MemoryTrack
import me.rerere.rikkahub.data.memory.PromptMeta
import me.rerere.rikkahub.ui.theme.extendColors

/** 取值为空字符串时表示不按情绪档位筛选。 */
internal const val ALL_EMOTIONS = ""

/** 情绪筛选条目的固定顺序；档位名直接复用 EmotionTagger.label 的输出，避免界面另立一套叫法。 */
private val EMOTION_BANDS = listOf("明快", "温暖", "激动", "低落", "起伏", "平静", "未标注")

/** 只有情绪轨记忆才有档位；事实轨或还没生成 meta 时返回 null。 */
internal fun emotionBandOf(meta: PromptMeta?): String? {
    if (meta == null || meta.track != MemoryTrack.EMOTION) return null
    return EmotionTagger.label(meta.valence, meta.arousal)
}

/**
 * 情绪档位筛选条：只在已经选了「情绪轨」且库里确实有情绪记忆时展示。
 * 档位顺序固定、空档位隐藏，并用计数告诉用户切过去能看到多少条。
 */
@Composable
internal fun EmotionFilterChips(
    selected: String,
    counts: Map<String, Int>,
    onSelect: (String) -> Unit,
) {
    val total = EMOTION_BANDS.sumOf { counts[it] ?: 0 }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selected == ALL_EMOTIONS,
            onClick = { onSelect(ALL_EMOTIONS) },
            label = { Text("全部情绪 $total") },
        )
        EMOTION_BANDS.forEach { band ->
            val count = counts[band] ?: 0
            if (count > 0) {
                FilterChip(
                    selected = selected == band,
                    onClick = { onSelect(band) },
                    label = { Text("$band $count") },
                )
            }
        }
    }
}

/**
 * 用一张小圆脸表达情绪坐标：嘴角由愉悦度（valence）决定，眼睛由唤醒度（arousal）决定。
 * 这是自己用 Compose Canvas 画的小图，不依赖图片资源，深色/浅色主题都跟随扩展色。
 */
@Composable
internal fun EmotionFace(
    valence: Float,
    arousal: Float,
    modifier: Modifier = Modifier,
    faceSize: Dp = 16.dp,
) {
    val extend = MaterialTheme.extendColors
    val color = when {
        valence == 0f && arousal == 0f -> MaterialTheme.colorScheme.outline
        valence >= 0.25f -> extend.green7
        valence <= -0.25f -> extend.red7
        else -> extend.gray7
    }
    Canvas(modifier = modifier.size(faceSize)) {
        val radius = size.minDimension / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val stroke = 1.2.dp.toPx()
        drawCircle(
            color = color,
            radius = (radius - stroke / 2f).coerceAtLeast(0f),
            center = center,
            style = Stroke(width = stroke),
        )
        val eyeY = center.y - radius * 0.18f
        val eyeDx = radius * 0.34f
        when {
            // 高唤醒：眼睛睁大
            arousal >= 0.6f -> {
                val dot = radius * 0.15f
                drawCircle(color = color, radius = dot, center = Offset(center.x - eyeDx, eyeY))
                drawCircle(color = color, radius = dot, center = Offset(center.x + eyeDx, eyeY))
            }
            // 低唤醒：半阖的弧线眼
            arousal <= 0.3f -> {
                val eyeW = radius * 0.4f
                val eyeH = radius * 0.24f
                drawArc(
                    color = color,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(center.x - eyeDx - eyeW / 2f, eyeY - eyeH / 2f),
                    size = Size(eyeW, eyeH),
                    style = Stroke(width = stroke * 0.9f, cap = StrokeCap.Round),
                )
                drawArc(
                    color = color,
                    startAngle = 200f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(center.x + eyeDx - eyeW / 2f, eyeY - eyeH / 2f),
                    size = Size(eyeW, eyeH),
                    style = Stroke(width = stroke * 0.9f, cap = StrokeCap.Round),
                )
            }
            else -> {
                val dot = radius * 0.1f
                drawCircle(color = color, radius = dot, center = Offset(center.x - eyeDx, eyeY))
                drawCircle(color = color, radius = dot, center = Offset(center.x + eyeDx, eyeY))
            }
        }
        val mouthCenterY = center.y + radius * 0.2f
        val mouthW = radius * 0.9f
        val mouthH = radius * 0.6f
        val mouthLeft = center.x - mouthW / 2f
        val mouthTop = mouthCenterY - mouthH / 2f
        when {
            valence >= 0.25f -> drawArc(
                color = color,
                startAngle = 0f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(mouthLeft, mouthTop),
                size = Size(mouthW, mouthH),
                style = Stroke(width = stroke * 0.9f, cap = StrokeCap.Round),
            )
            valence <= -0.25f -> drawArc(
                color = color,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(mouthLeft, mouthTop),
                size = Size(mouthW, mouthH),
                style = Stroke(width = stroke * 0.9f, cap = StrokeCap.Round),
            )
            else -> drawLine(
                color = color,
                start = Offset(center.x - mouthW / 2f, mouthCenterY),
                end = Offset(center.x + mouthW / 2f, mouthCenterY),
                strokeWidth = stroke * 0.9f,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * 愉悦度的小横条：左边低落（红）、中间平静（灰）、右边明快（绿），圆点落在 -1..1 的当前值上。
 * 唤醒度由 [EmotionFace] 的眼睛表达，这里只画更稳定的愉悦度，避免小尺寸下信息过载。
 */
@Composable
internal fun EmotionCoordinateBar(
    valence: Float,
    modifier: Modifier = Modifier,
    barWidth: Dp = 56.dp,
) {
    val extend = MaterialTheme.extendColors
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val neutral = extend.gray7
    val positive = extend.green7
    val negative = extend.red7
    Canvas(modifier = modifier.size(width = barWidth, height = 8.dp)) {
        val y = size.height / 2f
        val dotRadius = 3.dp.toPx()
        val stroke = 2.5.dp.toPx()
        val startX = dotRadius
        val endX = size.width - dotRadius
        drawLine(
            color = trackColor,
            start = Offset(startX, y),
            end = Offset(endX, y),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        val midX = (startX + endX) / 2f
        drawLine(
            color = neutral.copy(alpha = 0.7f),
            start = Offset(midX, y - 2.5.dp.toPx()),
            end = Offset(midX, y + 2.5.dp.toPx()),
            strokeWidth = 1.dp.toPx(),
        )
        val t = (valence.coerceIn(-1f, 1f) + 1f) / 2f
        val dotX = startX + (endX - startX) * t
        val dotColor = when {
            valence >= 0.25f -> positive
            valence <= -0.25f -> negative
            else -> neutral
        }
        drawCircle(color = dotColor, radius = dotRadius, center = Offset(dotX, y))
    }
}
