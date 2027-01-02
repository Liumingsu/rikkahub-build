package me.rerere.rikkahub.ui.pages.tarot

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.cos
import kotlin.math.sin
import kotlin.uuid.Uuid
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.game.GameAccountStore
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.tarot.TarotCard
import me.rerere.rikkahub.data.tarot.TarotDeck
import me.rerere.rikkahub.data.tarot.TarotMaterial
import me.rerere.rikkahub.data.tarot.TarotStore
import me.rerere.rikkahub.data.tarot.TarotSuit
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

// 牌台的夜空与古金配色：参照 tarot-ritual（ISC）的 style.css :root 色板改写。
private val TarotGold = Color(0xFFD4B073)
private val TarotGoldBright = Color(0xFFECD9A8)
private val TarotIvory = Color(0xFFE9DFC7)
private val TarotIvoryDim = Color(0xFFB5AB93)
private val TarotNightTop = Color(0xFF070510)
private val TarotNightMid = Color(0xFF0D0A18)
private val TarotNightBottom = Color(0xFF141021)

/**
 * 每日一牌：每天固定抽一张（先看牌背、点一下翻开），牌面留本地存档；
 * 翻开后可以征得同意再邀请先生解读，每天只邀请一次。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TarotPage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val state by TarotStore.state.collectAsState()
    var message by remember { mutableStateOf("") }
    var messageIsError by remember { mutableStateOf(false) }
    var showInviteDialog by remember { mutableStateOf(false) }

    val convId = remember(context) {
        GamePrefs.lastConversationId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    }

    // 回到页面时检查是否已经换天；跨过零点也会自动抽新的一张
    LifecycleResumeEffect(Unit) {
        TarotStore.ensureToday(context)
        onPauseOrDispose {}
    }

    val day = state.today
    val card = day?.let { TarotDeck.find(it.cardId) }

    fun noConversationMessage(): String = "还没找到聊天记录：先去和先生说句话，再回来请他解牌。"

    fun invite() {
        val currentDay = TarotStore.state.value.today ?: return
        val currentCard = TarotDeck.find(currentDay.cardId) ?: return
        val id = convId
        if (id == null) {
            message = noConversationMessage()
            messageIsError = true
            return
        }
        if (currentDay.invitedAt != null || !TarotStore.markInvited(context)) {
            message = "今天已经邀请过先生了，一天只邀请一次，明天再来吧。"
            messageIsError = false
            return
        }
        runCatching {
            val orientation = if (currentDay.reversed) "逆位" else "正位"
            chatService.postHerAction(
                conversationId = id,
                key = "tarot:invite:${currentDay.date}",
                herText = "我抽到了今天的塔罗牌：${currentCard.zh}（$orientation）。想听你说说它。",
                notice = UIMessagePart.Notice(
                    title = "今日塔罗 · ${currentCard.zh}",
                    text = TarotMaterial.build(currentDay, currentCard),
                ),
            )
        }.onFailure {
            message = "邀请没发出去，请稍后再试。"
            messageIsError = true
        }.onSuccess {
            // 记一次解牌邀请 + 3 积分（积分走 event → claim → ack 幂等协议，同一天重复调用不会重复加）
            GameAccountStore.recordTarotInvite(context)
            GameAccountStore.grantPoints(
                context = context,
                eventId = "tarot:invite:${currentDay.date}",
                amount = 3,
                reason = "tarot",
            )
            message = "已经把今天的牌发给先生了，等他说说看。"
            messageIsError = false
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("塔罗") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (day == null || card == null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Text(
                        "今天的牌还没准备好，稍后再来看看。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            } else {
                TarotFlipStage(
                    date = day.date,
                    card = card,
                    reversed = day.reversed,
                    revealed = day.revealed,
                    onClick = { if (!day.revealed) TarotStore.reveal(context) },
                )

                AnimatedVisibility(
                    visible = !day.revealed,
                    enter = fadeIn(animationSpec = tween(durationMillis = 260)),
                    exit = fadeOut(animationSpec = tween(durationMillis = 120)),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        MoonlightButton(
                            onClick = { TarotStore.reveal(context) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            shape = RoundedCornerShape(27.dp),
                        ) {
                            Text(
                                "翻开今天的牌",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            "今天的牌已经选好了，点一下牌背翻开它；没翻开前看不到牌面。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = day.revealed,
                    enter = fadeIn(
                        animationSpec = tween(durationMillis = 480, delayMillis = 200),
                    ) + slideInVertically(
                        animationSpec = tween(durationMillis = 480, delayMillis = 200),
                        initialOffsetY = { it / 5 },
                    ),
                    exit = fadeOut(animationSpec = tween(durationMillis = 120)),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        val orientation = if (day.reversed) "逆位" else "正位"
                        val keywords = if (day.reversed) card.keywordsReversed else card.keywordsUp
                        val meaning = if (day.reversed) card.meaningReversed else card.meaningUp
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "牌面 · $orientation",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    keywords,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    meaning,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        MoonlightButton(
                            onClick = { showInviteDialog = true },
                            enabled = day.invitedAt == null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp),
                            shape = RoundedCornerShape(27.dp),
                        ) {
                            Text(
                                if (day.invitedAt == null) "请先生解这张牌" else "今天已经请过先生了",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                if (message.isNotBlank()) {
                    val containerColor = if (messageIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    }
                    val contentColor = if (messageIsError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = containerColor,
                    ) {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Text(
                        "每天自动抽一张，同一天不会换牌。牌面和释义都留在本机，不联网。请先生解读前会先征求你的同意，一天只邀请一次。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }

    if (showInviteDialog) {
        MoonlightAlertDialog(
            onDismissRequest = { showInviteDialog = false },
            title = { Text("请先生来解这张牌？") },
            text = {
                Text("会把今天的牌面（牌名、正逆位、关键词和释义）作为一条「资料」发到聊天里，先生可以看到并陪你聊聊。每天只能邀请一次。")
            },
            confirmButton = {
                MoonlightTextButtonCompat(
                    onClick = {
                        showInviteDialog = false
                        invite()
                    },
                ) {
                    Text("邀请")
                }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { showInviteDialog = false }) {
                    Text("再想想")
                }
            },
        )
    }
}

/**
 * 牌台：深墨紫夜空 + 古金细边（参照 tarot-ritual 的牌桌配色与菱形分隔装饰改写）。
 * 翻牌用 rotationY 做 3D 翻转；翻开后牌面朝前，同一张牌只翻一次。
 */
