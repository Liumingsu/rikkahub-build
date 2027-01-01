package me.rerere.rikkahub.ui.pages.home

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.PaintBoard
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.data.home.BACKGROUND_ASSISTANT
import me.rerere.rikkahub.data.home.BACKGROUND_DEFAULT
import me.rerere.rikkahub.data.home.BACKGROUND_IMAGE
import me.rerere.rikkahub.data.home.HOME_THEME_DARK
import me.rerere.rikkahub.data.home.HOME_THEME_LIGHT
import me.rerere.rikkahub.data.home.HomeLayout
import me.rerere.rikkahub.data.home.HomeLayoutStore
import me.rerere.rikkahub.data.home.defaultDesktopLayout
import me.rerere.rikkahub.data.home.removeHomeItem
import me.rerere.rikkahub.data.home.sanitizeDesktopLayout
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.pages.chat.ChatDrawerContentForHome
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.LocalMaterialPhotoBackdrop
import me.rerere.rikkahub.ui.theme.MaterialPolicyProvider
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy
import me.rerere.rikkahub.utils.navigateToChatPage
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * 首页桌面：Aru 式整屏水彩画 + 深色透明玻璃。
 *
 * 按 DESIGN.md：整屏「一滴泪」底图 + 清透液态玻璃 + 流动高光细边；顶栏是轻量问候/日期 +
 * 深/浅切换圆形图标按钮 + 编辑胶囊；中间一张 Haze 液态玻璃身份主卡（先生头像 + 名字 + 今日日期）；
 * 下面是 4 列玻璃桌面（见 HomeDesktopBoard）：1×1 的应用图标卡 + 按 span 跨格占位的液态玻璃小组件
 * （4×4 / 4×2 / 2×4 / 2×2 / 2×1 / 1×2），位置与尺寸存在 HomeLayout.positions / spans：
 * 长按拿起后跟手拖动，落在空位就移过去、压住恰好一个同尺寸条目就互换、压住别的就让位，让不开回退，松手写入并持久化。
 * 编辑态在已占用行下方多留一行空位方便拖放，非编辑态只画到实际占用的最后一行。
 * 首页可单独切深/浅（跟随主题 / 浅色 / 深色），编辑态在底部「布置小桌」面板里通过
 * 「添加应用」「添加小组件」两个全屏选择器添东西（旧 chips 列表已折叠），换外观与背景的设置照旧。
 * 从屏幕左侧向右滑可拉出聊天页同款侧边抽屉，主页向左滑进入对话；
 * 底部中央另有一枚小玻璃胶囊「主页 / 对话」，每枚热区 ≥ 48dp，放在导航栏安全区之上。
 */
