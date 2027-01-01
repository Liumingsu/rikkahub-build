package me.rerere.rikkahub.ui.pages.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.chrisbanes.haze.HazeState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.astro.AstroFortune
import me.rerere.rikkahub.data.astro.AstroStore
import me.rerere.rikkahub.data.astro.AstroZodiacs
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.heartbeat.SentinelState
import me.rerere.rikkahub.data.heartbeat.SentinelStore
import me.rerere.rikkahub.data.home.HOME_WIDGETS_BY_ID
import me.rerere.rikkahub.data.home.HomeWidgetDef
import me.rerere.rikkahub.data.home.WIDGET_APPS_ID
import me.rerere.rikkahub.data.home.WidgetSpan
import me.rerere.rikkahub.data.jinianri.Jinianri
import me.rerere.rikkahub.data.jinianri.JinianriStatus
import me.rerere.rikkahub.data.jinianri.JinianriStore
import me.rerere.rikkahub.data.library.Book
import me.rerere.rikkahub.data.library.BookStore
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import me.rerere.rikkahub.data.todo.TodoItem
import me.rerere.rikkahub.data.todo.TodoStore
import me.rerere.rikkahub.ui.context.LocalAssistantScopeId

/**
 * 首页桌面小组件的真实内容（液态玻璃卡片）。
 *
 * 13 种组件：系统时间、系统电池状态、TodoStore、JinianriStore、云端记忆（MemoryCloudClient）、
 * AstroStore、GamePrefs、SentinelStore、BookStore；
 * 只有记忆小组件会读取云端（只读统计与最近几条），不造天气/步数，也不会在桌面上下文中自动调用模型
 * （星盘只显示今天已生成的结果，没有就去星盘页生成）。
 * 另有一个「应用」入口组件（点开全功能抽屉），以及用在「添加小组件」小预览里的同一份 composable
 * （preview = true 时不用 Haze，只画玻璃底色）。
 */

private val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

internal fun homeWidgetShape(span: WidgetSpan): Shape =
    if (span.cols >= 3 || span.rows >= 3) RoundedCornerShape(28.dp) else RoundedCornerShape(18.dp)

@Composable
internal fun HomeDesktopWidget(
    id: String,
    span: WidgetSpan,
    skin: HomeSkin,
    hazeState: HazeState,
    memoryId: String,
    interactive: Boolean,
    actions: HomeDesktopActions,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
    dragModifier: Modifier = Modifier,
) {
    val def = HOME_WIDGETS_BY_ID[id] ?: return
    val shape = homeWidgetShape(span)
    val surface = if (preview) {
        Modifier
            .background(Brush.verticalGradient(listOf(skin.tileFillTop, skin.tileFillBottom)), shape)
            .border(1.dp, skin.pillBorder, shape)
    } else {
        Modifier.homeGlassTile(shape = shape, skin = skin, hazeState = hazeState)
    }
    val rootAction: (() -> Unit)? = when (id) {
        "w_todo" -> actions.openTodo
        "w_jinianri" -> actions.openJinianri
        "w_memory" -> actions.openMemory
        "w_astro" -> actions.openAstro
        "w_continue" -> actions.openChat
        "w_moment" -> actions.openTodo
        "w_sentinel" -> ({ actions.openApp("heartbeat") })
        "w_library" -> ({ actions.openApp("library") })
        WIDGET_APPS_ID -> actions.openApps
        else -> null
    }
    val tappable = if (interactive && !preview && rootAction != null) {
        Modifier.clickable(onClick = rootAction)
    } else {
        Modifier
    }
    Box(modifier.then(surface).clip(shape).then(tappable).then(dragModifier)) {
        when (id) {
            "w_moment" -> MomentContent(skin, def, interactive, actions)
            "w_clock" -> ClockContent(span, skin, def)
            "w_year" -> YearContent(span, skin, def)
            "w_todo" -> TodoContent(span, skin, def, interactive, actions)
            "w_jinianri" -> JinianriContent(span, skin, def, interactive, actions)
            "w_memory" -> MemoryContent(span, skin, def, preview)
            "w_astro" -> AstroContent(span, skin, def)
            "w_continue" -> ContinueContent(span, skin, def)
            "w_battery" -> BatteryContent(span, skin, def)
            "w_month" -> MonthContent(span, skin, def)
            "w_sentinel" -> SentinelContent(span, skin, def)
            "w_library" -> LibraryContent(span, skin, def)
            WIDGET_APPS_ID -> AppsContent(skin, def)
        }
    }
}

// ——————————————————— 4×4 此刻 ———————————————————

