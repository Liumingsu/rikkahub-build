package me.rerere.rikkahub.data.privacy

import android.content.Context
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.MemoryFile

/**
 * 「拒绝的权利 / 隐私室」的本地状态。
 *
 * 这里只存「哪些东西是私密的」和一段边界说明，全部在本机 filesDir/privacy/state.json，
 * 不联网、不进日志。被标为私密的内容本身不复制到这里，只是把它的 id / 路径记下来，
 * 由助手读取的地方（记忆、往昔检索、后花园、最近聊天）按这里的清单过滤。
 */
@Serializable
data class PrivacyState(
    val version: Int = 1,
    /** 是否把边界说明注入对话的系统提示词 */
    val boundaryEnabled: Boolean = true,
    /** 可编辑的边界说明；为空时回落到默认句子 */
    val boundaryNote: String = PrivacyStore.DEFAULT_BOUNDARY_NOTE,
    /** 私密聊天会话 id */
    val privateChatIds: Set<String> = emptySet(),
    /** 私密记忆文件，格式 "$memoryId|$path" */
    val privateMemoryKeys: Set<String> = emptySet(),
    /** 私密后花园条目（日记等）id */
    val privateGardenIds: Set<String> = emptySet(),
    val updatedAt: Long = 0L,
)

object PrivacyStore {
    const val DEFAULT_BOUNDARY_NOTE: String =
        "我有些事不愿意讲，那不是隐瞒，而是我的边界。当我没主动提起某件事时，请先问一句我愿不愿意说，" +
            "不要替我翻出来，也不要假装不知道却绕弯子试探。如果我说不说，就尊重这个「不说」。"

    const val MAX_NOTE_LENGTH = 2000
    private const val MAX_BAD_BACKUPS = 2
    private const val DIR_NAME = "privacy"
    private const val FILE_NAME = "state.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun stateFile(context: Context): File =
        File(context.applicationContext.filesDir, "$DIR_NAME/$FILE_NAME").apply {
            parentFile?.mkdirs()
        }

    // ---------------- 坏档自保：损坏另存 + 原子写 ----------------

    private fun quarantine(file: File) {
        val parent = file.parentFile ?: return
        val stamp = System.currentTimeMillis()
        var backup = File(parent, "${file.name}.bad-$stamp")
        var seq = 1
        while (backup.exists()) {
            backup = File(parent, "${file.name}.bad-$stamp-$seq")
            seq++
        }
        val saved = runCatching {
            file.renameTo(backup) || runCatching { file.copyTo(backup, overwrite = false) }.isSuccess
        }.getOrDefault(false)
        if (!saved) return
        parent.listFiles { f -> f.isFile && f.name.startsWith("${file.name}.bad-") }
            ?.sortedByDescending { it.name }
            ?.drop(MAX_BAD_BACKUPS)
            ?.forEach { old -> runCatching { old.delete() } }
    }