@Composable
fun HomePage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val settings by rememberUserSettingsState()
    val assistant = settings.getCurrentAssistant()
    val stored = remember { HomeLayoutStore.loadWithAppsWidget(context) }
    var layout by remember { mutableStateOf(stored) }
    val followedDark = LocalDarkMode.current
    val dark = when (layout.themeMode) {
        HOME_THEME_LIGHT -> false
        HOME_THEME_DARK -> true
        else -> followedDark
    }
    val skin = remember(dark) { homeSkin(dark) }
    val hazeState = rememberHazeState()
    val customPhotoBackdrop = layout.backgroundMode == BACKGROUND_IMAGE && !layout.backgroundPath.isNullOrBlank()
    val artwork = rememberHomeArtwork(dark)
    val scope = rememberCoroutineScope()
    val activity = LocalActivity.current
    val view = LocalView.current
    var editing by remember { mutableStateOf(false) }
    var appsExpanded by remember { mutableStateOf(false) }
    val edgeFlow = rememberInfiniteTransition(label = "home_glass_edge").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 9000, easing = LinearEasing)),
        label = "home_edge_angle",
    )

    // 首页的深/浅色是页面级切换，状态栏/导航栏图标要跟着当前皮肤走；离开时还原给全局主题
    DisposableEffect(activity, view) {
        val controller = activity?.let { WindowCompat.getInsetsController(it.window, view) }
        val prevStatus = controller?.isAppearanceLightStatusBars
        val prevNav = controller?.isAppearanceLightNavigationBars
        onDispose {
            if (controller != null) {
                if (prevStatus != null) controller.isAppearanceLightStatusBars = prevStatus
                if (prevNav != null) controller.isAppearanceLightNavigationBars = prevNav
            }
        }
    }
    LaunchedEffect(activity, view, dark) {
        val controller = activity?.let { WindowCompat.getInsetsController(it.window, view) } ?: return@LaunchedEffect
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    val now = remember { LocalTime.now() }
    val today = remember { LocalDate.now() }
    val greeting = when (now.hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..17 -> "下午好"
        in 18..22 -> "晚上好"
        else -> "夜深了"
    }
    val dateText = today.format(DateTimeFormatter.ofPattern("M 月 d 日 · EEEE", Locale.CHINA))

    LaunchedEffect(layout) {
        withContext(Dispatchers.IO) { HomeLayoutStore.save(context, layout) }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) {
                    HomeLayoutStore.importBackground(context, uri)
                }
                if (path != null) {
                    layout = layout.copy(backgroundMode = BACKGROUND_IMAGE, backgroundPath = path)
                } else {
                    Toast.makeText(context, "这张图片没能读进来，换一张试试", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val boardScroll = rememberScrollState()

    // 刚添加的条目闪一圈金边，2.6 秒后自动淡掉
    var highlightId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(highlightId) {
        if (highlightId != null) {
            delay(2600)
            highlightId = null
        }
    }

    // 侧边抽屉：复用聊天页的抽屉内容（chat 包提供，自带 ModalDrawerSheet 与 300dp 宽度），这里只负责手势与返回键。
    // 抽屉内容按需组合：已打开 / 将要打开 / 关闭动画未落定时挂上，平时停在首页不会创建聊天状态机。
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerOpen = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open
    var drawerContentMounted by remember { mutableStateOf(false) }
    // 只在抽屉确实要显示时挂载真实内容，关闭动画落定后再卸载；不再用自定义指针监听提前挂载。
    // 未挂载时由 drawerContent 里的 300dp 占位撑住宽度，让 ModalNavigationDrawer 的锚点始终是
    // Closed = -300dp / Open = 0，不会因为内容从无到有而重算锚点、打断进行中的手势或让状态与位置错位。
    LaunchedEffect(drawerOpen, drawerState.isClosed, drawerState.isAnimationRunning) {
        drawerContentMounted = drawerOpen || !drawerState.isClosed || drawerState.isAnimationRunning
    }
    BackHandler(enabled = appsExpanded) {
        appsExpanded = false
    }
    BackHandler(enabled = drawerOpen && !appsExpanded) {
        scope.launch { drawerState.close() }
    }
    // 编辑布置时先退出编辑态
    BackHandler(enabled = editing && !drawerOpen && !appsExpanded) {
        editing = false
    }
    // 抽屉和编辑态都关闭时，主页按返回直接退出 App（主页是顶层页面）
    BackHandler(enabled = !drawerOpen && !editing && !appsExpanded) {
        activity?.finish()
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 底部「主页」：收起编辑面板并回到顶部；正常点得到它时抽屉是关着的，这里仍防御性关一下
    val goHomeTop: () -> Unit = {
        appsExpanded = false
        editing = false
        scope.launch {
            if (!drawerState.isClosed) drawerState.close()
            boardScroll.animateScrollTo(0)
        }
    }
    // 底部「对话」与左滑进对话共用：沿用「对话」小组件的语义，优先回最近一次会话，没有才新开；
    // 编辑态下点「对话」离开前先收起编辑面板，免得回来时还停在布置模式
    val openChat: () -> Unit = {
        appsExpanded = false
        editing = false
        val chatId = GamePrefs.lastConversationId(context)
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: Uuid.random()
        navigateToChatPage(nav, chatId = chatId)
    }
    // 桌面条目点击的跳转表（旧 navigateWidget 搬到 HomeDesktopNavigation.kt）：应用走 openApp，数据型小组件走各自直达入口
    val actions = homeDesktopActions(
        nav = nav,
        context = context,
        onOpenChat = openChat,
        onOpenApps = { appsExpanded = true },
    )

    CompositionLocalProvider(
        LocalHomeEdgeFlow provides edgeFlow,
        LocalMaterialPhotoBackdrop provides customPhotoBackdrop,
        me.rerere.rikkahub.ui.context.LocalAssistantScopeId provides assistant.id,
    ) {
        MaterialPolicyProvider(settings.displaySetting) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = true,
            drawerContent = {
                if (drawerContentMounted) {
                    ChatDrawerContentForHome(navController = nav, darkOverride = dark)
                } else {
                    // 与 ChatDrawer.kt 中 ModalDrawerSheet 的 300dp 宽度保持一致：真实内容未挂载时宽度也不变，
                    // 避免 ModalNavigationDrawer 在 0 与 -width 之间重算锚点（会卡住/错位抽屉）。
                    Box(
                        modifier = Modifier
                            .width(300.dp)
                            .fillMaxHeight(),
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // 主页左滑进对话；反方向不接管，留给抽屉。编辑态也生效，长按拖组件时被子组件先消费，互不抢手势
                    .homeSwipeToChat(
                        enabled = drawerState.isClosed,
                        onSwipeToChat = openChat,
                    ),
            ) {
                HomeBackdrop(
                    layout = layout,
                    assistant = assistant,
                    skin = skin,
                    hazeState = hazeState,
                    artwork = artwork,
                    modifier = Modifier.fillMaxSize(),
                )

                HomeDesktopBoard(
                    layout = layout,
                    editing = editing,
                    skin = skin,
                    hazeState = hazeState,
                    memoryId = assistant.id.toString(),
                    actions = actions,
                    scrollState = boardScroll,
                    highlightId = highlightId,
                    contentPadding = PaddingValues(
                        start = 14.dp,
                        end = 14.dp,
                        top = topInset + 10.dp,
                        // 底部让出 dock：导航栏安全区 + 48dp 胶囊 + 8dp 底距 + 14dp 呼吸，
                        // 滚到底时最后一行组件和编辑面板都停在胶囊上方
                        bottom = bottomInset + HOME_DOCK_CLEARANCE,
                    ),
                    onLayoutChange = { layout = it },
                    onRemoveItem = { id -> layout = removeHomeItem(layout, id) },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = 460.dp)
                        .fillMaxWidth()
                        .fillMaxHeight(),
                    header = {
                        HomeHeader(
                            greeting = greeting,
                            dateText = dateText,
                            assistant = assistant,
                            dark = dark,
                            skin = skin,
                            hazeState = hazeState,
                            editing = editing,
                            // 头部与桌面之间的呼吸间距统一由 Board 处理（编辑态 12dp / 平时 16dp）
                            tailGap = 0.dp,
                            onToggleEdit = { editing = !editing },
                            onToggleTheme = {
                                layout = layout.copy(themeMode = if (dark) HOME_THEME_LIGHT else HOME_THEME_DARK)
                            },
                            onOpenProfile = { nav.navigate(Screen.AssistantDetail(assistant.id.toString())) },
                        )
                    },
                    footer = {
                        HomeDesktopPanel(
                            layout = layout,
                            skin = skin,
                            hazeState = hazeState,
                            memoryId = assistant.id.toString(),
                            actions = actions,
                            onLayoutChange = { layout = it },
                            onAdded = { ids ->
                                // 刚添加的条目闪一圈金边；面板在桌面下方，顺手滚到底让用户看到它
                                highlightId = ids.lastOrNull()
                                scope.launch {
                                    delay(120)
                                    boardScroll.animateScrollTo(boardScroll.maxValue)
                                }
                            },
                            onBackgroundDefault = {
                                layout = layout.copy(backgroundMode = BACKGROUND_DEFAULT, backgroundPath = null)
                            },
                            onBackgroundAssistant = {
                                layout = layout.copy(backgroundMode = BACKGROUND_ASSISTANT, backgroundPath = null)
                            },
                            onThemeMode = { mode -> layout = layout.copy(themeMode = mode) },
                            onIconSize = { size -> layout = layout.copy(iconSize = size) },
                            onTileSize = { size -> layout = layout.copy(tileSize = size) },
                            onPickBackground = { imagePicker.launch("image/*") },
                            onReset = {
                                layout = defaultDesktopLayout()
                                highlightId = null
                            },
                            onClearBackground = {
                                HomeLayoutStore.deleteBackgroundFiles(context)
                                layout = layout.copy(backgroundMode = BACKGROUND_DEFAULT, backgroundPath = null)
                            },
                        )
                    },
                )

                // 底部小玻璃胶囊：叠在整个页面最上层（导航栏安全区之上）；编辑面板 / 拖动手势都在 Board 内部，与 dock 共存互不抢
                HomeBottomDock(
                    skin = skin,
                    hazeState = hazeState,
                    onHomeClick = goHomeTop,
                    onChatClick = openChat,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                // 点桌面上的「应用」或全局「应用」小组件：从底部展开全部功能，点背景或返回键收起
                HomeAppsOverlay(
                    visible = appsExpanded,
                    skin = skin,
                    hazeState = hazeState,
                    onDismiss = { appsExpanded = false },
                    onOpen = { id ->
                        appsExpanded = false
                        actions.openApp(id)
                    },
                    modifier = Modifier.fillMaxSize(),
                )

            }
        }
    }
    }
}

// ——————————————————— 轻量顶栏 + 身份主卡 ———————————————————

@Composable
private fun HomeHeader(
    greeting: String,
    dateText: String,
    assistant: Assistant,
    dark: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    editing: Boolean,
    tailGap: Dp,
    onToggleEdit: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenProfile: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = HugeIcons.Sparkles,
                        contentDescription = null,
                        tint = skin.gold.copy(alpha = 0.95f),
                        modifier = Modifier.size(11.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = greeting,
                        color = skin.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.sp,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = dateText,
                    color = skin.textTertiary,
                    fontSize = 10.5.sp,
                    lineHeight = 13.sp,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            HomeThemePill(dark = dark, skin = skin, hazeState = hazeState, onClick = onToggleTheme)
            Spacer(Modifier.width(6.dp))
            HomeTopPill(editing = editing, skin = skin, hazeState = hazeState, onClick = onToggleEdit)
        }

        Spacer(Modifier.height(8.dp))
        HomeHero(
            assistant = assistant,
            dateText = dateText,
            skin = skin,
            hazeState = hazeState,
            onClick = onOpenProfile,
        )

        if (editing) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "长按组件拖到任意位置 · 点 × 收起",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    letterSpacing = 1.sp,
                )
            }
        }
        Spacer(Modifier.height(tailGap))
    }
}

