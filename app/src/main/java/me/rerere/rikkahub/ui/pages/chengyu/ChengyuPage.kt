package me.rerere.rikkahub.ui.pages.chengyu

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.chengyu.ChengyuRules
import me.rerere.rikkahub.data.chengyu.ChengyuState
import me.rerere.rikkahub.data.chengyu.ChengyuStore
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import me.rerere.rikkahub.ui.components.moonlight.MoonlightButton
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChengyuPage() {
    val context = LocalContext.current
    val chatService: ChatService = koinInject()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val state by ChengyuStore.state.collectAsState()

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

    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var tip by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ChengyuStore.load(context) }
    }

    fun tellHim(after: ChengyuState, skipped: Boolean = false) {
        val id = convId
        if (id == null) {
            tip = "还没找到和先生的对话。先去和先生说句话，再回来接着玩。"
            return
        }
        val last = after.lastIdiom ?: return
        val suggestions = ChengyuRules.suggestions(after).joinToString("、")
        val tail = if (suggestions.isNotEmpty()) "如果一时想不到，可以参考：$suggestions。" else ""
        val head = if (skipped) {
            "她这轮跳过了，轮到你接「$last」"
        } else {
            "她接了「$last」，轮到你接龙了"
        }
        chatService.postHerAction(
            conversationId = id,
            key = "chengyu:" + System.currentTimeMillis(),
            herText = if (skipped) "这轮我跳过。" else "我接了「$last」。",
            notice = UIMessagePart.Notice(
                title = "成语接龙",
                text = "$head：请接一个以「${last.last()}」开头的四字成语，不能和已经用过的重复。" +
                    "先调 chengyu_board 看当前接龙，再用 chengyu_play 接上。" +
                    "${tail}接完说一句你为什么接这个成语。",
            ),
        )
    }

    fun submitHer() {
        if (convId == null) {
            tip = "还没找到和先生的对话。先去和先生说句话，再回来接着玩。"
            return
        }
        val before = ChengyuStore.state.value
        val err = ChengyuStore.play(context, input, "her")
        if (err != null) {
            val hint = ChengyuRules.hint(before)
            error = if (hint.isEmpty()) err else "$err。$hint"
            return
        }
        input = ""
        error = null
        tip = null
        val after = ChengyuStore.state.value
        if (!after.over) tellHim(after)
    }

    fun skipHer() {
        if (convId == null) {
            tip = "还没找到和先生的对话。先去和先生说句话，再回来接着玩。"
            return
        }
        if (!ChengyuStore.skipHer(context)) return
        input = ""
        error = null
        tip = null
        val after = ChengyuStore.state.value
        if (!after.over) tellHim(after, skipped = true)
    }

    fun fallbackForHim() {
        if (convId == null) {
            tip = "还没找到和先生的对话。先去和先生说句话，再回来接着玩。"
            return
        }
        error = null
        if (ChengyuStore.fallbackForHim(context)) {
            tip = "已经从词库里替先生接了一个。"
        } else {
            tip = "现在不是先生接的回合，等她接完或跳过再来。"
        }
    }

    fun resetGame() {
        ChengyuStore.reset(context)
        input = ""
        error = null
        tip = null
    }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("成语接龙") },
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
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("还没找到和先生的对话", fontWeight = FontWeight.Bold)
                        Text("先去和先生说句话，再回来玩成语接龙。")
                    }
                }
            }

            Card {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = when {
                            state.over -> "本局结束"
                            state.isHerTurn() -> "轮到你出成语"
                            else -> "轮到先生了"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    if (state.over) {
                        Text(
                            "${if (state.winner == "her") "你" else "先生"}赢了" +
                                if (state.reason.isNotEmpty()) " · ${state.reason}" else "",
                        )
                    } else if (state.moves.isEmpty()) {
                        Text("你先说一个四字成语开局。")
                    } else {
                        Text("上一个成语：${state.lastIdiom}（尾字「${state.lastIdiom?.last()}」）")
                    }
                    Text("你 ${state.herScore} 分 · 先生 ${state.himScore} 分 · 已接 ${state.moves.size} 个")
                }
            }

            tip?.let { message ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ) {
                    Text(message, modifier = Modifier.padding(16.dp))
                }
            }

            if (state.over) {
                MoonlightButton(onClick = { resetGame() }, modifier = Modifier.fillMaxWidth()) {
                    Text("再来一局")
                }
            } else if (state.isHerTurn()) {
                if (state.moves.isNotEmpty()) {
                    Text(
                        "要接「${state.lastIdiom?.last()}」开头的四字成语。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                MoonlightOutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        error = null
                    },
                    label = { Text("四字成语") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitHer() }),
                )
                error?.let { message ->
                    Text(message, color = MaterialTheme.colorScheme.error)
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MoonlightButton(onClick = { submitHer() }) { Text("接上") }
                    if (state.moves.isNotEmpty()) {
                        MoonlightTextButtonCompat(onClick = { skipHer() }) { Text("这轮跳过") }
                    }
                }
            } else {
                Text("等先生通过聊天接一个（它会用工具接龙），接完这里会自动刷新。")
                MoonlightButton(onClick = { fallbackForHim() }, modifier = Modifier.fillMaxWidth()) {
                    Text("替先生随便接一个")
                }
            }

            if (state.moves.isNotEmpty()) {
                Card {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "接龙记录",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(state.moves.joinToString(" → ") { it.idiom })
                    }
                }
            }

            hisWords?.let { words ->
                Card {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "他刚说",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(words, maxLines = 12)
                    }
                }
            }

            if (!state.over && state.moves.isNotEmpty()) {
                MoonlightTextButtonCompat(onClick = { resetGame() }) { Text("重开一局") }
            }

            Text(
                text = "规则：四字成语、要在词库里、首字接上一手尾字、不能重复。" +
                    "你接不上可以重试或跳过；尾字后面没词可接时，最后出词的一方赢。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
