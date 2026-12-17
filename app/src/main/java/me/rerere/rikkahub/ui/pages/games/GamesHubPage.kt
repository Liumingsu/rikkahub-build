package me.rerere.rikkahub.ui.pages.games

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Book04
import me.rerere.hugeicons.stroke.Book03
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.Idea01
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Puzzle
import me.rerere.hugeicons.stroke.Target01
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.game.Achievements
import me.rerere.rikkahub.data.game.AntiAddictionStatus
import me.rerere.rikkahub.data.game.GameAccountState
import me.rerere.rikkahub.data.game.GameAccountStore
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.theme.CustomColors

/** 游戏网格里的一项。 */
private data class GameEntry(
    val id: String,
    val title: String,
    val hint: String,
    val icon: ImageVector,
    val target: Screen,
)

/**
 * 游戏：把原来散在桌面的九个小游戏收进一个三列方格页。
 * 每一项都跳到各自现有的 Screen（都无参数），不改旧路由。
 *
 * 顶部加本地游戏账户卡（积分 / 成就列表 / 游玩时长提醒），
 * 防沉迷只提醒不拦截：每日 60 分钟和 22:00–08:00 休息时段仅显示提醒文案。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamesHubPage() {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var account by remember { mutableStateOf(GameAccountStore.load(context)) }
    var anti by remember { mutableStateOf(GameAccountStore.antiAddictionStatus(context)) }
    var showAchievements by remember { mutableStateOf(false) }
    var dialogMessage by remember { mutableStateOf("") }

    // 回到大厅（包括从某个小游戏返回）时结算上一段游玩时间，再刷新账户
    LifecycleResumeEffect(Unit) {
        GameAccountStore.endSession(context)
        account = GameAccountStore.load(context)
        anti = GameAccountStore.antiAddictionStatus(context)
        onPauseOrDispose {}
    }

    val games = listOf(
        GameEntry("soup", "海龟汤", "它出题", HugeIcons.Idea01, Screen.Soup),
        GameEntry("story", "剧本杀", "跟先生演一本", HugeIcons.Book03, Screen.Story),
        GameEntry("gomoku", "五子棋", "跟它下一盘", HugeIcons.Puzzle, Screen.Gomoku),
        GameEntry("ershidian", "24点", "四个数凑二十四", HugeIcons.Target01, Screen.Ershidian),
        GameEntry("tarot", "塔罗", "每天一张牌", HugeIcons.MagicWand01, Screen.Tarot),
        GameEntry("jingziqi", "井字棋", "三子连线", HugeIcons.GridView, Screen.Jingziqi),
        GameEntry("chengyu", "成语接龙", "跟它接一句", HugeIcons.Book04, Screen.Chengyu),
        GameEntry("tsumego", "围棋题", "死活和手筋", HugeIcons.Target01, Screen.Tsumego),
        GameEntry("gogame", "围棋", "跟它下一盘", HugeIcons.GridView, Screen.GoGame),
        GameEntry("pet", "宠物", "喂一下", HugeIcons.Favourite, Screen.Pet),
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("游戏") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "account") {
                AccountCard(
                    account = account,
                    anti = anti,
                    showAchievements = showAchievements,
                    onToggleAchievements = { showAchievements = !showAchievements },
                )
            }
            items(games, key = { it.id }) { game ->
                GameCard(game) {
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
                }
            }
        }
    }

    if (dialogMessage.isNotBlank()) {
        AlertDialog(
            onDismissRequest = { dialogMessage = "" },
            confirmButton = {
                TextButton(onClick = { dialogMessage = "" }) { Text("知道了") }
            },
            title = { Text("先歇一会儿") },
            text = { Text(dialogMessage) },
        )
    }
}

@Composable
private fun AccountCard(
    account: GameAccountState,
    anti: AntiAddictionStatus,
    showAchievements: Boolean,
    onToggleAchievements: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "游戏账户",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${account.points} 积分",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = "成就 ${account.achievements.size}/${Achievements.ALL.size} · 今日已玩 ${anti.playedMsToday / 60_000} 分钟",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = anti.message,
                style = MaterialTheme.typography.labelMedium,
                color = if (anti.allowed) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            TextButton(
                onClick = onToggleAchievements,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            ) {
                Text(if (showAchievements) "收起成就" else "看看成就")
            }
            if (showAchievements) {
                Achievements.ALL.forEach { def ->
                    val unlocked = account.achievements.containsKey(def.id)
                    val progress = Achievements.progress(account, def)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = (if (unlocked) "【已解锁】" else "") + def.title + "（+${def.rewardPoints} 积分）",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (unlocked) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        Text(
                            text = if (unlocked) {
                                def.description
                            } else {
                                "${def.description} · 进度 $progress/${def.threshold}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GameCard(game: GameEntry, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = game.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = game.title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = game.hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
    }
}
