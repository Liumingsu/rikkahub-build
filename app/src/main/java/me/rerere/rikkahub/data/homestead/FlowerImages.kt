package me.rerere.rikkahub.data.homestead

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import me.rerere.rikkahub.BuildConfig
import java.util.zip.ZipFile

/**
 * 花谱贴图。
 *
 * 448 张图（112 种 × 4 阶段）打成 assets/flowers/atlas.zip，运行时按需解码。
 * 不放进 drawable 的原因：448 个资源会让资源表膨胀，打包也慢。
 *
 * 缺图不报错：返回 null，界面回退到代码绘制。
 */
object FlowerImages {

    private const val ASSET = "flowers/atlas.zip"

    private var zip: ZipFile? = null

    /** 解出来的图放内存里，最多留 60 张，够滚动用 */
    private val cache = object : LinkedHashMap<String, ImageBitmap>(60, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) =
            size > 60
    }

    @Synchronized
    private fun zipOf(context: Context): ZipFile? {
        zip?.let { return it }
        return runCatching {
            // 缓存名带版本号：换版本（贴图可能变多）就重新解一次，免得旧的 448 张一直挡着
            val name = "flowers_atlas_v${BuildConfig.VERSION_CODE}.zip"
            context.cacheDir.listFiles { f -> f.name.startsWith("flowers_atlas") && f.name != name }
                ?.forEach { it.delete() }
            val tmp = java.io.File(context.cacheDir, name)
            if (!tmp.exists() || tmp.length() < 1024) {
                context.assets.open(ASSET).use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
            }
            ZipFile(tmp).also { zip = it }
        }.getOrNull()
    }

    /** 取一张图；阶段名用 seed / sprout / grow / bloom。 */
    @Synchronized
    fun bitmap(context: Context, id: String, stage: String): ImageBitmap? {
        if (id.isBlank()) return null
        val key = "${id}_$stage"
        cache[key]?.let { return it }

        val zf = zipOf(context) ?: return null
        val entry = zf.getEntry("f_${id}_$stage.webp") ?: return null
        return runCatching {
            zf.getInputStream(entry).use { input ->
                val bytes = input.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                bmp?.asImageBitmap()
            }
        }.getOrNull()?.also { cache[key] = it }
    }

    /** 有没有这张图（图鉴里用来判断是否已经有画） */
    fun has(context: Context, id: String, stage: String): Boolean =
        zipOf(context)?.getEntry("f_${id}_$stage.webp") != null
}
