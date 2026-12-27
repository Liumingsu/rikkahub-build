package me.rerere.rikkahub.data.bluetears

import android.content.Context
import java.io.File
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * 本机心潮的本地存档：filesDir/hearttide/state.json。
 *
 * 缺失或损坏回落到默认状态；坏档另存一份，最多留最近两份；
 * 写入走同目录 .tmp + rename，避免半截 JSON。
 */
object HeartTideStore {
    private const val DIR_NAME = "hearttide"
    private const val FILE_NAME = "state.json"

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME).apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context): HeartTideState {
        val f = file(context)
        if (!f.exists()) return HeartTideState()
        return runCatching {
            heartTideJson.decodeFromString(HeartTideState.serializer(), f.readText())
        }.getOrElse {
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            HeartTideState()
        }
    }

    @Synchronized
    fun save(context: Context, state: HeartTideState) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(heartTideJson.encodeToString(HeartTideState.serializer(), state))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 读 → 改 → 写，一次完成，避免页面与后台分别拿到旧状态。 */
    @Synchronized
    fun update(context: Context, transform: (HeartTideState) -> HeartTideState): HeartTideState {
        val next = transform(load(context))
        save(context, next)
        return next
    }
}
