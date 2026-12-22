package me.rerere.rikkahub.ui.pages.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Search01

/**
 * 「添加应用 / 添加小组件」两个全屏选择器的公共外壳：
 * Dialog(全屏，覆盖 home) + 一滴泪纯渐变底 + 安全区；不透明盖住底下的编辑面板，所以不会出现两层叠着。
 * 页面内的 [HomeDesktopPanel] 继续留在原处（被盖住），关掉选择器就回到编辑态。
 */
@Composable
internal fun HomePickerDialog(
    skin: HomeSkin,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(skin.bgBottom),
        ) {
            HomeSkinOnlyBackdrop(skin = skin, modifier = Modifier.fillMaxSize())
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
                content = content,
            )
        }
    }
}

/** 选择器顶栏：圆形返回键 + 标题 + 一行说明（返回/取消不写任何数据）。 */
@Composable
internal fun HomePickerTopBar(
    title: String,
    subtitle: String,
    skin: HomeSkin,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(skin.pillFill)
                    .border(1.dp, skin.pillBorder, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowLeft01,
                    contentDescription = "返回",
                    tint = skin.pillText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                color = skin.textPrimary,
                fontSize = 19.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.8.sp,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = skin.textSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

/** 选择器搜索框：胶囊玻璃 + 放大镜 + 清空按钮。 */
@Composable
internal fun HomePickerSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    skin: HomeSkin,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(skin.pillFill)
            .border(1.dp, skin.pillBorder, shape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = HugeIcons.Search01,
            contentDescription = null,
            tint = skin.pillText.copy(alpha = 0.72f),
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = skin.textTertiary,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = skin.textPrimary,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                ),
                cursorBrush = SolidColor(skin.gold),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "清空搜索",
                    tint = skin.pillText.copy(alpha = 0.72f),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** 选择器底部主按钮：金色实心胶囊，未选时退回玻璃底并禁用点击。 */
@Composable
internal fun HomePickerConfirmButton(
    text: String,
    enabled: Boolean,
    skin: HomeSkin,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    val fill = if (enabled) skin.gold else skin.pillFill
    val contentColor = if (enabled) Color(0xFF1E1608) else skin.pillText.copy(alpha = 0.6f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, if (enabled) skin.gold.copy(alpha = 0.8f) else skin.pillBorder, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            maxLines = 1,
        )
    }
}

/** 搜索无结果时的居中提示。 */
@Composable
internal fun HomePickerEmptyHint(text: String, skin: HomeSkin, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp, horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = skin.textTertiary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}
