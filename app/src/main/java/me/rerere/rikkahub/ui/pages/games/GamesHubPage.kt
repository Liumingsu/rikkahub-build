package me.rerere.rikkahub.ui.pages.games

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.Edit03
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.ImageAdd01
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Sun01
import me.rerere.hugeicons.stroke.Target01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Undo
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.game.Achievements
import me.rerere.rikkahub.data.game.AntiAddictionStatus
import me.rerere.rikkahub.data.game.GameAccountState
import me.rerere.rikkahub.data.game.GameAccountStore
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.LocalMaterialPhotoBackdrop
import me.rerere.rikkahub.ui.theme.MaterialPolicyProvider
import me.rerere.rikkahub.ui.theme.rememberMaterialPolicy

/** 游戏网格里的一项。 */
private data class GameEntry(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val target: Screen,
)

/** 十个小游戏入口：保持原有顺序和跳转目标（都无参数，不改旧路由）。 */
private val gamesHubEntries = listOf(
    GameEntry("soup", "海龟汤", HugeIcons.Idea01, Screen.Soup),
    GameEntry("story", "剧本杀", HugeIcons.Book03, Screen.Story),
    GameEntry("gomoku", "五子棋", HugeIcons.Puzzle, Screen.Gomoku),
    GameEntry("ershidian", "24点", HugeIcons.Target01, Screen.Ershidian),
    GameEntry("tarot", "塔罗", HugeIcons.MagicWand01, Screen.Tarot),
    GameEntry("jingziqi", "井字棋", HugeIcons.GridView, Screen.Jingziqi),
    GameEntry("chengyu", "成语接龙", HugeIcons.Book04, Screen.Chengyu),
    GameEntry("tsumego", "围棋题", HugeIcons.Target01, Screen.Tsumego),
    GameEntry("gogame", "围棋", HugeIcons.GridView, Screen.GoGame),
    GameEntry("pet", "宠物", HugeIcons.Favourite, Screen.Pet),
)

/** 按游戏页自己的深浅偏好解析皮肤明暗：选「跟随系统」时才用全局主题的 dark。 */
private fun resolveGamesDark(themeMode: String, systemDark: Boolean): Boolean = when (themeMode) {
    GAMES_THEME_LIGHT -> false
    GAMES_THEME_DARK -> true
    else -> systemDark
}

