package me.rerere.rikkahub.ui.pages.jingziqi

import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.uuid.Uuid
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_EMPTY
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_O
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_SIZE
import me.rerere.rikkahub.data.jingziqi.JINGZIQI_X
import me.rerere.rikkahub.data.jingziqi.JingziqiRules
import me.rerere.rikkahub.data.jingziqi.JingziqiState
import me.rerere.rikkahub.data.jingziqi.JingziqiStore
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

/**
 * 井字棋：她在棋盘页落子，落完发通知让先生（AI）通过 tictactoe_place 下。
 * 先生没接上或者下不了时，页面上的「代先生下一手」用本地 minimax 兜底。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JingziqiPage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val navController = LocalNavController.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val state by JingziqiStore.state.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }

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
        JingziqiStore.load(context)
        true
    }

    /** 给先生发通知；找不到会话时明确告诉她，不静默丢消息。 */
    fun tellHim(text: String, herLine: String) {
        val id = convId
        if (id == null) {
            hint = "还没找到你们的对话，这一步没能通知先生。先去和先生说句话，再回来下棋。"
            return
        }
        chatService.postHerAction(
            conversationId = id,
            key = "tictactoe:" + System.currentTimeMillis(),
            herText = herLine,
            notice = UIMessagePart.Notice(title = "井字棋", text = text),
        )
        hint = null
    }

    fun herMove(row: Int, cell: Int) {
        if (state.over || !state.isHerTurn()) return
        if (state.at(row, cell) != JINGZIQI_EMPTY) return
        if (!JingziqiStore.place(context, row, cell, "her")) return
        val after = JingziqiStore.state.value
        if (after.over) {
            hint = when {
                after.winner == JINGZIQI_X -> "你赢了，这盘结束。"
                after.isDraw -> "和棋，这盘结束。"
                else -> "这盘结束。"
            }
            return
        }
        tellHim(
            "她刚下在 row ${row + 1}, cell ${cell + 1}（她执 X，你执 O）。轮到你下了：" +
                "先调 tictactoe_board 看棋盘，再用 tictactoe_place 落子" +
                "（row 1-3 从上到下，cell 1-3 从左到右），下完说一句为什么下这里。",
            herLine = "我下在（第${row + 1}行，第${cell + 1}列）",
        )
    }

    /** 兜底：先生没下 / 下不了时，本地替他下一手。 */
    fun localReply() {
        if (!state.isHisTurn()) return
        val move = JingziqiRules.suggest(state, JINGZIQI_O) ?: return
        val row = move.first
        val cell = move.second
        if (!JingziqiStore.place(context, row, cell, "him")) return
        val after = JingziqiStore.state.value
        hint = when {
            after.winner == JINGZIQI_O ->
                "本地代先生下在 row ${row + 1}, cell ${cell + 1}：他赢了。"
            after.isDraw ->
                "本地代先生下在 row ${row + 1}, cell ${cell + 1}：和棋。"
            else ->
                "本地代先生下在 row ${row + 1}, cell ${cell + 1}，轮到你。"
        }
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("井字棋") },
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
            if (convId == null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "还没找到你们的对话",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            "先去和先生说句话，再回来下棋，这样你每下一步他才能收到通知。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        MoonlightTextButtonCompat(
                            onClick = {
                                navController.navigate(Screen.Chat(id = Uuid.random().toString()))
                            },
                        ) { Text("去和先生说句话") }
                    }
                }
            }

            StatusCard(state = state)

            Board(
                state = state,
                enabled = state.isHerTurn(),
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                onTap = { row, cell -> herMove(row, cell) },
            )

            MoonlightButton(
                onClick = { localReply() },
                enabled = state.isHisTurn(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    when {
                        state.over -> "这盘结束了"
                        state.isHisTurn() -> "代先生下一手"
                        else -> "轮到你，先落子"
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MoonlightTextButtonCompat(onClick = {
                    JingziqiStore.reset(context)
                    hint = null
                    tellHim(
                        "井字棋重开了一盘：你执 O 后手，她执 X 先手，现在轮到她。" +
                            "你先不用调工具，回她一句就好。",
                        herLine = "重开一盘吧，我先手。",
                    )
                }) { Text("重开") }
            }

            hint?.let { text ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(16.dp),
                    )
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
                "点空格直接落子（你执 X 先手）。落完会通知先生，轮到他时状态会显示「轮到先生了」；" +
                    "他要是一直没下，就按「代先生下一手」。重开会清空棋盘并重新通知他。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

@Composable
private fun StatusCard(state: JingziqiState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            val text = when {
                state.over && state.winner == JINGZIQI_X -> "你赢了"
                state.over && state.winner == JINGZIQI_O -> "先生赢了"
                state.over -> "和棋"
                state.isHerTurn() -> "轮到你（X）"
                else -> "轮到先生了（O），等他落子"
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
                    "第 ${state.moves.size} 手 · 上一手 row ${last.row + 1}, cell ${last.cell + 1}" +
                        if (last.by == "him") "（他）" else "（你）"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Board(
    state: JingziqiState,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onTap: (Int, Int) -> Unit,
) {
    val cellShape = RoundedCornerShape(14.dp)
    val line = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (row in 0 until JINGZIQI_SIZE) {
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (cell in 0 until JINGZIQI_SIZE) {
                    val value = state.at(row, cell)
                    val isLast = state.lastMove?.let { it.row == row && it.cell == cell } == true
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(cellShape)
                            .background(
                                if (isLast) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                cellShape,
                            )
                            .border(1.dp, line, cellShape)
                            .clickable(enabled = enabled && value == JINGZIQI_EMPTY) {
                                onTap(row, cell)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = when (value) {
                                JINGZIQI_X -> "X"
                                JINGZIQI_O -> "O"
                                else -> ""
                            },
                            fontSize = 44.sp,
                            fontWeight = FontWeight.Bold,
                            color = when (value) {
                                JINGZIQI_X -> MaterialTheme.colorScheme.primary
                                JINGZIQI_O -> MaterialTheme.colorScheme.tertiary
                                else -> Color.Transparent
                            },
                        )
                    }
                }
            }
        }
    }
}