@Composable
private fun MomentContent(skin: HomeSkin, def: HomeWidgetDef, interactive: Boolean, actions: HomeDesktopActions) {
    val time = rememberLiveTime()
    val today = remember { LocalDate.now() }
    val upcoming = rememberJinianriUpcoming(today)
    val todos = rememberTodoItems()
    val open = remember(todos) { todos.filter { !it.done } }
    val next = upcoming.firstOrNull()
    val progress = remember(today) { yearProgress(today) }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = time.format(CLOCK_FORMAT),
                    color = skin.textPrimary,
                    fontSize = 48.sp,
                    lineHeight = 52.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatFullDate(today),
                    color = skin.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    letterSpacing = 0.5.sp,
                )
            }
            Box(
                modifier = Modifier.size(30.dp).clip(CircleShape).background(skin.pillFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HugeIcons.Sparkles, contentDescription = null, tint = skin.gold, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(skin.hairline))
        Spacer(Modifier.height(4.dp))
        MomentRow(
            label = "最近的日子",
            icon = HugeIcons.Calendar03,
            tint = def.tint,
            skin = skin,
            interactive = interactive,
            onClick = actions.openJinianri,
        ) {
            if (next != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = next.first.name,
                        color = skin.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = next.second.text,
                        color = skin.gold,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                    )
                }
            } else {
                Text(
                    text = "还没有纪念日 · 去记一个",
                    color = skin.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        MomentRow(
            label = "待办",
            icon = HugeIcons.CheckList,
            tint = def.tint,
            skin = skin,
            interactive = interactive,
            onClick = actions.openTodo,
        ) {
            val firstTitle = open.firstOrNull()?.title
            if (open.isEmpty()) {
                Text(
                    text = "今天没有待办，轻松一点",
                    color = skin.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "${open.size} 件还没做",
                        color = skin.gold,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = firstTitle.orEmpty(),
                        color = skin.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今年已过 ${progress.percent}%", color = skin.textTertiary, fontSize = 10.5.sp, lineHeight = 13.sp, letterSpacing = 0.4.sp)
            Spacer(Modifier.weight(1f))
            Text("今年还剩 ${progress.remainingDays} 天", color = skin.textTertiary, fontSize = 10.5.sp, lineHeight = 13.sp, letterSpacing = 0.4.sp)
        }
    }
}

@Composable
private fun MomentRow(
    label: String,
    icon: ImageVector,
    tint: Color,
    skin: HomeSkin,
    interactive: Boolean,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = interactive, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint.copy(alpha = 0.95f), modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(7.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 13.sp, letterSpacing = 0.8.sp)
            Spacer(Modifier.height(3.dp))
            content()
        }
    }
}

// ——————————————————— 时钟（2×2 / 2×4 / 4×2） ———————————————————

