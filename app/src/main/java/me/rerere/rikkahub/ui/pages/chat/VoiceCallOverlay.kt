package me.rerere.rikkahub.ui.pages.chat

import android.media.MediaPlayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowUp02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.Keyboard
import me.rerere.hugeicons.stroke.Message01
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Refresh
import me.rerere.hugeicons.stroke.ScanText
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Stop
import me.rerere.hugeicons.stroke.StopCircle
import me.rerere.hugeicons.stroke.VolumeHigh
import me.rerere.rikkahub.data.voice.VoiceArchiveStore
import me.rerere.rikkahub.data.voice.VoiceBubbleMaker

private fun plain(text: String): String =
    text.replace("*", "").replace("`", "").replace("#", "").trim()

/** 81 睡眠时长档位（秒）：设置面板里直接点选。 */
private val SLEEP_PRESETS = listOf(15, 30, 45, 60, 120, 180, 300)

/** 通话底色：只换界面配色，不影响通话状态与记录。 */
private data class VoiceCallPalette(
    val name: String,
    val background: List<Color>,
    val surface: Color,
    val onSurface: Color,
    val mutedText: Color,
    val accent: Color,
    val onAccent: Color,
    val danger: Color,
)

private val VOICE_CALL_PALETTES = listOf(
    VoiceCallPalette(
        name = "暗夜",
        background = listOf(Color(0xFF0A0A0C), Color(0xFF14141A), Color(0xFF0A0A0C)),
        surface = Color(0xFF111114),
        onSurface = Color.White,
        mutedText = Color.White.copy(alpha = 0.45f),
        accent = Color(0xFF9AD0FF),
        onAccent = Color(0xFF0B0B0D),
        danger = Color(0xFFE5484D),
    ),
    VoiceCallPalette(
        name = "暮紫",
        background = listOf(Color(0xFF110A19), Color(0xFF1C1129), Color(0xFF110A19)),
        surface = Color(0xFF170F21),
        onSurface = Color(0xFFF5EEFF),
        mutedText = Color(0xFFF5EEFF).copy(alpha = 0.45f),
        accent = Color(0xFFD4B8FF),
        onAccent = Color(0xFF1B1026),
        danger = Color(0xFFE5484D),
    ),
    VoiceCallPalette(
        name = "雾松",
        background = listOf(Color(0xFF06110E), Color(0xFF0C1E19), Color(0xFF06110E)),
        surface = Color(0xFF0A1713),
        onSurface = Color(0xFFEAF8F3),
        mutedText = Color(0xFFEAF8F3).copy(alpha = 0.45f),
        accent = Color(0xFF9FE0CF),
        onAccent = Color(0xFF07110E),
        danger = Color(0xFFE5484D),
    ),
    VoiceCallPalette(
        name = "暖砂",
        background = listOf(Color(0xFF170F09), Color(0xFF261A10), Color(0xFF170F09)),
        surface = Color(0xFF1C130C),
        onSurface = Color(0xFFFFF4E6),
        mutedText = Color(0xFFFFF4E6).copy(alpha = 0.45f),
        accent = Color(0xFFF2C79A),
        onAccent = Color(0xFF1A0F06),
        danger = Color(0xFFE5484D),
    ),
    VoiceCallPalette(
        name = "墨色",
        background = listOf(Color(0xFF0A0A0A), Color(0xFF161616), Color(0xFF0A0A0A)),
        surface = Color(0xFF121212),
        onSurface = Color(0xFFF2F2F2),
        mutedText = Color(0xFFF2F2F2).copy(alpha = 0.45f),
        accent = Color(0xFFD9D9D9),
        onAccent = Color(0xFF111111),
        danger = Color(0xFFE5484D),
    ),
)

/**
 * 通话界面：上半是声波球，中间是字幕（最多三行、底锚定），下面是固定的底栏。
 *
 * 新增：82 私人/私密模式、实时字幕开关+用户字幕、静音时自动聚焦打字；79 重播归档；
 * 81 睡眠（可开关/可调时长/唤醒）与断连重连提示；37 心跳开关与接话字幕；挂断后可选开新会话。
 *
 * 本版参考了 voice-orb（圆形键+大挂断键的排布、静音才弹输入条、实时字幕的引号题签、
 * 五套通话底色）与 InternalBeyond-Mobile（底部主键“打字/挂断/静音”、设置面板、结束前确认），
 * 代码全部按 RikkaHub 现有 Compose 结构重写；两仓库均 PolyForm NC，仅借鉴布局、交互与文案思路。
 */
