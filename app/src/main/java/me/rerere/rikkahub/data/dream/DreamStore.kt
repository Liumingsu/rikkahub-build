package me.rerere.rikkahub.data.dream

import android.content.Context
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一个念头：她随手记下的，或他替她记下的。 */
@Serializable
data class Thought(
    val id: String = Uuid.random().toString(),
    val at: Long = System.currentTimeMillis(),
    val text: String,
    val author: String = "her",
)

/** 一个梦：他写的，或她自己记下的。 */
@Serializable
data class Dream(
    val id: String = Uuid.random().toString(),
    val at: Long = System.currentTimeMillis(),
    val text: String,
    val from: String = "ai",
)

@Serializable
data class DreamState(
    val thoughts: List<Thought> = emptyList(),
    val dreams: List<Dream> = emptyList(),
)

internal val dreamJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 念头池和梦境都存在本地：filesDir/dream/state.json。
 *
 * 页面、聊天里的工具共用这一份。文件缺失或损坏就当空的，不崩。
 */
object DreamStore {
    private const val FILE_NAME = "state.json"
    const val MAX_THOUGHTS = 200
    const val MAX_DREAMS = 60

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "dream/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context): DreamState {
        val f = file(context)
        if (!f.exists()) return DreamState()
        return runCatching {
            dreamJson.decodeFromString<DreamState>(f.readText())
        }.getOrElse {
            // 损坏的存档先另存一份（最多留最近两份），再回落为空，不覆盖原始坏文件前先留证
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            DreamState()
        }
    }

    @Synchronized
    fun save(context: Context, state: DreamState) {
        runCatching {
            val target = file(context)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(dreamJson.encodeToString(state))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 记一条念头。空内容不记，返回 null。 */
    @Synchronized
    fun addThought(context: Context, text: String, author: String = "her"): Thought? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val thought = Thought(text = clean, author = author)
        val state = load(context)
        save(
            context,
            state.copy(thoughts = (state.thoughts + thought).takeLast(MAX_THOUGHTS)),
        )
        return thought
    }

    /** 记一个梦。空内容不记，返回 null。 */
    @Synchronized
    fun addDream(context: Context, text: String, from: String = "ai"): Dream? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val dream = Dream(text = clean, from = from)
        val state = load(context)
        save(
            context,
            state.copy(dreams = (state.dreams + dream).takeLast(MAX_DREAMS)),
        )
        return dream
    }
}
