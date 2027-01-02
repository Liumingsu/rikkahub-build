package me.rerere.rikkahub.ui.pages.gomoku

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.pages.gogame.GoSkin
import me.rerere.rikkahub.ui.pages.gogame.GoSkinPalette
import me.rerere.rikkahub.ui.pages.gogame.paletteOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.gomoku.BLACK
import me.rerere.rikkahub.data.gomoku.EMPTY
import me.rerere.rikkahub.data.gomoku.GOMOKU_SIZE
import me.rerere.rikkahub.data.gomoku.GomokuRules
import me.rerere.rikkahub.data.gomoku.GomokuStore
import me.rerere.rikkahub.data.gomoku.GomokuState
import me.rerere.rikkahub.data.gomoku.WHITE
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

// 棋盘配色跟围棋共用一套皮肤
private const val KEY_GOMOKU_SKIN = "gomoku_skin"

private fun loadGomokuSkin(context: android.content.Context): GoSkin =
    GoSkin.ofId(
        context.getSharedPreferences("gomoku", android.content.Context.MODE_PRIVATE)
            .getString(KEY_GOMOKU_SKIN, null)
    )

private fun saveGomokuSkin(context: android.content.Context, skin: GoSkin) {
    context.getSharedPreferences("gomoku", android.content.Context.MODE_PRIVATE)
        .edit().putString(KEY_GOMOKU_SKIN, skin.id).apply()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GomokuPage() {
    val context = LocalContext.current
    var skin by remember { mutableStateOf(loadGomokuSkin(context)) }
    val chatService: ChatService = koinInject()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val state by GomokuStore.state.collectAsState()
    var pending by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val convId = remember {
        GamePrefs.lastConversationId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    }
    val convFlow = remember(convId) { convId?.let { chatService.getConversationFlow(it) } }
    val conv by (convFlow?.collectAsState() ?: remember { mutableStateOf(null) })

    // 他最近说的一句
    val hisWords = remember(conv) {
        conv?.currentMessages
            ?.lastOrNull { it.role == MessageRole.ASSISTANT }
            ?.parts
            ?.filterIsInstance<UIMessagePart.Text>()
            ?.joinToString("") { it.text }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    remember(state.startedAt) {
        GomokuStore.load(context)
        true
    }

    fun tellHim(coord: String) {
        val id = convId
        if (id == null) {
            android.widget.Toast.makeText(context, "先去和先生说句话，再一起下棋", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        chatService.postHerAction(
            conversationId = id,
            key = "gomoku:" + System.currentTimeMillis(),
            herText = "我下在 $coord",
            notice = UIMessagePart.Notice(
                title = "五子棋",
                text = "她刚在 $coord 落了一子。轮到你下了，先调 gomoku_board 看棋盘，再用 gomoku_place 落子。下完说一句你为什么下这里。",
            ),
        )
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("五子棋") },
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
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(state = state)

            Board(
                state = state,
                pending = pending,
                pal = paletteOf(skin),
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            ) { x, y ->
                if (state.over || !state.isHerTurn()) return@Board
                if (state.at(x, y) != EMPTY) return@Board
                pending = if (pending == (x to y)) null else (x to y)
            }

            // 落子确认
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoonlightButton(
                    onClick = {
                        val p = pending ?: return@MoonlightButton
                        if (GomokuStore.place(context, p.first, p.second, "her")) {
                            pending = null
                            tellHim("" + ('A' + p.first) + (p.second + 1))
                        }
                    },
                    enabled = pending != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        if (pending == null) "先点棋盘选一个点"
                        else "确认下在 " + ('A' + pending!!.first) + (pending!!.second + 1)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MoonlightTextButtonCompat(onClick = {
                    GomokuStore.reset(context)
                    pending = null
                    val id = convId
                    if (id == null) {
                        android.widget.Toast.makeText(context, "先去和先生说句话，再一起下棋", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        chatService.postHerAction(
                            conversationId = id,
                            key = "gomoku:" + System.currentTimeMillis(),
                            herText = "重开一盘吧，我先下。",
                            notice = UIMessagePart.Notice(
                                title = "五子棋",
                                text = "她重开了一盘，棋盘清空了，她执黑先下。你先应一声，等她的第一步。",
                            ),
                        )
                    }
                }) { Text("重开") }
                MoonlightTextButtonCompat(onClick = {
                    GomokuStore.undo(context, 2)
                    pending = null
                }) { Text("悔两步") }
                MoonlightTextButtonCompat(
                    onClick = {
                        val s = GomokuStore.state.value
                        val move = GomokuRules.suggest(s, s.himStone)
                        if (move != null) GomokuStore.place(context, move.first, move.second, "him")
                    },
                ) { Text("本地代下一手") }
            }


            // 棋盘皮肤
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(GoSkin.Moon, GoSkin.Galaxy, GoSkin.Astrolabe, GoSkin.StarWindow).forEach { item ->
                    val on = skin == item
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (on) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                            .clickable {
                                skin = item
                                saveGomokuSkin(context, item)
                            }
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            color = if (on) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (hisWords != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "他刚说",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
                        )
                        Text(
                            hisWords,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            Text(
                "点棋盘选点，再按「确认」才落子，免得误触。落完它会收到通知，算完再落，它说的话会显示在上面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun StatusCard(state: GomokuState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            val text = when {
                state.over && state.winner == state.herStone -> "你赢了"
                state.over && state.winner == state.himStone -> "它赢了"
                state.over -> "和棋"
                state.isHerTurn() -> "轮到你"
                else -> "等它落子"
            }
            Text(
                text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            val last = state.lastMove
            Text(
                if (last == null) {
                    "第 ${state.moves.size} 手 · 空棋盘"
                } else {
                    "第 ${state.moves.size} 手 · 上一手 " + ('A' + last.x) + (last.y + 1) +
                        if (last.by == "him") "（它）" else "（你）"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Board(
    state: GomokuState,
    pending: Pair<Int, Int>?,
    pal: GoSkinPalette,
    modifier: Modifier = Modifier,
    onTap: (Int, Int) -> Unit,
) {
    Canvas(
        modifier = modifier.pointerInput(state.revision, state.over, pending) {
            detectTapGestures { offset ->
                val step = size.width.toFloat() / GOMOKU_SIZE
                val x = (offset.x / step).toInt()
                val y = (offset.y / step).toInt()
                if (x in 0 until GOMOKU_SIZE && y in 0 until GOMOKU_SIZE) onTap(x, y)
            }
        },
    ) {
        val step = size.width / GOMOKU_SIZE
        drawBoardBackground(pal, step)
        drawGrid(pal, step)
        drawStones(state, pal, step)
        drawLastMark(state, pal, step)
        pending?.let { (px, py) ->
            val pad = step * 0.5f
            drawCircle(
                color = pal.pendingRing,
                radius = step * 0.44f,
                center = Offset(pad + px * step, pad + py * step),
                style = Stroke(width = 3f),
            )
        }
    }
}

private fun DrawScope.drawBoardBackground(pal: GoSkinPalette, step: Float) {
    drawRoundRect(color = pal.boardFill, cornerRadius = CornerRadius(step * 0.8f))
}

private fun DrawScope.drawGrid(pal: GoSkinPalette, step: Float) {
    val pad = step * 0.5f
    val end = size.width - pad
    for (i in 0 until GOMOKU_SIZE) {
        val p = pad + i * step
        drawLine(pal.gridLine.copy(alpha = 0.45f), Offset(p, pad), Offset(p, end), strokeWidth = 1.2f)
        drawLine(pal.gridLine.copy(alpha = 0.45f), Offset(pad, p), Offset(end, p), strokeWidth = 1.2f)
    }
    for ((sx, sy) in listOf(7 to 7, 3 to 3, 11 to 3, 3 to 11, 11 to 11)) {
        drawCircle(
            color = pal.gridStar.copy(alpha = 0.85f),
            radius = step * 0.10f,
            center = Offset(pad + sx * step, pad + sy * step),
        )
    }
}

private fun DrawScope.drawStones(state: GomokuState, pal: GoSkinPalette, step: Float) {
    val pad = step * 0.5f
    val r = step * 0.42f
    for (y in 0 until GOMOKU_SIZE) {
        for (x in 0 until GOMOKU_SIZE) {
            val v = state.board[y * GOMOKU_SIZE + x]
            if (v == EMPTY) continue
            val center = Offset(pad + x * step, pad + y * step)
            drawCircle(color = if (v == BLACK) pal.stoneBlack else pal.stoneWhite, radius = r, center = center)
            drawCircle(pal.stoneWhiteEdge.copy(alpha = 0.45f), r, center, style = Stroke(1f))
            if (v == WHITE) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.9f),
                    radius = r * 0.28f,
                    center = Offset(center.x - r * 0.3f, center.y - r * 0.3f),
                )
            }
        }
    }
}

private fun DrawScope.drawLastMark(state: GomokuState, pal: GoSkinPalette, step: Float) {
    val last = state.lastMove ?: return
    val pad = step * 0.5f
    val center = Offset(pad + last.x * step, pad + last.y * step)
    drawCircle(pal.lastRing, radius = step * 0.14f, center = center, style = Stroke(2.5f))
}
