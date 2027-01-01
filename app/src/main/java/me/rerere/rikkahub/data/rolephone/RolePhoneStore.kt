package me.rerere.rikkahub.data.rolephone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.identity.LegacyOwnerStore

/**
 * 角色手机记录的本地存档。
 *
 * 文件位置：filesDir/rolephone/state.json。
 * 读取失败时保留损坏副本（state.json.bad.1 / .bad.2），并回退到内置示例。
 */
object RolePhoneStore {
    private const val DIRECTORY_NAME = "rolephone"
    private const val STATE_FILE_NAME = "state.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 页面收集它就能实时看到角色手机的变化；初值是内置示例。 */
    private val _contents = java.util.concurrent.ConcurrentHashMap<Uuid, MutableStateFlow<RolePhoneContent>>()
    fun contentFlow(assistantId: Uuid): StateFlow<RolePhoneContent> =
        _contents.getOrPut(assistantId) { MutableStateFlow(RolePhoneState().toContent()) }.asStateFlow()

    fun stateFile(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, "$DIRECTORY_NAME/$STATE_FILE_NAME")

    @Synchronized
    fun load(context: Context,
        assistantId: Uuid): RolePhoneState {
        val state = readState(stateFile(context, assistantId))
        _contents.getOrPut(assistantId) { MutableStateFlow(RolePhoneState().toContent()) }.value = state.toContent()
        return state
    }

    fun loadContent(context: Context,
        assistantId: Uuid): RolePhoneContent = load(context, assistantId).toContent()

    /** 回到页面时重新读一次存档，保证看到别处（比如工具调用）写下的内容。 */
    fun refresh(context: Context,
        assistantId: Uuid) {
        load(context, assistantId)
    }

    @Synchronized
    fun save(context: Context,
        assistantId: Uuid,
        state: RolePhoneState) {
        if (writeState(stateFile(context, assistantId), state)) {
            _contents.getOrPut(assistantId) { MutableStateFlow(RolePhoneState().toContent()) }.value = state.toContent()
        }
    }

    /**
     * 同步读取 → 修改 → 原子写回。返回写入后的状态；写入失败返回 null。
     * 每次写入都会把 updatedAt 记为当前时间。
     */
    @Synchronized
    fun update(context: Context,
        assistantId: Uuid,
        transform: (RolePhoneState) -> RolePhoneState): RolePhoneState? {
        val current = readState(stateFile(context, assistantId))
        val next = transform(current).copy(updatedAt = System.currentTimeMillis())
        if (!writeState(stateFile(context, assistantId), next)) return null
        _contents.getOrPut(assistantId) { MutableStateFlow(RolePhoneState().toContent()) }.value = next.toContent()
        return next
    }

    private fun writeState(file: File, state: RolePhoneState): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "$STATE_FILE_NAME.tmp")
        tmp.writeText(json.encodeToString(state))
        if (!replaceFile(tmp, file)) {
            tmp.delete()
            false
        } else {
            true
        }
    }.getOrDefault(false)

    private fun readState(file: File): RolePhoneState {
        if (!file.isFile) return RolePhoneState()
        val raw = runCatching { file.readText() }.getOrNull() ?: return RolePhoneState()
        val parsed = runCatching { json.decodeFromString<RolePhoneState>(raw) }.getOrNull()
        if (parsed == null) {
            preserveBadState(file)
            return RolePhoneState()
        }
        return parsed
    }

    /** 解码失败时另存损坏副本，再回退默认值；最多保留最近两份。 */
    private fun preserveBadState(file: File) {
        runCatching {
            val parent = file.parentFile ?: return@runCatching
            val newest = File(parent, "$STATE_FILE_NAME.bad.1")
            val older = File(parent, "$STATE_FILE_NAME.bad.2")
            if (older.exists()) older.delete()
            if (newest.exists()) newest.renameTo(older)
            file.copyTo(newest, overwrite = true)
            file.delete()
        }
    }

    private fun replaceFile(tmp: File, target: File): Boolean {
        val atomicMoved = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess
        if (atomicMoved) return true
        return runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }.isSuccess
    }
}
