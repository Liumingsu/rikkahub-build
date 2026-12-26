package me.rerere.rikkahub.ui.theme

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import me.rerere.rikkahub.data.datastore.DisplayMaterialMode
import me.rerere.rikkahub.data.datastore.DisplaySetting

/**
 * 首页 / 游戏页当前使用用户自定义照片作底图时，由页面通过 CompositionLocal 提供 true。
 * 实时模糊会在照片上按封顶半径渲染（见 [ResolvedMaterial.capBlurRadius]），避免大图叠大半径掉帧。
 */
val LocalMaterialPhotoBackdrop = compositionLocalOf { false }

/** 设置页滑杆与渲染层共用的半径范围，避免两边各写一份数字。 */
val MaterialInterfaceBlurRange = 8f..28f
val MaterialBubbleBlurRange = 8f..32f

private const val MIN_BLUR_DP = 6f
private const val MAX_BLUR_DP = 36f
private const val PHOTO_BACKDROP_MAX_BLUR_DP = 12f

/** ActivityManager.MemoryInfo 里低内存设备的 memoryClass 经验上界（MB）。 */
private const val LOW_RAM_MEMORY_CLASS_MAX = 191

private data class MaterialEnvironment(
    val lowRam: Boolean,
    val powerSave: Boolean,
    val reducedMotion: Boolean,
)

private fun readMaterialEnvironment(context: Context): MaterialEnvironment {
    val app = runCatching { context.applicationContext }.getOrNull() ?: context
    val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val powerManager = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return MaterialEnvironment(
        lowRam = activityManager != null && (
            activityManager.isLowRamDevice ||
                activityManager.memoryClass in 1..LOW_RAM_MEMORY_CLASS_MAX
            ),
        powerSave = powerManager?.isPowerSaveMode == true,
        reducedMotion = !ValueAnimator.areAnimatorsEnabled(),
    )
}

/**
 * 一次设置解析后的材质结果，页面与气泡只消费它，不再各自读取旧开关或自己判断设备状态。
 *
 * 输入是 DisplaySetting（持久化用户选择）+ 设备环境（低端机 / 省电 / 动效开关）+ 是否照片底图。
 * 设备降档只影响当前这次组合的实时效果，不修改 DisplaySetting，因此退出省电模式后会自动恢复。
 */
@Immutable
data class ResolvedMaterial(
    val enabled: Boolean,
    val mode: DisplayMaterialMode,
    /** 首页、游戏页、输入区、顶栏是否真正启用实时模糊（Haze）。 */
    val pageRealtime: Boolean,
    /** 聊天气泡是否真正启用实时模糊；独立于 [pageRealtime]。 */
    val bubbleRealtime: Boolean,
    val interfaceBlurRadius: Dp,
    val bubbleBlurRadius: Dp,
    /** 是否允许流动边光；纯色档、设备降档、减弱动效时为 false。 */
    val edgeMotion: Boolean,
    val autoDowngraded: Boolean,
    val downgradeReason: String?,
    val photoBackdrop: Boolean,
) {
    /** 纯色档：界面与气泡都用不透明底色，不叠模糊。 */
    val solidInterfaces: Boolean get() = enabled && mode == DisplayMaterialMode.SOLID

    /** 玻璃档：启用液态玻璃高光 / 折射；半透明档只用磨砂模糊。 */
    val glassMode: Boolean get() = enabled && mode == DisplayMaterialMode.GLASS

    /**
     * 把各表面按档位偏移得到的标称半径换算成可实际渲染的半径：
     * 限制在 [MIN_BLUR_DP, MAX_BLUR_DP]，照片底图上再封顶到 12dp。
     */
    fun capBlurRadius(nominal: Dp): Dp {
        val capped = if (photoBackdrop) minOf(nominal, PHOTO_BACKDROP_MAX_BLUR_DP.dp) else nominal
        return capped.coerceIn(MIN_BLUR_DP.dp, MAX_BLUR_DP.dp)
    }
}

private fun resolveMaterial(
    setting: DisplaySetting,
    environment: MaterialEnvironment,
    photoBackdrop: Boolean,
): ResolvedMaterial {
    val enabled = setting.materialEnabled
    val mode = setting.materialMode
    // 纯色档不叠任何模糊；其余三档都允许配置实时渲染。
    val realtimeRequested = enabled && mode != DisplayMaterialMode.SOLID
    val downgradeReason = when {
        !enabled || !setting.materialAutoDowngrade -> null
        environment.lowRam -> "low_ram"
        environment.powerSave -> "power_save"
        environment.reducedMotion -> "reduced_motion"
        else -> null
    }
    val realtimeAllowed = realtimeRequested && downgradeReason == null
    val interfaceRadius = setting.interfaceBlurRadius
        .coerceIn(MaterialInterfaceBlurRange.start, MaterialInterfaceBlurRange.endInclusive)
    val bubbleRadius = setting.chatBubbleBlurRadius
        .coerceIn(MaterialBubbleBlurRange.start, MaterialBubbleBlurRange.endInclusive)
    return ResolvedMaterial(
        enabled = enabled,
        mode = mode,
        // 界面与气泡分开控制：气泡不受 pageRealtimeRendering 影响，但同样受总开关、纯色档与设备降档约束。
        pageRealtime = realtimeAllowed && setting.pageRealtimeRendering,
        bubbleRealtime = realtimeAllowed && setting.chatBubbleRealtimeBlur,
        interfaceBlurRadius = interfaceRadius.dp,
        bubbleBlurRadius = bubbleRadius.dp,
        edgeMotion = realtimeAllowed,
        autoDowngraded = downgradeReason != null,
        downgradeReason = downgradeReason,
        photoBackdrop = photoBackdrop,
    )
}

/**
 * 页面根部解析出的材质策略。页面通过 [MaterialPolicyProvider] 提供一次，内部的输入区、顶栏、
 * 顶部胶囊与每条聊天气泡都读这一份，避免每个气泡各自注册生命周期观察者或各自读取旧开关。
 */
val LocalResolvedMaterial = compositionLocalOf<ResolvedMaterial?> { null }

/**
 * 在页面根部解析材质策略；设置变化、进入不同底图页面或页面回到前台（ON_RESUME，可感知
 * 省电模式 / 减弱动效的切换）时重算。降档只是本次组合的渲染结果，不写回 DisplaySetting。
 */
@Composable
fun rememberResolvedMaterial(displaySetting: DisplaySetting): ResolvedMaterial {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val photoBackdrop = LocalMaterialPhotoBackdrop.current
    var environment by remember(context) { mutableStateOf(readMaterialEnvironment(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                environment = readMaterialEnvironment(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return remember(displaySetting, environment, photoBackdrop) {
        resolveMaterial(displaySetting, environment, photoBackdrop)
    }
}

/** 在页面根部包一层：解析一次材质，供整页子树共享。 */
@Composable
fun MaterialPolicyProvider(
    displaySetting: DisplaySetting,
    content: @Composable () -> Unit,
) {
    val material = rememberResolvedMaterial(displaySetting)
    CompositionLocalProvider(LocalResolvedMaterial provides material, content = content)
}

/**
 * 页面内部组件读取当前材质策略；页面根部已用 [MaterialPolicyProvider] 提供时零成本复用，
 * 被单独放在页面外预览时回退为自己解析。
 */
@Composable
fun rememberMaterialPolicy(displaySetting: DisplaySetting): ResolvedMaterial {
    return LocalResolvedMaterial.current ?: rememberResolvedMaterial(displaySetting)
}
