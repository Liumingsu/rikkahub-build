package me.rerere.rikkahub.ui.pages.phonehome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Home01
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.phonehome.PHONE_SMS_THREADS
import me.rerere.rikkahub.data.phonehome.PhoneSmsThread
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.phonehome.apps.CalendarAppPage
import me.rerere.rikkahub.ui.pages.phonehome.apps.PhotosAppPage
import me.rerere.rikkahub.ui.pages.phonehome.apps.SmsAppPage
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 小手机桌面里没有单独路由的「假 App」：在本页内部切换，返回键回到桌面。 */
private enum class PhoneLocalApp {
    Sms,
    Calendar,
    Photos,
}

/**
 * 手机主屏上的一个「应用」。
 *
 * [target] 不为空时走路由打开 App 里已注册 entry 的页面；
 * [local] 不为空时在当前页内部打开一个假 App。
 */
private data class PhoneApp(
    val title: String,
    val icon: ImageVector,
    val target: Screen? = null,
    val local: PhoneLocalApp? = null,
)

private val PHONE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val PHONE_DATE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)

/** 桌面网格里的应用（短信 / 日历 / 相册拆到下面 Dock 里）。 */
private val PHONE_HOME_APPS: List<PhoneApp> = listOf(
    PhoneApp("小院", HugeIcons.Home01, Screen.Homestead),
    PhoneApp("后花园", HugeIcons.Book02, Screen.Garden),
    PhoneApp("藏书阁", HugeIcons.Book04, Screen.Library),
    PhoneApp("小角落", HugeIcons.BubbleChat, Screen.Corner),
    PhoneApp("海龟汤", HugeIcons.Idea01, Screen.Soup),
    PhoneApp("剧本杀", HugeIcons.Book04, Screen.Story),
    PhoneApp("塔罗", HugeIcons.Favourite, Screen.Tarot),
    PhoneApp("星盘", HugeIcons.Sparkles, Screen.Astro),
    PhoneApp("电台", HugeIcons.PlayCircle, Screen.Radio),
    PhoneApp("音乐", HugeIcons.MusicNote03, Screen.Music),
    PhoneApp("宠物", HugeIcons.Favourite, Screen.Pet),
    PhoneApp("往昔", HugeIcons.Clock01, Screen.Archive),
    PhoneApp("待办", HugeIcons.CheckList, Screen.Todo),
    PhoneApp("设置", HugeIcons.Settings03, Screen.Setting),
)

/** 底部 Dock 里常驻的三个假 App。 */
private val PHONE_DOCK_APPS: List<PhoneApp> = listOf(
    PhoneApp("短信", HugeIcons.Message02, local = PhoneLocalApp.Sms),
    PhoneApp("日历", HugeIcons.Calendar03, local = PhoneLocalApp.Calendar),
    PhoneApp("相册", HugeIcons.Image01, local = PhoneLocalApp.Photos),
)

/** 桌面通知卡展示最近的一条短信；示例数据为空时回落到空状态文案。 */
private val PHONE_LATEST_SMS_THREAD: PhoneSmsThread? =
    PHONE_SMS_THREADS.maxByOrNull { it.time }

/**
 * 小手机桌面：大号时钟 + 短信通知卡 + 4 列应用图标 + 底部玻璃 Dock + 两块小卡片。
 *
 * 视觉与交互参考了「弯弯机」模拟手机（该仓库无许可证，这里只借鉴布局、配色和交互思路，
 * 代码为重新实现）：玻璃质感图标与边缘高光、悬浮 Dock、通知卡片、点开假 App 时的上滑过渡。
 * 只是一层壳：大部分图标点开的是 App 里已有的页面，短信 / 日历 / 相册是本地示例数据的
 * 小页面；没有聊天、没有联网。
 */
@Composable
fun PhoneHomePage() {
    val nav = LocalNavController.current
    var openLocalApp by rememberSaveable { mutableStateOf<PhoneLocalApp?>(null) }
    val scheme = MaterialTheme.colorScheme
    val wallpaper = Brush.verticalGradient(
        colors = listOf(
            scheme.primaryContainer,
            scheme.surface,
            scheme.tertiaryContainer.copy(alpha = 0.9f),
        )
    )
    val openApp: (PhoneApp) -> Unit = { app ->
        val local = app.local
        if (local != null) {
            openLocalApp = local
        } else {
            app.target?.let { nav.navigate(it) }
        }
    }

    // 假 App 是小手机里的二级页：系统返回键回桌面，而不是离开小手机。
    BackHandler(enabled = openLocalApp != null) { openLocalApp = null }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(wallpaper)
    ) {
        AnimatedContent(
            targetState = openLocalApp,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState != null) {
                    // 打开假 App：像从屏幕底部推上来，桌面同时淡出。
                    (slideInVertically(animationSpec = tween(280)) { height -> height } +
                        fadeIn(animationSpec = tween(220))) togetherWith
                        fadeOut(animationSpec = tween(160))
                } else {
                    // 返回桌面：假 App 向下退场，桌面淡入。
                    fadeIn(animationSpec = tween(220)) togetherWith
                        (slideOutVertically(animationSpec = tween(280)) { height -> height } +
                            fadeOut(animationSpec = tween(160)))
                }
            },
            label = "phoneLocalAppSwitch",
        ) { localApp ->
            when (localApp) {
                PhoneLocalApp.Sms -> SmsAppPage(onBack = { openLocalApp = null })
                PhoneLocalApp.Calendar -> CalendarAppPage(onBack = { openLocalApp = null })
                PhoneLocalApp.Photos -> PhotosAppPage(onBack = { openLocalApp = null })
                null -> PhoneHomeContent(
                    onOpenApp = openApp,
                    onNavigate = { screen -> nav.navigate(screen) },
                    onOpenNotice = { openLocalApp = PhoneLocalApp.Sms },
                )
            }
        }
    }
}

