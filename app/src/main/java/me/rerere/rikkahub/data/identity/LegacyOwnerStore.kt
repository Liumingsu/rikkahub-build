package me.rerere.rikkahub.data.identity

import android.content.Context
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

/** 旧共享数据继承者的持久化状态。持久化的是 UUID，不是名字。 */
@Serializable
data class LegacyOwnerState(
    val legacyOwnerAssistantId: String? = null,
    val selectedAt: Long = 0L,
    val schemaVersion: Int = 1,
)

/**
 * `legacyOwnerAssistantId` 的唯一持久化入口。
 *
 * - 状态文件：`filesDir/assistant_ownership/legacy_owner.json`（原子写 + 损坏自保）。
 * - 选择继承者之前：[current] 返回未选中状态，旧共享数据不被任何助手认领，也不自动按名字/当前助手猜。
 * - 选择之后：继承者沿用旧文件与旧云端池 `liuxingzhou`，其它助手从空目录/空 scope 开始。
 * - 旧文件原件在首次选择前复制到 `assistant_ownership/legacy_backup/`（幂等，可回滚）。
 */
object LegacyOwnerStore {
    private const val DIR = "assistant_ownership"
    private const val STATE_FILE = "legacy_owner.json"
    private const val BACKUP_DIR = "legacy_backup"
    private const val TAG = "LegacyOwnerStore"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 需要为继承者留存原件的旧共享相对路径（只备份，不改写）。 */
    private val LEGACY_RELATIVE_PATHS = listOf(
        "garden/entries.json", "garden/daily_qa.json",
        "moments/state.json", "letters/state.json", "dream/state.json",
        "archive/state.json", "archive/summaries.json", "archive_versions/state.json",
        "follow_up/state.json", "proactive_life_prefs.xml",
        "heartbeat/loop.json", "heartbeat/timeline.json", "heartbeat/timeline_beats.json",
        "heartbeat/records.json", "heartbeat/rules.json", "heartbeat/patrol.json",
        "heartbeat/self_read.json", "heartbeat/sentinel.json", "heartbeat/store.json",
        "heartbeat_prefs.xml", "heartbeat_triggers_prefs.xml", "sentinel_ingress_prefs.xml",
        "whiff/cooldown.json", "whiff/recall_log.json",
        "active/active_rules.json", "active/presence.json",
        "future_instruction/state.json",
        "homestead/state.json", "fishing/state.json", "kitchen/state.json", "collection/state.json",
        "pet/pet.json", "soup/records.json", "jinianri/state.json",
        "continuity_memory.db", "local_memory.db", "memory_library.db",
    )

    @Volatile
    private var cachedState: LegacyOwnerState? = null

    @Volatile
    private var currentOwnership: AssistantOwnership = AssistantOwnership(null)

    private val pathCache = ConcurrentHashMap<String, File>()

    private fun stateFile(context: Context): File =
        File(context.applicationContext.filesDir, "$DIR/$STATE_FILE").apply { parentFile?.mkdirs() }

    private fun backupDir(context: Context): File =
        File(context.applicationContext.filesDir, "$DIR/$BACKUP_DIR").apply { parentFile?.mkdirs() }

    @Synchronized
    fun state(context: Context): LegacyOwnerState {
        cachedState?.let { return it }
        val f = stateFile(context)
        val parsed = if (!f.exists()) {
            LegacyOwnerState()
        } else {
            runCatching { json.decodeFromString<LegacyOwnerState>(f.readText()) }
                .onFailure { error ->
                    Log.w(TAG, "继承者状态损坏，暂按未选择处理", error)
                    runCatching {
                        f.copyTo(File(f.parentFile, "${f.name}.corrupt-${System.currentTimeMillis()}"), overwrite = false)
                    }
                }
                .getOrDefault(LegacyOwnerState())
        }
        cachedState = parsed
        currentOwnership = AssistantOwnership(parsed.legacyOwnerAssistantId?.let {
            runCatching { Uuid.parse(it) }.getOrNull()
        })
        CloudMemoryIdentity.setOwnership(currentOwnership)
        return parsed
    }

    /** 当前归属规则。未选择继承者时所有助手都是独立空空间。 */
    fun current(context: Context): AssistantOwnership {
        state(context)
        return currentOwnership
    }

    fun isSelectionRequired(context: Context): Boolean = state(context).legacyOwnerAssistantId == null

    fun legacyOwnerId(context: Context): Uuid? =
        state(context).legacyOwnerAssistantId?.let { runCatching { Uuid.parse(it) }.getOrNull() }

    /**
     * 用户显式选择唯一继承者。幂等；重复传同一个 id 返回相同结果；传不同 id 直接拒绝。
     */
    @Synchronized
    fun selectLegacyOwner(
        context: Context,
        candidate: Uuid,
        knownAssistantIds: Set<Uuid>,
    ): AssistantOwnership {
        val st = state(context)
        val next = AssistantOwnership(st.legacyOwnerAssistantId?.let {
            runCatching { Uuid.parse(it) }.getOrNull()
        }).selectLegacyOwner(candidate, knownAssistantIds)
        if (next.legacyOwnerAssistantId == legacyOwnerId(context)) return next
        backupLegacyFiles(context)
        val newState = LegacyOwnerState(
            legacyOwnerAssistantId = candidate.toString(),
            selectedAt = System.currentTimeMillis(),
        )
        writeAtomic(stateFile(context), json.encodeToString(LegacyOwnerState.serializer(), newState))
        cachedState = newState
        currentOwnership = next
        CloudMemoryIdentity.setOwnership(next)
        pathCache.clear()
        return next
    }

    /** 首次选择前备份旧文件原件；只复制尚不存在的备份，重复调用不会覆盖。 */
    @Synchronized
    fun backupLegacyFiles(context: Context): File {
        val dir = backupDir(context)
        val root = context.applicationContext.filesDir
        for (relative in LEGACY_RELATIVE_PATHS) {
            val src = File(root, relative)
            if (!src.isFile) continue
            val dst = File(dir, relative)
            if (dst.isFile) continue
            runCatching {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = false)
            }.onFailure { Log.w(TAG, "旧共享文件备份失败：$relative", it) }
        }
        return dir
    }

    /** 解析某个助手实际使用的文件路径；拒绝路径穿越。 */
    fun scopedFile(context: Context, assistantId: Uuid, legacyRelativePath: String): File {
        val clean = legacyRelativePath.trim('/')
        require(!clean.contains("..") && clean.isNotEmpty()) { "非法的数据相对路径：$legacyRelativePath" }
        val key = current(context).relativeDataPath(assistantId, clean)
        return pathCache.getOrPut(key) {
            File(context.applicationContext.filesDir, key).apply { parentFile?.mkdirs() }
        }
    }

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(target)) target.writeText(text)
        } finally {
            runCatching { tmp.delete() }
        }
    }
}
