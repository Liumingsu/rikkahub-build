package me.rerere.rikkahub.ui.pages.setting

import me.rerere.hugeicons.stroke.FileImport
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Clock01
import me.rerere.hugeicons.stroke.Earth
import me.rerere.hugeicons.stroke.LanguageCircle
import me.rerere.hugeicons.stroke.Image01
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.Mic01
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.Notification01
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.PlayCircle
import me.rerere.hugeicons.stroke.Pulse01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Target01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.rememberUserSettingsState

/**
 * 应用：把小机里那些「像 App 一样」的功能都收在这里。
 * 设置页只留一个入口，免得一屏几十条。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingAppsPage() {
    val navController = LocalNavController.current
    val settings by rememberUserSettingsState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("应用") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                CardGroup(title = { Text("我做的") }) {
                    AppItem("小机器人", HugeIcons.Target01) { navController.navigate(Screen.StackChan) }
                    AppItem("往昔", HugeIcons.Book03) { navController.navigate(Screen.Archive) }
                }
            }

            item {
                CardGroup(title = { Text("玩") }) {
                    AppItem("游戏", HugeIcons.Puzzle) { navController.navigate(Screen.Games) }
                }
            }

            item {
                CardGroup(title = { Text("听和看") }) {
                    AppItem("网易云", HugeIcons.MusicNote03) { navController.navigate(Screen.Netease) }
                    AppItem("音乐", HugeIcons.MusicNote03) { navController.navigate(Screen.Music) }
                    AppItem("哔哩哔哩", HugeIcons.PlayCircle) { navController.navigate(Screen.Bilibili) }
                    AppItem("相册", HugeIcons.Image01) { navController.navigate(Screen.Gallery) }
                    AppItem("表情包", HugeIcons.Image01) { navController.navigate(Screen.Sticker) }
                    AppItem("媒体创作", HugeIcons.Image02) { navController.navigate(Screen.MediaCreationSessions) }
                    AppItem("藏书阁", HugeIcons.Book04) { navController.navigate(Screen.Library) }
                    AppItem("后花园", HugeIcons.Book02) { navController.navigate(Screen.Garden) }
                }
            }

            item {
                CardGroup(title = { Text("日常") }) {
                    AppItem("待办", HugeIcons.CheckList) { navController.navigate(Screen.Todo) }
                    AppItem("他的一天", HugeIcons.Calendar03) { navController.navigate(Screen.Day) }
                    AppItem("通知", HugeIcons.Notification01) { navController.navigate(Screen.Notice) }
                    AppItem("主动通知", HugeIcons.Notification01) { navController.navigate(Screen.NotifyUser) }
                    AppItem("健康数据", HugeIcons.Pulse01) { navController.navigate(Screen.Health) }
        AppItem("哨兵", HugeIcons.Clock01) { navController.navigate(Screen.Heartbeat) }
                    AppItem("记忆库", HugeIcons.Book03) {
                        navController.navigate(Screen.MemoryCloud)
                    }
                    AppItem("本机记忆", HugeIcons.Book04) {
                        navController.navigate(Screen.LocalMemory)
                    }
                    AppItem("念头池", HugeIcons.Moon02) { navController.navigate(Screen.Dream) }
                    AppItem("地球", HugeIcons.Earth) { navController.navigate(Screen.Globe) }
                }
            }

            item {
                CardGroup(title = { Text("声音") }) {
                    AppItem("语音唤醒", HugeIcons.Mic01) { navController.navigate(Screen.VoiceWake) }
                    AppItem("耳朵", HugeIcons.FileAudio) { navController.navigate(Screen.Ears()) }
                    AppItem("语音台", HugeIcons.MusicNote03) { navController.navigate(Screen.VoiceStudio) }
                    AppItem("语音条收藏", HugeIcons.MusicNote03) { navController.navigate(Screen.VoiceFavorites) }
                }
            }

            item {
                CardGroup(title = { Text("工具和权限") }) {
                    AppItem("插件", HugeIcons.Package) { navController.navigate(Screen.Plugins) }
                    AppItem("工具自检", HugeIcons.Settings03) { navController.navigate(Screen.ToolDoctor) }
                    AppItem("应用锁", HugeIcons.Settings03) { navController.navigate(Screen.AppLock) }
                    AppItem("私密室", HugeIcons.Settings03) { navController.navigate(Screen.PrivateRoom) }
                    AppItem("时间锁信件", HugeIcons.Clock01) { navController.navigate(Screen.TimeLetter) }
                    AppItem("角色手机", HugeIcons.SmartPhone01) { navController.navigate(Screen.RolePhone) }
                    AppItem("朋友圈", HugeIcons.Image01) { navController.navigate(Screen.Moments) }
                    AppItem("任意门", HugeIcons.MagicWand01) { navController.navigate(Screen.AnyDoor) }
                    AppItem("蓝眼泪", HugeIcons.Moon02) { navController.navigate(Screen.BlueTears) }
                    AppItem("旧聊天导入", HugeIcons.FileImport) { navController.navigate(Screen.SettingOldChatImport) }
                    AppItem("AI 翻译", HugeIcons.LanguageCircle) { navController.navigate(Screen.Translator) }
                }
            }
        }
    }
}

private fun me.rerere.rikkahub.ui.components.ui.CardGroupScope.AppItem(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    item(
        onClick = onClick,
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = { Text(title) },
        trailingContent = {
            Icon(
                imageVector = HugeIcons.ArrowRight01,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    )
}
