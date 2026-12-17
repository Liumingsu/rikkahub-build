package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.Github
import me.rerere.hugeicons.stroke.SmartPhone01
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.Version
import me.rerere.rikkahub.utils.UiState
import org.koin.compose.koinInject
import me.rerere.hugeicons.stroke.Refresh01
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import android.widget.Toast
import me.rerere.rikkahub.utils.UpdateInfo
import me.rerere.hugeicons.stroke.Bug01
import me.rerere.rikkahub.utils.CrashStore
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.drawAppLogo
import me.rerere.rikkahub.ui.components.ui.logoMorphShape
import me.rerere.rikkahub.ui.components.ui.rememberAppLogoLayers
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.SoundEffectPlayer
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.easteregg.EmojiBurstHost

@Composable
fun SettingAboutPage() {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val context = LocalContext.current
    val navController = LocalNavController.current
    val updateChecker: UpdateChecker = koinInject()
    val updateState by updateChecker.updateState.collectAsStateWithLifecycle()
    // 点了「检查更新」之后，把结果做成对话框：有新版本就给下载按钮
    var pendingCheck by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf<UpdateInfo?>(null) }
    var caughtLatest by remember { mutableStateOf(false) }
    // 连点版本号 7 次 → 制造一次测试崩溃（只在 debug 包里给）
    var versionTaps by remember { mutableIntStateOf(0) }
    var showTestCrash by remember { mutableStateOf(false) }
    // 进页面时数一次，够用了：删记录不会让「有没有崩溃」变多
    val crashCount = remember { CrashStore.list(context).size }
    LaunchedEffect(updateState, pendingCheck) {
        if (!pendingCheck) return@LaunchedEffect
        when (val st = updateState) {
            is UiState.Success -> {
                pendingCheck = false
                if (Version(st.data.version) > Version(BuildConfig.VERSION_NAME)) {
                    newVersion = st.data
                } else {
                    caughtLatest = true
                }
            }
            is UiState.Error -> pendingCheck = false
            else -> Unit
        }
    }
    val soundOptions = remember { listOf(R.raw.bingbingbing, R.raw.gangguan) }
    val soundEffectPlayer = remember(context) { SoundEffectPlayer(context) }
    DisposableEffect(soundEffectPlayer) {
        soundEffectPlayer.preload(*soundOptions.toIntArray())
        onDispose {
            soundEffectPlayer.release()
        }
    }
    val emojiOptions = remember {
        listOf(
            "🎉", "✨", "🌟", "💫", "🎊", "🥳", "🎈", "🎆", "🎇", "🧨",
            "🌈", "🧧", "🎁", "🍬", "🍭", "🍉", "🍓", "🍒", "🍍", "🥭",
            "🐱", "🐶", "🦊", "🐼", "🦁", "🐯", "🐵", "🦄",
            "❤️", "🧡", "💛", "💚", "💙", "💜",
            "🇨🇳", "🌏", "🌍", "🌎",
            "🤗", "🤩", "😆", "😺", "😸", "🤡",
            "💡", "🔥", "💥", "🚀", "⭐", "🌙"
        )
    }
    // 表情从 logo 中心喷出，坐标要换算到 EmojiBurstHost 里
    var hostCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var logoCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.about_page_title))
                },
                navigationIcon = {
                    BackButton()
                },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        EmojiBurstHost(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { hostCoordinates = it },
            emojiOptions = emojiOptions,
            burstCount = 12
        ) { onBurst ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    val interactionSource = remember { MutableInteractionSource() }
                    val pressed by interactionSource.collectIsPressedAsState()
                    val logoScale by animateFloatAsState(
                        targetValue = if (pressed) 0.88f else 1f,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    )
                    // 每点一次，轮廓变形到下一个形状
                    var shapeIndex by remember { mutableIntStateOf(0) }
                    val shapePosition by animateFloatAsState(
                        targetValue = shapeIndex.toFloat(),
                        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(168.dp)
                                .semantics { contentDescription = "Logo" }
                                .onGloballyPositioned { logoCoordinates = it }
                                .graphicsLayer {
                                    scaleX = logoScale
                                    scaleY = logoScale
                                }
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = LocalIndication.current,
                                ) {
                                    val host = hostCoordinates
                                    val logo = logoCoordinates
                                    if (host != null && logo != null && host.isAttached && logo.isAttached) {
                                        onBurst(host.localPositionOf(logo, logo.size.center.toOffset()))
                                    }
                                    soundEffectPlayer.play(soundOptions.random())
                                    shapeIndex++
                                }
                        ) {
                            Image(
                                painter = painterResource(R.drawable.elowen_logo),
                                contentDescription = "Elowen",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )
                        }

                        Text(
                            text = "Elowen",
                            style = MaterialTheme.typography.headlineLargeEmphasized.copy(
                                fontWeight = FontWeight.Black,
                            ),
                        )
                    }
                }

                item {
                    val containerColor = MaterialTheme.colorScheme.primaryContainer
                    val contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    CardGroup {
                        item(
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    // 连点 7 次：debug 包给出「制造一次测试崩溃」，用来验证崩溃兜底整条链路
                                    versionTaps++
                                    if (versionTaps >= 7) {
                                        versionTaps = 0
                                        if (BuildConfig.DEBUG) showTestCrash = true
                                    }
                                },
                                onLongClick = { navController.navigate(Screen.Debug) },
                            ),
                            leadingContent = { CardGroupIcon(HugeIcons.Code, containerColor = containerColor, contentColor = contentColor) },
                            supportingContent = {
                                Text("${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}")
                            },
                            headlineContent = { Text(stringResource(R.string.about_page_version)) },
                        )
                        item(
                            leadingContent = { CardGroupIcon(HugeIcons.SmartPhone01, containerColor = containerColor, contentColor = contentColor) },
                            supportingContent = {
                                Text("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE} / SDK ${android.os.Build.VERSION.SDK_INT}")
                            },
                            headlineContent = { Text(stringResource(R.string.about_page_system)) },
                        )
                        item(
                            onClick = { navController.navigate(Screen.SettingDiagnostics) },
                            leadingContent = { CardGroupIcon(HugeIcons.Bug01, containerColor = containerColor, contentColor = contentColor) },
                            supportingContent = {
                                Text(if (crashCount > 0) "有 $crashCount 份崩溃记录，可复制、可导出" else "暂时没有崩溃记录")
                            },
                            headlineContent = { Text("诊断日志") },
                        )
                    }
                }

                item {
                    val containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    CardGroup {
                        item(
                            onClick = {
                                pendingCheck = true
                                updateChecker.refresh()
                            },
                            leadingContent = { CardGroupIcon(HugeIcons.Refresh01, containerColor = containerColor, contentColor = contentColor) },
                            supportingContent = {
                                Text(
                                    when (val st = updateState) {
                                        is UiState.Loading -> "正在检查"
                                        is UiState.Error -> "检查失败，点一下重试"
                                        is UiState.Success -> {
                                            if (Version(st.data.version) > Version(BuildConfig.VERSION_NAME)) {
                                                "发现新版本 ${st.data.version}"
                                            } else {
                                                "已经是最新版"
                                            }
                                        }
                                        else -> "点一下检查"
                                    }
                                )
                            },
                            headlineContent = { Text("检查更新") },
                        )
                    }
                }
            }
        }
    }
    newVersion?.let { info ->
        AlertDialog(
            onDismissRequest = { newVersion = null },
            title = { Text("Elowen ${info.version}") },
            text = {
                Text(
                    info.changelog.ifBlank { "有新版本可以安装" }
                        .replace("%s", "")
                        .replace("%d", "")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val dl = info.downloads.firstOrNull()
                    if (dl != null) {
                        updateChecker.downloadUpdate(context, dl)
                        Toast.makeText(context, "正在下载，完成后在通知栏点一下安装", Toast.LENGTH_LONG).show()
                    }
                    newVersion = null
                }) { Text("下载更新") }
            },
            dismissButton = {
                TextButton(onClick = { newVersion = null }) { Text("稍后") }
            },
        )
    }
    if (caughtLatest) {
        AlertDialog(
            onDismissRequest = { caughtLatest = false },
            title = { Text("已经是最新版") },
            text = { Text("当前版本 ${BuildConfig.VERSION_NAME}") },
            confirmButton = {
                TextButton(onClick = { caughtLatest = false }) { Text("好") }
            },
        )
    }
    if (showTestCrash) {
        AlertDialog(
            onDismissRequest = { showTestCrash = false },
            title = { Text("制造一次测试崩溃") },
            text = {
                Text("点「崩溃」之后 App 会立刻关掉。下次打开会先进入安全模式，并且能看到这次的记录。只有开发版里才有这个入口。")
            },
            confirmButton = {
                TextButton(onClick = {
                    showTestCrash = false
                    // 从主线程的 Looper 里抛，才和真实崩溃走同一条路（逃出 Looper.loop → 进程被杀 → 我们的兜底被调用）
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        throw IllegalStateException("测试崩溃：来自关于页「制造一次测试崩溃」，可以安全忽略")
                    }
                }) { Text("崩溃") }
            },
            dismissButton = {
                TextButton(onClick = { showTestCrash = false }) { Text("取消") }
            },
        )
    }

}
