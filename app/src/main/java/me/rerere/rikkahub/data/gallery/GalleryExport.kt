package me.rerere.rikkahub.data.gallery

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 把应用私有目录里的图存到系统相册。
 *
 * Android 10 以上走 MediaStore，不用权限；
 * 更老的系统要写权限，失败就把原因还回去，让界面提示。
 */
object GalleryExport {

    fun export(context: Context, file: File, displayName: String): Result<String> {
        if (!file.exists()) return Result.failure(IllegalStateException("文件不在了"))
        val name = displayName.ifBlank { file.name }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                exportScoped(context, file, name)
            } else {
                exportLegacy(context, file, name)
            }
        }.recoverCatching { e ->
            throw IllegalStateException(
                if (e is SecurityException) "系统不让写相册，去设置里给 Elowen 存储权限" else (e.message ?: "存不进去")
            )
        }
    }

    private fun exportScoped(context: Context, file: File, name: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, guessMime(name))
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/小机")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("系统没给位置")
        resolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { input -> input.copyTo(out) }
        } ?: error("写不进去")
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return "已存到 相册/Elowen"
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(context: Context, file: File, name: String): String {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "Elowen",
        )
        dir.mkdirs()
        val target = File(dir, name)
        file.inputStream().use { input ->
            target.outputStream().use { out -> input.copyTo(out) }
        }
        android.media.MediaScannerConnection.scanFile(
            context,
            arrayOf(target.absolutePath),
            arrayOf(guessMime(name)),
            null,
        )
        return "已存到 相册/Elowen"
    }

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "heic" -> "image/heic"
        else -> "image/jpeg"
    }
}
