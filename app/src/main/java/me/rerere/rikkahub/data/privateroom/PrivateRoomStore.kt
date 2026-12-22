package me.rerere.rikkahub.data.privateroom

import android.content.Context
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 私密室的本地状态：是否上锁、图案的 SHA-256 哈希、私密笔记。
 *
 * 只存图案哈希，不存明文；文件在 filesDir/privateroom/state.json，
 * 先写 .tmp 再 rename，读坏了先另存一份损坏副本并回落默认值。
 */
@Serializable
data class PrivateRoomState(
    /** 是否要求画图案才能进入；默认关闭 */
    val enabled: Boolean = false,
    /** 九宫格图案的 SHA-256 哈希（点序号用 - 连接）；还没有设置过时为 null */
    val patternHash: String? = null,
    /** 私密笔记正文 */
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

object PrivateRoomStore {
    private const val FILE_NAME = "state.json"
    const val MIN_PATTERN_POINTS = 4

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _state = MutableStateFlow(PrivateRoomState())
    val state: StateFlow<PrivateRoomState> = _state.asStateFlow()

    private var loaded = false

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, "privateroom/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    @Synchronized
    fun load(context: Context) {
        val target = file(context)
        if (target.exists()) {
            runCatching { json.decodeFromString<PrivateRoomState>(target.readText()) }
                .onSuccess {
                    _state.value = it.copy(
                        patternHash = it.patternHash?.takeIf { hash -> hash.isNotBlank() },
                    )
                }
                .onFailure {
                    // 存档坏了先另存一份损坏副本，再回落默认值
                    runCatching {
                        target.copyTo(
                            File(target.parentFile, "state.corrupt.${System.currentTimeMillis()}.json"),
                            overwrite = true,
                        )
                    }
                    _state.value = PrivateRoomState()
                }
        } else {
            _state.value = PrivateRoomState()
        }
        loaded = true
    }

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (!loaded) load(context)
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
            // 写盘失败不让页面崩，内存状态仍可展示
            tmp.delete()
        }
    }

    /** 保存图案并同时开启私密室；少于 4 个点视为非法，不写入。 */
    @Synchronized
    fun setPattern(context: Context, pattern: List<Int>) {
        if (pattern.size < MIN_PATTERN_POINTS) return
        ensureLoaded(context)
        _state.value = _state.value.copy(
            enabled = true,
            patternHash = hash(pattern),
            updatedAt = System.currentTimeMillis(),
        )
        save(context)
    }

    @Synchronized
    fun enable(context: Context) {
        ensureLoaded(context)
        if (_state.value.patternHash == null) return
        _state.value = _state.value.copy(enabled = true, updatedAt = System.currentTimeMillis())
        save(context)
    }

    @Synchronized
    fun disable(context: Context) {
        ensureLoaded(context)
        _state.value = _state.value.copy(enabled = false, updatedAt = System.currentTimeMillis())
        save(context)
    }

    /** 清空私密室：图案、开关、笔记全部回到初始状态。 */
    @Synchronized
    fun clear(context: Context) {
        _state.value = PrivateRoomState()
        loaded = true
        save(context)
    }

    @Synchronized
    fun setNote(context: Context, note: String) {
        ensureLoaded(context)
        _state.value = _state.value.copy(note = note.take(4000), updatedAt = System.currentTimeMillis())
        save(context)
    }

    /** 比对画出的图案与保存的哈希。 */
    fun verify(pattern: List<Int>): Boolean {
        val stored = _state.value.patternHash ?: return false
        return stored == hash(pattern)
    }

    fun hash(pattern: List<Int>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(pattern.joinToString("-").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