/**
 * 游戏大厅：液态玻璃风格（浅色/深色可单独切换，默认跟随系统），每行 4 个圆角正方形游戏格，图标与气泡大小各自可调；格内只留图标 + 标题。
 *
 * - 顶栏保留返回键；右上角小图标进入编辑态（编辑中变成对勾），可切深浅外观 / 换相册背景 / 恢复默认背景 / 调气泡大小 / 调图标大小 / 恢复默认外观。
 * - 外观配置（iconSize + tileSize + 背景路径 + themeMode）持久化在 filesDir/games/prefs.json，背景图复制进 filesDir/games/。
 * - themeMode 三态（跟随系统 / 浅色 / 深色）只影响本页；编辑时用草稿实时预览所选皮肤，取消还原、完成保存。
 * - 顶部保留本地游戏账户卡（积分 / 成就列表 / 游玩时长提醒），防沉迷只提醒不拦截：
 *   每日 60 分钟和 22:00–08:00 休息时段仅显示提醒文案。
 * - 所有玻璃卡片通过 Haze 实时模糊背景层；背景图与草稿状态只存在本页内存和私有文件中。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamesHubPage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val settings by rememberUserSettingsState()
    val scope = rememberCoroutineScope()
    // 页面自己的深浅偏好优先；选「跟随系统」时才看全局主题
    val systemDark = LocalDarkMode.current
    val activity = LocalActivity.current
    val view = LocalView.current
    val hazeState = rememberHazeState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val gridState = rememberLazyGridState()

    var saved by remember { mutableStateOf(GamesHubPrefsStore.load(context)) }
    var draft by remember { mutableStateOf(saved) }
    var editing by remember { mutableStateOf(false) }
    // 异步回调（选图导入、保存、离开页面）里要读到最新的草稿 / 已保存配置
    val latestDraft by rememberUpdatedState(draft)
    val latestSaved by rememberUpdatedState(saved)
    val latestEditing by rememberUpdatedState(editing)

    var account by remember { mutableStateOf(GameAccountStore.load(context)) }
    var anti by remember { mutableStateOf(GameAccountStore.antiAddictionStatus(context)) }
    var showAchievements by remember { mutableStateOf(false) }
    var dialogMessage by remember { mutableStateOf("") }

    // 沿玻璃描边缓缓流动的一圈暖金高光（只改绘制变换，不触发重组）
    val edgeFlow = rememberInfiniteTransition(label = "gamesEdgeFlow").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(animation = tween(durationMillis = 9000, easing = LinearEasing)),
        label = "gamesEdgeFlowAngle",
    )

    // 回到大厅（包括从某个小游戏返回）时结算上一段游玩时间，再刷新账户
    LifecycleResumeEffect(Unit) {
        GameAccountStore.endSession(context)
        account = GameAccountStore.load(context)
        anti = GameAccountStore.antiAddictionStatus(context)
        onPauseOrDispose {}
    }

    // 编辑态下直接返回 / 离开页面：丢掉还没点「完成」的临时背景图，已保存的配置不受影响
    DisposableEffect(Unit) {
        onDispose {
            if (latestEditing) {
                val pending = latestDraft.backgroundPath
                val committed = latestSaved.backgroundPath
                if (pending != null && pending != committed) {
                    GamesHubPrefsStore.deleteBackground(context, pending)
                }
            }
        }
    }

    /** 丢弃一张草稿背景：只在它不是当前已保存的那张时才真删文件。 */
    fun discardDraftBackground(candidate: String?) {
        val raw = candidate?.trim().orEmpty()
        if (raw.isEmpty() || raw == saved.backgroundPath) return
        scope.launch(Dispatchers.IO) { GamesHubPrefsStore.deleteBackground(context, raw) }
    }

    fun enterEdit() {
        draft = saved
        editing = true
    }

    fun cancelEdit() {
        val pending = draft.backgroundPath
        draft = saved
        editing = false
        discardDraftBackground(pending)
    }

    fun commitEdit() {
        if (!editing) return
        val target = GamesHubPrefsStore.sanitize(context, draft)
        val previous = saved
        saved = target
        draft = target
        editing = false
        scope.launch {
            val ok = withContext(Dispatchers.IO) { GamesHubPrefsStore.save(context, target) }
            if (ok) {
                Toast.makeText(context, "游戏页外观已保存", Toast.LENGTH_SHORT).show()
            } else {
                // 写盘失败：回滚内存态、删掉这次新导入的背景，旧配置继续生效
                if (target.backgroundPath != previous.backgroundPath) {
                    withContext(Dispatchers.IO) {
                        GamesHubPrefsStore.deleteBackground(context, target.backgroundPath)
                    }
                }
                if (saved == target) {
                    saved = previous
                    if (!editing) draft = previous
                }
                Toast.makeText(context, "外观设置没能保存，已恢复上一次的设置", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 编辑中按系统返回键：先取消编辑并丢掉临时背景，而不是直接离开页面
    BackHandler(enabled = editing) { cancelEdit() }

    // 相册选图（系统 GetContent，不需要存储权限）；结果复制进应用私有目录后再引用
    val pickBackground = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val oldDraftPath = latestDraft.backgroundPath
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                GamesHubPrefsStore.importBackground(context, uri)
            }
            when {
                imported == null -> {
                    Toast.makeText(context, "这张图片没能读进来，换一张试试", Toast.LENGTH_SHORT).show()
                }

                !editing -> {
                    // 导入期间已经退出编辑：刚拷进来的图没人用了，立刻清掉
                    withContext(Dispatchers.IO) { GamesHubPrefsStore.deleteBackground(context, imported) }
                }

                else -> {
                    draft = draft.copy(backgroundPath = imported)
                    // 换掉上一张草稿图：它不是已保存的那张才删，别误删还在用的背景
                    if (oldDraftPath != null && oldDraftPath != latestSaved.backgroundPath) {
                        withContext(Dispatchers.IO) {
                            GamesHubPrefsStore.deleteBackground(context, oldDraftPath)
                        }
                    }
                }
            }
        }
    }

    val shown = if (editing) draft else saved
    // 编辑时用草稿解析皮肤：切换选项后整页与预览立即变成所选深浅；取消 / 保存失败时 shown 回到 saved，皮肤随之还原
    val dark = resolveGamesDark(shown.themeMode, systemDark)
    val skin = remember(dark) { gamesHubSkin(dark) }
    val customPhotoBackdrop = !shown.backgroundPath.isNullOrBlank()

    // 游戏页可单独切深/浅：状态栏、导航栏图标跟着当前皮肤走，退出本页时恢复进入前的样子（与首页同一做法）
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
    // 系统主题变化时全局 Theme 会重设一次系统栏；这里也按当前皮肤再设一遍，避免本页切了浅/深后被全局主题盖掉
    LaunchedEffect(activity, view, dark, systemDark) {
        val controller = activity?.let { WindowCompat.getInsetsController(it.window, view) } ?: return@LaunchedEffect
        // ELO-003：深浅档均为白 + 月光紫浅色底，系统栏图标统一深色
        controller.isAppearanceLightStatusBars = true
        controller.isAppearanceLightNavigationBars = true
    }

    CompositionLocalProvider(
        LocalGamesEdgeFlow provides edgeFlow,
        LocalMaterialPhotoBackdrop provides customPhotoBackdrop,
    ) {
        MaterialPolicyProvider(settings.displaySetting) {
        Box(modifier = Modifier.fillMaxSize()) {
            GamesHubBackdrop(
                prefs = shown,
                skin = skin,
                hazeState = hazeState,
                modifier = Modifier.fillMaxSize(),
            )
            Scaffold(
                modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
                containerColor = Color.Transparent,
                topBar = {
                    LargeFlexibleTopAppBar(
                        title = {
                            Text(
                                text = "游戏",
                                color = skin.textPrimary,
                            )
                        },
                        navigationIcon = {
                            GamesTopBarIconButton(
                                icon = HugeIcons.ArrowLeft01,
                                contentDescription = stringResource(R.string.back),
                                skin = skin,
                                hazeState = hazeState,
                                onClick = { nav.popBackStack() },
                            )
                        },
                        actions = {
                            GamesTopBarIconButton(
                                icon = if (editing) HugeIcons.Tick01 else HugeIcons.Edit03,
                                contentDescription = if (editing) "完成编辑" else "编辑游戏页外观",
                                skin = skin,
                                hazeState = hazeState,
                                active = editing,
                                onClick = { if (editing) commitEdit() else enterEdit() },
                            )
                            Spacer(Modifier.width(10.dp))
                        },
                        scrollBehavior = scrollBehavior,
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = skin.topBarScrolled,
                            navigationIconContentColor = skin.textPrimary,
                            titleContentColor = skin.textPrimary,
                            actionIconContentColor = skin.textPrimary,
                        ),
                    )
                },
            ) { padding ->
                if (editing) {
                    GamesEditContent(
                        draft = draft,
                        skin = skin,
                        hazeState = hazeState,
                        contentPadding = padding,
                        onPickBackground = { pickBackground.launch("image/*") },
                        onResetBackground = {
                            val current = draft.backgroundPath
                            draft = draft.copy(backgroundPath = null)
                            discardDraftBackground(current)
                        },
                        onTileSizeChange = { percent ->
                            draft = draft.copy(
                                tileSize = percent.coerceIn(GAMES_TILE_SIZE_MIN, GAMES_TILE_SIZE_MAX),
                            )
                        },
                        onIconSizeChange = { size ->
                            draft = draft.copy(
                                iconSize = size.coerceIn(GAMES_ICON_SIZE_MIN, GAMES_ICON_SIZE_MAX),
                            )
                        },
                        onThemeModeChange = { mode ->
                            draft = draft.copy(themeMode = sanitizeGamesThemeMode(mode))
                        },
                        onResetDefaults = {
                            val pending = draft.backgroundPath
                            draft = GamesHubPrefs()
                            discardDraftBackground(pending)
                        },
                        onCancel = { cancelEdit() },
                        onDone = { commitEdit() },
                    )
                } else {
                    GamesGridContent(
                        account = account,
                        anti = anti,
                        showAchievements = showAchievements,
                        iconSizeDp = saved.iconSize,
                        tileSizePercent = saved.tileSize,
                        skin = skin,
                        hazeState = hazeState,
                        gridState = gridState,
                        contentPadding = padding,
                        onToggleAchievements = { showAchievements = !showAchievements },
                        onGameClick = { game ->
                            val status = GameAccountStore.antiAddictionStatus(context)
                            if (!status.allowed) {
                                dialogMessage = status.message
                            } else if (!GameAccountStore.enterGame(context, game.id)) {
                                dialogMessage = GameAccountStore.antiAddictionStatus(context).message
                            } else {
                                account = GameAccountStore.load(context)
                                anti = GameAccountStore.antiAddictionStatus(context)
                                nav.navigate(game.target)
                            }
                        },
                    )
                }
            }
        }
    }
    }

    if (dialogMessage.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { dialogMessage = "" },
            confirmButton = {
                TextButton(
                    onClick = { dialogMessage = "" },
                    colors = ButtonDefaults.textButtonColors(contentColor = skin.gold),
                ) {
                    Text("知道了")
                }
            },
            title = { Text("先歇一会儿", color = skin.textPrimary) },
            text = { Text(dialogMessage, color = skin.textSecondary) },
            containerColor = skin.dialogFill,
            shape = RoundedCornerShape(26.dp),
        )
    }
}