@Composable
fun VoiceCallOverlay(
    name: String,
    state: VoiceSessionState,
    subtitle: String = "",
    muted: Boolean = false,
    onToggleMute: () -> Unit = {},
    onSendText: (String) -> Unit = {},
    onLook: () -> Unit = {},
    onInterrupt: () -> Unit = {},
    onReroll: () -> Unit = {},
    onHangUp: () -> Unit,
    controls: VoiceCallUiControls = VoiceCallUiControls(),
) {
    val context = LocalContext.current
    val audioManager = remember {
        context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
    }
    var speakerOn by remember { mutableStateOf(audioManager.isSpeakerphoneOn) }
    var captionsOn by remember { mutableStateOf(true) }
    var showStartNewDialog by remember { mutableStateOf(false) }
    var showSheet by remember { mutableStateOf(false) }
    var archivePlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var paletteIndex by remember { mutableIntStateOf(0) }
    val palette = VOICE_CALL_PALETTES[paletteIndex]
    var typingOpen by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { archivePlayer?.stop(); archivePlayer?.release() }
            archivePlayer = null
        }
    }

    val speaking = state.phase == VoicePhase.Speaking

    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            seconds++
        }
    }
    val timer = "%d:%02d".format(seconds / 60, seconds % 60)

    val status = when {
        muted -> "静音中 · 打字即可"
        state.sleeping -> "睡眠中"
        state.reconnecting -> "重连中 ${state.reconnectAttempt}/${state.maxReconnectAttempts}"
        state.phase == VoicePhase.Off -> "已结束"
        state.phase == VoicePhase.Connecting -> "连接中"
        state.phase == VoicePhase.Listening -> "正在听"
        state.phase == VoicePhase.Transcribing -> "听到了"
        state.phase == VoicePhase.Waiting -> "在想你"
        state.phase == VoicePhase.Speaking -> "正在说"
        state.phase == VoicePhase.Error -> "通话中断"
        else -> "通话中"
    }
    val statusLine = buildString {
        append("$timer · $status")
        if (state.privateMode) append(" · 私密")
        if (state.sleepMode) append(" · 睡眠${state.sleepAfterSeconds}秒")
    }

    // 字幕：按句子切，只留最近三句
    val sentences = remember(subtitle) {
        subtitle
            .split(Regex("(?<=[.!?。！？])\\s*"))
            .map { plain(it) }
            .filter { it.isNotEmpty() }
    }
    val recent = sentences.takeLast(3)

    val transition = rememberInfiniteTransition(label = "orb")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 24000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spin",
    )
    val breath by transition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (speaking) 1100 else 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )
    val livePulse by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live_pulse",
    )

    // 静音时自动把焦点给输入框并拉起键盘，方便打字说话；「打字」键也走同一条路。
    val typingVisible = typingOpen || muted
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(typingVisible) {
        if (typingVisible) {
            runCatching { inputFocus.requestFocus() }
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }

    val sendDraft: () -> Unit = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            onSendText(text)
            draft = ""
        }
    }
    val requestHangUp: () -> Unit = {
        if (controls.onStartNewConversation != null) {
            showStartNewDialog = true
        } else {
            onHangUp()
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = palette.surface) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(palette.background))
                .imePadding(),
        ) {
            // 顶部：结束、居中标题、设置。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                CallCircleButton(
                    icon = HugeIcons.ArrowLeft01,
                    description = "结束通话",
                    container = palette.onSurface.copy(alpha = 0.07f),
                    tint = palette.onSurface,
                    onClick = { requestHangUp() },
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    "语音通话",
                    fontSize = 11.sp,
                    letterSpacing = 5.sp,
                    color = palette.mutedText,
                    modifier = Modifier.align(Alignment.Center),
                )
                CallCircleButton(
                    icon = HugeIcons.Settings02,
                    description = "通话设置",
                    container = palette.onSurface.copy(alpha = 0.07f),
                    tint = palette.onSurface,
                    onClick = { showSheet = true },
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }

            // 上半：球 + 名字 + 状态；打字时让位给字幕与输入条，避免键盘顶起后重叠。
            if (!typingVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Canvas(modifier = Modifier.size(220.dp)) {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val baseRadius = size.minDimension * 0.23f * breath

                            // 柔光：亮时更暖，静时更淡。
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        palette.accent.copy(alpha = if (speaking) 0.26f else 0.15f),
                                        Color.Transparent,
                                    ),
                                    center = center,
                                    radius = baseRadius * 2.1f,
                                ),
                                radius = baseRadius * 2.1f,
                                center = center,
                            )

                            // 绕球缓慢游动的细粒子。
                            for (i in 0 until 22) {
                                val angle = (i.toFloat() / 22f) * 2f * Math.PI.toFloat() +
                                    spin * Math.PI.toFloat() / 180f * (0.25f + (i % 3) * 0.08f)
                                val orbit = baseRadius * (1.42f + 0.34f * sin(i * 1.9f + spin / 60f))
                                drawCircle(
                                    color = palette.accent.copy(alpha = 0.10f + 0.08f * (i % 4)),
                                    radius = size.minDimension * (0.005f + 0.003f * (i % 3)),
                                    center = Offset(
                                        center.x + cos(angle) * orbit,
                                        center.y + sin(angle) * orbit,
                                    ),
                                )
                            }

                            // 暗核 + 左上高光 + 细描边。
                            drawCircle(
                                color = palette.surface,
                                radius = baseRadius,
                                center = center,
                            )
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(palette.accent.copy(alpha = 0.30f), Color.Transparent),
                                    center = Offset(
                                        center.x - baseRadius * 0.28f,
                                        center.y - baseRadius * 0.30f,
                                    ),
                                    radius = baseRadius * 0.95f,
                                ),
                                radius = baseRadius,
                                center = center,
                            )
                            drawCircle(
                                color = palette.onSurface.copy(alpha = 0.08f),
                                radius = baseRadius,
                                center = center,
                                style = Stroke(width = 1.2f),
                            )

                            val lines = 84
                            for (i in 0 until lines) {
                                val angle = (i.toFloat() / lines) * 2 * Math.PI.toFloat()
                                val wave = if (speaking) {
                                    (sin((i * 0.55f) + spin / 18f) * 0.5f + 0.5f)
                                } else {
                                    (sin((i * 0.35f) - spin / 30f) * 0.25f + 0.35f)
                                }
                                val len = baseRadius * (0.24f + wave * 0.42f)
                                val start = baseRadius + 6f
                                val end = start + len
                                val a = angle + spin * Math.PI.toFloat() / 180f
                                drawLine(
                                    color = palette.accent.copy(alpha = if (speaking) 0.55f else 0.26f),
                                    start = Offset(
                                        center.x + cos(a) * start,
                                        center.y + sin(a) * start,
                                    ),
                                    end = Offset(
                                        center.x + cos(a) * end,
                                        center.y + sin(a) * end,
                                    ),
                                    strokeWidth = 1.5f,
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Text(
                            name,
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                            ),
                            color = palette.mutedText,
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                        if (state.phase == VoicePhase.Error) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                state.error?.takeIf { it.isNotBlank() }
                                    ?: "通话中断了，可以重新连接，或先挂断。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.danger,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 32.dp),
                            )
                        }
                        val resumeAudio = controls.onResumeAudio
                        val confirmHandsFree = controls.onConfirmHandsFree
                        val revokeHandsFree = controls.onRevokeHandsFree
                        if (state.audioFocusPaused) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (state.audioFocusPermanent) "收音被其他应用占用了，需要点一下恢复。"
                                else "收音暂时停了一下，等一会儿会自动恢复。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.danger,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 32.dp),
                            )
                            if (state.audioFocusPermanent && resumeAudio != null) {
                                Spacer(Modifier.height(6.dp))
                                CallActionButton(
                                    label = "恢复收音",
                                    icon = HugeIcons.Play,
                                    palette = palette,
                                    onClick = { resumeAudio() },
                                )
                            }
                        }
                        if (state.handsFreeTestAvailable && confirmHandsFree != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "外放回声已受控。试一下免按键，只对这台手机当前路线生效；回声大就关掉。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.mutedText,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 28.dp),
                            )
                            Spacer(Modifier.height(6.dp))
                            CallActionButton(
                                label = "本机外放自检",
                                icon = HugeIcons.Sparkles,
                                palette = palette,
                                onClick = { confirmHandsFree() },
                            )
                        } else if (state.handsFreeVerified && revokeHandsFree != null) {
                            Spacer(Modifier.height(6.dp))
                            CallActionButton(
                                label = "关闭本机免按键",
                                icon = HugeIcons.Mic01,
                                palette = palette,
                                onClick = { revokeHandsFree() },
                            )
                        }
                        if (state.phase == VoicePhase.Speaking || state.phase == VoicePhase.Waiting) {
                            Spacer(Modifier.height(8.dp))
                            CallActionButton(
                                label = "点一下打断",
                                icon = HugeIcons.StopCircle,
                                palette = palette,
                                onClick = {
                                    val action = controls.onInterruptSpeech
                                    if (action != null) action() else onInterrupt()
                                },
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            // 中间：字幕，底锚定，最多三行
            if (captionsOn) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (typingVisible) 116.dp else 164.dp)
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(palette.accent.copy(alpha = livePulse), CircleShape),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "实时字幕 · LIVE",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 3.sp),
                            color = palette.mutedText,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val shownSentences = if (typingVisible) recent.takeLast(2) else recent
                    AnimatedVisibility(
                        visible = shownSentences.isNotEmpty(),
                        enter = fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 3 },
                        exit = fadeOut(tween(200)),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            shownSentences.forEachIndexed { index, sentence ->
                                val isCurrent = index == shownSentences.lastIndex
                                Text(
                                    if (isCurrent) "“$sentence”" else sentence,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontFamily = FontFamily.Serif,
                                        fontStyle = FontStyle.Italic,
                                        lineHeight = 26.sp,
                                        fontWeight = FontWeight.Light,
                                    ),
                                    color = if (isCurrent) {
                                        palette.onSurface
                                    } else {
                                        palette.onSurface.copy(alpha = 0.4f)
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 4.dp),
                                )
                            }
                        }
                    }
                    // 37 心跳接话的短字幕
                    state.backchannel?.takeIf { it.isNotBlank() }?.let { line ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = HugeIcons.Message01,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(13.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                plain(line),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                ),
                                color = palette.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                    }
                    // 82 实时字幕：把用户刚说的话也显示出来
                    state.transcript.takeIf { it.isNotBlank() }?.let { text ->
                        Text(
                            "你：${plain(text)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.onSurface.copy(alpha = 0.55f),
                            maxLines = if (typingVisible) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                }
            } else {
                Spacer(Modifier.height(24.dp))
            }

            Spacer(Modifier.height(10.dp))

            // 底部：固定底栏，实底色，不浮在正文上
            Surface(
                color = palette.surface,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    if (typingVisible) {
                        Text(
                            statusLine,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                            ),
                            color = palette.mutedText,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                        )
                    }

                    // 静音或点「打字」时才出现的输入条。
                    AnimatedVisibility(
                        visible = typingVisible,
                        enter = fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 3 },
                        exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 3 },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(inputFocus),
                                singleLine = true,
                                shape = RoundedCornerShape(24.dp),
                                placeholder = {
                                    Text(
                                        if (muted) "已静音，打字说…" else "打字说…",
                                        color = palette.mutedText,
                                    )
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { sendDraft() }),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = palette.onSurface,
                                    unfocusedTextColor = palette.onSurface,
                                    focusedContainerColor = palette.onSurface.copy(alpha = 0.05f),
                                    unfocusedContainerColor = palette.onSurface.copy(alpha = 0.05f),
                                    focusedBorderColor = palette.accent.copy(alpha = 0.55f),
                                    unfocusedBorderColor = palette.onSurface.copy(alpha = 0.12f),
                                    cursorColor = palette.accent,
                                    focusedPlaceholderColor = palette.mutedText,
                                    unfocusedPlaceholderColor = palette.mutedText,
                                ),
                            )
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (draft.isNotBlank()) {
                                            palette.accent
                                        } else {
                                            palette.onSurface.copy(alpha = 0.08f)
                                        },
                                    )
                                    .clickable(enabled = draft.isNotBlank()) { sendDraft() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = HugeIcons.ArrowUp02,
                                    contentDescription = "发送",
                                    tint = if (draft.isNotBlank()) {
                                        palette.onAccent
                                    } else {
                                        palette.mutedText
                                    },
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    // 主键：打字、静音、挂断、私密、免提；其余收进右上角设置面板。
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.Top,
                    ) {
                        CallKey(
                            label = "打字",
                            icon = HugeIcons.Keyboard,
                            active = typingVisible,
                            palette = palette,
                            onClick = {
                                if (muted) {
                                    typingOpen = true
                                    runCatching { inputFocus.requestFocus() }
                                    keyboard?.show()
                                } else {
                                    typingOpen = !typingOpen
                                    if (!typingOpen) keyboard?.hide()
                                }
                            },
                        )
                        CallKey(
                            label = if (muted) "已静音" else "静音",
                            icon = HugeIcons.Mic01,
                            active = muted,
                            palette = palette,
                            onClick = onToggleMute,
                        )
                        CallHangUpKey(palette = palette, onClick = { requestHangUp() })
                        CallKey(
                            label = if (state.privateMode) "私密中" else "私密",
                            icon = HugeIcons.Eye,
                            active = state.privateMode,
                            palette = palette,
                            onClick = controls.onTogglePrivate,
                        )
                        CallKey(
                            label = if (speakerOn) "免提" else "听筒",
                            icon = HugeIcons.VolumeHigh,
                            active = speakerOn,
                            palette = palette,
                            onClick = {
                                speakerOn = !speakerOn
                                runCatching { audioManager.isSpeakerphoneOn = speakerOn }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            containerColor = palette.surface,
            contentColor = palette.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "通话设置",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.onSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "调整不会打断这通电话",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.mutedText,
                        )
                    }
                    TextButton(onClick = { showSheet = false }) {
                        Text("完成", color = palette.accent)
                    }
                }
                Spacer(Modifier.height(8.dp))

                CallSettingRow(
                    icon = HugeIcons.ScanText,
                    title = "实时字幕",
                    subtitle = "显示 TA 说的话、你说的话与接话",
                    palette = palette,
                ) {
                    CallSwitch(
                        checked = captionsOn,
                        onCheckedChange = { captionsOn = it },
                        palette = palette,
                    )
                }
                CallSettingRow(
                    icon = HugeIcons.Eye,
                    title = "私密模式",
                    subtitle = "把音量与音高作为状态带给 TA，语气更贴近此刻",
                    palette = palette,
                ) {
                    CallSwitch(
                        checked = state.privateMode,
                        onCheckedChange = { controls.onTogglePrivate() },
                        palette = palette,
                    )
                }
                CallSettingRow(
                    icon = HugeIcons.Moon02,
                    title = "睡眠模式",
                    subtitle = "安静 ${state.sleepAfterSeconds} 秒后暂停采集，点「唤醒」继续",
                    palette = palette,
                ) {
                    CallSwitch(
                        checked = state.sleepMode,
                        onCheckedChange = { controls.onToggleSleep() },
                        palette = palette,
                    )
                }
                if (state.sleepMode) {
                    Text(
                        "安静多久后睡去",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.mutedText,
                        modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SLEEP_PRESETS.forEach { preset ->
                            CallPill(
                                label = "${preset}秒",
                                selected = state.sleepAfterSeconds == preset,
                                palette = palette,
                                onClick = { controls.onSleepAfterChange(preset) },
                            )
                        }
                    }
                }
                CallSettingRow(
                    icon = HugeIcons.Pulse01,
                    title = "通话心跳",
                    subtitle = "隔几句轻轻停一下，偶尔补一句短接话",
                    palette = palette,
                ) {
                    CallSwitch(
                        checked = state.heartbeatEnabled,
                        onCheckedChange = { controls.onToggleHeartbeat() },
                        palette = palette,
                    )
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    "想做点什么",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CallActionButton(
                        label = "打断",
                        icon = HugeIcons.StopCircle,
                        palette = palette,
                        onClick = {
                            showSheet = false
                            val action = controls.onInterruptSpeech
                            if (action != null) action() else onInterrupt()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    CallActionButton(
                        label = "重念",
                        icon = HugeIcons.Refresh,
                        palette = palette,
                        onClick = {
                            showSheet = false
                            onReroll()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    CallActionButton(
                        label = "看一眼",
                        icon = HugeIcons.Eye,
                        palette = palette,
                        onClick = {
                            showSheet = false
                            onLook()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (state.sleeping || state.reconnecting || controls.conversationId.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.sleeping) {
                            CallActionButton(
                                label = "唤醒",
                                icon = HugeIcons.Sparkles,
                                palette = palette,
                                onClick = { controls.onWake() },
                            )
                        }
                        if (state.reconnecting) {
                            CallActionButton(
                                label = "立即重连 ${state.reconnectAttempt}/${state.maxReconnectAttempts}",
                                icon = HugeIcons.Refresh,
                                palette = palette,
                                onClick = { controls.onReconnectNow() },
                            )
                        }
                        if (controls.conversationId.isNotBlank()) {
                            val playing = archivePlayer?.isPlaying == true
                            CallActionButton(
                                label = if (playing) "停止回放" else "重播归档",
                                icon = if (playing) HugeIcons.Stop else HugeIcons.Play,
                                palette = palette,
                                onClick = {
                                    // 79 重播归档：重播这通电话里最近说出口的一句
                                    val entry = VoiceArchiveStore.latest(context, controls.conversationId)
                                    if (entry != null) {
                                        val file = VoiceArchiveStore.fileOf(
                                            context,
                                            controls.conversationId,
                                            entry,
                                        )
                                        VoiceBubbleMaker.togglePlay(
                                            path = file.absolutePath,
                                            player = archivePlayer,
                                            onReleased = { archivePlayer = it },
                                            context = context,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    "通话底色",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.mutedText,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VOICE_CALL_PALETTES.forEachIndexed { index, item ->
                        CallPill(
                            label = item.name,
                            selected = paletteIndex == index,
                            palette = palette,
                            leadingColor = item.accent,
                            onClick = { paletteIndex = index },
                        )
                    }
                }
            }
        }
    }

    // 82 挂断后可选开新会话（先挂断再开，避免旧通话残留）
    if (showStartNewDialog) {
        AlertDialog(
            onDismissRequest = { showStartNewDialog = false },
            containerColor = palette.surface,
            titleContentColor = palette.onSurface,
            textContentColor = palette.mutedText,
            title = { Text("结束这通电话？") },
            text = { Text("已聊 $timer。挂断后要不要顺手开一段新会话？") },
            confirmButton = {
                TextButton(onClick = {
                    showStartNewDialog = false
                    onHangUp()
                    controls.onStartNewConversation?.invoke()
                }) { Text("开新会话", color = palette.accent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    showStartNewDialog = false
                    onHangUp()
                }) { Text("留在原会话", color = palette.mutedText) }
            },
        )
    }
}

@Composable
private fun CallCircleButton(
    icon: ImageVector,
    description: String,
    container: Color,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(container)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun CallKey(
    label: String,
    icon: ImageVector,
    active: Boolean,
    palette: VoiceCallPalette,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.width(56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier.height(64.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(
                        if (active) palette.accent else palette.onSurface.copy(alpha = 0.08f),
                    )
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = if (active) palette.onAccent else palette.onSurface.copy(alpha = 0.85f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            label,
            fontSize = 10.sp,
            color = if (active) palette.accent else palette.mutedText,
            maxLines = 1,
        )
    }
}

@Composable
private fun CallHangUpKey(
    palette: VoiceCallPalette,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.width(64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(palette.danger)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.Cancel01,
                contentDescription = "挂断",
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            "挂断",
            fontSize = 10.sp,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 1,
        )
    }
}

@Composable
private fun CallSettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    palette: VoiceCallPalette,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.onSurface.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.onSurface.copy(alpha = 0.8f),
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurface,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.mutedText,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun CallSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    palette: VoiceCallPalette,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = palette.surface,
            checkedTrackColor = palette.accent,
            checkedBorderColor = palette.accent,
            uncheckedThumbColor = palette.mutedText,
            uncheckedTrackColor = palette.onSurface.copy(alpha = 0.10f),
            uncheckedBorderColor = palette.onSurface.copy(alpha = 0.24f),
        ),
    )
}

@Composable
private fun CallPill(
    label: String,
    selected: Boolean,
    palette: VoiceCallPalette,
    onClick: () -> Unit,
    leadingColor: Color? = null,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (selected) palette.accent.copy(alpha = 0.18f) else palette.onSurface.copy(alpha = 0.06f),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingColor != null) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(leadingColor, CircleShape),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) palette.accent else palette.onSurface.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun CallActionButton(
    label: String,
    icon: ImageVector,
    palette: VoiceCallPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(palette.onSurface.copy(alpha = 0.07f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.onSurface.copy(alpha = 0.85f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = palette.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