    /** 先写同目录 .tmp 再改名替换；改名不成功时退回覆盖写，绝不留下半截文件。 */
    private fun writeTextAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            tmp.writeText(text)
            if (tmp.renameTo(file)) return
            if (file.exists()) file.delete()
            if (tmp.renameTo(file)) return
            file.writeText(text)
            runCatching { tmp.delete() }
        } catch (_: Throwable) {
            runCatching { tmp.delete() }
            runCatching { file.writeText(text) }
        }
    }

    // ---------------- 读 / 写 ----------------

    private fun normalize(state: PrivacyState): PrivacyState = state.copy(
        version = 1,
        boundaryNote = state.boundaryNote.trim().take(MAX_NOTE_LENGTH).ifBlank { DEFAULT_BOUNDARY_NOTE },
        privateChatIds = state.privateChatIds.filter { it.isNotBlank() }.toSet(),
        privateMemoryKeys = state.privateMemoryKeys.filter { it.isNotBlank() }.toSet(),
        privateGardenIds = state.privateGardenIds.filter { it.isNotBlank() }.toSet(),
    )

    @Synchronized
    fun load(context: Context): PrivacyState {
        val file = stateFile(context)
        if (!file.exists()) return PrivacyState()
        return runCatching {
            json.decodeFromString(PrivacyState.serializer(), file.readText())
        }.getOrElse {
            quarantine(file)
            PrivacyState()
        }.let(::normalize)
    }

    @Synchronized
    private fun save(context: Context, state: PrivacyState) {
        writeTextAtomic(stateFile(context), json.encodeToString(PrivacyState.serializer(), state))
    }

    /**
     * 读-改-写一次隐私清单。失败时（磁盘写不进去）保留内存里的最新值，不让界面显示成
     * 「没改成」——但下次启动会从磁盘读回旧值。
     */
    @Synchronized
    fun update(context: Context, transform: (PrivacyState) -> PrivacyState): PrivacyState {
        val next = normalize(transform(load(context))).copy(updatedAt = System.currentTimeMillis())
        runCatching { save(context, next) }
        return next
    }

    // ---------------- 判定与过滤 ----------------

    fun memoryKey(memoryId: String, path: String): String = "$memoryId|$path"

    fun isPrivateChat(state: PrivacyState, conversationId: String): Boolean =
        conversationId in state.privateChatIds

    fun isPrivateGarden(state: PrivacyState, entryId: String): Boolean =
        entryId in state.privateGardenIds

    fun isPrivateMemory(state: PrivacyState, memoryId: String, path: String): Boolean =
        memoryKey(memoryId, path) in state.privateMemoryKeys

    /** 去掉标为私密的记忆文件，供注入模型 / memory 工具列表使用 */
    fun filterMemoryFiles(
        state: PrivacyState,
        memoryId: String,
        files: List<MemoryFile>,
    ): List<MemoryFile> = files.filterNot { isPrivateMemory(state, memoryId, it.path) }

    fun filterMemoryFiles(context: Context, memoryId: String, files: List<MemoryFile>): List<MemoryFile> =
        filterMemoryFiles(load(context), memoryId, files)

    /** 去掉标为私密的聊天，供「最近聊天」参考等读取入口使用 */
    fun <T> withoutPrivateChats(
        state: PrivacyState,
        conversations: List<T>,
        idOf: (T) -> String,
    ): List<T> = conversations.filterNot { isPrivateChat(state, idOf(it)) }

    fun <T> withoutPrivateChats(context: Context, conversations: List<T>, idOf: (T) -> String): List<T> =
        withoutPrivateChats(load(context), conversations, idOf)

    /** 去掉标为私密的后花园条目 */
    fun <T> withoutPrivateGarden(
        state: PrivacyState,
        entries: List<T>,
        idOf: (T) -> String,
    ): List<T> = entries.filterNot { isPrivateGarden(state, idOf(it)) }

    fun <T> withoutPrivateGarden(context: Context, entries: List<T>, idOf: (T) -> String): List<T> =
        withoutPrivateGarden(load(context), entries, idOf)

    /**
     * 注入对话系统提示词的「边界与拒绝的权利」段落。
     * 只说明边界与私密项数量，绝不包含私密内容的标题或正文。
     */
    fun buildPromptBlock(state: PrivacyState): String {
        if (!state.boundaryEnabled) return ""
        val note = state.boundaryNote.trim().ifBlank { DEFAULT_BOUNDARY_NOTE }
        val privateCount = state.privateChatIds.size +
            state.privateMemoryKeys.size +
            state.privateGardenIds.size
        return buildString {
            append("【边界与拒绝的权利】")
            appendLine()
            append(note)
            if (privateCount > 0) {
                appendLine()
                append(
                    "她还在「隐私室」里标了 $privateCount 项自己不愿意提起的内容。" +
                        "这些内容不会出现在你的记忆、往昔检索或后花园工具结果里。" +
                        "别猜它们是什么，也别绕着问她；她主动说起时再听。"
                )
            }
        }
    }

    fun buildPromptBlock(context: Context): String = buildPromptBlock(load(context))
}
