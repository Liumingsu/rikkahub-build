package me.rerere.rikkahub.ui.pages.pet

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.pet.PetState
import me.rerere.rikkahub.data.pet.PetStore
import me.rerere.rikkahub.service.PetOverlayService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetPage() {
    val context = LocalContext.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var state by remember(assistantId) { mutableStateOf(PetStore.loadSettled(context, assistantId)) }
    var lastMessage by remember { mutableStateOf("") }
    // 头顶气泡的显示状态与计时序号（重复触发时换序号，重新计时）
    var bubbleVisible by remember { mutableStateOf(false) }
    var bubbleKey by remember { mutableStateOf(0) }
    // 喂 / 喝 / 摸 / 玩 的 1.5 秒小动作
    var actionFeedback by remember { mutableStateOf("") }
    var actionKey by remember { mutableStateOf(0) }

    // 悬浮团子的开关状态来自服务本身，服务一停按钮就自动变回「悬浮在屏幕上」
    val overlayRunning by PetOverlayService.running.collectAsStateWithLifecycle()
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        // 通知权限被拒绝也照常开悬浮窗：前台服务不依赖通知权限，也不会崩
        PetOverlayService.start(context)
    }

    fun togglePetOverlay() {
        when {
            overlayRunning -> PetOverlayService.stop(context)
            !Settings.canDrawOverlays(context) -> {
                Toast.makeText(context, "请先允许「显示在其他应用上层」，回来后再点一次", Toast.LENGTH_LONG).show()
                val permissionIntent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri(),
                )
                runCatching { context.startActivity(permissionIntent) }
                    .onFailure {
                        Toast.makeText(context, "打不开悬浮窗权限页，请到系统设置里手动打开", Toast.LENGTH_LONG).show()
                    }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED -> {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> PetOverlayService.start(context)
        }
    }

    fun care(action: String) {
        val (next, message) = PetStore.care(context, assistantId, action)
        state = next
        lastMessage = message
        // 不管按哪个照顾按钮，都把最新一句话放进头顶气泡，2.5 秒后淡出
        bubbleKey++
        bubbleVisible = true
        // 四个按钮各有一个即时的动作反馈，持续 1.5 秒
        if (action == "feed" || action == "water" || action == "pet" || action == "play") {
            actionFeedback = action
            actionKey++
        }
    }

    // 气泡 2.5 秒后消失；连续按会重新计时，只显示最新一条
    LaunchedEffect(bubbleKey) {
        if (bubbleVisible) {
            delay(2500)
            bubbleVisible = false
        }
    }
    // 动作反馈 1.5 秒后结束
    LaunchedEffect(actionKey) {
        if (actionFeedback.isNotEmpty()) {
            delay(1500)
            actionFeedback = ""
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(settings = settings, selectedAssistantId = assistantId, onSelectAssistant = { scopeState.value = it })
            LargeFlexibleTopAppBar(
                title = { Text("宠物") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                // 顶部团子区：柔和的渐变底卡，把气泡、团子、名字和状态词收在一起
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceBright,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                                        MaterialTheme.colorScheme.surfaceBright,
                                    ),
                                ),
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // 头顶气泡：固定在角色正上方，占位高度不变，避免整排上下跳
                        // 最近一句话优先用 events 里的记录，没有记录时用按钮返回的文案
                        val bubbleText = state.events.lastOrNull()?.message?.takeIf { it.isNotBlank() }
                            ?: lastMessage
                        Box(
                            modifier = Modifier.fillMaxWidth().height(62.dp),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            // 显式写全名：外层 Column 的隐式接收者会盖掉无作用域的 AnimatedVisibility
                            androidx.compose.animation.AnimatedVisibility(
                                visible = bubbleVisible,
                                enter = fadeIn() + slideInVertically { it / 2 },
                                exit = fadeOut(),
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(
                                        text = bubbleText,
                                        modifier = Modifier
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                            .widthIn(max = 220.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        PetFace(
                            state = state,
                            action = actionFeedback,
                            actionKey = actionKey,
                            modifier = Modifier.size(160.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(state.name, style = MaterialTheme.typography.titleLarge)
                        Text(
                            state.moodLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                CardGroup(title = { Text("状态") }) {
                    item(headlineContent = { StatBar("饱", state.food, MaterialTheme.colorScheme.tertiary) })
                    item(headlineContent = { StatBar("水", state.water, MaterialTheme.colorScheme.primary) })
                    item(headlineContent = { StatBar("心情", state.mood, MaterialTheme.colorScheme.secondary) })
                    item(headlineContent = { StatBar("身体", state.health, MaterialTheme.colorScheme.error) })
                }
            }

            item {
                CardGroup(title = { Text("照顾它") }) {
                    // 一整块照顾面板：主照顾四枚一排，次照顾三枚一排，等宽小卡
                    formItem {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CareTile("🍚", "喂", Modifier.weight(1f)) { care("feed") }
                                CareTile("💧", "喝", Modifier.weight(1f)) { care("water") }
                                CareTile("✋", "摸", Modifier.weight(1f)) { care("pet") }
                                CareTile("🎾", "玩", Modifier.weight(1f)) { care("play") }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CareTile(
                                    emoji = "🧹",
                                    label = "收拾",
                                    modifier = Modifier.weight(1f),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ) { care("tidy") }
                                CareTile(
                                    emoji = "😴",
                                    label = "睡觉",
                                    modifier = Modifier.weight(1f),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ) { care("sleep") }
                                CareTile(
                                    emoji = "🏡",
                                    label = if (state.boarding) "接回来" else "寄养",
                                    modifier = Modifier.weight(1f),
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ) { care(if (state.boarding) "return" else "board") }
                            }
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text("桌宠") }) {
                    item(
                        onClick = { togglePetOverlay() },
                        headlineContent = { Text(if (overlayRunning) "收回团子" else "悬浮在屏幕上") },
                        supportingContent = {
                            Text(
                                if (overlayRunning) {
                                    "团子正浮在其他应用上面，点这里收回"
                                } else {
                                    "让团子像桌宠一样浮在手机桌面上，不打开应用也能看到它"
                                },
                            )
                        },
                    )
                }
            }

            if (state.events.isNotEmpty()) {
                item {
                    CardGroup(title = { Text("最近") }) {
                        state.events.takeLast(6).reversed().forEach { event ->
                            item(
                                headlineContent = { Text(event.message) },
                                supportingContent = { Text(timeText(event.at)) },
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    "它会自己饿、自己渴、自己没精神，关掉应用的时间也算。跟它说「看看宠物怎么样」，它会查一眼。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 照顾用的小卡片按钮：表情在上、文字在下，整块可点。
 * 按下时用弹簧轻微缩一下，并保留 Material 的波纹反馈。
 */
@Composable
private fun CareTile(
    emoji: String,
    label: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "careTileScale",
    )
    val shape = RoundedCornerShape(22.dp)
    Surface(
        modifier = modifier
            .height(64.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(emoji, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StatBar(label: String, value: Double, color: Color) {
    // 数值太低时统一换成提示色，正常时用各自的主题色
    val barColor = if (value < 25.0) MaterialTheme.colorScheme.error else color
    val fraction by animateFloatAsState(
        targetValue = (value / 100.0).toFloat().coerceIn(0f, 1f),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "statBarProgress",
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 32.dp),
        )
        // 圆角胶囊进度条：底轨淡一点，填充用主题色
        Box(
            modifier = Modifier
                .weight(1f)
                .height(10.dp)
                .clip(RoundedCornerShape(50))
                .background(barColor.copy(alpha = 0.18f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(10.dp)
                    .clip(RoundedCornerShape(50))
                    .background(barColor),
            )
        }
        Text(
            text = "${value.toInt()}",
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 32.dp),
        )
    }
}

/**
 * 先生画的团子（透明底图片）加上呼吸、眨眼、按压和照料时的小反馈。
 *
 * 图片在 res/drawable-nodpi/pet_tuanzi.webp。眨眼和动作反馈都按图片的归一化
 * 坐标叠在图上；以后换图时，只需要重新量一下下面这几个比例常量。
 */
@Composable
private fun PetFace(
    state: PetState,
    modifier: Modifier = Modifier,
    action: String = "",
    actionKey: Int = 0,
) {
    // 摸的时候强制开心（哪怕状态还差）
    val forceHappy = action == "pet"
    val sad = !forceHappy && (state.mood < 30 || state.food < 20)

    // 状态差时把团子稍微褪色，正常时保持原色
    val sadFilter = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.55f) })
    }

    // 呼吸：纵向 1 → 1.02 → 1，一次约 2.4 秒；同时很轻地左右晃一下
    val breath by rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
    )
    val breathScaleY = 1f + 0.02f * breath
    val idleSway = (breath - 0.5f) * 2f

    // 眨眼：原图本来就是闭眼笑，眨眼时用一小块绒毛色的眼皮盖住眼睛
    var blink by remember { mutableStateOf(1f) }
    LaunchedEffect(Unit) {
        delay(Random.nextLong(2000L, 3001L))
        while (true) {
            blink = 0.1f
            delay(120)
            blink = 1f
            delay(Random.nextLong(2880L, 4880L))
        }
    }

    // 按下去缩到 0.97，松手用弹簧弹回 1
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "petPress",
    )

    // 按钮动作：进度 0 → 1，走 1.5 秒
    val actionProgress = remember { Animatable(0f) }
    LaunchedEffect(actionKey) {
        if (action.isNotEmpty()) {
            actionProgress.snapTo(0f)
            actionProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 1500, easing = LinearEasing),
            )
        }
    }
    val p = actionProgress.value
    val pd = p.toDouble()
    // 摸：Q 弹（衰减的上下缩放）
    val petBounce = if (action == "pet") {
        (1.0 + 0.10 * sin(pd * PI * 3.0) * (1.0 - pd)).toFloat()
    } else {
        1f
    }
    // 玩：左右轻晃
    val sway = if (action == "play") {
        (sin(pd * PI * 6.0) * 6.0 * (1.0 - pd)).toFloat()
    } else {
        0f
    }
    // 动作小反馈的显隐：0 → 1 → 0
    val actionAlpha = if (action.isEmpty()) 0f else sin(pd * PI).toFloat().coerceIn(0f, 1f)
    val chewing = action == "feed" || action == "water"

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale * petBounce
                scaleY = breathScaleY * pressScale * petBounce
                rotationZ = idleSway + sway
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.pet_tuanzi),
            contentDescription = state.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            colorFilter = if (sad) sadFilter else null,
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            // 眨眼：一层柔边的眼皮，睁眼时完全透明
            val lidAlpha = ((1f - blink) / 0.9f).coerceIn(0f, 1f)
            if (lidAlpha > 0.01f) {
                drawEyelid(
                    center = Offset(w * EYE_LEFT_X, h * EYE_LEFT_Y),
                    radius = w * EYE_LID_RADIUS,
                    alpha = lidAlpha,
                )
                drawEyelid(
                    center = Offset(w * EYE_RIGHT_X, h * EYE_RIGHT_Y),
                    radius = w * EYE_LID_RADIUS,
                    alpha = lidAlpha,
                )
            }

            // 摸 / 喂 / 喝：腮红圆点，摸的时候更明显
            val blushAlpha = when (action) {
                "pet" -> actionAlpha
                "feed", "water" -> actionAlpha * 0.6f
                else -> 0f
            }
            if (blushAlpha > 0.01f) {
                drawBlush(
                    center = Offset(w * CHEEK_LEFT_X, h * CHEEK_LEFT_Y),
                    radius = w * CHEEK_RADIUS,
                    alpha = blushAlpha,
                )
                drawBlush(
                    center = Offset(w * CHEEK_RIGHT_X, h * CHEEK_RIGHT_Y),
                    radius = w * CHEEK_RADIUS,
                    alpha = blushAlpha,
                )
            }

            // 喂 / 喝：嘴巴位置叠一个一张一合的小口
            if (chewing && actionAlpha > 0.01f) {
                val chew = abs(sin(pd * PI * 6.0)).toFloat()
                val mouthW = w * 0.055f
                val mouthH = h * (0.018f + 0.05f * chew)
                val mouthX = w * MOUTH_X
                val mouthY = h * MOUTH_Y
                drawOval(
                    color = MOUTH_COLOR.copy(alpha = actionAlpha),
                    topLeft = Offset(mouthX - mouthW / 2f, mouthY - mouthH / 2f),
                    size = Size(mouthW, mouthH),
                )
            }
        }
    }
}

// 团子图上的位置（按图片宽高归一化，0~1）；换图时重新量一下这几个值
private const val EYE_LEFT_X = 0.370f
private const val EYE_LEFT_Y = 0.473f
private const val EYE_RIGHT_X = 0.616f
private const val EYE_RIGHT_Y = 0.504f
private const val EYE_LID_RADIUS = 0.066f
private const val CHEEK_LEFT_X = 0.283f
private const val CHEEK_LEFT_Y = 0.518f
private const val CHEEK_RIGHT_X = 0.684f
private const val CHEEK_RIGHT_Y = 0.557f
private const val CHEEK_RADIUS = 0.085f
private const val MOUTH_X = 0.489f
private const val MOUTH_Y = 0.520f

private val LID_COLOR = Color(0xFFD0BFBB)
private val CHEEK_COLOR = Color(0xFFF08A9B)
private val MOUTH_COLOR = Color(0xFF4A3B38)

// 柔边的眼皮：中间实、边缘渐隐，眨眼时盖在原图闭着的眼睛上
private fun DrawScope.drawEyelid(center: Offset, radius: Float, alpha: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            0f to LID_COLOR.copy(alpha = alpha),
            0.72f to LID_COLOR.copy(alpha = alpha),
            1f to LID_COLOR.copy(alpha = 0f),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}

// 柔边的腮红圆点：中间颜色浓、边缘渐隐
private fun DrawScope.drawBlush(center: Offset, radius: Float, alpha: Float) {
    drawCircle(
        brush = Brush.radialGradient(
            0f to CHEEK_COLOR.copy(alpha = 0.55f * alpha),
            0.55f to CHEEK_COLOR.copy(alpha = 0.35f * alpha),
            1f to CHEEK_COLOR.copy(alpha = 0f),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}

private fun timeText(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
