package me.rerere.rikkahub.ui.pages.homestead

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * 院子里的「贴图插口」。
 *
 * 池塘、篝火现在都是代码画的，诉诉以后会把自己的手绘图放进来。约定很简单：
 * 把图丢进 `assets/homestead/`，名字固定（`pond.png`、`fire.png`），重开 App 就自动用图。
 *
 * 三条保证：
 *   · 没图 → 返回 null，调用方继续走原来那套代码绘制，画面和现在一模一样；
 *   · 图坏了 / 不是图 → 解码失败也返回 null，同样回退，不会崩；
 *   · 找不到也记一笔，不会每次重组都去翻 AssetManager。
 *
 * 只读 assets，不写盘、不联网，卸载重装也不会丢（图是打进包里跟着版本走的）。
 */
private const val DIR = "homestead"

/** 她发来的图可能是 png，也可能是 webp / jpg，别为了改个后缀再折腾她 */
private val EXTENSIONS = listOf("png", "webp", "jpg")

/** key 是名字（不含后缀），value 为 null 表示「确认没有这张图」，见上面的第三条保证 */
private val cache = HashMap<String, ImageBitmap?>()

/**
 * 取一张场景贴图；没放图就返回 null。
 *
 * @param name 文件名，不带后缀，例如 "pond"、"fire"
 */
fun sceneArt(context: Context, name: String): ImageBitmap? = synchronized(cache) {
    if (cache.containsKey(name)) {
        cache[name]
    } else {
        load(context, name).also { cache[name] = it }
    }
}

private fun load(context: Context, name: String): ImageBitmap? {
    for (ext in EXTENSIONS) {
        val bitmap = runCatching {
            context.assets.open("$DIR/$name.$ext").use { input ->
                BitmapFactory.decodeStream(input)?.asImageBitmap()
            }
        }.getOrNull()
        if (bitmap != null) return bitmap
    }
    return null
}
