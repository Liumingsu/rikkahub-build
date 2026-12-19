package me.rerere.rikkahub.ui.pages.home

import me.rerere.hugeicons.stroke.Undo
import me.rerere.hugeicons.stroke.Eye
import me.rerere.rikkahub.ui.pages.presence.PresenceCountdownCard
import me.rerere.hugeicons.stroke.Home01

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.FingerPrint
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.applock.AppLockStore
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.garden.TogetherDaysCard
import me.rerere.rikkahub.utils.navigateToChatPage

/** 桌面上的一个入口。 */
private data class HomeEntry(
    val title: String,
    val hint: String,
    val icon: ImageVector,
    val target: () -> Screen,
)

/**
 * 桌面：打开先看到这里。
 *
 * 分成两组：跟它一起做的事，和管它的事。
 */
@Composable
fun HomePage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val now = remember { LocalTime.now() }
    val today = remember { LocalDate.now() }

    val greeting = when (now.hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..17 -> "下午好"
        in 18..22 -> "晚上好"
        else -> "夜深了"
    }
    val dateText = today.format(DateTimeFormatter.ofPattern("M 月 d 日 · EEEE", java.util.Locale.CHINA))
    val lockedCount = remember { AppLockStore.lockedPackages(context).size }
    // 回到上次聊天的会话；找不到就用新会话
    val chatId = remember {
        GamePrefs.lastConversationId(context)
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: Uuid.random()
    }

    val together = listOf(
        HomeEntry("小院", "海边的小院", HugeIcons.Home01) { Screen.Homestead },
        HomeEntry("后花园", "写点什么", HugeIcons.Book02) { Screen.Garden },
        HomeEntry("藏书阁", "一起读", HugeIcons.Book04) { Screen.Library },
        HomeEntry("游戏", "下棋、猜谜、逗它玩", HugeIcons.Puzzle) { Screen.Games },
        HomeEntry("念头池", "念头和梦", HugeIcons.Moon02) { Screen.Dream },
        HomeEntry("音乐", "放首歌", HugeIcons.MusicNote03) { Screen.Music },
        HomeEntry("哔哩哔哩", "一起刷", HugeIcons.PlayCircle) { Screen.Bilibili },
        HomeEntry("相册", "存下的图和事", HugeIcons.Image01) { Screen.Gallery },
        HomeEntry("表情包", "发一张表情", HugeIcons.Image01) { Screen.Sticker },
        HomeEntry("耳朵", "听听声音", HugeIcons.FileAudio) { Screen.Ears() },
        HomeEntry("地球", "看卫星", HugeIcons.Earth) { Screen.Globe },
        HomeEntry("任意门", "一句话做个小页面", HugeIcons.MagicWand01) { Screen.AnyDoor },
        HomeEntry("待办", "她记它记", HugeIcons.CheckList) { Screen.Todo },
        HomeEntry("他的一天", "今天聊了什么", HugeIcons.Calendar03) { Screen.Day },
        HomeEntry("哨兵", "它在值班时叫先生", HugeIcons.Clock01) { Screen.Heartbeat },
        HomeEntry("想见你", "约好下次见", HugeIcons.Calendar03) { Screen.Presence },
        HomeEntry("时间锁信件", "留给未来的信", HugeIcons.Clock01) { Screen.TimeLetter },
        HomeEntry("角色手机", "先生那侧的通话、短信和相册", HugeIcons.SmartPhone01) { Screen.RolePhone },
        HomeEntry("朋友圈", "只属于你们的小圈子", HugeIcons.Image01) { Screen.Moments },
        HomeEntry("蓝眼泪", "看一眼海", HugeIcons.Moon02) { Screen.BlueTears },
        HomeEntry("纪念日", "还记得那天吗", HugeIcons.Calendar03) { Screen.Jinianri },
        HomeEntry("今日星盘", "看看今天的运势", HugeIcons.Sparkles) { Screen.Astro },
        HomeEntry("月度回忆", "这个月留下了什么", HugeIcons.Clock01) { Screen.MonthlyRecap },
        HomeEntry("日程", "未来的话和系统日历", HugeIcons.Calendar03) { Screen.FutureInstruction },
        HomeEntry("隐私室", "不想说的权利", HugeIcons.Eye) { Screen.Privacy },
    )

    val manage = listOf(
        HomeEntry("健康", "手环数据", HugeIcons.Pulse01) { Screen.Health },
        HomeEntry("语音", "唤醒和音色", HugeIcons.Mic01) { Screen.VoiceWake },
        HomeEntry(
            "应用锁",
            if (lockedCount > 0) "锁着 $lockedCount 个" else "还没锁",
            HugeIcons.FingerPrint,
        ) { Screen.AppLock },
        HomeEntry("媒体创作", "图和视频", HugeIcons.Image02) { Screen.MediaCreationSessions },
        HomeEntry("设置小助手", "改了什么可撤销", HugeIcons.Undo) { Screen.SettingChanges },
        HomeEntry("设置", "模型、工具", HugeIcons.Settings03) { Screen.Setting },
    )

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(
                        greeting,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        dateText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                // 那年今日：只读往年同月同日，有记录才显示
                OnThisDayCard()
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionLabel("一起做的事")
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                TogetherDaysCard()
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                PresenceCountdownCard(onClick = { nav.navigate(Screen.Presence) })
            }

            items(together) { entry ->
                EntryTile(entry) {
                    val target = entry.target()
                    if (target is Screen.Chat) {
                        // 聊天入口：复用全局的「回聊天」导航，清掉桌面这一层
                        val id = runCatching { Uuid.parse(target.id) }.getOrNull()
                        if (id != null) {
                            navigateToChatPage(nav, chatId = id)
                        } else {
                            nav.navigate(target)
                        }
                    } else {
                        nav.navigate(target)
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Spacer(Modifier.height(6.dp))
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionLabel("管它的事")
            }

            items(manage) { entry ->
                EntryTile(entry) { nav.navigate(entry.target()) }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 2.dp, top = 4.dp),
    )
}

@Composable
private fun EntryTile(entry: HomeEntry, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MoonBadge(icon = entry.icon)
        Spacer(Modifier.height(7.dp))
        Text(
            entry.title,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            entry.hint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** 统一的图标底：淡紫圆环 + 玻璃底 + 右上角一颗小星。 */
@Composable
private fun MoonBadge(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    val purple = Color(0xFF9C86D6)
    Box(
        modifier = Modifier.size(46.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 外圈柔光
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(purple.copy(alpha = 0.22f), purple.copy(alpha = 0.06f)),
                    )
                )
                .border(1.dp, purple.copy(alpha = 0.35f), CircleShape),
        )
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = purple,
            modifier = Modifier.size(20.dp),
        )
        // 右上角的小星
        Canvas(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 2.dp)
                .size(9.dp)
        ) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = size.minDimension / 2f
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(cx, cy - r)
                quadraticTo(cx + r * 0.18f, cy - r * 0.18f, cx + r, cy)
                quadraticTo(cx + r * 0.18f, cy + r * 0.18f, cx, cy + r)
                quadraticTo(cx - r * 0.18f, cy + r * 0.18f, cx - r, cy)
                quadraticTo(cx - r * 0.18f, cy - r * 0.18f, cx, cy - r)
                close()
            }
            drawPath(path, color = purple.copy(alpha = 0.55f))
        }
    }
}
