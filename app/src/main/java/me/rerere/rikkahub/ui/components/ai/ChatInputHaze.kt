package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.material3.Material3
import dev.chrisbanes.haze.glass.GlassDefaults
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.GlassStyleScope
import dev.chrisbanes.haze.glass.OpticalSizeValue
import dev.chrisbanes.haze.glass.hazeGlass
import dev.chrisbanes.haze.glass.material3.material3
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.DisplayMaterialMode
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.ResolvedMaterial

/**
 * 输入区 / 顶栏容器的背景效果，由统一的 [ResolvedMaterial] 决定是否实时渲染、采用磨砂还是玻璃，
 * 以及实际模糊半径；未启用时原样返回（调用方用不透明 [containerColor] 铺底）。
 *
 * [displaySetting] 只用于「跟随主题」档读取旧的 BLUR / GLASS 偏好，不再直接决定是否启用。
 */
@Composable
internal fun Modifier.chatInputHaze(
    hazeState: HazeState,
    displaySetting: DisplaySetting,
    material: ResolvedMaterial,
    containerColor: Color,
    shape: RoundedCornerShape,
): Modifier {
    if (!material.pageRealtime) return this
    val glass = when (material.mode) {
        DisplayMaterialMode.FOLLOW_THEME -> displaySetting.backgroundEffectType == BackgroundEffectType.GLASS
        DisplayMaterialMode.GLASS -> true
        DisplayMaterialMode.TRANSLUCENT, DisplayMaterialMode.SOLID -> false
    }
    // 玻璃比同档磨砂多 4dp（与旧版 12dp→16dp 的配比一致）；纯色档在 pageRealtime 解析时已关闭。
    val radius = material.capBlurRadius(
        if (glass) material.interfaceBlurRadius + 4.dp else material.interfaceBlurRadius,
    )
    if (!glass) {
        return hazeBlur(
            input = HazeInput.Sources(hazeState),
            style = HazeBlurStyle.Material3 {
                blurRadius(radius)
            },
        )
    }
    val darkMode = LocalDarkMode.current
    val baseStyle = GlassStyle.material3(
        containerColor = containerColor,
        tint = containerColor.copy(alpha = 0.3f),
    )
    // 2.1.0 起样式按实例比较，记住它，避免每次重组都换一个新样式
    val style = remember(baseStyle, darkMode, shape, radius, material.mode) {
        baseStyle.then {
            appearanceResponse(dark = darkMode)
            // 半透明档不走这里；玻璃档略增深度，让折射/高光与普通磨砂有可感知的区别。
            // Keep background text from competing with the input text.
            optics {
                copy(
                    blurRadius = OpticalSizeValue.Fixed(radius),
                    depth = OpticalSizeValue.Fixed(if (material.mode == DisplayMaterialMode.GLASS) 0.62f else 0.5f),
                )
            }
            shape(shape)
        }
    }
    return hazeGlass(
        input = HazeInput.Sources(hazeState),
        style = style,
    )
}

// Haze 按系统夜间模式选玻璃的明暗预设，应用内单独设置主题时会选错（深色主题下被提亮发白），
// 所以按应用主题显式写入。深色数值对应库里 internal 的 GlassStyle.regularDark。
private fun GlassStyleScope.appearanceResponse(dark: Boolean) {
    if (dark) {
        specularIntensity(0.38f)
        edgeShadow(Color.Black.copy(alpha = 0.32f))
        ambientResponse(0.08f)
        contrast(0.08f)
        whitePoint(-0.22f)
        chromaMultiplier(1.1f)
    } else {
        specularIntensity(GlassDefaults.specularIntensity)
        edgeShadow(GlassDefaults.edgeShadow)
        ambientResponse(GlassDefaults.ambientResponse)
        contrast(GlassDefaults.contrast)
        whitePoint(GlassDefaults.whitePoint)
        chromaMultiplier(GlassDefaults.chromaMultiplier)
    }
}
