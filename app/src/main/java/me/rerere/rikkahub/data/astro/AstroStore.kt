package me.rerere.rikkahub.data.astro

import android.content.Context
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 今日星盘的本地存档：filesDir/astro/state.json。
 *
 * 规则：
 *  - 同一天、同一星座（空串=通用）只保存一份；跨天或改了生日/星座会自动重算。
 *  - 改生日/星座会丢掉当天已生成的运势（包括模型写的），按新信息重算。
 *  - 文件缺失或损坏都不崩：坏档先另存一份（最多留最近两份）再回落默认值。
 *  - 写盘走「同目录 .tmp + rename」原子替换，写失败不影响内存里的展示。
 */
object AstroStore {
    private const val FILE_NAME = "state.json"

    private val _state = MutableStateFlow(AstroState())
    val state: StateFlow<AstroState> = _state.asStateFlow()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val dateRegex = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    private var loaded = false

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "astro/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    /** 解析 yyyy-MM-dd；格式不对或日历上没这一天（如 2026-02-30）都返回 null。 */
    fun parseBirthday(raw: String): LocalDate? {
        val text = raw.trim()
        if (!dateRegex.matches(text)) return null
        return runCatching { LocalDate.parse(text) }.getOrNull()
    }

    @Synchronized
    fun load(context: Context): AstroState {
        val target = file(context)
        if (target.exists()) {
            runCatching { json.decodeFromString<AstroState>(target.readText()) }
                .onSuccess { _state.value = it }
                .onFailure {
                    // 坏档先另存一份（最多留最近两份），再回落默认值；旧文件不直接盖掉
                    runCatching {
                        val bad = File(target.parentFile, "state.json.bad-${System.currentTimeMillis()}")
                        target.copyTo(bad, overwrite = true)
                        target.parentFile?.listFiles { child -> child.name.startsWith("state.json.bad-") }
                            ?.sortedByDescending { it.name }
                            ?.drop(2)
                            ?.forEach { old -> old.delete() }
                    }
                    _state.value = AstroState()
                }
        }
        loaded = true
        return _state.value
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
            // 写盘失败不让页面崩，内存状态仍可展示今天的运势
            tmp.delete()
        }
    }

    /**
     * 保证今天已经有一份运势：日期或星座变了就用本地模板重算。
     * 同一天、同星座重复调用直接返回已有的（模型写的那份也会保留）。
     */
    @Synchronized
    fun ensureToday(context: Context, today: LocalDate = LocalDate.now()): AstroFortune {
        if (!loaded) load(context)
        val key = _state.value.profile.zodiacKey
        val current = _state.value.today
        if (current != null && current.date == today.toString() && current.zodiacId == key) {
            return current
        }
        val fortune = AstroFortuneGenerator.local(today, key)
        _state.value = _state.value.copy(today = fortune, modelAttemptedKey = "")
        save(context)
        return fortune
    }

    /**
     * 保存生日/星座并让今天按新信息重算。
     * 生日格式不对或星座 id 不认识时返回 false，不写盘。
     */
    @Synchronized
    fun updateProfile(context: Context, birthday: String, zodiacId: String): Boolean {
        val cleanBirthday = if (birthday.isBlank()) {
            ""
        } else {
            parseBirthday(birthday)?.toString() ?: return false
        }
        val cleanZodiac = if (zodiacId.isBlank()) {
            ""
        } else {
            AstroZodiacs.find(zodiacId)?.id ?: return false
        }
        if (!loaded) load(context)
        val next = AstroProfile(birthday = cleanBirthday, zodiacId = cleanZodiac)
        if (next == _state.value.profile) return true
        _state.value = _state.value.copy(profile = next, today = null, modelAttemptedKey = "")
        save(context)
        return true
    }

    /**
     * 保存模型写的运势。等结果期间生日/星座改过、或者已经换天，就不保存（返回 false），
     * 避免旧信息覆盖新结果。
     */
    @Synchronized
    fun saveModelFortune(context: Context, fortune: AstroFortune, today: LocalDate = LocalDate.now()): Boolean {
        if (!loaded) load(context)
        val key = _state.value.profile.zodiacKey
        if (fortune.date != today.toString() || fortune.zodiacId != key) return false
        _state.value = _state.value.copy(
            today = fortune.copy(source = AstroFortune.SOURCE_MODEL),
            modelAttemptedKey = attemptedKey(today, key),
        )
        save(context)
        return true
    }

    /** 模型失败时落回本地模板；同样只在日期与星座还对得上时写入。 */
    @Synchronized
    fun saveLocalFortune(context: Context, fortune: AstroFortune, today: LocalDate = LocalDate.now()): Boolean {
        if (!loaded) load(context)
        val key = _state.value.profile.zodiacKey
        if (fortune.date != today.toString() || fortune.zodiacId != key) return false
        _state.value = _state.value.copy(
            today = fortune.copy(source = AstroFortune.SOURCE_LOCAL),
            modelAttemptedKey = attemptedKey(today, key),
        )
        save(context)
        return true
    }

    /** 自动尝试过（成功或失败）的标记值；同一天、同一星座下不会自动重复请求模型。 */
    private fun attemptedKey(today: LocalDate, zodiacId: String): String = "${today}|$zodiacId"
}
