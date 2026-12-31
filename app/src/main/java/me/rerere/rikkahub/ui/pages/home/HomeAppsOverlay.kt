package me.rerere.rikkahub.ui.pages.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.rikkahub.data.home.HOME_APPLICATIONS
import me.rerere.rikkahub.data.home.HOME_APP_CATEGORIES
import me.rerere.rikkahub.data.home.HomeAppDef

/**
 * 首页上的「应用」抽屉：从底部展开的一整块液态玻璃面板，把 34 个入口按分类收进来。
 *
 * - 只负责展示和回调，不改桌面布局；点一枚应用后由首页关闭抽屉并跳转。
 * - 每枚应用是 1:1 的圆角方形玻璃气泡（不压扁），四列等宽；图标 19dp、文字 10sp，保持克制。
 * - 面板自己吃掉点击，点空白背景或右上角按钮才收起；返回键由首页的 BackHandler 处理。
 * - 玻璃面沿用首页同一份 [HomeSkin] 与 [HazeState]；没有实时材质时自动退回静态半透明底。
 */
@Composable
internal fun HomeAppsOverlay(
    visible: Boolean,
    skin: HomeSkin,
    hazeState: HazeState,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    apps: List<HomeAppDef> = HOME_APPLICATIONS,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(180)) + slideInVertically(tween(240)) { it / 9 },
        exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 11 },
    ) {
        val grouped = remember(apps) {
            HOME_APP_CATEGORIES.map { category ->
                category to apps.filter { it.category == category }
            }.filter { it.second.isNotEmpty() }
        }
        val noInteraction = remember { MutableInteractionSource() }
        val panelShape = RoundedCornerShape(30.dp)

        Box(modifier = Modifier.fillMaxSize()) {
            // 玻璃面板后面的整页遮罩：深色更暗一点，浅色只压一层冷雾
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (skin.dark) Color(0xFF02040B).copy(alpha = 0.38f)
                        else Color(0xFF17243A).copy(alpha = 0.16f),
                    )
                    .clickable(
                        interactionSource = noInteraction,
                        indication = null,
                        onClick = onDismiss,
                    ),
            )

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 460.dp)
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f)
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .homeGlassPanel(shape = panelShape, skin = skin, hazeState = hazeState)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp)) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(width = 34.dp, height = 4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(skin.pillBorder.copy(alpha = 0.7f)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "应用",
                                color = skin.textPrimary,
                                fontSize = 20.sp,
                                lineHeight = 25.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 1.6.sp,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "${apps.size} 个功能 · 点一下就到",
                                color = skin.textTertiary,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .homeGlassPill(
                                    shape = RoundedCornerShape(13.dp),
                                    skin = skin,
                                    hazeState = hazeState,
                                )
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = HugeIcons.Cancel01,
                                contentDescription = "收起应用",
                                tint = skin.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    grouped.forEach { (category, list) ->
                        item(key = "header_$category", span = { GridItemSpan(maxLineSpan) }) {
                            AppCategoryHeader(category = category, count = list.size, skin = skin)
                        }
                        items(items = list, key = { it.id }) { app ->
                            AppBubble(app = app, skin = skin, hazeState = hazeState, onOpen = onOpen)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppCategoryHeader(category: String, count: Int, skin: HomeSkin) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(skin.gold.copy(alpha = 0.9f)),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = category,
            color = skin.gold,
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.8.sp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = count.toString(),
            color = skin.textTertiary,
            fontSize = 9.5.sp,
            lineHeight = 12.sp,
        )
        Spacer(Modifier.width(9.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .height(1.dp)
                .background(skin.hairline.copy(alpha = 0.55f)),
        )
    }
}

@Composable
private fun AppBubble(
    app: HomeAppDef,
    skin: HomeSkin,
    hazeState: HazeState,
    onOpen: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .homeGlassTile(shape = RoundedCornerShape(18.dp), skin = skin, hazeState = hazeState)
            .clickable { onOpen(app.id) }
            .padding(horizontal = 3.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = app.icon,
                contentDescription = null,
                tint = skin.tileIcon,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = app.title,
                color = skin.tileLabel,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
