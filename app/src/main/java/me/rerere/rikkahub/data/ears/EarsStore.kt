package me.rerere.rikkahub.data.ears

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class EarsState(
    val history: List<EarsResult> = emptyList(),
)

/**
 * 「耳朵」的本地存档：最近 20 条分析结果，写 filesDir/ears/state.json。
 * 坏档不删，留成 state.json.bad-<时间>（最多最近两份），再回到空状态。
 */
object EarsStore {
    private const val DIR_NAME = "ears"
    private const val FILE_NAME = "state.json"
    const val MAX_HISTORY = 20

    private val earsJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    @Synchronized
    fun load(context: Context): EarsState {
        val target = file(context)
        if (!target.isFile) return EarsState()
        return try {
            val text = target.readText(Charsets.UTF_8)
            earsJson.decodeFromString<EarsState>(text)
        } catch (e: Exception) {
            quarantineBadFile(target)
            EarsState()
        }
    }

    @Synchronized
    fun save(context: Context, state: EarsState) {
        val target = file(context)
        val dir = target.parentFile ?: return
        if (!dir.exists() && !dir.mkdirs()) return
        val tmp = File(dir, "$FILE_NAME.tmp-${System.currentTimeMillis()}")
        try {
            tmp.writeText(earsJson.encodeToString(state), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        } catch (e: Exception) {
            tmp.delete()
        }
    }

    @Synchronized
    fun add(context: Context, result: EarsResult): EarsState {
        val state = load(context)
        val next = state.copy(history = (state.history + result).takeLast(MAX_HISTORY))
        save(context, next)
        return next
    }

    @Synchronized
    fun clear(context: Context) {
        save(context, EarsState())
    }

    private fun quarantineBadFile(target: File) {
        runCatching {
            val stamp = System.currentTimeMillis()
            val backup = File(target.parentFile, "$FILE_NAME.bad-$stamp")
            target.copyTo(backup, overwrite = true)
            val bad = target.parentFile?.listFiles { f ->
                f.isFile && f.name.startsWith("$FILE_NAME.bad-")
            }?.sortedByDescending { it.name } ?: emptyList()
            for (old in bad.drop(2)) old.delete()
            target.delete()
        }
    }
}
