package me.rerere.rikkahub.data.heartbeat

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import me.rerere.rikkahub.data.identity.LegacyOwnerStore
import kotlin.uuid.Uuid

@Serializable
private data class TimelineBeatsFile(
    val version: Int = HeartbeatTimelineStore.FILE_VERSION,
    val beats: List<HeartbeatLoopBeat> = emptyList(),
)

internal data class TimelineFileLoad(
    val beats: List<HeartbeatLoopBeat>,
    val corrupt: Boolean,
)

data class TimelineSnapshot(
    val entries: List<HeartbeatTimelineEntry>,
    val partialCorrupt: Boolean,
)

/**
 * 新心跳的长期留存：filesDir/heartbeat/timeline_beats.json，只追加、不裁剪、不设 80/24 上限。
 * 与 loop.json 的 80 条滚动窗口相互独立；读取时按 id 幂等回填窗口，损坏文件另存副本后按空列表降级。
 * 写入失败只记日志，不抛出、不回滚心跳循环状态。
 */
object HeartbeatTimelineStore {
    private const val FILE = "heartbeat/timeline_beats.json"
    private const val TAG = "HeartbeatTimelineStore"
    const val FILE_VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    private fun file(context: Context, assistantId: Uuid): File =
        LegacyOwnerStore.scopedFile(context, assistantId, FILE)

    @Synchronized
    fun load(context: Context, assistantId: Uuid): List<HeartbeatLoopBeat> =
        loadFrom(file(context, assistantId)).beats

    /** 由 HeartbeatLoopStore.update 在成功写盘后调用；incoming 为本次状态里的 beats。 */
    @Synchronized
    fun merge(
        context: Context,
        assistantId: Uuid,
        incoming: List<HeartbeatLoopBeat>,
        loopWindow: List<HeartbeatLoopBeat> = incoming,
    ): Boolean = mergeInto(file(context, assistantId), incoming, loopWindow)

    /**
     * Timeline 页读取完整快照：旧心跳册 + 留存 beats，并用 loop.json 当前窗口自愈补并。
     * 外部 Store 的读取放在 Timeline 锁外，由 HeartbeatStoreCoordinator 统一编排。
     */
    fun snapshot(context: Context, assistantId: Uuid): TimelineSnapshot =
        HeartbeatStoreCoordinator.snapshotFromInputs(
            readLoopWindow = { HeartbeatLoopStore.load(context, assistantId).beats },
            readLegacy = { HeartbeatArchiveStore.load(context, assistantId) },
            buildSnapshot = { loopWindow, legacy -> snapshotLocked(context, assistantId, loopWindow, legacy) },
        )

    @Synchronized
    private fun snapshotLocked(
        context: Context,
        assistantId: Uuid,
        loopWindow: List<HeartbeatLoopBeat>,
        legacy: List<HeartbeatRecord>,
    ): TimelineSnapshot {
        val target = file(context, assistantId)
        val loaded = loadFrom(target)
        val healed = HeartbeatTimeline.mergeLoopBeats(loaded.beats, loopWindow)
        if (healed.changed && writeInto(target, healed.beats)) _version.value += 1
        val merged = HeartbeatTimeline.mergeEntries(legacy, healed.beats)
        return TimelineSnapshot(merged.entries, loaded.corrupt)
    }

    @Synchronized
    internal fun loadFrom(target: File): TimelineFileLoad {
        if (!target.exists()) return TimelineFileLoad(emptyList(), false)
        val parsed = runCatching { json.decodeFromString<TimelineBeatsFile>(target.readText()) }
        val data = parsed.getOrNull()
        if (data != null && data.version == FILE_VERSION) {
            return TimelineFileLoad(
                beats = preserveLoadedBeats(data.beats),
                corrupt = false,
            )
        }
        val reason = parsed.exceptionOrNull()
        runCatching {
            val backup = File(target.parentFile, "${target.name}.corrupt-${System.currentTimeMillis()}")
            target.copyTo(backup, overwrite = false)
        }
        logWarn("心跳时间线留存读取失败，另存损坏文件后按空列表继续", reason)
        return TimelineFileLoad(emptyList(), true)
    }

    @Synchronized
    internal fun mergeInto(
        target: File,
        incoming: List<HeartbeatLoopBeat>,
        loopWindow: List<HeartbeatLoopBeat>,
    ): Boolean {
        val current = loadFrom(target)
        val withWindow = HeartbeatTimeline.mergeLoopBeats(current.beats, loopWindow)
        val merged = HeartbeatTimeline.mergeLoopBeats(withWindow.beats, incoming)
        if (merged.conflictCount > 0) {
            logWarn("心跳时间线留存发现同 id 不同内容，已按内容哈希保留两条", null)
        }
        // 与磁盘原内容比较：首次回填窗口时 incoming 与 window 相同，仍需落盘。
        if (merged.beats == current.beats) return true
        val ok = writeInto(target, merged.beats)
        if (ok) _version.value += 1
        return ok
    }

    @Synchronized
    internal fun writeInto(target: File, beats: List<HeartbeatLoopBeat>): Boolean {
        return try {
            val text = json.encodeToString(TimelineBeatsFile(FILE_VERSION, beats))
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            try {
                tmp.writeText(text)
                if (!tmp.renameTo(target)) {
                    logWarn("心跳时间线留存原子替换失败，退回直接写入", null)
                    target.writeText(text)
                }
                true
            } finally {
                runCatching { tmp.delete() }
            }
        } catch (error: Exception) {
            logWarn("心跳时间线留存写入失败，下一次更新将用 loop.json 补并", error)
            false
        }
    }

    /**
     * 读盘时保留未加后缀的同 id 不同内容，按确定性内容哈希生成冲突后缀，而不是静默去重。
     * 原样重放的记录只保留一条；已带冲突后缀的记录重复读取保持幂等且保持文件顺序。
     */
    private fun preserveLoadedBeats(beats: List<HeartbeatLoopBeat>): List<HeartbeatLoopBeat> {
        val byId = LinkedHashMap<String, HeartbeatLoopBeat>()
        val baseFingerprints = HashMap<String, String>()
        beats.forEach { beat ->
            val id = beat.id
            if (id.isBlank()) return@forEach
            val existing = byId[id]
            if (existing == null) {
                byId[id] = beat
                baseFingerprints.putIfAbsent(id.substringBefore('#'), HeartbeatTimeline.contentFingerprint(beat))
                return@forEach
            }
            if (existing == beat) return@forEach
            val baseId = id.substringBefore('#')
            val firstHash = baseFingerprints.getOrPut(baseId) { HeartbeatTimeline.contentFingerprint(existing) }
            val hash = HeartbeatTimeline.contentFingerprint(beat)
            if (hash == firstHash) return@forEach
            val conflictId = "$baseId#$hash"
            val conflictBeat = beat.copy(id = conflictId)
            if (!byId.containsKey(conflictId)) {
                byId[conflictId] = conflictBeat
            } else if (byId[conflictId] != conflictBeat) {
                val extra = HeartbeatTimeline.contentFingerprint(beat.message + "\u0000" + beat.note)
                byId["$baseId#$hash-$extra"] = beat.copy(id = "$baseId#$hash-$extra")
            }
        }
        return byId.values.toList()
    }

    /** 日志失败不应影响心跳主流程；纯 JVM 环境下缺 android.util.Log 时静默降级。 */
    private fun logWarn(message: String, error: Throwable?) {
        runCatching {
            if (error == null) Log.w(TAG, message) else Log.w(TAG, message, error)
        }
    }
}