@Composable
private fun TarotFlipStage(
    date: String,
    card: TarotCard,
    reversed: Boolean,
    revealed: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(32.dp)
    val rotation = remember { Animatable(if (revealed) 180f else 0f) }
    LaunchedEffect(revealed) {
        when {
            revealed && rotation.value < 90f -> {
                rotation.animateTo(
                    targetValue = 180f,
                    animationSpec = tween(durationMillis = 760, easing = FastOutSlowInEasing),
                )
            }

            !revealed && rotation.value >= 90f -> rotation.snapTo(0f)
        }
    }
    val twinkle by rememberInfiniteTransition(label = "tarotTwinkle").animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tarotStarAlpha",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(listOf(TarotNightTop, TarotNightMid, TarotNightBottom)),
            )
            .border(1.dp, TarotGold.copy(alpha = 0.38f), shape),
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val seeds = listOf(11, 23, 37, 41, 53, 67, 71, 83, 97, 103, 113, 127)
            seeds.forEachIndexed { index, seed ->
                val x = size.width * (0.06f + 0.88f * ((seed * 37 + index * 13) % 100) / 100f)
                val y = size.height * (0.05f + 0.90f * ((seed * 53 + index * 7) % 100) / 100f)
                drawCircle(
                    color = TarotIvory.copy(alpha = twinkle * (0.35f + (index % 3) * 0.18f)),
                    radius = (1.2f + (index % 3) * 0.6f).dp.toPx(),
                    center = Offset(x, y),
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "每日一牌",
                style = MaterialTheme.typography.labelSmall,
                color = TarotGold,
                fontWeight = FontWeight.Medium,
                letterSpacing = 4.sp,
            )
            TarotOrnament(
                color = TarotGold,
                modifier = Modifier
                    .width(140.dp)
                    .height(14.dp),
            )
            Text(
                text = "今天 · $date",
                style = MaterialTheme.typography.labelMedium,
                color = TarotIvoryDim,
                letterSpacing = 1.2.sp,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        rotationY = rotation.value
                        cameraDistance = 14f * density
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (rotation.value < 90f) {
                    TarotCardBack(onClick = onClick, hintAlpha = twinkle)
                } else {
                    Box(modifier = Modifier.graphicsLayer { rotationY = 180f }) {
                        TarotCardFront(card = card, reversed = reversed)
                    }
                }
            }
        }
    }
}

