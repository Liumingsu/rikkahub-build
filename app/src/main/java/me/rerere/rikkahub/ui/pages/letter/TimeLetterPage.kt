package me.rerere.rikkahub.ui.pages.letter

import androidx.compose.ui.graphics.Color
import me.rerere.rikkahub.ui.components.moonlight.MoonlightPageScaffold
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTopBarColors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.rikkahub.data.letter.Letter
import me.rerere.rikkahub.data.letter.LetterStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.toast.ToastType
import me.rerere.rikkahub.ui.components.ai.AssistantScopeBar
import me.rerere.rikkahub.ui.components.ai.rememberAssistantScope
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.components.moonlight.MoonlightAlertDialog
import me.rerere.rikkahub.ui.components.moonlight.MoonlightExtendedFAB
import me.rerere.rikkahub.ui.components.moonlight.MoonlightFilterChip
import me.rerere.rikkahub.ui.components.moonlight.MoonlightOutlinedTextField
import me.rerere.rikkahub.ui.components.moonlight.MoonlightTextButtonCompat

private fun formatCountdown(remainMillis: Long): String {
    if (remainMillis <= 0) return "到日子了"
    val totalMinutes = remainMillis / 60_000
    val days = totalMinutes / (24 * 60)
    val hours = (totalMinutes % (24 * 60)) / 60
    val minutes = totalMinutes % 60
    return buildString {
        if (days > 0) append("${days} 天 ")
        if (hours > 0 || days > 0) append("${hours} 小时 ")
        append("${minutes} 分钟")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeLetterPage() {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val settings = LocalSettings.current
    val scopeState = rememberAssistantScope()
    val assistantId = scopeState.value
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var state by remember(assistantId) { mutableStateOf(LetterStore.load(context, assistantId)) }
    LaunchedEffect(assistantId) { state = LetterStore.load(context, assistantId) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var composing by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<Letter?>(null) }

    // 倒计时：每 20 秒刷新一次「现在」，到点自动从「还没到日子」挪到「可以拆了」
    LaunchedEffect(Unit) {
        while (true) {
            delay(20_000)
            now = System.currentTimeMillis()
        }
    }

    var recipient by remember { mutableStateOf("先生") }
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var dateText by remember { mutableStateOf("") }
    var composingError by remember { mutableStateOf<String?>(null) }

    val locked = state.letters.filter { it.unlockAt > now }.sortedBy { it.unlockAt }
    val unlocked = state.letters.filter { it.unlockAt <= now }.sortedByDescending { it.unlockAt }

    MoonlightPageScaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AssistantScopeBar(
                settings = settings,
                selectedAssistantId = assistantId,
                onSelectAssistant = { scopeState.value = it },
                label = "正在查看信件",
            )
            LargeFlexibleTopAppBar(
                title = { Text("时间锁信件") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = MoonlightTopBarColors,
            )
        },
        floatingActionButton = {
            MoonlightExtendedFAB(onClick = {
                recipient = "先生"
                title = ""
                content = ""
                dateText = LocalDate.now(ZoneId.systemDefault()).plusDays(7).toString()
                composingError = null
                composing = true
            }) {
                Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" 写一封信", modifier = Modifier.padding(start = 6.dp))
            }
        },
        containerColor = Color.Transparent,
    ) { padding ->
        if (state.letters.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "还没有信。写一封，交给时间保管吧。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (locked.isNotEmpty()) {
                    item {
                        Text(
                            "还没到日子（${locked.size}）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(locked, key = { it.id }) { letter ->
                        TimeLetterCard(
                            letter = letter,
                            now = now,
                            onClick = {
                                toaster.show(
                                    "还没到日子，${formatCountdown(letter.unlockAt - now)} 后才能拆开",
                                    ToastType.Info,
                                )
                            },
                        )
                    }
                }
                if (unlocked.isNotEmpty()) {
                    item {
                        Text(
                            "可以拆了（${unlocked.size}）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(unlocked, key = { it.id }) { letter ->
                        TimeLetterCard(
                            letter = letter,
                            now = now,
                            onClick = {
                                val result = LetterStore.markOpened(context, assistantId, letter.id)
                                if (result != null) {
                                    opened = result
                                    state = LetterStore.load(context, assistantId)
                                } else {
                                    toaster.show("这封信暂时打不开，稍后再试", ToastType.Error)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (composing) {
        MoonlightAlertDialog(
            onDismissRequest = { composing = false },
            title = { Text("写给未来的一封信") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "写给",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LetterStore.ALLOWED_PEOPLE.forEach { person ->
                            MoonlightFilterChip(
                                selected = recipient == person,
                                onClick = { recipient = person },
                                label = { Text(person) },
                            )
                        }
                    }
                    MoonlightOutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("标题（可不填）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    MoonlightOutlinedTextField(
                        value = content,
                        onValueChange = { content = it },
                        label = { Text("信的内容") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 8,
                        shape = RoundedCornerShape(16.dp),
                    )
                    MoonlightOutlinedTextField(
                        value = dateText,
                        onValueChange = { dateText = it },
                        label = { Text("哪天能拆（yyyy-MM-dd）") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(1L to "+1 天", 7L to "+7 天", 30L to "+30 天").forEach { (days, label) ->
                            MoonlightTextButtonCompat(onClick = {
                                dateText = LocalDate.now(ZoneId.systemDefault()).plusDays(days).toString()
                                composingError = null
                            }) { Text(label) }
                        }
                    }
                    composingError?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = {
                    val cleanContent = content.trim()
                    if (cleanContent.isEmpty()) {
                        composingError = "先写点内容吧"
                        return@MoonlightTextButtonCompat
                    }
                    val unlockAt = LetterStore.parseUnlockAt(dateText)
                    if (unlockAt == null) {
                        composingError = "日期格式不对，请用 yyyy-MM-dd，比如 2026-12-22"
                        return@MoonlightTextButtonCompat
                    }
                    val current = System.currentTimeMillis()
                    if (unlockAt <= current) {
                        composingError = "要选一个还没到的日子（今天 0 点已过，请至少选明天）"
                        return@MoonlightTextButtonCompat
                    }
                    val letter = LetterStore.addLetter(
                        context = context,
                        assistantId = assistantId,
                        from = "诉诉",
                        to = recipient,
                        title = title,
                        content = cleanContent,
                        unlockAt = unlockAt,
                        now = current,
                    )
                    if (letter == null) {
                        composingError = "没保存成功，请检查内容或日期"
                        return@MoonlightTextButtonCompat
                    }
                    state = LetterStore.load(context, assistantId)
                    composing = false
                    toaster.show("收好了，${LetterStore.formatTime(unlockAt)} 才能拆开", ToastType.Success)
                }) { Text("封好") }
            },
            dismissButton = {
                MoonlightTextButtonCompat(onClick = { composing = false }) { Text("算了") }
            },
        )
    }

    opened?.let { letter ->
        MoonlightAlertDialog(
            onDismissRequest = { opened = null },
            title = { Text(letter.title.ifBlank { "一封时间锁的信" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "${letter.from} 写给 ${letter.to}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(letter.content, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "写于 ${LetterStore.formatTime(letter.createdAt)} · 拆信时间 ${LetterStore.formatTime(letter.unlockAt)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                MoonlightTextButtonCompat(onClick = { opened = null }) { Text("收好了") }
            },
        )
    }
}

@Composable
private fun TimeLetterCard(
    letter: Letter,
    now: Long,
    onClick: () -> Unit,
) {
    val unlocked = now >= letter.unlockAt
    val openedAt = letter.openedAt
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (unlocked) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = if (unlocked) HugeIcons.Calendar03 else HugeIcons.Clock01,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${letter.from} → ${letter.to}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        when {
                            !unlocked -> "还没到日子"
                            openedAt == null -> "可以拆啦"
                            else -> "已读"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (unlocked) {
                    if (letter.title.isNotBlank()) {
                        Text(letter.title, style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    Text(
                        "信还封着，到日子再拆",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (unlocked) {
                    Text(
                        if (openedAt == null) {
                            "点开看看 · ${LetterStore.formatTime(letter.unlockAt)} 可拆"
                        } else {
                            "已读于 ${LetterStore.formatTime(openedAt)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "还有 ${formatCountdown(letter.unlockAt - now)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "${LetterStore.formatTime(letter.unlockAt)} 拆开",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