@Composable
private fun HomeThemePill(
    dark: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    // 圆形图标按钮：外圈 48dp 方形热区（与编辑胶囊同高，行高不变），视觉是 34dp 小玻璃圆；
    // 只留月亮 / 太阳图标，不再带文字；显示当前皮肤，点一下切到另一种
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .homeGlassPill(shape = CircleShape, skin = skin, hazeState = hazeState),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (dark) HugeIcons.Moon02 else HugeIcons.Sun01,
                contentDescription = if (dark) "切换到浅色" else "切换到深色",
                tint = skin.pillText,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun HomeTopPill(
    editing: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val content = if (editing) skin.pillTextActive else skin.pillText
    // 外圈 48dp 可点热区；视觉仍是 34dp 小玻璃胶囊（DESIGN.md §6 / §10）
    Box(
        modifier = Modifier
            .height(48.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .homeGlassPill(shape = shape, skin = skin, hazeState = hazeState, active = editing)
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = if (editing) HugeIcons.Tick01 else HugeIcons.PaintBoard,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = if (editing) "完成" else "编辑",
                color = content,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HomeHero(
    assistant: Assistant,
    dateText: String,
    skin: HomeSkin,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 150.dp)
            .homeHeroGlass(heroShape = shape, skin = skin, hazeState = hazeState)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 13.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
                // 头像身后的一圈柔光：让深色底图上的圆头像不显得孤立
                Canvas(Modifier.fillMaxSize()) {
                    val radius = size.minDimension * 0.5f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(skin.avatarHalo, Color.Transparent),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(skin.avatarPlateTop, skin.avatarPlateBottom)))
                        .border(1.dp, skin.avatarRing, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    HomeAvatar(
                        avatar = assistant.avatar,
                        name = assistant.name,
                        skin = skin,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.height(1.dp))
            Text(
                text = assistant.name,
                color = skin.textPrimary,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "今天 $dateText",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    letterSpacing = 1.sp,
                )
                Spacer(Modifier.width(3.dp))
                Icon(
                    imageVector = HugeIcons.ArrowRight01,
                    contentDescription = null,
                    tint = skin.textSecondary.copy(alpha = 0.72f),
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

// ——————————————————— 整屏底图 ———————————————————

@Composable
private fun HomeBackdrop(
    layout: HomeLayout,
    assistant: Assistant,
    skin: HomeSkin,
    hazeState: HazeState,
    artwork: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    // 页面级实时渲染关闭（总开关 / 纯色档 / 降档 / 省电等）时不再登记 Haze 来源层；
    // 开启时 hazeSource 必须包住所有会被模糊的内容，玻璃片本身在网格里叠在它上面。
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    Box(modifier = modifier.then(if (material.pageRealtime) Modifier.hazeSource(hazeState) else Modifier)) {
        val imagePath = layout.backgroundPath
        when (layout.backgroundMode) {
            BACKGROUND_IMAGE -> {
                // 先铺同色系底色，图片未解码出来或文件丢了也不会黑屏
                HomeSkinOnlyBackdrop(skin = skin)
                if (!imagePath.isNullOrBlank()) {
                    BackdropPhoto(model = File(imagePath), alpha = 1f)
                    HomeScrim(skin = skin)
                }
            }
            BACKGROUND_ASSISTANT -> {
                val assistantBackground = assistant.background
                when {
                    !assistantBackground.isNullOrBlank() -> {
                        HomeSkinOnlyBackdrop(skin = skin)
                        BackdropPhoto(
                            model = assistantBackground,
                            alpha = assistant.backgroundOpacity.coerceIn(0f, 1f),
                        )
                        HomeScrim(skin = skin)
                    }
                    assistant.useGradientBackground -> HomeSkinOnlyBackdrop(skin = skin)
                    else -> HomeDefaultBackdrop(skin = skin, artwork = artwork)
                }
            }
            else -> HomeDefaultBackdrop(skin = skin, artwork = artwork)
        }
    }
}

@Composable
private fun BackdropPhoto(model: Any?, alpha: Float) {
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha },
    )
}
