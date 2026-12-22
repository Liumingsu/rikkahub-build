package me.rerere.rikkahub.data.tarot

import android.content.Context
import java.io.File
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 今天的这一张牌。同一天只存一条，换天自动作废。 */
@Serializable
data class TarotDayCard(
    /** 本地日期，形如 2026-12-15 */
    val date: String,
    val cardId: String,
    val reversed: Boolean,
    val revealed: Boolean = false,
    /** 当天已邀请先生解读的时间；null 表示今天还没邀请 */
    val invitedAt: Long? = null,
    val drawnAt: Long = System.currentTimeMillis(),
)

@Serializable
data class TarotState(
    /** 首次抽牌时生成一次的随机盐，换天不会变，保证同一天抽到的牌可复现 */
    val salt: Long = 0L,
    val today: TarotDayCard? = null,
)

/**
 * 每日一牌的本地存档（filesDir/tarot/state.json）。
 *
 * 规则（先做最简单的一版）：
 *  - 每天第一眼打开页面就定好一张牌，可先看到牌背，点一下才翻开（revealed）。
 *  - 同一天不管调用几次都是同一张、同一个正逆位；第二天自动换新牌。
 *  - 每天最多邀请先生解读一次（MAX_INVITES_PER_DAY）；邀请前页面会先弹窗征求同意。
 */
object TarotStore {
    private const val FILE_NAME = "state.json"

    const val MAX_INVITES_PER_DAY = 1

    private val _state = MutableStateFlow(TarotState())
    val state: StateFlow<TarotState> = _state.asStateFlow()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var loaded = false

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "tarot/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        val target = file(context)
        if (target.exists()) {
            runCatching { json.decodeFromString<TarotState>(target.readText()) }
                .onSuccess { _state.value = it }
                .onFailure {
                    // 存档坏了先另存一份损坏副本，再回落默认值
                    runCatching {
                        target.copyTo(
                            File(target.parentFile, "state.corrupt.${System.currentTimeMillis()}.json"),
                            overwrite = true,
                        )
                    }
                    _state.value = TarotState()
                }
        }
        loaded = true
    }

    private fun save(context: Context) {
        val target = file(context)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        runCatching {
            tmp.writeText(json.encodeToString(_state.value))
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        }.onFailure {
            // 写盘失败不让页面崩，内存状态仍可展示今天的牌
            tmp.delete()
        }
    }

    /** 保证今天已经定好一张牌；同一天重复调用不会换牌。 */
    @Synchronized
    fun ensureToday(context: Context, today: LocalDate = LocalDate.now()) {
        if (!loaded) load(context)
        val key = today.toString()
        if (_state.value.today?.date == key) return
        val before = _state.value
        val salt = before.salt.takeIf { it != 0L } ?: Random.nextLong().let { if (it == 0L) 1L else it }
        val (card, reversed) = TarotDeck.daily(key, salt)
        _state.value = TarotState(
            salt = salt,
            today = TarotDayCard(date = key, cardId = card.id, reversed = reversed),
        )
        save(context)
    }

    /** 翻开今天的牌；已经翻开就保持原样。 */
    @Synchronized
    fun reveal(context: Context, today: LocalDate = LocalDate.now()): TarotDayCard? {
        ensureToday(context, today)
        val current = _state.value.today ?: return null
        if (current.revealed) return current
        val revealed = current.copy(revealed = true)
        _state.value = _state.value.copy(today = revealed)
        save(context)
        return revealed
    }

    /** 占用当天的邀请名额；返回 false 表示今天已经邀请过（或没有牌）。 */
    @Synchronized
    fun markInvited(context: Context, today: LocalDate = LocalDate.now()): Boolean {
        ensureToday(context, today)
        val current = _state.value.today ?: return false
        if (current.invitedAt != null) return false
        _state.value = _state.value.copy(today = current.copy(invitedAt = System.currentTimeMillis()))
        save(context)
        return true
    }
}
