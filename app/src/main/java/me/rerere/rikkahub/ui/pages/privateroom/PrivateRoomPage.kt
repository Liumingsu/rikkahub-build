package me.rerere.rikkahub.ui.pages.privateroom

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.rikkahub.data.privateroom.PrivateRoomStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors

private const val MIN_PATTERN_POINTS = 4
private const val MAX_WRONG_ATTEMPTS = 3
private const val COOLDOWN_MILLIS = 3_000L

/**
 * 私密室：默认关闭。开启后进入要画对九宫格图案；画错会抖一下，
 * 连错 3 次要等 3 秒。里面先放一份私密笔记和一个隐藏入口占位。
 * 只想锁这一页，不改 App 启动流程。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateRoomPage() {
    val context = LocalContext.current
    val state by PrivateRoomStore.state.collectAsState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var loaded by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }
    var setupMode by remember { mutableStateOf(false) }
    var setupFirst by remember { mutableStateOf<List<Int>?>(null) }
    var setupMessage by remember { mutableStateOf("") }
    var lockMessage by remember { mutableStateOf("") }
    var wrongCount by remember { mutableStateOf(0) }
    var cooldownUntil by remember { mutableStateOf(0L) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var showClearDialog by remember { mutableStateOf(false) }
    var shakeKey by remember { mutableStateOf(0) }

    LaunchedEffect(Unit) {
        PrivateRoomStore.ensureLoaded(context)
        val current = PrivateRoomStore.state.value
        unlocked = !(current.enabled && current.patternHash != null)
        loaded = true
    }

    LaunchedEffect(cooldownUntil) {
        if (cooldownUntil == 0L) return@LaunchedEffect
        while (System.currentTimeMillis() < cooldownUntil) {
            now = System.currentTimeMillis()
            delay(100)
        }
        now = System.currentTimeMillis()
        cooldownUntil = 0L
        wrongCount = 0
        lockMessage = ""
    }

    val cooldownSeconds =
        if (cooldownUntil > now) (((cooldownUntil - now) + 999) / 1000).toInt() else 0

    fun cancelSetup() {
        setupMode = false
        setupFirst = null
        setupMessage = ""
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("私密室") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
                actions = {
                    if (loaded && !setupMode && state.enabled && unlocked) {
                        TextButton(onClick = {
                            unlocked = false
                            lockMessage = ""
                            wrongCount = 0
                        }) { Text("锁定") }
                    }
                },
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        if (loaded) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    setupMode -> {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = if (setupFirst == null) "画一个图案，至少连 4 个点" else "再画一次确认",
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                                PatternLockBoard(
                                    enabled = true,
                                    shakeKey = shakeKey,
                                    onPattern = { pattern ->
                                        val first = setupFirst
                                        if (first == null) {
                                            setupFirst = pattern
                                            setupMessage = ""
                                        } else if (first == pattern) {
                                            PrivateRoomStore.setPattern(context, pattern)
                                            setupFirst = null
                                            setupMode = false
                                            unlocked = true
                                            setupMessage = ""
                                            lockMessage = ""
                                        } else {
                                            setupFirst = null
                                            setupMessage = "两次画的图案不一样，请重新设置"
                                            shakeKey++
                                        }
                                    },
                                    onTooShort = { setupMessage = "至少连接 4 个点" },
                                )
                                if (setupMessage.isNotEmpty()) {
                                    Text(
                                        text = setupMessage,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                TextButton(onClick = { cancelSetup() }) { Text("取消") }
                            }
                        }
                    }

                    state.enabled && !unlocked -> {
                        item {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = "画出你的图案",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                PatternLockBoard(
                                    enabled = cooldownSeconds == 0,
                                    shakeKey = shakeKey,
                                    onPattern = { pattern ->
                                        if (PrivateRoomStore.verify(pattern)) {
                                            unlocked = true
                                            wrongCount = 0
                                            lockMessage = ""
                                        } else {
                                            wrongCount += 1
                                            shakeKey++
                                            if (wrongCount >= MAX_WRONG_ATTEMPTS) {
                                                wrongCount = 0
                                                val currentTime = System.currentTimeMillis()
                                                now = currentTime
                                                lockMessage = "错太多次了，请等 3 秒再试"
                                                cooldownUntil = currentTime + COOLDOWN_MILLIS
                                            } else {
                                                lockMessage = "图案不对，还可以再试 ${MAX_WRONG_ATTEMPTS - wrongCount} 次"
                                            }
                                        }
                                    },
                                    onTooShort = { lockMessage = "至少连接 4 个点" },
                                )
                                val statusText = when {
                                    cooldownSeconds > 0 -> "错太多次了，请 $cooldownSeconds 秒后再试"
                                    lockMessage.isNotEmpty() -> lockMessage
                                    else -> "至少连 4 个点，画对才能进"
                                }
                                Text(
                                    text = statusText,
                                    color = if (cooldownSeconds > 0 || lockMessage.isNotEmpty()) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                )
                                TextButton(onClick = { showClearDialog = true }) { Text("忘记图案？清空私密室") }
                            }
                        }
                    }

                    else -> {
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("私密笔记", style = MaterialTheme.typography.titleMedium)
                                    OutlinedTextField(
                                        value = state.note,
                                        onValueChange = { PrivateRoomStore.setNote(context, it) },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = { Text("这里只有你自己看") },
                                        minLines = 4,
                                        maxLines = 10,
                                    )
                                }
                            }
                        }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text("隐藏的入口", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "占位：以后可以在这里放只属于你的入口。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        item {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "进入私密室要画图案",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                text = if (state.enabled) {
                                                    "已开启：每次进入都要画对图案"
                                                } else {
                                                    "已关闭：进入私密室不需要图案"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Switch(
                                            checked = state.enabled,
                                            onCheckedChange = { on ->
                                                if (on) {
                                                    if (state.patternHash == null) {
                                                        setupMode = true
                                                        setupFirst = null
                                                        setupMessage = ""
                                                    } else {
                                                        PrivateRoomStore.enable(context)
                                                        unlocked = false
                                                        wrongCount = 0
                                                        lockMessage = "已开启私密室，请画图案进入"
                                                    }
                                                } else {
                                                    PrivateRoomStore.disable(context)
                                                    unlocked = true
                                                }
                                            },
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = {
                                            setupMode = true
                                            setupFirst = null
                                            setupMessage = ""
                                        }) {
                                            Text(if (state.patternHash == null) "设置图案" else "重设图案")
                                        }
                                        TextButton(onClick = { showClearDialog = true }) { Text("清空私密室") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空私密室") },
            text = { Text("会清掉图案和私密笔记，私密室回到未开启状态。确定要清空吗？") },
            confirmButton = {
                TextButton(onClick = {
                    PrivateRoomStore.clear(context)
                    showClearDialog = false
                    unlocked = true
                    setupMode = false
                    setupFirst = null
                    setupMessage = ""
                    lockMessage = ""
                    wrongCount = 0
                    cooldownUntil = 0L
                }) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 九宫格绘制板：只负责收集手势和画线，不判断对错。
 * 手指抬起时把 >=4 个点的序列回调出去，由页面决定是设图案还是验图案。
 */
