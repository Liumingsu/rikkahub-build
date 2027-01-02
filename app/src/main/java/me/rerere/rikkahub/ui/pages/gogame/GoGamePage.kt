package me.rerere.rikkahub.ui.pages.gogame

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.uuid.Uuid
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.InLove
import me.rerere.hugeicons.stroke.Logout03
import me.rerere.hugeicons.stroke.PaintBrush01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Undo
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.go.GoEngine
import me.rerere.rikkahub.data.go.GoGameState
import me.rerere.rikkahub.data.go.GoGameStore
import me.rerere.rikkahub.data.go.goLetter
import me.rerere.rikkahub.service.ChatService
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightModalBottomSheet
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightSlider
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoGamePage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val navController = me.rerere.rikkahub.ui.context.LocalNavController.current

    val state by GoGameStore.state.collectAsState()
    var skin by remember { mutableStateOf(loadGoSkin(context)) }
    val pal = remember(skin) { paletteOf(skin) }
    var boardAlpha by remember { mutableStateOf(loadBoardAlpha(context)) }

    var pending by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var showSkinPicker by remember { mutableStateOf(false) }
    var showNewGame by remember { mutableStateOf(false) }
    var showResign by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var chosenSize by remember { mutableStateOf(state.size) }
    // 她这手落在哪，以及她要不要在这个基础上说一句
    var myMove by remember { mutableStateOf<String?>(null) }
    var myNote by remember { mutableStateOf<String?>(null) }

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

    remember(state.startedAt) {
        GoGameStore.load(context)
        true
    }

    // 背景慢慢转动
    val motion = rememberInfiniteTransition(label = "sky")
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

    /** 把当前局面写成给他看的文字，省得他再调一次 go_board。 */
    fun boardBrief(): String {
        val s = GoGameStore.state.value
        val hisSide = if (s.himStone == GoEngine.BLACK) "执黑" else "执白"
        return buildString {
            append("当前局面（X 黑 O 白，行号在左边）：\n")
            append(s.render())
            append('\n')
            if (s.isHerTurn()) {
                // 说清楚现在不该他动，免得他反复调 go_play 试到停不下来
                append("现在轮到她，你不用下，等她说下一步就行。")
            } else {
                append("现在轮到你（$hisSide）。直接用 go_play 下，不用先调 go_board。")
            }
        }
    }

    fun tellHim(text: String, herLine: String) {
        val id = convId
        if (id == null) {
            android.widget.Toast.makeText(context, "先去和先生说句话，再来下棋", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        chatService.postHerAction(
            conversationId = id,
            key = "go:" + System.currentTimeMillis(),
            herText = herLine,
            notice = UIMessagePart.Notice(title = "围棋", text = text),
        )
    }

    fun sendChat() {
        val id = convId ?: return
        val text = draft.trim()
        if (text.isEmpty()) return
        draft = ""
        myNote = text
        chatService.sendMessage(id, listOf(UIMessagePart.Text(text)))
        showChat = false
    }

    fun startGame(size: Int) {
        GoGameStore.newGame(context, size, GoEngine.BLACK)
        pending = null
        myMove = null
        myNote = null
        tellHim(
            "${size} 路新开一盘，她执黑先行，你执白。\n\n" +
                boardBrief() +
                "\n她还没下第一手；按规矩黑先，所以你等她。开局说一句你打算怎么下就行。",
            herLine = "来一盘 ${size} 路围棋吧。",
        )
    }

    val herCapture = if (state.herStone == GoEngine.BLACK) state.capturedByBlack() else state.capturedByWhite()
    val himCapture = if (state.himStone == GoEngine.BLACK) state.capturedByBlack() else state.capturedByWhite()
    val playing = state.moves.isNotEmpty() && !state.over

    Box(modifier = Modifier.fillMaxSize()) {
        SkyBackdrop(pal, skin, spin, twinkle)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 14.dp),
        ) {
            // 顶行
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundIcon(pal, onClick = { navController.popBackStack() }) {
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
                        if (state.moves.isEmpty()) "未开局" else "第 ${state.moves.size} 手",
                        color = pal.chipText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "${state.size} 路",
                        color = pal.chipSub,
                        fontSize = 11.sp,
                    )
                }
                RoundIcon(pal, onClick = { showSkinPicker = true }) {
                    Icon(
                        HugeIcons.PaintBrush01,
                        contentDescription = "换肤",
                        modifier = Modifier.size(16.dp),
                        tint = pal.chipText,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 双方
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PlayerChip(
                    pal = pal,
                    name = "你",
                    side = if (state.herStone == GoEngine.BLACK) "黑方" else "白方",
                    capture = herCapture,
                    black = state.herStone == GoEngine.BLACK,
                    active = state.isHerTurn() && !state.over,
                    modifier = Modifier.weight(1f),
                )
                PlayerChip(
                    pal = pal,
                    name = "先生",
                    side = if (state.himStone == GoEngine.BLACK) "黑方" else "白方",
                    capture = himCapture,
                    black = state.himStone == GoEngine.BLACK,
                    active = !state.isHerTurn() && !state.over,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(10.dp))

            // 开新局 + 棋盘路数
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MiniButton(
                    pal = pal,
                    label = if (playing) "重开" else "开新局",
                    filled = !playing,
                ) {
                    if (playing) showNewGame = true else startGame(chosenSize)
                }
                Spacer(Modifier.weight(1f))
                listOf(9, 13, 19).forEach { size ->
                    SizeChip(
                        pal = pal,
                        label = "$size 路",
                        selected = chosenSize == size,
                    ) {
                        chosenSize = size
                        if (playing) showNewGame = true else startGame(size)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 棋盘
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(state.revision, state.over, state.size) {
                            detectTapGestures { offset ->
                                if (state.over || !state.isHerTurn()) return@detectTapGestures
                                val cell = size.width / (state.size + 1f)
                                val origin = cell
                                val x = ((offset.x - origin) / cell + 0.5f).toInt()
                                val y = ((offset.y - origin) / cell + 0.5f).toInt()
                                if (x in 0 until state.size && y in 0 until state.size) {
                                    if (state.at(x, y) != GoEngine.EMPTY) return@detectTapGestures
                                    pending = if (pending == (x to y)) null else (x to y)
                                }
                            }
                        },
                ) {
                    drawStarBoard(
                        board = state.board,
                        size = state.size,
                        pal = pal,
                        lastIdx = state.lastMove?.let { m ->
                            if (m.x >= 0) m.y * state.size + m.x else -1
                        } ?: -1,
                        pending = pending,
                        pulse = twinkle,
                        boardAlpha = boardAlpha,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            val status = when {
                state.over -> "这盘结束了"
                state.moves.isEmpty() -> "选好路数，点「开新局」"
                pending != null -> "确认下在 ${goLetter(pending!!.first)}${pending!!.second + 1} 吗"
                state.isHerTurn() -> "轮到你"
                else -> "等它落子"
            }
            Text(
                status,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                color = pal.chipText,
                fontSize = 13.sp,
            )

            Spacer(Modifier.height(8.dp))

            // 棋盘下面这一条：你这手落在哪、有没有想说的，他刚才又说了什么
            if (myMove != null || hisWords != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(pal.chipBg, RoundedCornerShape(14.dp))
                        .clickable { showChat = true }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (myMove != null) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .size(6.dp)
                                    .background(pal.chipSub, CircleShape),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (myNote.isNullOrBlank()) {
                                        "你落子 $myMove"
                                    } else {
                                        "你落子 $myMove · $myNote"
                                    },
                                    color = pal.chipText,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (myNote.isNullOrBlank()) {
                                    Text(
                                        "想说点什么就点这里",
                                        color = pal.accent,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(top = 1.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (hisWords != null) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .size(6.dp)
                                    .background(pal.accent, CircleShape),
                            )
                            Text(
                                hisWords,
                                color = pal.chipText,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            if (pending != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(pal.accent, RoundedCornerShape(22.dp))
                        .clickable {
                            val p = pending ?: return@clickable
                            if (GoGameStore.place(context, p.first, p.second, "her")) {
                                pending = null
                                myMove = "${goLetter(p.first)}${p.second + 1}"
                                myNote = null
                                tellHim(
                                    "她刚在 ${goLetter(p.first)}${p.second + 1} 落子。\n\n" +
                                        boardBrief() +
                                        "\n只调一次工具，下完用一句话说这手想干什么。",
                                    herLine = "我下在 ${goLetter(p.first)}${p.second + 1}",
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("确认落子", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(8.dp))
            }

            Spacer(Modifier.weight(1f))

            // 底部四个
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionButton(pal, HugeIcons.Undo, "悔棋", Modifier.weight(1f)) {
                    GoGameStore.undoTwo(context)
                    pending = null
                }
                ActionButton(pal, HugeIcons.Logout03, "认输", Modifier.weight(1f)) {
                    showResign = true
                }
                ActionButton(pal, HugeIcons.InLove, "求和", Modifier.weight(1f)) {
                    tellHim("她提和棋。你同意就把这盘收掉，不同意就说清楚还差在哪。", herLine = "和棋吧。")
                }
                ActionButton(pal, HugeIcons.BubbleChat, "聊天", Modifier.weight(1f)) {
                    showChat = true
                }
            }
        }
    }

    if (showSkinPicker) {
        MoonlightAlertDialog(
            onDismissRequest = { showSkinPicker = false },
            title = { Text("换一套") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GoSkin.entries.forEach { item ->
                        val p = paletteOf(item)
                        val selected = item == skin
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (selected) p.bgTop.copy(alpha = 0.55f) else Color.Transparent,
                                    RoundedCornerShape(14.dp),
                                )
                                .clickable {
                                    skin = item
                                    saveGoSkin(context, item)
                                    showSkinPicker = false
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row {
                                Box(Modifier.size(16.dp).background(p.bgTop, CircleShape))
                                Spacer(Modifier.width(3.dp))
                                Box(Modifier.size(16.dp).background(p.boardFill, CircleShape))
                                Spacer(Modifier.width(3.dp))
                                Box(Modifier.size(16.dp).background(p.accent, CircleShape))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.label, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                Text(item.hint, fontSize = 11.sp)
                            }
                            if (selected) Text("用着", fontSize = 11.sp, color = p.accent)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("棋盘透明度", fontSize = 12.sp)
                    MoonlightSlider(
                        value = boardAlpha,
                        onValueChange = { boardAlpha = it },
                        onValueChangeFinished = { saveBoardAlpha(context, boardAlpha) },
                        valueRange = 0.45f..1f,
                    )
                }
            },
            confirmButton = { MoonlightTextButtonCompat(onClick = { showSkinPicker = false }) { Text("关掉") } },
        )
    }

    if (showNewGame) {
        MoonlightAlertDialog(
            onDismissRequest = { showNewGame = false },
            title = { Text("这盘还没下完") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("重开一盘 ${chosenSize} 路的？现在这盘就没了。")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(9, 13, 19).forEach { size ->
                            MoonlightTextButtonCompat(onClick = { chosenSize = size }) {
                                Text(
                                    "$size 路",
                                    fontWeight = if (chosenSize == size) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    showNewGame = false
                    startGame(chosenSize)
                }) { Text("重开") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { showNewGame = false }) { Text("接着下") } },
        )
    }

    if (showResign) {
        MoonlightAlertDialog(
            onDismissRequest = { showResign = false },
            title = { Text("认输？") },
            text = { Text("这一盘就到此为止了。") },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    showResign = false
                    GoGameStore.resign(context)
                    pending = null
                    tellHim(
                        "她认输了。说一句不难听的话，然后问她要不要再来一盘。",
                        herLine = "我认输了。",
                    )
                }) { Text("认输") }
            },
            dismissButton = { MoonlightTextButtonCompat(onClick = { showResign = false }) { Text("接着下") } },
        )
    }

    if (showChat) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        MoonlightModalBottomSheet(
            onDismissRequest = { showChat = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("跟他说", fontWeight = FontWeight.Medium)
                if (hisWords != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                RoundedCornerShape(16.dp),
                            )
                            .padding(12.dp),
                    ) {
                        Text("他刚说", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(hisWords, fontSize = 14.sp)
                    }
                }
                MoonlightOutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("哪里不懂就问，比如「这手为什么下这」") },
                    minLines = 2,
                    shape = RoundedCornerShape(16.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MoonlightTextButtonCompat(onClick = { showChat = false }) { Text("算了") }
                    MoonlightTextButtonCompat(onClick = { sendChat() }, enabled = draft.isNotBlank()) { Text("发给他") }
                }
            }
        }
    }
}

@Composable
private fun RoundIcon(pal: GoSkinPalette, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .background(pal.chipBg, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun PlayerChip(
    pal: GoSkinPalette,
    name: String,
    side: String,
    capture: Int,
    black: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(pal.chipBg, RoundedCornerShape(16.dp))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .background(if (black) pal.stoneBlack else pal.stoneWhite, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (black) "黑" else "白",
                fontSize = 10.sp,
                color = if (black) Color.White else pal.stoneBlackEdge,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = pal.chipText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                if (active) {
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.size(5.dp).background(pal.accent, CircleShape))
                }
            }
            Text("$side · 提 $capture", color = pal.chipSub, fontSize = 10.sp)
        }
    }
}

@Composable
private fun MiniButton(
    pal: GoSkinPalette,
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .height(32.dp)
            .background(
                if (filled) pal.accent else pal.buttonBg,
                RoundedCornerShape(16.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            HugeIcons.Refresh01,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = if (filled) Color.White else pal.buttonText,
        )
        Text(
            label,
            color = if (filled) Color.White else pal.buttonText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SizeChip(
    pal: GoSkinPalette,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .background(
                if (selected) pal.accent.copy(alpha = 0.18f) else Color.Transparent,
                RoundedCornerShape(16.dp),
            )
            .clickable { onClick() }
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) pal.accent else pal.chipSub,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@Composable
private fun ActionButton(
    pal: GoSkinPalette,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .height(40.dp)
            .background(pal.buttonBg, RoundedCornerShape(20.dp))
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = pal.buttonText,
        )
        Spacer(Modifier.width(5.dp))
        Text(label, color = pal.buttonText, fontSize = 13.sp)
    }
}
