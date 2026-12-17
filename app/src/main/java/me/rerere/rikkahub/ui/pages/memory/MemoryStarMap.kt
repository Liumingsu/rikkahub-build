package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import org.koin.compose.koinInject

/** 星图最多画多少颗星：超过就只取最近更新的这 [MAX_STARS] 条，避免把上千条一次塞进画面。 */
private const val MAX_STARS = 300

/** 点星星时的手指容错半径。 */
private val STAR_HIT_RADIUS = 32.dp

/** 一颗星，位置用 0..1 的相对坐标保存，画的时候再乘画面宽高。 */
private data class MemoryStar(
    val path: String,
    val x: Float,
    val y: Float,
    /** 星点大小相对值，0..1 之间。 */
    val radius: Float,
    val color: Color,
    /** 闪烁相位，0..1 之间；同一颗星每次进来闪的节奏一样，不抖动。 */
    val phase: Float,
    val memory: MemoryFile,
)

/**
 * 2D 记忆星图：把记忆库里每条记忆画成一颗星。
 *
 * 位置与大小都由现有记忆列表算出来，不新建数据表、不改文件：
 * - 越新的记忆离圆心越近，越旧的越靠外；
 * - 字越多星点越大；
 * - 颜色按目录（沿用记忆库的目录色）。
 *
 * 点一颗星打开和记忆库页同一个详情抽屉，里面能进原来的记忆文件页。
 * 数据为空时显示空状态，最多只画最近 [MAX_STARS] 条。
 */
@Composable
fun MemoryStarMapPage(memoryId: String) {
    val repository: MemoryRepository = koinInject()
    val navController = LocalNavController.current
    val memories by remember(memoryId) { repository.getFilesFlow(memoryId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val sampled = remember(memories) {
        memories.sortedByDescending { it.updatedAt }.take(MAX_STARS)
    }
    val directoryColors = sampled.map { it.directory }.distinct().associateWith { memoryAccent(it) }
    val stars = remember(sampled, directoryColors) { layoutStars(sampled, directoryColors) }
    var opened by remember { mutableStateOf<MemoryFile?>(null) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text("记忆星图")
                },
                subtitle = {
                    val subtitle = when {
                        sampled.isEmpty() -> "还没有记忆"
                        sampled.size < memories.size -> "画了最近的 ${sampled.size} 条 · 共 ${memories.size} 条"
                        else -> "${memories.size} 条记忆"
                    }
                    Text(subtitle)
                },
                navigationIcon = {
                    BackButton()
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        if (sampled.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                ExtensionEmptyState(
                    message = "记忆库里还没有星星",
                    description = "和 TA 多聊几句，或者先去新建一条记忆，星图就会亮起来",
                    buttonText = "新建记忆",
                    onAction = { navController.navigate(Screen.MemoryFile(memoryId, null)) },
                    icon = HugeIcons.Brain02,
                )
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            StarCanvas(
                stars = stars,
                onClickStar = { opened = it.memory },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            StarMapLegend(
                directories = sampled.map { it.directory }.distinct().sortedBy { libraryDirectoryOrderOf(it) },
                colors = directoryColors,
            )
        }
    }

    opened?.let { memory ->
        MemoryDetailSheet(
            memory = memory,
            onDismiss = { opened = null },
            onOpenFullText = {
                opened = null
                navController.navigate(Screen.MemoryFile(memoryId, memory.path))
            },
        )
    }
}

@Composable
private fun StarCanvas(
    stars: List<MemoryStar>,
    onClickStar: (MemoryStar) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDarkMode.current
    val haloAlpha = if (dark) 0.16f else 0.10f
    val backgroundTop = MaterialTheme.colorScheme.surfaceContainerHigh
    val backgroundBottom = MaterialTheme.colorScheme.surfaceContainerLowest

    val transition = rememberInfiniteTransition(label = "memory_star_map")
    val twinkle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "star_twinkle",
    )

    Canvas(
        modifier = modifier.pointerInput(stars, onClickStar) {
            detectTapGestures { position ->
                val hit = stars
                    .map { star -> star to Offset(star.x * size.width, star.y * size.height) }
                    .filter { (_, center) -> (center - position).getDistance() <= STAR_HIT_RADIUS.toPx() }
                    .minByOrNull { (_, center) -> (center - position).getDistance() }
                hit?.first?.let { onClickStar(it) }
            }
        },
    ) {
        drawRect(
            brush = Brush.verticalGradient(listOf(backgroundTop, backgroundBottom)),
        )
        val width = size.width
        val height = size.height
        val fullTurn = (2.0 * PI).toFloat()
        stars.forEach { star ->
            val center = Offset(star.x * width, star.y * height)
            val radiusPx = (2.6f + 5.8f * star.radius).dp.toPx()
            val twinkleFactor = 0.55f + 0.45f * sin(fullTurn * (twinkle + star.phase))
            // 光晕：很淡的一圈，让星点从深色背景里浮出来
            drawCircle(
                color = star.color.copy(alpha = haloAlpha * twinkleFactor),
                radius = radiusPx * 2.6f,
                center = center,
            )
            drawCircle(
                color = star.color.copy(alpha = 0.5f + 0.5f * twinkleFactor),
                radius = radiusPx,
                center = center,
            )
        }
    }
}

@Composable
private fun StarMapLegend(
    directories: List<String>,
    colors: Map<String, Color>,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            directories.forEach { dir ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(colors[dir] ?: Color.Gray, CircleShape),
                    )
                    Text(
                        text = memoryDirectoryLabel(dir),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Text(
            text = "越新的记忆越靠中间 · 字越多星点越大 · 点一颗星就能翻开",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

/**
 * 把记忆列表摆到星盘上。纯计算函数，不读界面状态，方便之后单独改公式。
 */
private fun layoutStars(
    memories: List<MemoryFile>,
    colors: Map<String, Color>,
): List<MemoryStar> {
    if (memories.isEmpty()) return emptyList()
    val newest = memories.maxOf { it.updatedAt }
    val oldest = memories.minOf { it.updatedAt }
    val timeSpan = (newest - oldest).coerceAtLeast(1L).toFloat()
    val maxChars = memories.maxOf { it.displayBody.length }.coerceAtLeast(1).toFloat()
    return memories.map { memory ->
        // 用路径哈希定方向：同一份记忆库每次进来位置不变，不会乱跳
        val seed = memory.path.hashCode()
        val angle = (((seed ushr 8) and 0xFFFF).toFloat() / 65536f) * (2f * PI.toFloat())
        val jitter = (((seed ushr 3) and 0x3F).toFloat() / 63f) - 0.5f
        val age = ((newest - memory.updatedAt).toFloat() / timeSpan).coerceIn(0f, 1f)
        val distance = 0.10f + age * 0.34f + jitter * 0.06f
        val charRatio = memory.displayBody.length.toFloat() / maxChars
        MemoryStar(
            path = memory.path,
            x = (0.5f + cos(angle) * distance).coerceIn(0.04f, 0.96f),
            y = (0.5f + sin(angle) * distance * 0.92f).coerceIn(0.04f, 0.96f),
            radius = 0.35f + 0.65f * charRatio,
            color = colors[memory.directory] ?: Color.Gray,
            phase = (((seed ushr 16) and 0xFF).toFloat() / 255f),
            memory = memory,
        )
    }
}