/** 顶栏小图标按钮：48dp 触达区 + 玻璃胶囊底 + 流光边。 */
@Composable
private fun GamesTopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    skin: GamesHubSkin,
    hazeState: HazeState,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .gamesGlassPill(CircleShape, skin, hazeState, active = active)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) skin.pillTextActive else skin.textPrimary,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** 玻璃胶囊按钮：编辑态的取消 / 完成 / 相册选择 / 恢复默认 / 成就开关共用。 */
@Composable
private fun GamesPillButton(
    text: String,
    skin: GamesHubSkin,
    hazeState: HazeState,
    active: Boolean = false,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val contentColor = (if (active) skin.pillTextActive else skin.pillText).copy(
        alpha = if (enabled) 1f else 0.42f,
    )
    Row(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .gamesGlassPill(RoundedCornerShape(50), skin, hazeState, active = active && enabled)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = contentColor,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 面板小标题：金色圆点 + 金色小字（与首页面板的标题语言一致）。 */
@Composable
private fun GamesSectionLabel(
    text: String,
    skin: GamesHubSkin,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(4.dp).background(skin.gold, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = skin.gold.copy(alpha = 0.92f),
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.5.sp,
            maxLines = 1,
        )
    }
}

/** 正常态：账户卡 + 4 列游戏网格，滚动状态由页面持有（进编辑再回来不丢位置）。 */
@Composable
private fun GamesGridContent(
    account: GameAccountState,
    anti: AntiAddictionStatus,
    showAchievements: Boolean,
    iconSizeDp: Int,
    tileSizePercent: Int,
    skin: GamesHubSkin,
    hazeState: HazeState,
    gridState: LazyGridState,
    contentPadding: PaddingValues,
    onToggleAchievements: () -> Unit,
    onGameClick: (GameEntry) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        state = gridState,
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 108.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "account") {
            AccountCard(
                account = account,
                anti = anti,
                showAchievements = showAchievements,
                skin = skin,
                hazeState = hazeState,
                onToggleAchievements = onToggleAchievements,
            )
        }
        items(gamesHubEntries, key = { it.id }) { game ->
            GameCard(
                game = game,
                iconSizeDp = iconSizeDp,
                tileSizePercent = tileSizePercent,
                skin = skin,
                hazeState = hazeState,
                onClick = { onGameClick(game) },
            )
        }
    }
}