@Composable
private fun PhoneHomeContent(
    onOpenApp: (PhoneApp) -> Unit,
    onNavigate: (Screen) -> Unit,
    onOpenNotice: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            // 底部多留一截，保证最后一行能滚到 Dock 上方。
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 132.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BackButton()
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "小手机",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    // 与返回键等宽的空位，让标题居中
                    Spacer(Modifier.size(40.dp))
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                PhoneClock()
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                PhoneNoticeCard(
                    thread = PHONE_LATEST_SMS_THREAD,
                    onClick = onOpenNotice,
                )
            }

            items(PHONE_HOME_APPS) { app ->
                PhoneAppTile(
                    app = app,
                    onClick = { onOpenApp(app) },
                )
            }

            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PhoneSmallCard(
                        title = "今天",
                        headline = "他的一天",
                        hint = "今天聊了什么",
                        onClick = { onNavigate(Screen.Day) },
                        modifier = Modifier.weight(1f),
                    )
                    PhoneSmallCard(
                        title = "原来的桌面",
                        headline = "聊天和全部应用",
                        hint = "回到经典首页",
                        onClick = { onNavigate(Screen.Home) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        PhoneDock(
            apps = PHONE_DOCK_APPS,
            onOpen = onOpenApp,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** 时钟单独成一块，只有它每分钟跟着系统时间刷新，离开页面自动取消。 */
@Composable
private fun PhoneClock() {
    val now by produceState(initialValue = LocalDateTime.now()) {
        while (true) {
            delay(1_000L)
            value = LocalDateTime.now()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = now.format(PHONE_TIME_FORMATTER),
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.Light,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = now.format(PHONE_DATE_FORMATTER),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 桌面上的短信通知卡：头像 + 联系人 + 最近一条消息，点一下进短信。
 *
 * 没有示例数据时也保留这张卡，给出「暂时没有新消息」的兜底文案。
 */
@Composable
private fun PhoneNoticeCard(thread: PhoneSmsThread?, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(phoneGlassFill(scheme, alpha = 0.72f))
            .border(1.dp, phoneGlassEdge(scheme), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(44.dp)) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(scheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = thread?.name?.takeIf { it.isNotBlank() }?.take(1) ?: "讯",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSecondaryContainer,
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(scheme.primary)
                    .border(2.dp, scheme.surface, CircleShape),
            )
        }
        Spacer(Modifier.size(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = thread?.name ?: "短信",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (thread != null) {
                    Text(
                        text = thread.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = thread?.preview ?: "暂时没有新消息，点开写一条吧。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PhoneAppTile(app: PhoneApp, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interactionSource, pressedScale = 0.88f)
    val scheme = MaterialTheme.colorScheme
    val tileShape = RoundedCornerShape(24.dp)
    val iconShape = RoundedCornerShape(15.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(tileShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(iconShape)
                .background(phoneGlassFill(scheme))
                .border(0.8.dp, phoneGlassEdge(scheme), iconShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = app.icon,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.title,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** 底部悬浮 Dock：半透明玻璃胶囊，居中摆三个常驻 App。 */
@Composable
private fun PhoneDock(
    apps: List<PhoneApp>,
    onOpen: (PhoneApp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .clip(shape)
            .background(phoneGlassFill(scheme, alpha = 0.55f))
            .border(0.8.dp, phoneGlassEdge(scheme), shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        apps.forEach { app ->
            PhoneDockApp(
                app = app,
                onClick = { onOpen(app) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PhoneDockApp(
    app: PhoneApp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interactionSource, pressedScale = 0.88f)
    val scheme = MaterialTheme.colorScheme
    val iconShape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(iconShape)
                .background(phoneGlassFill(scheme))
                .border(0.8.dp, phoneGlassEdge(scheme), iconShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = app.icon,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.title,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurface.copy(alpha = 0.72f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun PhoneSmallCard(
    title: String,
    headline: String,
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(phoneGlassFill(scheme, alpha = 0.66f))
            .border(0.8.dp, phoneGlassEdge(scheme), shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.primary,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = headline,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
            maxLines = 2,
        )
    }
}

/** 按下时缩到 [pressedScale]，松手回弹；Dock 与网格图标共用。 */
@Composable
private fun rememberPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float,
): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "phonePressScale",
    )
    return scale
}

/** 玻璃质感底色：上面亮一点、下面淡一点，替代纯色半透明。 */
private fun phoneGlassFill(scheme: ColorScheme, alpha: Float = 0.62f): Brush =
    Brush.verticalGradient(
        colors = listOf(
            scheme.surfaceContainerHigh.copy(alpha = alpha),
            scheme.surface.copy(alpha = (alpha - 0.08f).coerceAtLeast(0f)),
        )
    )

/** 玻璃边缘高光：左上偏亮、右下偏淡，模拟弯弯机的玻璃描边。 */
private fun phoneGlassEdge(scheme: ColorScheme): Brush =
    Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.55f),
            scheme.outlineVariant.copy(alpha = 0.22f),
            Color.White.copy(alpha = 0.08f),
        )
    )