/** 两条渐隐金线 + 旋转 45° 小菱形（参照 tarot-ritual 的 .ornament 改写）。 */
@Composable
private fun TarotOrnament(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val midY = size.height / 2f
        val midX = size.width / 2f
        val gap = 10.dp.toPx()
        val stroke = 1.dp.toPx()
        drawLine(
            color = color.copy(alpha = 0.7f),
            start = Offset(0f, midY),
            end = Offset(midX - gap, midY),
            strokeWidth = stroke,
        )
        drawLine(
            color = color.copy(alpha = 0.7f),
            start = Offset(midX + gap, midY),
            end = Offset(size.width, midY),
            strokeWidth = stroke,
        )
        val radius = 4.dp.toPx()
        val diamond = Path().apply {
            moveTo(midX, midY - radius)
            lineTo(midX + radius, midY)
            lineTo(midX, midY + radius)
            lineTo(midX - radius, midY)
            close()
        }
        drawPath(diamond, color)
    }
}

@Composable
private fun TarotCardBack(onClick: () -> Unit, hintAlpha: Float) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.68f)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(TarotNightMid, TarotNightBottom, Color(0xFF1B1530)),
                ),
            )
            .border(1.2.dp, TarotGold.copy(alpha = 0.6f), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val stroke = 1.2f.dp.toPx()
            drawRect(
                color = TarotGold.copy(alpha = 0.28f),
                topLeft = Offset(w * 0.05f, h * 0.04f),
                size = Size(w * 0.9f, h * 0.92f),
                style = Stroke(stroke),
            )
            val inner = TarotGold.copy(alpha = 0.35f)
            drawCircle(inner, radius = w * 0.30f, center = center, style = Stroke(stroke))
            drawCircle(inner, radius = w * 0.37f, center = center, style = Stroke(stroke))
            val seeds = listOf(13, 29, 41, 57, 68, 77, 86, 94)
            seeds.forEachIndexed { index, seed ->
                val x = w * (0.1f + 0.8f * ((seed * 37 + index * 11) % 100) / 100f)
                val y = h * (0.08f + 0.84f * ((seed * 53 + index * 17) % 100) / 100f)
                drawCircle(
                    color = TarotGoldBright.copy(alpha = 0.35f + (index % 3) * 0.12f),
                    radius = 1.6f.dp.toPx() + (index % 3) * 0.35f,
                    center = Offset(x, y),
                )
            }
            listOf(
                Offset(w * 0.05f, h * 0.04f),
                Offset(w * 0.95f, h * 0.04f),
                Offset(w * 0.05f, h * 0.96f),
                Offset(w * 0.95f, h * 0.96f),
            ).forEach { corner ->
                drawCircle(TarotGold.copy(alpha = 0.8f), radius = 3.dp.toPx(), center = corner)
            }
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "塔罗",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = TarotIvory,
                letterSpacing = 6.sp,
            )
            TarotOrnament(
                color = TarotGold.copy(alpha = 0.8f),
                modifier = Modifier
                    .width(96.dp)
                    .height(12.dp),
            )
            Text(
                text = "今日一牌",
                style = MaterialTheme.typography.titleSmall,
                color = TarotGoldBright,
                letterSpacing = 2.sp,
            )
            Text(
                text = "点一下翻开",
                style = MaterialTheme.typography.labelMedium,
                color = TarotIvory.copy(alpha = hintAlpha),
                letterSpacing = 1.5.sp,
            )
        }
    }
}