@Composable
private fun ClockContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val time = rememberLiveTime()
    val today = remember { LocalDate.now() }
    val progress = remember(today) { yearProgress(today) }
    when {
        span.cols >= 4 -> Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = time.format(CLOCK_FORMAT),
                    color = skin.textPrimary,
                    fontSize = 40.sp,
                    lineHeight = 44.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = 1.sp,
                )
                Text(formatFullDate(today), color = skin.textSecondary, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("今年已过", color = skin.textTertiary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.6.sp)
                Text(
                    text = "${progress.percent}%",
                    color = skin.gold,
                    fontSize = 22.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text("还剩 ${progress.remainingDays} 天", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp)
            }
        }
        span.rows >= 3 -> Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WidgetHeader(def, skin)
            Spacer(Modifier.height(28.dp))
            Text(
                text = time.format(CLOCK_FORMAT),
                color = skin.textPrimary,
                fontSize = 34.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(formatShortDate(today), color = skin.textSecondary, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
            Spacer(Modifier.weight(1f))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 4.dp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth()) {
                Text("今年已过 ${progress.percent}%", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp)
                Spacer(Modifier.weight(1f))
                Text("还剩 ${progress.remainingDays} 天", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp)
            }
        }
        else -> Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 13.dp)) {
            Text(
                text = time.format(CLOCK_FORMAT),
                color = skin.textPrimary,
                fontSize = 32.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.sp,
                maxLines = 1,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = formatShortDate(today),
                color = skin.textSecondary,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 3.dp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(5.dp))
            Text(
                text = "还剩 ${progress.remainingDays} 天 · 已过 ${progress.percent}%",
                color = skin.textTertiary,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ——————————————————— 今年进度（1×2 / 2×1 / 2×2） ———————————————————

@Composable
private fun YearContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val today = remember { LocalDate.now() }
    val progress = remember(today) { yearProgress(today) }
    when {
        span.cols <= 1 -> Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "今年",
                color = skin.textSecondary,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                letterSpacing = 0.8.sp,
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${progress.percent}%",
                color = skin.gold,
                fontSize = 21.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text("已过", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
            Spacer(Modifier.height(10.dp))
            VerticalYearBar(fraction = progress.percent / 100f, skin = skin)
            Spacer(Modifier.weight(1f))
            Text("剩 ${progress.remainingDays} 天", color = skin.textTertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
        }
        span.rows <= 1 -> Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("今年", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.6.sp)
                Text(
                    text = "已过 ${progress.percent}%",
                    color = skin.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 4.dp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text("还剩", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp)
                Text(
                    text = "${progress.remainingDays} 天",
                    color = skin.gold,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
        else -> Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin)
            Spacer(Modifier.height(7.dp))
            Text(
                text = "今年已过 ${progress.percent}%",
                color = skin.textPrimary,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(Modifier.height(9.dp))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 4.dp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth()) {
                Text("第 ${progress.dayOfYear} / ${progress.yearLength} 天", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp)
                Spacer(Modifier.weight(1f))
                Text("还剩 ${progress.remainingDays} 天", color = skin.gold, fontSize = 9.5.sp, lineHeight = 12.sp)
            }
        }
    }
}

@Composable
private fun YearBar(fraction: Float, skin: HomeSkin, height: Dp, modifier: Modifier = Modifier) {
    val f = fraction.coerceIn(0f, 1f)
    Box(modifier.height(height).clip(RoundedCornerShape(50)).background(skin.hairline)) {
        Box(
            Modifier
                .fillMaxWidth(f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(Brush.horizontalGradient(listOf(skin.gold.copy(alpha = 0.7f), skin.gold))),
        )
    }
}

@Composable
private fun VerticalYearBar(fraction: Float, skin: HomeSkin) {
    val f = fraction.coerceIn(0.02f, 1f)
    Box(Modifier.width(5.dp).height(44.dp).clip(RoundedCornerShape(50)).background(skin.hairline)) {
        Box(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(f)
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(50))
                .background(Brush.verticalGradient(listOf(skin.gold, skin.gold.copy(alpha = 0.6f)))),
        )
    }
}

// ——————————————————— 待办清单（2×2 / 2×4 / 4×2，点圆圈直接打勾） ———————————————————

@Composable
private fun TodoContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef, interactive: Boolean, actions: HomeDesktopActions) {
    val context = LocalContext.current
    val todos = rememberTodoItems()
    val open = remember(todos) { todos.filter { !it.done } }
    val maxItems = when {
        span.rows >= 4 -> 6
        span.cols >= 4 -> 2
        else -> 3
    }
    val shown = open.take(maxItems)
    val tall = span.rows >= 3
    Column(
        modifier = Modifier.fillMaxSize().padding(
            horizontal = if (span.cols >= 4) 16.dp else 14.dp,
            vertical = if (tall) 13.dp else 11.dp,
        ),
    ) {
        WidgetHeader(def, skin) {
            if (open.isNotEmpty()) {
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(skin.pillFill).padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text("${open.size} 件", color = skin.gold, fontSize = 9.5.sp, lineHeight = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(if (tall) 8.dp else 5.dp))
        if (open.isEmpty()) {
            Spacer(Modifier.weight(1f))
            Text("暂时没有待办", color = skin.textSecondary, fontSize = 11.5.sp, lineHeight = 15.sp)
            if (interactive) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "去记一件 →",
                    color = skin.gold,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.openTodo() }.padding(vertical = 2.dp),
                )
            }
            Spacer(Modifier.weight(1f))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(if (tall) 5.dp else 3.dp)) {
                shown.forEach { item ->
                    TodoRow(item = item, skin = skin, interactive = interactive, onToggle = { TodoStore.toggleDone(context, LocalAssistantScopeId.current, item.id) })
                }
            }
            if (open.size > shown.size || tall) {
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (open.size > shown.size) "还有 ${open.size - shown.size} 件 · 查看全部" else "查看全部",
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .then(if (interactive) Modifier.clickable { actions.openTodo() } else Modifier)
                        .padding(vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun TodoRow(item: TodoItem, skin: HomeSkin, interactive: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(26.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .then(if (interactive) Modifier.clickable(onClick = onToggle) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(19.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, skin.gold.copy(alpha = 0.72f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (item.done) {
                    Icon(HugeIcons.Tick01, contentDescription = "完成 ${item.title}", tint = skin.gold, modifier = Modifier.size(11.dp))
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = item.title,
            color = if (item.done) skin.textTertiary else skin.textPrimary,
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val due = item.dueAt
        if (due != null) {
            Spacer(Modifier.width(6.dp))
            Text(formatDueDate(due), color = skin.textTertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
        }
    }
}

// ——————————————————— 倒计时（1×2 / 2×1 / 2×2） ———————————————————

@Composable
private fun JinianriContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef, interactive: Boolean, actions: HomeDesktopActions) {
    val today = remember { LocalDate.now() }
    val upcoming = rememberJinianriUpcoming(today)
    val next = upcoming.firstOrNull()
    when {
        span.cols <= 1 -> Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "倒计时",
                color = skin.textSecondary,
                fontSize = 10.sp,
                lineHeight = 13.sp,
                letterSpacing = 0.8.sp,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            if (next == null) {
                Text("—", color = skin.gold, fontSize = 22.sp, lineHeight = 26.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "还没有纪念日",
                    color = skin.textTertiary,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                val todayIsTheDay = next.second.isToday
                Text(
                    text = if (todayIsTheDay) "今天" else next.second.distanceDays.toString(),
                    color = skin.textPrimary,
                    fontSize = if (todayIsTheDay) 22.sp else 30.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Light,
                    maxLines = 1,
                )
                if (!todayIsTheDay) {
                    Text("天", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = next.first.name,
                    color = skin.textSecondary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
        }
        span.rows <= 1 -> Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(32.dp).clip(RoundedCornerShape(11.dp)).background(skin.pillFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HugeIcons.Calendar03, contentDescription = null, tint = def.tint.copy(alpha = 0.95f), modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = next?.first?.name ?: "还没有纪念日",
                    color = skin.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = when {
                        next == null -> "添一个值得记住的日子"
                        next.second.isToday -> "就是今天"
                        else -> "还有 ${next.second.distanceDays} 天"
                    },
                    color = if (next != null && next.second.isToday) skin.gold else skin.textSecondary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        else -> Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin)
            Spacer(Modifier.weight(1f))
            if (next == null) {
                Text("还没有纪念日", color = skin.textPrimary, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                if (interactive) {
                    Text(
                        text = "去记一个 →",
                        color = skin.gold,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.openJinianri() }.padding(vertical = 2.dp),
                    )
                } else {
                    Text("去记一个值得记住的日子", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1)
                }
            } else {
                Text(
                    text = next.first.name,
                    color = skin.textPrimary,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    if (next.second.isToday) {
                        Text("就是今天", color = skin.gold, fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    } else {
                        Text("还有", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = next.second.distanceDays.toString(),
                            color = skin.gold,
                            fontSize = 26.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(3.dp))
                        Text("天", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

// ——————————————————— 记忆库（2×2 / 4×2） ———————————————————

private sealed interface CloudMemoryWidgetState {
    data object Preview : CloudMemoryWidgetState
    data object Loading : CloudMemoryWidgetState
    data object Unconfigured : CloudMemoryWidgetState
    data object Error : CloudMemoryWidgetState
    data class Ready(
        val total: Int,
        val updatedToday: Int,
        val latestTitle: String?,
    ) : CloudMemoryWidgetState
}

@Composable
private fun MemoryContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef, preview: Boolean) {
    // ELO-002：桌面记忆卡按显式选中的助手 UUID 统计；未选中时显示空空间，不回退到别的助手。
    val settingsStore = org.koin.compose.koinInject<me.rerere.rikkahub.data.datastore.SettingsStore>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val widgetScope = remember(settings.assistantId) {
        settings.assistants.firstOrNull { it.id == settings.assistantId }?.let {
            me.rerere.rikkahub.data.repository.CloudMemoryIdentity.scopeFor(it.id)
        }
    }
    // 只读云端：每次进入桌面/重新组合读一次统计和最近 50 条，不做轮询，也不在预览里发请求。
    val state = produceState<CloudMemoryWidgetState>(
        initialValue = CloudMemoryWidgetState.Loading,
        key1 = preview,
        key2 = widgetScope,
    ) {
        if (preview) {
            value = CloudMemoryWidgetState.Preview
            return@produceState
        }
        if (!MemoryCloudClient.isConfigured()) {
            value = CloudMemoryWidgetState.Unconfigured
            return@produceState
        }
        val scope = widgetScope
        if (scope == null) {
            value = CloudMemoryWidgetState.Ready(total = 0, updatedToday = 0, latestTitle = null)
            return@produceState
        }
        value = try {
            val stats = MemoryCloudClient.stats(scope)
            val recent = try {
                MemoryCloudClient.recent(limit = 50, character = scope)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val latest = recent.maxByOrNull { it.at }
            CloudMemoryWidgetState.Ready(
                total = stats.total,
                updatedToday = recent.count { millisToLocalDate(it.at) == LocalDate.now() },
                latestTitle = latest?.let { memory -> cloudMemoryTitle(memory) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CloudMemoryWidgetState.Error
        }
    }.value
    val ready = state as? CloudMemoryWidgetState.Ready
    val totalText = when (state) {
        is CloudMemoryWidgetState.Ready -> state.total.toString()
        CloudMemoryWidgetState.Loading -> "…"
        else -> "—"
    }
    val updatedToday = ready?.updatedToday ?: 0
    if (span.cols >= 4) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.width(104.dp)) {
                WidgetHeader(def, skin)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = totalText,
                        color = skin.textPrimary,
                        fontSize = 30.sp,
                        lineHeight = 32.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("条记忆", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, modifier = Modifier.padding(bottom = 3.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
            Box(Modifier.width(1.dp).height(46.dp).background(skin.hairline))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("今天更新", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when (state) {
                            is CloudMemoryWidgetState.Ready ->
                                if (updatedToday > 0) "＋${updatedToday} 条" else "还没有"

                            CloudMemoryWidgetState.Loading -> "读取中"
                            CloudMemoryWidgetState.Unconfigured -> "未配置"
                            CloudMemoryWidgetState.Error -> "暂不可用"
                            CloudMemoryWidgetState.Preview -> "云端"
                        },
                        color = if (updatedToday > 0) skin.gold else skin.textTertiary,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when (state) {
                        is CloudMemoryWidgetState.Ready ->
                            state.latestTitle?.let { "最近：$it" } ?: "记忆库还是空的"

                        CloudMemoryWidgetState.Loading -> "正在读取云端记忆…"
                        CloudMemoryWidgetState.Unconfigured -> "云端记忆未配置"
                        CloudMemoryWidgetState.Error -> "云端记忆暂时连不上"
                        CloudMemoryWidgetState.Preview -> "云端记忆"
                    },
                    color = skin.textPrimary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text("查看记忆库 →", color = skin.gold, fontSize = 10.sp, lineHeight = 13.sp, maxLines = 1)
            }
        }
    } else {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin)
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = totalText,
                    color = skin.textPrimary,
                    fontSize = 32.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Light,
                    maxLines = 1,
                )
                Spacer(Modifier.width(5.dp))
                Text("条记忆", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val fresh = updatedToday > 0
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (fresh) skin.gold else skin.hairline))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = when (state) {
                        is CloudMemoryWidgetState.Ready -> when {
                            state.total == 0 -> "还没有记忆"
                            fresh -> "今天更新了 ${state.updatedToday} 条"
                            else -> "今天还没有更新"
                        }

                        CloudMemoryWidgetState.Loading -> "正在读取云端记忆…"
                        CloudMemoryWidgetState.Unconfigured -> "云端记忆未配置"
                        CloudMemoryWidgetState.Error -> "云端记忆暂时连不上"
                        CloudMemoryWidgetState.Preview -> "云端记忆"
                    },
                    color = skin.textSecondary,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

// ——————————————————— 今日星盘（4×2，只读本地已生成结果） ———————————————————

@Composable
private fun AstroContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val context = LocalContext.current
    val state by AstroStore.state.collectAsState()
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { AstroStore.load(context) } }
    }
    val today = remember { LocalDate.now() }
    val fortune = state.today?.takeIf { it.date == today.toString() }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        WidgetHeader(def, skin) {
            if (fortune != null) {
                Text(
                    text = if (fortune.source == AstroFortune.SOURCE_MODEL) "模型生成" else "本地模板",
                    color = skin.textTertiary,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    letterSpacing = 0.4.sp,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        if (fortune == null) {
            Spacer(Modifier.weight(1f))
            Text("今天还没有星盘", color = skin.textPrimary, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Spacer(Modifier.height(3.dp))
            Text("点开看看今天的运势 →", color = skin.gold, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1)
            Spacer(Modifier.weight(1f))
        } else {
            val zodiacName = AstroZodiacs.find(fortune.zodiacId)?.name ?: "今日"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = zodiacName,
                    color = skin.gold,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Text("· 今日运势", color = skin.textSecondary, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 1)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = fortune.oneLiner,
                color = skin.textPrimary,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            val lucky = buildList {
                if (fortune.luckyColor.isNotBlank()) add("幸运色 ${fortune.luckyColor}")
                if (fortune.luckyItem.isNotBlank()) add("幸运物 ${fortune.luckyItem}")
                if (fortune.luckyNumber != 0) add("幸运数字 ${fortune.luckyNumber}")
            }.joinToString(" · ")
            if (lucky.isNotEmpty()) {
                Text(
                    text = lucky,
                    color = skin.gold.copy(alpha = 0.92f),
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ——————————————————— 继续聊（2×1） ———————————————————

@Composable
private fun ContinueContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val context = LocalContext.current
    val lastId = remember { runCatching { GamePrefs.lastConversationId(context) }.getOrNull() }
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(30.dp).clip(CircleShape).background(skin.pillFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(HugeIcons.BubbleChat, contentDescription = null, tint = def.tint.copy(alpha = 0.95f), modifier = Modifier.size(15.dp))
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = if (lastId != null) "继续和先生聊" else "和先生聊聊",
                color = skin.textPrimary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = if (lastId != null) "回到上次的对话" else "点这里开始聊",
                color = skin.textSecondary,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(2.dp))
        Icon(HugeIcons.ArrowRight01, contentDescription = null, tint = skin.gold.copy(alpha = 0.85f), modifier = Modifier.size(14.dp))
    }
}

// ——————————————————— 应用（1×1） ———————————————————

/** 桌面上的一枚小玻璃按钮：点开就是首页上方的「应用」抽屉。 */
@Composable
private fun AppsContent(skin: HomeSkin, def: HomeWidgetDef) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(29.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(skin.pillFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.GridView,
                contentDescription = null,
                tint = def.tint.copy(alpha = 0.95f),
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = def.title,
            color = skin.textPrimary,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
    }
}

// ——————————————————— 共用小件与数据读取 ———————————————————

@Composable
private fun WidgetHeader(def: HomeWidgetDef, skin: HomeSkin, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(def.icon, contentDescription = null, tint = def.tint.copy(alpha = 0.95f), modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text = def.title,
            color = skin.textSecondary,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            letterSpacing = 0.8.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) trailing()
    }
}

/** 每秒对齐整秒刷新一次当前时间（只给时钟 / 此刻用）。 */
@Composable
private fun rememberLiveTime(): LocalTime {
    val time by produceState(initialValue = LocalTime.now()) {
        while (true) {
            delay((1000L - System.currentTimeMillis() % 1000L).coerceAtLeast(1L))
            value = LocalTime.now()
        }
    }
    return time
}

@Composable
private fun rememberTodoItems(): List<TodoItem> {
    val context = LocalContext.current
    val items by TodoStore.items(LocalAssistantScopeId.current).collectAsState()
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { TodoStore.load(context, LocalAssistantScopeId.current) } }
    }
    return items
}

/** 未来的纪念日（含今天），按距离今天从近到远；过去且不重复的、日期坏掉的不显示。 */
@Composable
private fun rememberJinianriUpcoming(today: LocalDate): List<Pair<Jinianri, JinianriStatus>> {
    val context = LocalContext.current
    val assistantId = LocalAssistantScopeId.current
    val upcoming by produceState(initialValue = emptyList<Pair<Jinianri, JinianriStatus>>(), key1 = today, key2 = assistantId) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                JinianriStore.load(context, assistantId).entries
                    .map { it to JinianriStore.statusOf(it, today) }
                    .filter { it.second.distanceDays != Long.MAX_VALUE && it.second.distanceDays >= 0L }
                    .sortedBy { it.second.distanceDays }
            }
        }.getOrDefault(emptyList())
    }
    return upcoming
}

private data class YearProgress(val percent: Int, val remainingDays: Int, val dayOfYear: Int, val yearLength: Int)

private fun yearProgress(today: LocalDate): YearProgress {
    val length = today.lengthOfYear()
    val day = today.dayOfYear
    return YearProgress(
        percent = (day * 100f / length).roundToInt(),
        remainingDays = length - day,
        dayOfYear = day,
        yearLength = length,
    )
}

private fun formatFullDate(today: LocalDate): String =
    "${today.year}年${today.monthValue}月${today.dayOfMonth}日 · ${weekdayOf(today)}"

private fun formatShortDate(today: LocalDate): String =
    "${today.monthValue}月${today.dayOfMonth}日 · ${weekdayOf(today)}"

private fun weekdayOf(today: LocalDate): String =
    today.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)

private fun formatDueDate(dueAt: Long): String {
    val date = millisToLocalDate(dueAt)
    return "${date.monthValue}/${date.dayOfMonth}"
}

private fun millisToLocalDate(millis: Long): LocalDate =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

private fun cloudMemoryTitle(memory: CloudMemory): String =
    memory.title.trim().ifBlank {
        memory.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }.ifBlank { "未命名记忆" }

// ——————————————————— 电量（2×2 / 2×1，系统 BatteryManager / ACTION_BATTERY_CHANGED） ———————————————————

/** percent 为 null 表示系统没给出可用电量（无电池 / 读取失败）；界面要给出空态而不是显示 0%。 */
private data class BatteryReading(val percent: Int?, val charging: Boolean)

@Composable
private fun BatteryContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val reading = rememberBatteryReading()
    val percent = reading.percent
    if (percent == null) {
        BatteryEmpty(span, skin, def)
        return
    }
    val statusText = when {
        percent >= 100 && reading.charging -> "已充满"
        reading.charging -> "正在充电"
        else -> "未在充电"
    }
    val statusColor = if (reading.charging) skin.gold else skin.textTertiary
    if (span.rows <= 1) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("电量", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.6.sp, maxLines = 1)
                Text(
                    text = "$percent%",
                    color = skin.textPrimary,
                    fontSize = 17.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            BatteryBar(
                fraction = percent / 100f,
                charging = reading.charging,
                skin = skin,
                height = 4.dp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Text(statusText, color = statusColor, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
        }
    } else {
        Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(statusColor))
                    Spacer(Modifier.width(4.dp))
                    Text(statusText, color = statusColor, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = "$percent%",
                    color = skin.textPrimary,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.Light,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "当前电量",
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 5.dp),
                )
            }
            Spacer(Modifier.height(9.dp))
            BatteryBar(
                fraction = percent / 100f,
                charging = reading.charging,
                skin = skin,
                height = 5.dp,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth()) {
                Text("系统电池", color = skin.textTertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
                Spacer(Modifier.weight(1f))
                Text("随系统状态更新", color = skin.textTertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun BatteryEmpty(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    if (span.rows <= 1) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("电量", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.6.sp, maxLines = 1)
            Spacer(Modifier.width(10.dp))
            Text(
                text = "暂时读不到电量",
                color = skin.textTertiary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin)
            Column(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "暂时读不到电量",
                    color = skin.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "等系统上报后会自动恢复",
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun BatteryBar(fraction: Float, charging: Boolean, skin: HomeSkin, height: Dp, modifier: Modifier = Modifier) {
    val f = fraction.coerceIn(0f, 1f)
    val fill = if (charging) {
        Brush.horizontalGradient(listOf(skin.gold.copy(alpha = 0.7f), skin.gold))
    } else {
        Brush.horizontalGradient(listOf(skin.textSecondary.copy(alpha = 0.5f), skin.textSecondary.copy(alpha = 0.8f)))
    }
    Box(modifier.height(height).clip(RoundedCornerShape(50)).background(skin.hairline)) {
        Box(
            Modifier
                .fillMaxWidth(f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(fill),
        )
    }
}

/**
 * 一次性读当前粘性广播，再注册 ACTION_BATTERY_CHANGED 跟随系统刷新。
 * 系统广播在 Android 13+ 要用 RECEIVER_EXPORTED；ACTION_BATTERY_CHANGED 是受保护广播，别的应用发不了，不需要任何权限。
 * registerReceiver 在部分 ROM 上可能抛 SecurityException；失败时保留空态，不让桌面崩。
 * 注意：这里不用 produceState 做无界轮询，接收器随组件离开组合而注销。
 */
@Composable
private fun rememberBatteryReading(): BatteryReading {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    var reading by remember(appContext) { mutableStateOf(readBatteryIntent(appContext)) }
    DisposableEffect(appContext) {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                reading = parseBattery(intent)
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)
        onDispose {
            if (registered) runCatching { appContext.unregisterReceiver(receiver) }
        }
    }
    return reading
}

private fun readBatteryIntent(context: Context): BatteryReading {
    val intent = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    return parseBattery(intent)
}

private fun parseBattery(intent: Intent?): BatteryReading {
    if (intent == null) return BatteryReading(percent = null, charging = false)
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val percent = if (level >= 0 && scale > 0) {
        (level * 100f / scale).roundToInt().coerceIn(0, 100)
    } else {
        null
    }
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL ||
        plugged
    return BatteryReading(percent = percent, charging = charging)
}

// ——————————————————— 本月进度（1×2 / 2×1 / 2×2，系统时间） ———————————————————

private data class MonthProgress(
    val percent: Int,
    val remainingDays: Int,
    val dayOfMonth: Int,
    val monthLength: Int,
    val month: Int,
)

private fun monthProgress(today: LocalDate): MonthProgress {
    val length = today.lengthOfMonth()
    val day = today.dayOfMonth
    return MonthProgress(
        percent = (day * 100f / length).roundToInt(),
        remainingDays = length - day,
        dayOfMonth = day,
        monthLength = length,
        month = today.monthValue,
    )
}

@Composable
private fun MonthContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val today = remember { LocalDate.now() }
    val progress = remember(today) { monthProgress(today) }
    when {
        span.cols <= 1 -> Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("本月", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.8.sp, maxLines = 1)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${progress.percent}%",
                color = skin.gold,
                fontSize = 21.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Text("已过", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
            Spacer(Modifier.height(10.dp))
            VerticalYearBar(fraction = progress.percent / 100f, skin = skin)
            Spacer(Modifier.weight(1f))
            Text("剩 ${progress.remainingDays} 天", color = skin.textTertiary, fontSize = 9.sp, lineHeight = 12.sp, maxLines = 1)
        }
        span.rows <= 1 -> Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("本月", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.6.sp, maxLines = 1)
                Text(
                    text = "已过 ${progress.percent}%",
                    color = skin.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(10.dp))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 4.dp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text("还剩", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                Text(
                    text = "${progress.remainingDays} 天",
                    color = skin.gold,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
        else -> Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin) {
                Text(
                    text = "${progress.month}月",
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(7.dp))
            Text(
                text = "本月已过 ${progress.percent}%",
                color = skin.textPrimary,
                fontSize = 15.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(Modifier.height(9.dp))
            YearBar(fraction = progress.percent / 100f, skin = skin, height = 4.dp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "第 ${progress.dayOfMonth} / ${progress.monthLength} 天",
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                Text("还剩 ${progress.remainingDays} 天", color = skin.gold, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
            }
        }
    }
}

// ——————————————————— 哨兵（2×2 / 1×2，SentinelStore.rules.json，只读） ———————————————————

private enum class SentinelPhase { Loading, Ready, Failed }

private data class SentinelSummary(
    val phase: SentinelPhase = SentinelPhase.Loading,
    val masterEnabled: Boolean = false,
    val ruleCount: Int = 0,
    val enabledRuleCount: Int = 0,
    val wakesToday: Int = 0,
    val lastWakeAtMs: Long? = null,
    val lastWakeRule: String = "",
)

private val WAKE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

private fun formatWakeTime(atMs: Long, today: LocalDate): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    val time = Instant.ofEpochMilli(atMs).atZone(zone).toLocalTime().format(WAKE_TIME_FORMAT)
    return when {
        date == today -> "今天 $time"
        date == today.minusDays(1) -> "昨天 $time"
        else -> "${date.monthValue}月${date.dayOfMonth}日 $time"
    }
}

/**
 * 与哨兵页同口径：今日醒来次数 = 各规则 firedByDay[今天] 之和（SentinelStore.dayKey）。
 * recentWakes 只留最近 50 条，所以页面上的「今天」计数以 firedByDay 为准，记录用来取最近一次醒来的时间。
 */
private fun summarizeSentinel(state: SentinelState): SentinelSummary {
    val today = LocalDate.now()
    val todayKey = SentinelStore.dayKey(System.currentTimeMillis())
    val todayStart = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val wakesToday = state.rules.sumOf { rule -> rule.firedByDay[todayKey] ?: 0 }
    val lastRecord = state.recentWakes.maxByOrNull { it.atMs }
    val lastRuleFire = state.rules.mapNotNull { rule -> rule.lastFiredAtMs?.let { at -> at to rule } }.maxByOrNull { it.first }
    val lastWakeAtMs = when {
        lastRecord != null && (lastRuleFire == null || lastRecord.atMs >= lastRuleFire.first) -> lastRecord.atMs
        lastRuleFire != null -> lastRuleFire.first
        else -> null
    }
    val lastWakeRule = when {
        lastWakeAtMs == null -> ""
        lastRecord != null && lastRecord.atMs == lastWakeAtMs -> lastRecord.ruleName
        else -> state.rules.firstOrNull { it.lastFiredAtMs == lastWakeAtMs }?.name.orEmpty()
    }
    return SentinelSummary(
        phase = SentinelPhase.Ready,
        masterEnabled = state.masterEnabled,
        ruleCount = state.rules.size,
        enabledRuleCount = state.rules.count { it.enabled },
        wakesToday = wakesToday,
        lastWakeAtMs = lastWakeAtMs,
        lastWakeRule = lastWakeRule.trim(),
    )
}

@Composable
private fun SentinelContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    // 哨兵页改动不会通知桌面，这里每 30 秒在 IO 线程重读一次，离开组合即自动取消。
    val sentinelSettingsStore = org.koin.compose.koinInject<me.rerere.rikkahub.data.datastore.SettingsStore>()
    val sentinelSettings by sentinelSettingsStore.settingsFlow.collectAsStateWithLifecycle()
    val sentinelAssistantId = sentinelSettings.assistants.firstOrNull { it.id == sentinelSettings.assistantId }?.id
    val summary by produceState(initialValue = SentinelSummary(), key1 = appContext, key2 = sentinelAssistantId) {
        while (true) {
            value = try {
                val id = sentinelAssistantId
                withContext(Dispatchers.IO) {
                    if (id == null) SentinelSummary() else summarizeSentinel(SentinelStore.load(appContext, id))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SentinelSummary(phase = SentinelPhase.Failed)
            }
            delay(30_000L)
        }
    }
    val phase = summary.phase
    if (span.cols <= 1) {
        // 1×2 宽度只有一列，横排「今天醒了 N 次 + 总开关」会挤爆，改成竖排。
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("哨兵", color = skin.textSecondary, fontSize = 10.sp, lineHeight = 13.sp, letterSpacing = 0.8.sp, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            when (phase) {
                SentinelPhase.Loading -> Text(
                    text = "读取中…",
                    color = skin.textTertiary,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                )
                SentinelPhase.Failed -> Text(
                    text = "暂时读不到",
                    color = skin.textTertiary,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                )
                SentinelPhase.Ready -> {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = "${summary.wakesToday}",
                            color = skin.textPrimary,
                            fontSize = 30.sp,
                            lineHeight = 34.sp,
                            fontWeight = FontWeight.Light,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = "次",
                            color = skin.textSecondary,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text("今天醒来", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(if (summary.masterEnabled) skin.gold else skin.textTertiary),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (summary.masterEnabled) "已开启" else "已关闭",
                            color = if (summary.masterEnabled) skin.gold else skin.textTertiary,
                            fontSize = 9.5.sp,
                            lineHeight = 12.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
        WidgetHeader(def, skin) {
            when (phase) {
                SentinelPhase.Loading -> Text("读取中…", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                SentinelPhase.Failed -> Text("读取失败", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                SentinelPhase.Ready -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (summary.masterEnabled) skin.gold else skin.textTertiary),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (summary.masterEnabled) "总开关 · 开" else "总开关 · 关",
                        color = if (summary.masterEnabled) skin.gold else skin.textTertiary,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        when (phase) {
            SentinelPhase.Loading -> SentinelEmpty("正在读取哨兵…", skin)
            SentinelPhase.Failed -> SentinelEmpty("哨兵记录暂时读不到", skin)
            SentinelPhase.Ready -> {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "${summary.wakesToday}",
                        color = skin.textPrimary,
                        fontSize = 32.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "次",
                        color = skin.textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "今天醒来",
                        color = skin.textTertiary,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(bottom = 5.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(skin.hairline))
                Spacer(Modifier.height(7.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("最近醒来", color = skin.textTertiary, fontSize = 9.5.sp, lineHeight = 12.sp, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = summary.lastWakeAtMs?.let { formatWakeTime(it, LocalDate.now()) } ?: "还没有记录",
                        color = if (summary.lastWakeAtMs == null) skin.textTertiary else skin.textPrimary,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (summary.lastWakeRule.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = summary.lastWakeRule,
                        color = skin.textTertiary,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (summary.ruleCount == 0) {
                        "还没有哨兵规则，点开去写一条"
                    } else {
                        "共 ${summary.ruleCount} 条规则 · ${summary.enabledRuleCount} 条启用"
                    },
                    color = skin.textTertiary,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.SentinelEmpty(message: String, skin: HomeSkin) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = skin.textSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "点开可以查看总开关和规则",
            color = skin.textTertiary,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ——————————————————— 藏书阁（2×2 / 4×2，BookStore.books/index.json，只读） ——————————————

private data class LibraryBook(
    val title: String,
    val author: String,
    val chapterCount: Int,
    val progressChapter: Int,
    val addedAt: Long,
) {
    val percent: Int
        get() = if (chapterCount > 0) (progressChapter * 100f / chapterCount).roundToInt().coerceIn(0, 100) else 0

    /** 4×2 列表右侧的一句进度，缺数据时也说人话。 */
    val progressLabel: String
        get() = when {
            chapterCount <= 0 -> "暂无章节"
            percent >= 100 -> "已读完"
            percent <= 0 -> "还没开始"
            else -> "读到 $percent%"
        }
}

private data class LibrarySummary(
    val books: List<LibraryBook> = emptyList(),
    val failed: Boolean = false,
)

private fun summarizeLibrary(raw: List<Book>): LibrarySummary = LibrarySummary(
    books = raw
        .sortedByDescending { it.addedAt }
        .map { book ->
            LibraryBook(
                title = book.title.trim().ifBlank { "未命名" },
                author = book.author.trim(),
                chapterCount = book.chapterCount,
                progressChapter = book.progressChapter,
                addedAt = book.addedAt,
            )
        },
    failed = false,
)

@Composable
private fun LibraryContent(span: WidgetSpan, skin: HomeSkin, def: HomeWidgetDef) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    // 只在本地读 index.json，不碰书的内容文件，也不触发任何联网/模型调用。
    val state by produceState(initialValue = LibrarySummary(), key1 = appContext) {
        while (true) {
            value = try {
                withContext(Dispatchers.IO) { summarizeLibrary(BookStore.all(appContext)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LibrarySummary(failed = true)
            }
            delay(30_000L)
        }
    }
    val books = state.books
    if (span.cols >= 3) {
        Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
            WidgetHeader(def, skin) {
                Text(
                    text = if (state.failed) "读取失败" else "共 ${books.size} 本",
                    color = if (state.failed) skin.textTertiary else skin.gold,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(7.dp))
            when {
                state.failed -> LibraryEmpty("书架暂时读不到", skin)
                books.isEmpty() -> LibraryEmpty("书架还是空的，点开去添一本", skin)
                else -> {
                    val shown = books.take(3)
                    Column(Modifier.fillMaxWidth().weight(1f)) {
                        shown.forEachIndexed { index, book ->
                            LibraryListRow(rank = index + 1, book = book, skin = skin)
                            if (index != shown.lastIndex) {
                                Spacer(Modifier.height(7.dp))
                            }
                        }
                        if (books.size > shown.size) {
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = "还有 ${books.size - shown.size} 本，点开看书架",
                                color = skin.textTertiary,
                                fontSize = 9.sp,
                                lineHeight = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
        return
    }
    val recent = books.firstOrNull()
    Column(Modifier.fillMaxSize().padding(horizontal = 15.dp, vertical = 12.dp)) {
        WidgetHeader(def, skin) {
            Text(
                text = if (state.failed) "读取失败" else "共 ${books.size} 本",
                color = if (state.failed) skin.textTertiary else skin.gold,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(8.dp))
        when {
            state.failed -> LibraryEmpty("书架暂时读不到", skin)
            recent == null -> LibraryEmpty("书架还是空的，点开去添一本", skin)
            else -> Column(Modifier.fillMaxWidth().weight(1f)) {
                Text(
                    text = "最近收录",
                    color = skin.textTertiary,
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = recent.title,
                    color = skin.textPrimary,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = buildString {
                        append(if (recent.chapterCount > 0) "${recent.chapterCount} 章" else "暂无章节")
                        if (recent.author.isNotBlank()) append(" · ${recent.author}")
                    },
                    color = skin.textTertiary,
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (recent.chapterCount > 0) "读到 ${recent.progressChapter} / ${recent.chapterCount} 章" else "未开始",
                        color = skin.textSecondary,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${recent.percent}%",
                        color = skin.gold,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(5.dp))
                YearBar(fraction = recent.percent / 100f, skin = skin, height = 3.dp, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryEmpty(message: String, skin: HomeSkin) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = skin.textSecondary,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "点开可以查看整个书架",
            color = skin.textTertiary,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun LibraryListRow(rank: Int, book: LibraryBook, skin: HomeSkin) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(18.dp).clip(RoundedCornerShape(5.dp)).background(skin.pillFill),
            contentAlignment = Alignment.Center,
        ) {
            Text("$rank", color = skin.textSecondary, fontSize = 9.sp, lineHeight = 11.sp, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = book.title,
                    color = skin.textPrimary,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = book.progressLabel,
                    color = skin.textTertiary,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(4.dp))
            YearBar(fraction = book.percent / 100f, skin = skin, height = 2.5.dp, modifier = Modifier.fillMaxWidth())
        }
    }
}
