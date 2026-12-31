package me.rerere.rikkahub.data.homestead

import android.content.Context
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 花谱里的一种花，字段与 assets/flowers/flowers.json 一一对应。
 *
 * 每个字段都带默认值：数据是外部批量生成的，个别条目缺字段时应该退化成默认外观，
 * 而不是让整份花谱解析失败、花园里一朵花都种不了。
 */
@Serializable
data class FlowerDef(
    val id: String = "",
    val name: String = "",
    /** 花语，卡片上的一句话 */
    val word: String = "",
    val intro: String = "",
    /** 形态描述，用于绘制与图鉴展示 */
    val form: String = "",
    val petals: Int = 5,
    /** 形如 #RRGGBB，解析交给 [FlowerCatalog.colorOf] */
    val petalColor: String = "#B7A8D8",
    val centerColor: String = "#F2ECFF",
    /** 从种下到开花的小时数 */
    val bloomHours: Int = 60,
    /** 开花后结籽的小时数 */
    val seedHours: Int = 36,
    /** 只能配出来、商店买不到 */
    val bred: Boolean = false,
    /** 隔代用的中间花 */
    val bridge: Boolean = false,
    /** 父母品种 id；空表表示基础品种 */
    val parents: List<String> = emptyList(),
    /** 图鉴里显示用的符号 */
    val glyph: String = "🌿",
)

object FlowerCatalog {
    private const val ASSET = "flowers/flowers.json"

    // 数据之后可能加字段，老版本 App 不该因此崩掉，所以忽略未知键
    private val json = Json { ignoreUnknownKeys = true }

    private var cache: List<FlowerDef>? = null

    /**
     * 读 assets 里的花谱。任何失败都当作空表：数据坏了顶多没有新花，
     * 不该让种花系统连带抛异常。
     */
    @Synchronized
    fun load(context: Context): List<FlowerDef> = runCatching {
        context.assets.open(ASSET).use { input ->
            // 显式传序列化器，和 PluginStore 里的写法一致，不依赖 reified 扩展是否在作用域内
            json.decodeFromString(ListSerializer(FlowerDef.serializer()), input.readBytes().decodeToString())
        }
    }.getOrElse { emptyList() }

    /** 只读一次盘，页面重组时反复调用也不心疼；空结果同样缓存，避免每次重试 IO。 */
    @Synchronized
    fun cached(context: Context): List<FlowerDef> {
        cache?.let { return it }
        return load(context).also { cache = it }
    }

    /**
     * 把 "#RRGGBB" 解析成 Compose 的 Color。写错的颜色退回 fallback，
     * 让这一朵花颜色难看总好过整个花园渲染不出来。
     */
    fun colorOf(hex: String, fallback: Color): Color {
        val raw = hex.trim().removePrefix("#")
        if (raw.length != 6) return fallback
        val rgb = raw.toLongOrNull(16) ?: return fallback
        return Color(rgb or 0xFF000000L)
    }
}
