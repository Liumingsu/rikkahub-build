package me.rerere.rikkahub.ui.pages.corner

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.corner.CornerClient
import me.rerere.rikkahub.data.corner.CornerNote
import me.rerere.rikkahub.ui.components.nav.BackButton

private val CornerPurple = Color(0xFF9C86D6)
private val CornerPurpleDeep = Color(0xFF7B63C4)
private val CornerPurpleSoft = Color(0xFFEDE7FA)
private val CornerInk = Color(0xFF2E2A3A)
private val CornerMuted = Color(0xFF8B86A0)
private val CornerGlass = Color(0xF2FFFFFF)
private val CornerStroke = Color(0x80FFFFFF)

@Composable
fun CornerPage() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFF4F0FC), Color.White)))
            .statusBarsPadding()
            .imePadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackButton()
                Spacer(Modifier.width(4.dp))
                Column {
                    Text(
                        text = "小角落",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = CornerInk,
                    )
                    Text(
                        text = "没有分类，也不用有意义",
                        fontSize = 11.sp,
                        color = CornerMuted,
                    )
                }
            }
            CornerContent(modifier = Modifier.weight(1f))
        }
    }
}

/**
 * 小角落主体的可嵌入版本：不带返回按钮和页面标题，调用方自己决定头部。
 * 进入组合就会触发一次远端列表加载（原来的 LaunchedEffect 留在这里）。
 */
@Composable
fun CornerContent(modifier: Modifier = Modifier) {
    var notes by remember { mutableStateOf<List<CornerNote>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }
    // 看谁的：me=我的，ai=祂的
    var who by remember { mutableStateOf("me") }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val settings by rememberUserSettingsState()
    val assistant = settings.assistants.firstOrNull { it.id == settings.assistantId }
        ?: settings.assistants.firstOrNull()
    val myName = settings.displaySetting.userNickname.ifBlank { "诉诉" }
    val aiName = assistant?.name?.ifBlank { null } ?: "祂"
    val myAvatar = settings.displaySetting.userAvatar
    val aiAvatar = assistant?.avatar ?: Avatar.Dummy

    suspend fun reload() {
        loading = true
        error = null
        runCatching { withContext(Dispatchers.IO) { CornerClient.list(who, 60) } }
            .onSuccess { notes = it }
            .onFailure { error = it.message ?: "连不上" }
        loading = false
        refreshing = false
    }

    LaunchedEffect(refreshKey, who) { reload() }

    Column(modifier = modifier.fillMaxSize()) {
        // 我的 / 祂的
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("me" to myName, "ai" to aiName).forEach { (key, label) ->
                val on = who == key
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) CornerPurple else CornerGlass)
                        .border(
                            1.dp,
                            if (on) CornerPurple else CornerStroke,
                            RoundedCornerShape(14.dp),
                        )
                        .clickable { who = key }
                        .padding(vertical = 8.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) Color.White else CornerMuted,
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                refreshing = true
                refreshKey += 1
            },
            state = pullState,
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (loading) {
                    item {
                        Text("正在看…", fontSize = 13.sp, color = CornerMuted, modifier = Modifier.padding(8.dp))
                    }
                } else if (error != null) {
                    item {
                        GlassCard {
                            Text("没连上", fontSize = 13.sp, color = CornerInk, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(4.dp))
                            Text(error ?: "", fontSize = 11.sp, color = CornerMuted)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "点这里重试",
                                fontSize = 12.sp,
                                color = CornerPurpleDeep,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { refreshKey += 1 }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                } else if (notes.isEmpty()) {
                    item {
                        GlassCard {
                            Text(if (who == "me") "还没写过" else "祂还没写", fontSize = 13.sp, color = CornerInk, fontWeight = FontWeight.Medium)
                        }
                    }
                } else {
                    items(notes.size) { i ->
                        val n = notes[i]
                        NoteRow(n, myName, aiName, myAvatar, aiAvatar)
                    }
                }
            }
        }

        // 写一笔（只有「我的」能写）
        if (who == "me") Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(CornerGlass)
                    .border(1.dp, CornerStroke, RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (draft.isEmpty()) {
                    Text("写一笔", fontSize = 14.sp, color = CornerMuted.copy(alpha = 0.6f))
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 800) draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(fontSize = 14.sp, color = CornerInk),
                    cursorBrush = SolidColor(CornerPurpleDeep),
                    maxLines = 4,
                )
            }
            val canSend = draft.isNotBlank() && !sending
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (canSend) CornerPurple else CornerPurpleSoft)
                    .clickable(enabled = canSend) {
                        val text = draft.trim()
                        sending = true
                        draft = ""
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { CornerClient.write(text) } }
                                .onSuccess { reload() }
                                .onFailure { error = it.message; draft = text }
                            sending = false
                        }
                    },
            ) {
                Text("↑", color = if (canSend) Color.White else CornerMuted, fontSize = 18.sp)
            }
        }
    }
}

@Composable
private fun NoteRow(
    note: CornerNote,
    myName: String,
    aiName: String,
    myAvatar: Avatar,
    aiAvatar: Avatar,
) {
    val mine = note.owner == "me"
    val name = if (mine) myName else aiName
    val avatar = if (mine) myAvatar else aiAvatar
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.width(42.dp).padding(top = 10.dp),
        ) {
            Text(
                text = SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(note.createdAt)),
                fontSize = 10.sp,
                color = CornerMuted.copy(alpha = 0.8f),
            )
            Text(
                text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(note.createdAt)),
                fontSize = 10.sp,
                color = CornerMuted.copy(alpha = 0.8f),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(if (mine) CornerGlass else CornerPurpleSoft)
                .border(
                    1.dp,
                    if (mine) CornerStroke else CornerPurple.copy(alpha = 0.25f),
                    RoundedCornerShape(18.dp),
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                // 头像和名字放在上面
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    UIAvatar(
                        name = name,
                        value = avatar,
                        modifier = Modifier.size(22.dp),
                        loading = false,
                    )
                    Text(
                        text = name,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (mine) CornerMuted else CornerPurpleDeep,
                    )
                }
                Text(
                    text = note.content,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = CornerInk,
                )
            }
        }
    }
}

@Composable
private fun GlassCard(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(CornerGlass)
            .border(1.dp, CornerStroke, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column { content() }
    }
}