@Composable
private fun PatternLockBoard(
    enabled: Boolean,
    shakeKey: Int,
    onPattern: (List<Int>) -> Unit,
    onTooShort: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    var selected by remember { mutableStateOf<List<Int>>(emptyList()) }
    var pointer by remember { mutableStateOf<Offset?>(null) }
    val currentOnPattern = rememberUpdatedState(onPattern)
    val currentOnTooShort = rememberUpdatedState(onTooShort)

    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakeKey) {
        if (shakeKey > 0) {
            shake.snapTo(0f)
            shake.animateTo(
                targetValue = 0f,
                animationSpec = keyframes<Float> {
                    durationMillis = 360
                    -18f at 40
                    18f at 100
                    -12f at 170
                    12f at 240
                    -6f at 300
                },
            )
        }
    }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .graphicsLayer { translationX = shake.value }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { start ->
                        selected = emptyList()
                        pointer = start
                        nearestDot(start, size)?.let { selected = selected + it }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        pointer = change.position
                        nearestDot(change.position, size)?.let { dot ->
                            if (dot !in selected) selected = selected + dot
                        }
                    },
                    onDragEnd = {
                        val result = selected
                        selected = emptyList()
                        pointer = null
                        if (result.size >= MIN_PATTERN_POINTS) {
                            currentOnPattern.value(result)
                        } else if (result.isNotEmpty()) {
                            currentOnTooShort.value()
                        }
                    },
                    onDragCancel = {
                        selected = emptyList()
                        pointer = null
                    },
                )
            },
    ) {
        val strokeWidth = 3.dp.toPx()
        val dotRadius = size.minDimension * 0.032f
        val lineColor = primary.copy(alpha = 0.75f)

        for (index in 0 until selected.size - 1) {
            drawLine(
                color = lineColor,
                start = dotCenter(selected[index], size.width, size.height),
                end = dotCenter(selected[index + 1], size.width, size.height),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
        val pointerPosition = pointer
        val last = selected.lastOrNull()
        if (last != null && pointerPosition != null) {
            drawLine(
                color = primary.copy(alpha = 0.45f),
                start = dotCenter(last, size.width, size.height),
                end = pointerPosition,
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
        for (index in 0..8) {
            val center = dotCenter(index, size.width, size.height)
            if (index in selected) {
                drawCircle(color = primary.copy(alpha = 0.2f), radius = dotRadius * 2.1f, center = center)
                drawCircle(color = primary, radius = dotRadius * 1.25f, center = center)
            } else {
                drawCircle(
                    color = onSurfaceVariant.copy(alpha = 0.5f),
                    radius = dotRadius,
                    center = center,
                    style = Stroke(width = strokeWidth),
                )
            }
        }
    }
}

private fun dotCenter(index: Int, width: Float, height: Float): Offset {
    val col = index % 3
    val row = index / 3
    return Offset((col + 0.5f) * width / 3f, (row + 0.5f) * height / 3f)
}

private fun nearestDot(position: Offset, boardSize: IntSize): Int? {
    if (boardSize.width <= 0 || boardSize.height <= 0) return null
    val hitRadius = minOf(boardSize.width, boardSize.height) / 7f
    var bestIndex: Int? = null
    var bestDistance = Float.MAX_VALUE
    for (index in 0..8) {
        val center = dotCenter(index, boardSize.width.toFloat(), boardSize.height.toFloat())
        val distance = (center - position).getDistance()
        if (distance < bestDistance) {
            bestDistance = distance
            bestIndex = index
        }
    }
    return bestIndex?.takeIf { bestDistance <= hitRadius }
}
