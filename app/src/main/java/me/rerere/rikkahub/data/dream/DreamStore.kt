package me.rerere.rikkahub.data.dream

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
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

/** 自动整理记忆的梦设置：规则都在这里，页面和后台共用。 */
@Serializable
data class DreamAutoSettings(
    val enabled: Boolean = true,
    /** daily = 每天定时；quiet = 聊完安静一段时间后 */
    val schedule: String = "daily",
    /** 每天几点做梦，HH:mm */
    val dailyAt: String = "23:30",
    /** 安静模式的等待分钟数 */
    val quietMinutes: Int = 60,
    /** 每天最多做几场梦 */
    val maxPerDay: Int = 1,
    /** 每场最多写几条 */
    val maxEntries: Int = 1,
    /** 每条最多多少字 */
    val maxChars: Int = 400,
    /** direct = 直接进记忆；candidate = 先放候选，等你看过再收 */
    val collectMode: String = "direct",
)

/** 一场梦写下的其中一条总结。 */
@Serializable
data class DreamItem(
    val text: String,
    val memoryId: Long? = null,
    val accepted: Boolean = false,
    val skipped: Boolean = false,
    val error: String = "",
)

/** 一场梦的记录：什么时候、整理了哪段对话、写了什么、有没有失败。 */
@Serializable
data class DreamRun(
    val id: String = Uuid.random().toString(),
    val at: Long = System.currentTimeMillis(),
    /** ok = 写成了；nothing = 这次没记；error = 失败 */
    val status: String = "ok",
    /** 整理的对话时间范围 */
    val fromAt: Long = 0L,
    val toAt: Long = 0L,
    val messageCount: Int = 0,
    val conversationCount: Int = 0,
    val entries: List<DreamItem> = emptyList(),
    val note: String = "",
)

@Serializable
data class DreamState(
    val thoughts: List<Thought> = emptyList(),
    val dreams: List<Dream> = emptyList(),
    val auto: DreamAutoSettings = DreamAutoSettings(),
    val runs: List<DreamRun> = emptyList(),
    /** 上次整理覆盖到的消息时间；只有成功或「这次没记」才推进 */
    val coveredUntil: Long = 0L,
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
    const val MAX_RUNS = 60

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "dream/$FILE_NAME")

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): DreamState {
        val f = file(context, assistantId)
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
    fun save(context: Context,
        assistantId: Uuid,
        state: DreamState) {
        runCatching {
            val target = file(context, assistantId)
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
    fun addThought(context: Context,
        assistantId: Uuid,
        text: String, author: String = "her"): Thought? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val thought = Thought(text = clean, author = author)
        val state = load(context, assistantId)
        save(
            context,
            assistantId,
            state.copy(thoughts = (state.thoughts + thought).takeLast(MAX_THOUGHTS)),
        )
        return thought
    }

    /** 记一个梦。空内容不记，返回 null。 */
    @Synchronized
    fun addDream(context: Context,
        assistantId: Uuid,
        text: String, from: String = "ai"): Dream? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val dream = Dream(text = clean, from = from)
        val state = load(context, assistantId)
        save(
            context,
            assistantId,
            state.copy(dreams = (state.dreams + dream).takeLast(MAX_DREAMS)),
        )
        return dream
    }

    /** 改自动做梦的设置。 */
    @Synchronized
    fun saveAuto(context: Context,
        assistantId: Uuid,
        auto: DreamAutoSettings) {
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(auto = auto.copy(
            dailyAt = auto.dailyAt.takeIf { it.matches(Regex("^\\d{2}:\\d{2}$")) } ?: "23:30",
            maxPerDay = auto.maxPerDay.coerceIn(1, 2),
            maxEntries = auto.maxEntries.coerceIn(1, 2),
            maxChars = auto.maxChars.coerceIn(150, 800),
            schedule = if (auto.schedule == "quiet") "quiet" else "daily",
            collectMode = if (auto.collectMode == "candidate") "candidate" else "direct",
            quietMinutes = auto.quietMinutes.coerceIn(10, 720),
        )))
    }

    /** 记一场梦。成功或「这次没记」时把覆盖进度推进到 [DreamRun.toAt]。 */
    @Synchronized
    fun addRun(context: Context,
        assistantId: Uuid,
        run: DreamRun) {
        val state = load(context, assistantId)
        val covered = if (run.status == "error") state.coveredUntil else maxOf(state.coveredUntil, run.toAt)
        save(
            context,
            assistantId,
            state.copy(
                runs = (state.runs + run).takeLast(MAX_RUNS),
                coveredUntil = covered,
            ),
        )
    }

    /** 改一场梦的记录（收下候选、跳过、删除已写入的记忆等）。 */
    @Synchronized
    fun updateRun(context: Context,
        assistantId: Uuid,
        run: DreamRun) {
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(runs = state.runs.map { if (it.id == run.id) run else it }))
    }
}