@Composable
private fun TarotCardFront(card: TarotCard, reversed: Boolean) {
    val shape = RoundedCornerShape(24.dp)
    val accent = suitAccent(card)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.68f)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFFF8F1E0), Color(0xFFEADFC6))))
            .border(1.5f.dp, accent.copy(alpha = 0.7f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(color = accent.copy(alpha = 0.06f), topLeft = Offset.Zero, size = size)
            drawLine(accent.copy(alpha = 0.35f), Offset(w * 0.08f, h * 0.08f), Offset(w * 0.92f, h * 0.08f), 1.5f.dp.toPx())
            drawLine(accent.copy(alpha = 0.35f), Offset(w * 0.08f, h * 0.92f), Offset(w * 0.92f, h * 0.92f), 1.5f.dp.toPx())
            drawCircle(accent.copy(alpha = 0.45f), 3.dp.toPx(), Offset(w * 0.08f, h * 0.08f))
            drawCircle(accent.copy(alpha = 0.45f), 3.dp.toPx(), Offset(w * 0.92f, h * 0.92f))
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
                .rotate(if (reversed) 180f else 0f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    card.numeral,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
                Text(
                    card.suit?.zh ?: "大阿卡纳",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SuitEmblem(card = card, color = accent, modifier = Modifier.size(86.dp))
                Text(
                    card.zh,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2A2233),
                    textAlign = TextAlign.Center,
                )
                Text(
                    card.en,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF6B6070),
                    textAlign = TextAlign.Center,
                )
            }
            Text(
                card.astro,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF7A6E78),
                textAlign = TextAlign.Center,
            )
        }
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            shape = CircleShape,
            color = if (reversed) Color(0xFF6B4E9B) else accent,
        ) {
            Text(
                if (reversed) "逆位" else "正位",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun SuitEmblem(card: TarotCard, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f * 0.82f
        val origin = center
        drawCircle(color.copy(alpha = 0.10f), radius = radius, center = origin)
        drawCircle(color, radius = radius, center = origin, style = Stroke(2.dp.toPx()))
        if (card.isMajor) {
            val points = List(5) { index ->
                val angle = Math.toRadians(-90.0 + index * 144.0)
                Offset(
                    origin.x + radius * 0.62f * cos(angle).toFloat(),
                    origin.y + radius * 0.62f * sin(angle).toFloat(),
                )
            }
            for (index in 0 until 5) {
                drawLine(color, points[index], points[(index + 2) % 5], strokeWidth = 2.dp.toPx())
            }
        } else {
            val count = when (card.rank) {
                "page" -> 11
                "knight" -> 12
                "queen" -> 13
                "king" -> 14
                else -> card.rank.toIntOrNull() ?: 5
            }
            val dots = count.coerceIn(1, 10)
            for (index in 0 until dots) {
                val angle = Math.toRadians(-90.0 + index * 360.0 / dots)
                drawCircle(
                    color = color,
                    radius = radius * 0.10f,
                    center = Offset(
                        origin.x + radius * 0.58f * cos(angle).toFloat(),
                        origin.y + radius * 0.58f * sin(angle).toFloat(),
                    ),
                )
            }
            drawCircle(color.copy(alpha = 0.55f), radius * 0.12f, origin)
        }
    }
}

private fun suitAccent(card: TarotCard): Color = when (card.suit) {
    TarotSuit.WANDS -> Color(0xFFB85C38)
    TarotSuit.CUPS -> Color(0xFF3E7CA5)
    TarotSuit.SWORDS -> Color(0xFF5F6B7A)
    TarotSuit.PENTACLES -> Color(0xFF4D7B46)
    null -> Color(0xFF6B4E9B)
}
