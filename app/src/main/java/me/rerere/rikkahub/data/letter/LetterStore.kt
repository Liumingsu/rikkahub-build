package me.rerere.rikkahub.data.letter

import android.content.Context
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 一封时间锁的信：到了 unlockAt 那一刻才能拆开。 */
@Serializable
data class Letter(
    val id: String = Uuid.random().toString(),
    val from: String = "诉诉",
    val to: String = "先生",
    val title: String = "",
    val content: String,
    val createdAt: Long = System.currentTimeMillis(),
    val unlockAt: Long,
    val openedAt: Long? = null,
)

@Serializable
data class LetterState(
    val letters: List<Letter> = emptyList(),
)

internal val letterJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * 时间锁信件存在本地：filesDir/letters/state.json。
 *
 * 页面和聊天里的工具共用这一份。文件缺失或损坏就当空的，不崩。
 */
object LetterStore {
    private const val FILE_NAME = "state.json"
    const val MAX_LETTERS = 300
    val ALLOWED_PEOPLE = listOf("先生", "诉诉")

    private const val DAY_MILLIS = 24L * 60 * 60 * 1000

    private val dateOnlyRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val dateTimeFormatters = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"),
    )
    private val displayFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "letters/$FILE_NAME")

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): LetterState {
        val f = file(context, assistantId)
        if (!f.exists()) return LetterState()
        return runCatching {
            letterJson.decodeFromString<LetterState>(f.readText())
        }.getOrElse {
            // 损坏的存档先另存一份（最多留最近两份），再回落为空
            runCatching {
                val bad = File(f.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                f.copyTo(bad, overwrite = true)
                f.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                    ?.sortedByDescending { it.name }
                    ?.drop(2)
                    ?.forEach { old -> old.delete() }
            }
            LetterState()
        }
    }

    @Synchronized
    fun save(context: Context,
        assistantId: Uuid,
        state: LetterState) {
        runCatching {
            val target = file(context, assistantId)
            val tmp = File(target.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(letterJson.encodeToString(state.copy(letters = state.letters.takeLast(MAX_LETTERS))))
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    /** 写一封信。收件人/内容不合法、或解锁时间不在未来时不写，返回 null。 */
    @Synchronized
    fun addLetter(
        context: Context,
        assistantId: Uuid,
        from: String,
        to: String,
        title: String,
        content: String,
        unlockAt: Long,
        now: Long = System.currentTimeMillis(),
    ): Letter? {
        val cleanTo = to.trim()
        val cleanContent = content.trim()
        val cleanFrom = from.trim().ifBlank { "诉诉" }
        if (cleanTo !in ALLOWED_PEOPLE) return null
        if (cleanContent.isEmpty()) return null
        if (unlockAt <= now) return null
        val letter = Letter(
            from = cleanFrom,
            to = cleanTo,
            title = title.trim(),
            content = cleanContent,
            createdAt = now,
            unlockAt = unlockAt,
        )
        val state = load(context, assistantId)
        save(context, assistantId, state.copy(letters = state.letters + letter))
        return letter
    }

    fun isUnlocked(letter: Letter, now: Long = System.currentTimeMillis()): Boolean =
        now >= letter.unlockAt

    /** 到日子后拆信并记下已读时间；没到日子或找不到返回 null。 */
    @Synchronized
    fun markOpened(context: Context,
        assistantId: Uuid,
        id: String, now: Long = System.currentTimeMillis()): Letter? {
        val state = load(context, assistantId)
        val target = state.letters.firstOrNull { it.id == id } ?: return null
        if (now < target.unlockAt) return null
        if (target.openedAt != null) return target
        val opened = target.copy(openedAt = now)
        save(context, assistantId, state.copy(letters = state.letters.map { if (it.id == id) opened else it }))
        return opened
    }

    /** 默认拆信时间：7 天后的此刻。 */
    fun defaultUnlockAt(now: Long = System.currentTimeMillis()): Long = now + 7 * DAY_MILLIS

    /** 解析用户/模型给的解锁时间，支持 yyyy-MM-dd（当天 0 点）和几种常见日期时间写法。 */
    fun parseUnlockAt(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val zone = ZoneId.systemDefault()
        return runCatching {
            if (dateOnlyRegex.matches(text)) {
                LocalDate.parse(text).atStartOfDay(zone).toInstant().toEpochMilli()
            } else {
                val formatter = dateTimeFormatters.firstOrNull { formatter ->
                    runCatching { LocalDateTime.parse(text, formatter) }.isSuccess
                } ?: return@runCatching null
                LocalDateTime.parse(text, formatter).atZone(zone).toInstant().toEpochMilli()
            }
        }.getOrNull()
    }

    fun formatTime(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(displayFormatter)
}
