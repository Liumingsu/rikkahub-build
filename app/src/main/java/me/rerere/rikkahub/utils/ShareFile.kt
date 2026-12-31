package me.rerere.rikkahub.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把 App 自己目录里的文件交给别的 App（系统分享面板）。
 * Android 10 起不能再用 file:// 直接分享，必须走 manifest 里声明的 FileProvider。
 */
fun shareFile(context: Context, file: File, mime: String = "application/zip") {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
