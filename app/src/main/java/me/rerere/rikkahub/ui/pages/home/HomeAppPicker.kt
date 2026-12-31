package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.data.home.HOME_APPLICATIONS
import me.rerere.rikkahub.data.home.HOME_APP_CATEGORIES
import me.rerere.rikkahub.data.home.HomeAppDef
import me.rerere.rikkahub.data.home.HomeLayout

/**
 * 【添加应用】全屏选择器（p4）。
 *
 * 列出全部 34 个 Elowen 应用（从旧 WIDGET_CATALOG 拆出来的「应用入口」，不再和小组件混在一起）：
 * 3 列卡片 + 分类 chips + 搜索；支持多选，已在桌面的标「已在桌面」且不可再选（不会重复添加）。
 * 底部按钮确认后把选中应用交给 [HomeDesktopPanel] → [me.rerere.rikkahub.data.home.addHomeApps]，
 * 由引擎按 1×1 行优先找空位；无空位会 Toast 提示且不写入；返回/取消零写入。
 */
@Composable
internal fun HomeAppPicker(
    layout: HomeLayout,
    skin: HomeSkin,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    val addedIds = remember(layout.widgets) { layout.widgets.toSet() }
    val keyword = query.trim()
    val filtered = remember(keyword, category) {
        HOME_APPLICATIONS.filter { def ->
            val inCategory = category == null || def.category == category
            val matches = keyword.isEmpty() ||
                def.title.contains(keyword, ignoreCase = true) ||
                def.hint.contains(keyword, ignoreCase = true) ||
                def.category.contains(keyword, ignoreCase = true)
            inCategory && matches
        }
    }
    val sections: List<Pair<String, List<HomeAppDef>>> = remember(filtered, category) {
        if (category == null) {
            HOME_APP_CATEGORIES
                .map { cat -> cat to filtered.filter { it.category == cat } }
                .filter { it.second.isNotEmpty() }
        } else {
            listOf(category.orEmpty() to filtered)
        }
    }
    val categoryCounts = remember { HOME_APPLICATIONS.groupingBy { it.category }.eachCount() }
    // 按目录顺序提交，落座顺序稳定
    val orderedSelected = HOME_APPLICATIONS.map { it.id }.filter { it in selected }

    HomePickerDialog(skin = skin, onDismiss = onDismiss) {
        HomePickerTopBar(
            title = "添加应用",
            subtitle = "把 Elowen 的应用摆上小桌 · 已在桌面的标了「已在桌面」",
            skin = skin,
            onBack = onDismiss,
        )
        HomePickerSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = "搜应用名，比如 记忆、星盘、音乐",
            skin = skin,
            modifier = Modifier
                .padding(horizontal = 14.dp)
                .padding(top = 2.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HomeChip(
                text = "全部 ${HOME_APPLICATIONS.size}",
                selected = category == null,
                skin = skin,
                onClick = { category = null },
            )
            HOME_APP_CATEGORIES.forEach { cat ->
                HomeChip(
                    text = "$cat ${categoryCounts[cat] ?: 0}",
                    selected = category == cat,
                    skin = skin,
                    onClick = { category = if (category == cat) null else cat },
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sections.isEmpty()) {
                item(key = "app_picker_empty", span = { GridItemSpan(maxLineSpan) }) {
                    HomePickerEmptyHint(text = "没有找到「$keyword」相关的应用，换个词试试", skin = skin)
                }
            }
            sections.forEach { (cat, defs) ->
                item(key = "app_picker_section_$cat", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(skin.gold.copy(alpha = 0.85f)),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = cat,
                            color = skin.gold.copy(alpha = 0.92f),
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            letterSpacing = 1.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "${defs.size}",
                            color = skin.textTertiary,
                            fontSize = 10.sp,
                            lineHeight = 13.sp,
                        )
                    }
                }
                items(items = defs, key = { "app_pick_${it.id}" }) { def ->
                    val added = def.id in addedIds
                    val isSelected = def.id in selected
                    HomeAppPickCard(
                        def = def,
                        added = added,
                        selected = isSelected,
                        skin = skin,
                        onToggle = {
                            selected = if (isSelected) selected - def.id else selected + def.id
                        },
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(top = 6.dp, bottom = 10.dp),
        ) {
            if (selected.isNotEmpty()) {
                Text(
                    text = "已选 ${selected.size} 个应用",
                    color = skin.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
            }
            HomePickerConfirmButton(
                text = if (selected.isEmpty()) "选择要添加的应用" else "添加 ${selected.size} 个应用到桌面",
                enabled = selected.isNotEmpty(),
                skin = skin,
                onClick = { onConfirm(orderedSelected) },
            )
        }
    }
}

/** 一个可选应用：玻璃小卡 + 主题色图标底 + 名称 + 一句话说明；已添加置灰禁用，选中金边 + 勾。 */
@Composable
private fun HomeAppPickCard(
    def: HomeAppDef,
    added: Boolean,
    selected: Boolean,
    skin: HomeSkin,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    val fill = when {
        selected -> skin.pillFillActive
        added -> skin.pillFill.copy(alpha = 0.55f)
        else -> skin.pillFill
    }
    val borderColor = when {
        selected -> skin.gold.copy(alpha = 0.85f)
        else -> skin.pillBorder
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(0.92f)
            .clip(shape)
            .background(fill)
            .border(if (selected) 1.5.dp else 1.dp, borderColor, shape)
            .clickable(enabled = !added, onClick = onToggle)
            .padding(10.dp),
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val iconShape = RoundedCornerShape(15.dp)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(iconShape)
                    .background(def.tint.copy(alpha = if (added) 0.08f else 0.16f))
                    .border(1.dp, def.tint.copy(alpha = if (added) 0.18f else 0.35f), iconShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = def.icon,
                    contentDescription = null,
                    tint = if (added) def.tint.copy(alpha = 0.45f) else def.tint,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = def.title,
                color = if (added) skin.textTertiary else skin.textPrimary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (added) "已在桌面" else def.hint,
                color = if (added) skin.gold.copy(alpha = 0.8f) else skin.textTertiary,
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        when {
            selected -> Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(skin.gold),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = "已选中",
                    tint = Color(0xFF1E1608),
                    modifier = Modifier.size(12.dp),
                )
            }
            added -> Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(skin.pillFillActive)
                    .border(1.dp, skin.pillBorder, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = "已在桌面",
                    tint = skin.textTertiary,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}
