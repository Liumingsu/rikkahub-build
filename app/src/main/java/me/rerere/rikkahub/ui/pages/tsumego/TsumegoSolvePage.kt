package me.rerere.rikkahub.ui.pages.tsumego

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.uuid.Uuid
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.go.GoEngine
import me.rerere.rikkahub.data.go.TsumegoProblem
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.pages.gogame.GoSkin
import me.rerere.rikkahub.ui.pages.gogame.SkyBackdrop
import me.rerere.rikkahub.ui.pages.gogame.drawStarBoard
import me.rerere.rikkahub.ui.pages.gogame.loadBoardAlpha
import me.rerere.rikkahub.ui.pages.gogame.loadGoSkin
import me.rerere.rikkahub.ui.pages.gogame.paletteOf
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 做题的整页界面，跟对局共用同一套星轨背景和棋盘。
 */
@Composable
fun TsumegoSolvePage(
    problem: TsumegoProblem,
    index: Int,
    total: Int,
    onClose: () -> Unit,
    onSolved: () -> Unit,
) {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()

    val skin = remember { loadGoSkin(context) }
    val pal = remember(skin) { paletteOf(skin) }
    val boardAlpha = remember { loadBoardAlpha(context) }

    var board by remember(problem.id) { mutableStateOf(problem.initialBoard()) }
    var cur by remember(problem.id) { mutableStateOf(-1) }
    var ko by remember(problem.id) { mutableStateOf(-1) }
    var status by remember(problem.id) { mutableStateOf("点一个点，再按确认") }
    var solved by remember(problem.id) { mutableStateOf(false) }
    var wrongAt by remember(problem.id) { mutableStateOf(-1) }
    var pending by remember(problem.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    var moveCount by remember(problem.id) { mutableStateOf(0) }
    var lastIdx by remember(problem.id) { mutableStateOf(-1) }
    var wrongCount by remember(problem.id) { mutableStateOf(0) }
    var revealed by remember(problem.id) { mutableStateOf(false) }

    val convId = remember {
        GamePrefs.lastConversationId(context)?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    }
    val convFlow = remember(convId) { convId?.let { chatService.getConversationFlow(it) } }
    val conv by (convFlow?.collectAsState() ?: remember { mutableStateOf(null) })
    val hisWords = remember(conv) {
        conv?.currentMessages
            ?.lastOrNull { it.role == MessageRole.ASSISTANT }
            ?.parts
            ?.filterIsInstance<UIMessagePart.Text>()
            ?.joinToString("") { it.text }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    val motion = rememberInfiniteTransition(label = "tsumego-sky")
    val spin by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(48_000), RepeatMode.Restart),
        label = "spin",
    )
    val twinkle by motion.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_600), RepeatMode.Reverse),
        label = "twinkle",
    )

    val useTree = problem.nodes.isNotEmpty()
    val linear = problem.solutionPoints()
    val herStone = problem.toPlay

    fun kidsOf(parent: Int) = problem.nodes.withIndex().filter { it.value.p == parent }

    /** 正确答案在哪一片，只给方向不给点。 */
    fun directionHint(): String {
        val (ax, ay) = if (useTree) {
            kidsOf(cur).firstOrNull()?.let { it.value.x to it.value.y } ?: return ""
        } else {
            linear.getOrNull(moveCount) ?: return ""
        }
        val half = problem.size / 2.0
        val third = problem.size / 6.0
        val dx = ax - half
        val dy = ay - half
        val horizontal = when {
            dx < -third -> "左"
            dx > third -> "右"
            else -> ""
        }
        val vertical = when {
            dy < -third -> "上"
            dy > third -> "下"
            else -> ""
        }
        val where = when {
            horizontal.isEmpty() && vertical.isEmpty() -> "中间"
            vertical.isEmpty() -> horizontal + "边"
            horizontal.isEmpty() -> vertical + "边"
            else -> horizontal + vertical
        }
        return where
    }

    /** 提示点：只在看过答案之后才画。 */
    fun hintIndex(): Int {
        if (!revealed) return -1
        val (ax, ay) = if (useTree) {
            kidsOf(cur).firstOrNull()?.let { it.value.x to it.value.y } ?: return -1
        } else {
            linear.getOrNull(moveCount) ?: return -1
        }
        return GoEngine.index(problem.size, ax, ay)
    }


    fun applyMove(x: Int, y: Int, color: Int): Boolean {
        return when (val r = GoEngine.play(board, problem.size, x, y, color, ko)) {
            is GoEngine.MoveResult.Ok -> {
                board = r.board
                ko = GoEngine.koPointAfter(board, problem.size, x, y, r.captured)
                lastIdx = GoEngine.index(problem.size, x, y)
                moveCount += 1
                true
            }
            else -> false
        }
    }

    fun finishIfDone(): Boolean {
        if (!useTree) return false
        if (kidsOf(cur).isEmpty()) {
            solved = true
            status = "做对了"
            onSolved()
            return true
        }
        return false
    }

    fun autoAdvance() {
        while (true) {
            if (finishIfDone()) return
            val kids = kidsOf(cur)
            if (kids.isEmpty()) return
            val theirs = kids.filter { it.value.c != problem.toPlay }
            if (theirs.isEmpty()) {
                status = "继续，轮到你"
                return
            }
            val k = theirs.first()
            if (!applyMove(k.value.x, k.value.y, k.value.c)) {
                status = "这题的主线有点问题"
                return
            }
            cur = k.index
        }
    }

    fun confirmMove() {
        val (x, y) = pending ?: return
        if (solved) return

        if (useTree) {
            val hit = kidsOf(cur).firstOrNull { it.value.x == x && it.value.y == y }
            if (hit == null) {
                wrongAt = GoEngine.index(problem.size, x, y)
                wrongCount += 1
                val dir = directionHint()
                status = if (dir.isBlank()) "不对，再看看" else "不对，往${dir}那边想"
                pending = null
                return
            }
            if (!applyMove(x, y, hit.value.c)) {
                status = "这一手不合法"
                return
            }
            cur = hit.index
            wrongAt = -1
            pending = null
            autoAdvance()
            return
        }

        val want = linear.getOrNull(moveCount)
        if (want == null || want.first != x || want.second != y) {
            wrongAt = GoEngine.index(problem.size, x, y)
            wrongCount += 1
            val dir = directionHint()
            status = if (dir.isBlank()) "不对，再看看" else "不对，往${dir}那边想"
            pending = null
            return
        }
        val stone = if (moveCount % 2 == 0) problem.toPlay
        else if (problem.toPlay == GoEngine.BLACK) GoEngine.WHITE else GoEngine.BLACK
        if (!applyMove(x, y, stone)) {
            status = "这一手不合法"
            return
        }
        wrongAt = -1
        pending = null
        if (moveCount >= linear.size) {
            solved = true
            status = "做对了"
            onSolved()
            return
        }
        val reply = linear.getOrNull(moveCount)
        if (reply != null) {
            val replyStone = if (moveCount % 2 == 0) problem.toPlay
            else if (problem.toPlay == GoEngine.BLACK) GoEngine.WHITE else GoEngine.BLACK
            applyMove(reply.first, reply.second, replyStone)
            if (moveCount >= linear.size) {
                solved = true
                onSolved()
                status = "做对了"
            } else {
                status = "继续"
            }
        }
    }

    fun askHim() {
        val id = convId ?: return
        val sb = StringBuilder()
        sb.append("题名：").append(problem.name).append("（").append(problem.level).append("）\n")
        sb.append("她").append(if (herStone == GoEngine.BLACK) "执黑" else "执白")
            .append("，卡住了，问你这题怎么想。\n\n")
        sb.append("当前局面（X 黑 O 白，行号在左边）：\n")
        for (y in 0 until problem.size) {
            sb.append(y + 1).append(' ')
            for (x in 0 until problem.size) {
                sb.append(
                    when (board[y * problem.size + x]) {
                        GoEngine.BLACK -> 'X'
                        GoEngine.WHITE -> 'O'
                        else -> '.'
                    }
                ).append(' ')
            }
            sb.append('\n')
        }
        sb.append("\n她已经下了 ").append(moveCount).append(" 手。")
        sb.append("别直接说答案，讲先看什么、哪块棋气紧。")
        chatService.postHerAction(
            conversationId = id,
            key = "tsumego:" + System.currentTimeMillis(),
            herText = "这题我有点卡住了，你怎么想？",
            notice = UIMessagePart.Notice(title = "围棋题", text = sb.toString()),
        )
    }

    fun restart() {
        board = problem.initialBoard()
        cur = -1
        ko = -1
        solved = false
        wrongAt = -1
        pending = null
        moveCount = 0
        lastIdx = -1
        wrongCount = 0
        revealed = false
        status = "重来一次，点一个点"
    }

    BackHandler(enabled = true) { onClose() }

    val boardList = remember(board) { board.toList() }

    Box(modifier = Modifier.fillMaxSize()) {
        SkyBackdrop(pal, skin, spin, twinkle)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(pal.chipBg, CircleShape)
                        .clickable { onClose() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        HugeIcons.ArrowLeft01,
                        contentDescription = "返回",
                        modifier = Modifier.size(17.dp),
                        tint = pal.chipText,
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        problem.name,
                        color = pal.chipText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (herStone == GoEngine.BLACK) "你执黑" else "你执白",
                        color = pal.chipSub,
                        fontSize = 11.sp,
                    )
                }
                Text(
                    "$index / $total",
                    color = pal.chipSub,
                    fontSize = 12.sp,
                )
            }

            Spacer(Modifier.height(12.dp))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .pointerInput(problem.id, cur, solved) {
                        detectTapGestures { offset ->
                            if (solved) return@detectTapGestures
                            val cell = size.width / (problem.size + 1f)
                            val origin = cell
                            val x = ((offset.x - origin) / cell + 0.5f).toInt()
                            val y = ((offset.y - origin) / cell + 0.5f).toInt()
                            if (x !in 0 until problem.size || y !in 0 until problem.size) {
                                return@detectTapGestures
                            }
                            if (board[y * problem.size + x] != GoEngine.EMPTY) return@detectTapGestures
                            pending = if (pending == (x to y)) null else (x to y)
                        }
                    },
            ) {
                drawStarBoard(
                    board = boardList,
                    size = problem.size,
                    pal = pal,
                    lastIdx = lastIdx,
                    wrongIdx = wrongAt,
                    hintIdx = hintIndex(),
                    pending = pending,
                    pulse = twinkle,
                    boardAlpha = boardAlpha,
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    status,
                    color = pal.chipText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                if (wrongCount >= 2 && !solved && !revealed) {
                    MoonlightTextButtonCompat(onClick = { revealed = true }) {
                        Text("看一眼答案", color = pal.accent, fontSize = 12.sp)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (hisWords != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(pal.chipBg, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                ) {
                    Text(
                        "他刚说",
                        color = pal.chipSub,
                        fontSize = 11.sp,
                    )
                    Text(
                        hisWords,
                        color = pal.chipText,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(
                        if (pending != null && !solved) pal.accent else pal.buttonBg,
                        RoundedCornerShape(25.dp),
                    )
                    .clickable(enabled = pending != null && !solved) { confirmMove() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when {
                        solved -> "做对了"
                        pending == null -> "先点一个点"
                        else -> "确认下在这里"
                    },
                    color = if (pending != null && !solved) Color.White else pal.buttonText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoonlightTextButtonCompat(onClick = { restart() }) {
                    Text("重来", color = pal.chipSub, fontSize = 13.sp)
                }
                MoonlightTextButtonCompat(onClick = onClose) {
                    Text("关掉", color = pal.chipSub, fontSize = 13.sp)
                }
                MoonlightTextButtonCompat(onClick = { askHim() }) {
                    Text("问先生", color = pal.accent, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}