/** 账户卡：玻璃面板上的积分 / 今日时长 / 防沉迷提醒 / 可展开的成就列表。 */
@Composable
private fun AccountCard(
    account: GameAccountState,
    anti: AntiAddictionStatus,
    showAchievements: Boolean,
    skin: GamesHubSkin,
    hazeState: HazeState,
    onToggleAchievements: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .gamesGlassPanel(shape = RoundedCornerShape(26.dp), skin = skin, hazeState = hazeState)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(skin.pillFillActive, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Favourite,
                    contentDescription = null,
                    tint = skin.gold,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = "游戏账户",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = skin.textPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${account.points} 积分",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = skin.gold,
                maxLines = 1,
            )
        }
        Text(
            text = "成就 ${account.achievements.size}/${Achievements.ALL.size} · 今日已玩 ${anti.playedMsToday / 60_000} 分钟",
            style = MaterialTheme.typography.labelMedium,
            color = skin.textSecondary,
        )
        Text(
            text = anti.message,
            style = MaterialTheme.typography.labelMedium,
            color = if (anti.allowed) skin.textSecondary else skin.warning,
        )
        GamesPillButton(
            text = if (showAchievements) "收起成就" else "看看成就",
            leadingIcon = if (showAchievements) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
            skin = skin,
            hazeState = hazeState,
            onClick = onToggleAchievements,
        )
        if (showAchievements) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .height(1.dp)
                    .background(skin.hairline),
            )
            Achievements.ALL.forEach { def ->
                val unlocked = account.achievements.containsKey(def.id)
                val progress = Achievements.progress(account, def)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = (if (unlocked) "【已解锁】" else "") + def.title + "（+${def.rewardPoints} 积分）",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (unlocked) skin.gold else skin.textPrimary,
                    )
                    Text(
                        text = if (unlocked) {
                            def.description
                        } else {
                            "${def.description} · 进度 $progress/${def.threshold}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = skin.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 游戏入口：圆角正方形玻璃气泡 + 可调小图标；气泡按偏好缩放并居中，整格热区与 4 列布局不变。
 * 点击走原有的防沉迷检查与跳转。
 */
@Composable
private fun GameCard(
    game: GameEntry,
    iconSizeDp: Int,
    tileSizePercent: Int,
    skin: GamesHubSkin,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "gamesTileScale",
    )
    val tileFraction = tileSizePercent.coerceIn(GAMES_TILE_SIZE_MIN, GAMES_TILE_SIZE_MAX) / 100f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 外层始终占满整格：4 列网格、行高与整格点击热区不随气泡变小而改变
            .aspectRatio(1f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                // 气泡自身保持圆角正方形：按百分比缩小并在整格里居中，100% 时铺满整格
                .fillMaxWidth(tileFraction)
                .aspectRatio(1f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .gamesGlassTile(shape = RoundedCornerShape(20.dp), skin = skin, hazeState = hazeState),
            contentAlignment = Alignment.Center,
        ) {
            GamesSquareTileContent(
                game = game,
                iconSizeDp = iconSizeDp,
                skin = skin,
                titleFontSize = 12.sp,
                titleLineHeight = 15.sp,
            )
        }
    }
}

/**
 * 方形游戏格（主网格与编辑预览共用）的内容排版：只留图标 + 单行标题，整体在气泡里居中。
 *
 * 卡片本身由调用方约束成 1:1；这里再按可用高度兜底一次：
 * - 标题保持单行、居中：先用 autoSize 在 8sp–原字号间自动缩小以放进气泡；缩到下限仍放不下才省略；
 * - 图标优先用偏好大小；遇到小屏 + 小气泡 + 大图标时只把图标略收一点，
 *   保证图标和标题都放得下、不被裁切；
 * - 每行文字用 fillMaxWidth + 居中，省略号对称，不会贴边。
 */
@Composable
private fun GamesSquareTileContent(
    game: GameEntry,
    iconSizeDp: Int,
    skin: GamesHubSkin,
    titleFontSize: TextUnit,
    titleLineHeight: TextUnit,
) {
    val iconGap = 3.dp
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 2.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        // 行高是 sp（跟随系统字体放大）；换成 dp 才知道标题实际占多高
        val textHeight = with(LocalDensity.current) { titleLineHeight.toDp() }
        // 正方形里取较短边当可用高度，再「先保标题、图标让位」；留 2dp 给字体行高取整 / 厂商字体的细微差异，
        // 极端组合（320dp 屏 + 28dp 图标 + 75% 气泡 + 大字号）下也不会把标题挤出气泡底边。
        val contentHeight = minOf(maxWidth, maxHeight)
        val iconSize = iconSizeDp.dp.coerceAtMost(
            (contentHeight - textHeight - iconGap - 2.dp).coerceAtLeast(0.dp),
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = game.icon,
                contentDescription = null,
                tint = skin.tileIcon,
                modifier = Modifier.size(iconSize),
            )
            Spacer(Modifier.height(iconGap))
            Text(
                text = game.title,
                color = skin.tileLabel,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 8.sp,
                    maxFontSize = titleFontSize,
                    stepSize = 0.5.sp,
                ),
                lineHeight = titleLineHeight,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 编辑态：实时预览 + 深浅外观（跟随系统 / 浅色 / 深色）+ 背景（相册选图 / 恢复默认）
 * + 气泡大小滑块 + 图标大小滑块 + 恢复默认外观 + 取消 / 完成。
 * 整块内容可纵向滚动，窄屏 / 大字号 / 小屏展开时不会挤压或裁掉控件。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GamesEditContent(
    draft: GamesHubPrefs,
    skin: GamesHubSkin,
    hazeState: HazeState,
    contentPadding: PaddingValues,
    onPickBackground: () -> Unit,
    onResetBackground: () -> Unit,
    onTileSizeChange: (Int) -> Unit,
    onIconSizeChange: (Int) -> Unit,
    onThemeModeChange: (String) -> Unit,
    onResetDefaults: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
) {
    val hasCustomBackground = draft.backgroundPath != null
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "编辑游戏页外观",
                    color = skin.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "完成后保存，取消则还原。",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            GamesPillButton(
                text = "取消",
                skin = skin,
                hazeState = hazeState,
                onClick = onCancel,
            )
            Spacer(Modifier.width(8.dp))
            GamesPillButton(
                text = "完成",
                leadingIcon = HugeIcons.Tick01,
                skin = skin,
                hazeState = hazeState,
                active = true,
                onClick = onDone,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GamesSectionLabel(text = "实时预览", skin = skin)
            Spacer(Modifier.weight(1f))
            Text(
                text = "4 列 · 改动即时预览",
                color = skin.textTertiary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GamesPreviewCard(draft = draft, skin = skin)

        // 深浅外观：只影响游戏页，默认跟随系统；编辑时改的是草稿，预览与整页即时跟着换肤
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gamesGlassPanel(shape = RoundedCornerShape(24.dp), skin = skin, hazeState = hazeState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GamesSectionLabel(text = "深浅外观", skin = skin)
                Spacer(Modifier.weight(1f))
                Text(
                    text = gamesThemeModeLabel(draft.themeMode),
                    color = skin.gold,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GamesThemeOption(
                    text = "跟随系统",
                    icon = HugeIcons.Sparkles,
                    selected = draft.themeMode == GAMES_THEME_AUTO,
                    skin = skin,
                    hazeState = hazeState,
                    onClick = { onThemeModeChange(GAMES_THEME_AUTO) },
                )
                GamesThemeOption(
                    text = "浅色",
                    icon = HugeIcons.Sun01,
                    selected = draft.themeMode == GAMES_THEME_LIGHT,
                    skin = skin,
                    hazeState = hazeState,
                    onClick = { onThemeModeChange(GAMES_THEME_LIGHT) },
                )
                GamesThemeOption(
                    text = "深色",
                    icon = HugeIcons.Moon02,
                    selected = draft.themeMode == GAMES_THEME_DARK,
                    skin = skin,
                    hazeState = hazeState,
                    onClick = { onThemeModeChange(GAMES_THEME_DARK) },
                )
            }
            Text(
                text = "只切换游戏页的深浅皮肤，不影响其它页面；默认跟随系统。选中后预览和整页立即换成对应皮肤，点「完成」保存，点「取消」还原。",
                color = skin.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // 背景：相册选图 / 恢复默认
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gamesGlassPanel(shape = RoundedCornerShape(24.dp), skin = skin, hazeState = hazeState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GamesSectionLabel(text = "背景", skin = skin)
                Spacer(Modifier.weight(1f))
                Text(
                    text = if (hasCustomBackground) "相册图片 · 已叠可读性蒙层" else "默认玻璃渐变",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GamesPillButton(
                    text = "从相册选择",
                    leadingIcon = HugeIcons.ImageAdd01,
                    active = hasCustomBackground,
                    skin = skin,
                    hazeState = hazeState,
                    onClick = onPickBackground,
                )
                GamesPillButton(
                    text = "恢复默认背景",
                    leadingIcon = HugeIcons.Undo,
                    enabled = hasCustomBackground,
                    skin = skin,
                    hazeState = hazeState,
                    onClick = onResetBackground,
                )
            }
            Text(
                text = "选中的图片会复制到应用私有目录，仅本机使用、不申请存储权限；有图时整页自动叠可读性蒙层，文字和玻璃卡片依然清楚。",
                color = skin.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // 气泡大小：75–100%，默认 100% 铺满整格；只缩放圆角气泡并居中
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gamesGlassPanel(shape = RoundedCornerShape(24.dp), skin = skin, hazeState = hazeState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GamesSectionLabel(text = "气泡大小", skin = skin)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${draft.tileSize}%" + if (draft.tileSize == GAMES_TILE_SIZE_DEFAULT) " · 默认" else "",
                    color = skin.gold,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Slider(
                value = draft.tileSize.toFloat(),
                onValueChange = { onTileSizeChange(it.roundToInt()) },
                valueRange = GAMES_TILE_SIZE_MIN.toFloat()..GAMES_TILE_SIZE_MAX.toFloat(),
                steps = GAMES_TILE_SIZE_MAX - GAMES_TILE_SIZE_MIN - 1,
                colors = SliderDefaults.colors(
                    thumbColor = skin.gold,
                    activeTrackColor = skin.gold.copy(alpha = 0.85f),
                    inactiveTrackColor = skin.hairline,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "$GAMES_TILE_SIZE_MIN% · 更紧凑",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$GAMES_TILE_SIZE_MAX% · 铺满整格",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "只把每个游戏格的圆角气泡按比例缩小并居中，图标大小单独调；4 列排布和整格点击热区不变。",
                color = skin.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // 图标大小：12–28dp，默认 20dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gamesGlassPanel(shape = RoundedCornerShape(24.dp), skin = skin, hazeState = hazeState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GamesSectionLabel(text = "图标大小", skin = skin)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${draft.iconSize} dp" + if (draft.iconSize == GAMES_ICON_SIZE_DEFAULT) " · 默认" else "",
                    color = skin.gold,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Slider(
                value = draft.iconSize.toFloat(),
                onValueChange = { onIconSizeChange(it.roundToInt()) },
                valueRange = GAMES_ICON_SIZE_MIN.toFloat()..GAMES_ICON_SIZE_MAX.toFloat(),
                steps = GAMES_ICON_SIZE_MAX - GAMES_ICON_SIZE_MIN - 1,
                colors = SliderDefaults.colors(
                    thumbColor = skin.gold,
                    activeTrackColor = skin.gold.copy(alpha = 0.85f),
                    inactiveTrackColor = skin.hairline,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "$GAMES_ICON_SIZE_MIN · 小巧",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "默认 $GAMES_ICON_SIZE_DEFAULT",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "$GAMES_ICON_SIZE_MAX · 醒目",
                    color = skin.textTertiary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "每行 4 个圆角正方形游戏格：图标越小越轻巧；游戏名保持单行居中，放不下时自动缩小字号，缩到下限仍放不下才省略。",
                color = skin.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // 一键恢复默认外观：只改草稿，点「完成」才落盘；取消仍还原到已保存的设置
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .gamesGlassPanel(shape = RoundedCornerShape(24.dp), skin = skin, hazeState = hazeState)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GamesSectionLabel(text = "恢复默认", skin = skin)
                Spacer(Modifier.weight(1f))
                GamesPillButton(
                    text = "恢复默认外观",
                    leadingIcon = HugeIcons.Undo,
                    enabled = draft != GamesHubPrefs(),
                    skin = skin,
                    hazeState = hazeState,
                    onClick = onResetDefaults,
                )
            }
            Text(
                text = "图标 $GAMES_ICON_SIZE_DEFAULT dp、气泡 $GAMES_TILE_SIZE_DEFAULT%、深浅跟随系统、默认玻璃背景一起还原；只改当前草稿，点「完成」才保存。",
                color = skin.textSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** 深浅外观面板右上角的当前选择文案，与三个胶囊一一对应。 */
private fun gamesThemeModeLabel(mode: String): String = when (mode) {
    GAMES_THEME_LIGHT -> "浅色 · 雾光"
    GAMES_THEME_DARK -> "深色 · 夜色"
    else -> "跟随系统"
}

/**
 * 深浅外观选项胶囊：48dp 热区；选中时底色更亮、图标换成金色对勾并加粗（不只靠颜色表达选中），
 * 语义上标成 RadioButton，读屏能读到当前选中项。
 */
@Composable
private fun GamesThemeOption(
    text: String,
    icon: ImageVector,
    selected: Boolean,
    skin: GamesHubSkin,
    hazeState: HazeState,
    onClick: () -> Unit,
) {
    val contentColor = if (selected) skin.pillTextActive else skin.pillText
    Row(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .gamesGlassPill(RoundedCornerShape(50), skin, hazeState, active = selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (selected) HugeIcons.Tick01 else icon,
            contentDescription = null,
            tint = if (selected) skin.gold else contentColor,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = contentColor,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * 实时预览卡：按真实 4 列比例排 10 个游戏小格，背景 = 草稿里的背景（含相册图与蒙层），
 * 玻璃小格叠在预览背景上做实时模糊；气泡按草稿的 tileSize 同比例缩放并居中。
 * 纯展示、不可点击，手势直接交给外层滚动。
 */
@Composable
private fun GamesPreviewCard(
    draft: GamesHubPrefs,
    skin: GamesHubSkin,
) {
    val previewHaze = rememberHazeState()
    val material = rememberMaterialPolicy(LocalSettings.current.displaySetting)
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 236.dp)
            .clip(shape)
            .gamesFlowingEdge(shape = shape, skin = skin, width = 1.25.dp),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .then(if (material.pageRealtime) Modifier.hazeSource(previewHaze) else Modifier),
        ) {
            GamesBackdropArtwork(prefs = draft, skin = skin)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            gamesHubEntries.chunked(4).forEach { rowGames ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowGames.forEach { game ->
                        GamesPreviewTile(
                            game = game,
                            iconSizeDp = draft.iconSize,
                            tileSizePercent = draft.tileSize,
                            skin = skin,
                            hazeState = previewHaze,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(4 - rowGames.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 预览里的小游戏格：与真实网格同一套玻璃/流光/图标尺寸与气泡比例，也是圆角正方形，只是更紧凑。 */
@Composable
private fun GamesPreviewTile(
    game: GameEntry,
    iconSizeDp: Int,
    tileSizePercent: Int,
    skin: GamesHubSkin,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val tileFraction = tileSizePercent.coerceIn(GAMES_TILE_SIZE_MIN, GAMES_TILE_SIZE_MAX) / 100f
    Box(
        modifier = modifier
            // 与主网格一致：外层留出整格；气泡按比例缩小并居中，预览里的比例就是真实效果
            .aspectRatio(1f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(tileFraction)
                .aspectRatio(1f)
                .gamesGlassTile(
                    shape = RoundedCornerShape(16.dp),
                    skin = skin,
                    hazeState = hazeState,
                    blurRadius = 8.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            GamesSquareTileContent(
                game = game,
                iconSizeDp = iconSizeDp,
                skin = skin,
                titleFontSize = 11.sp,
                titleLineHeight = 14.sp,
            )
        }
    }
}
