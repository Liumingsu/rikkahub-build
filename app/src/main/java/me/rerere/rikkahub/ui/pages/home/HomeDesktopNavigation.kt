package me.rerere.rikkahub.ui.pages.home

import android.content.Context
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.game.GamePrefs
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.utils.navigateToChatPage
import kotlin.uuid.Uuid

/** 桌面条目点击后去哪儿：普通应用走 [openApp]，数据型小组件走各自的直达入口。 */
internal data class HomeDesktopActions(
    val openApp: (String) -> Unit,
    val openChat: () -> Unit,
    val openTodo: () -> Unit,
    val openJinianri: () -> Unit,
    val openMemory: () -> Unit,
    val openAstro: () -> Unit,
    val openApps: () -> Unit = {},
)

internal fun homeDesktopActions(
    nav: Navigator,
    context: Context,
    onOpenChat: () -> Unit,
    onOpenApps: () -> Unit = {},
): HomeDesktopActions = HomeDesktopActions(
    openApp = { id -> navigateHomeDesktopApp(id, nav, context) },
    openChat = onOpenChat,
    openTodo = { nav.navigate(Screen.Todo) },
    openJinianri = { nav.navigate(Screen.Jinianri) },
    openMemory = { nav.navigate(Screen.MemoryCloud) },
    openAstro = { nav.navigate(Screen.Astro) },
    openApps = onOpenApps,
)

/** 原来的 34 个桌面入口的跳转表，只是从 HomePage 里搬了出来，映射保持不变。 */
private fun navigateHomeDesktopApp(id: String, nav: Navigator, context: Context) {
    when (id) {
        "chat" -> {
            val chatId = GamePrefs.lastConversationId(context)
                ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
                ?: Uuid.random()
            navigateToChatPage(nav, chatId = chatId)
        }
        "homestead" -> nav.navigate(Screen.Homestead)
        "lorebooks" -> nav.navigate(Screen.Lorebooks)
        "memory" -> nav.navigate(Screen.MemoryCloud)
        "games" -> nav.navigate(Screen.Games)
        "setting" -> nav.navigate(Screen.Setting)
        "garden" -> nav.navigate(Screen.Garden)
        "library" -> nav.navigate(Screen.Library)
        "dream" -> nav.navigate(Screen.Dream)
        "music" -> nav.navigate(Screen.Music)
        "bilibili" -> nav.navigate(Screen.Bilibili)
        "gallery" -> nav.navigate(Screen.Gallery)
        "sticker" -> nav.navigate(Screen.Sticker)
        "ears" -> nav.navigate(Screen.Ears())
        "globe" -> nav.navigate(Screen.Globe)
        "anydoor" -> nav.navigate(Screen.AnyDoor)
        "todo" -> nav.navigate(Screen.Todo)
        "day" -> nav.navigate(Screen.Day)
        "heartbeat" -> nav.navigate(Screen.Heartbeat)
        "presence" -> nav.navigate(Screen.Presence)
        "timeletter" -> nav.navigate(Screen.TimeLetter)
        "rolephone" -> nav.navigate(Screen.RolePhone)
        "moments" -> nav.navigate(Screen.Moments)
        "bluetears" -> nav.navigate(Screen.BlueTears)
        "jinianri" -> nav.navigate(Screen.Jinianri)
        "astro" -> nav.navigate(Screen.Astro)
        "monthly" -> nav.navigate(Screen.MonthlyRecap)
        "future" -> nav.navigate(Screen.FutureInstruction)
        "privacy" -> nav.navigate(Screen.Privacy)
        "health" -> nav.navigate(Screen.Health)
        "voice" -> nav.navigate(Screen.VoiceWake)
        "applock" -> nav.navigate(Screen.AppLock)
        "mediacreation" -> nav.navigate(Screen.MediaCreationSessions)
        "settingchanges" -> nav.navigate(Screen.SettingChanges)
        else -> Unit
    }
}
