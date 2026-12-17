package me.rerere.rikkahub.data.memory

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow

/** 记忆分层：确认事实 > 摘要 > 原始尾 > 向量线索。数值越大越可信。 */
enum class MemoryLayer(val id: String, val label: String, val authority: Int) {
    FACT("fact", "确认事实", 4),
    SUMMARY("summary", "摘要", 3),
    QUOTE("quote", "原始尾", 2),
    VECTOR_CLUE("vector-clue", "向量线索", 1);

    companion object {
        val ALL: List<MemoryLayer> = values().toList()

        fun parse(raw: String?): MemoryLayer {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return SUMMARY
            return ALL.firstOrNull { it.id.equals(text, ignoreCase = true) || it.label == text } ?: SUMMARY
        }
    }
}

/** 遗忘曲线与归档配置，全局共用，可在记忆库的「衰减与归档」里改。 */
@Serializable
data class DecayConfig(
    /** 半衰期（天）：无情绪时每过这么久，重要度减半 */
    val halfLifeDays: Double = 90.0,
    /** 情绪权重：情绪强度越高，半衰期按 1 + emotionWeight × intensity 拉长 */
    val emotionWeight: Double = 0.5,
    /** 重要度低于这个值就归档 */
    val archiveThreshold: Double = 0.15,
    val archiveEnabled: Boolean = true,
) {
    fun sanitized(): DecayConfig = copy(
        halfLifeDays = halfLifeDays.takeIf { it.isFinite() && it > 0.0 } ?: 90.0,
        emotionWeight = emotionWeight.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(5.0) ?: 0.5,
        archiveThreshold = archiveThreshold.takeIf { it.isFinite() && it > 0.0 && it <= 1.0 } ?: 0.15,
    )
}

/** 一条记忆的扩展状态：层级、证据、创建时间、内容版本、是否已归档。 */
@Serializable
data class MemoryMeta(
    val path: String = "",
    val layer: String = MemoryLayer.SUMMARY.id,
    val evidence: String = "",
    val createdAt: Long = 0L,
    val contentVersion: String = "",
    val archived: Boolean = false,
    val archivedAt: Long = 0L,
    /** 用户手动恢复过的归档记忆：在内容再次变化前不再自动归档 */
    val kept: Boolean = false,
    /** 双轨：fact = 事实轨，emotion = 情绪轨；旧数据缺省归到事实轨 */
    val track: String = MemoryTrack.FACT.id,
    /** 情绪轨的愉悦度（-1..1）与唤醒度（0..1）；事实轨恒为 0 */
    val valence: Float = 0f,
    val arousal: Float = 0f,
) {
    val layerType: MemoryLayer get() = MemoryLayer.parse(layer)
}

/** 待审记忆：助手写入的新记忆或 Seed 毕业后的补充行，用户通过后才入库。 */
@Serializable
data class PendingMemory(
    val id: String = "",
    val path: String = "",
    val content: String = "",
    val layer: String = MemoryLayer.SUMMARY.id,
    val evidence: String = "",
    val source: String = "",
    /** create = 完整文件；append = 追加一段（Seed 毕业出来的斜线） */
    val mode: String = MemoryLifecycle.MODE_CREATE,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val seedKey: String = "",
    val track: String = MemoryTrack.FACT.id,
    val valence: Float = 0f,
    val arousal: Float = 0f,
)

/** Seed：弱线索，出现 3 次且跨 2 天后才毕业进待审。 */
@Serializable
data class SeedMemory(
    val key: String = "",
    val path: String = "",
    val content: String = "",
    val layer: String = MemoryLayer.SUMMARY.id,
    val evidence: String = "",
    val count: Int = 0,
    /** 出现过的自然日（yyyy-MM-dd），去重后计数 */
    val seenDays: List<String> = emptyList(),
    val firstSeenAt: Long = 0L,
    val lastSeenAt: Long = 0L,
    val track: String = MemoryTrack.FACT.id,
    val valence: Float = 0f,
    val arousal: Float = 0f,
)

/** 某个记忆库的扩展状态。 */
@Serializable
data class StoreLifecycle(
    val metas: Map<String, MemoryMeta> = emptyMap(),
    val pending: List<PendingMemory> = emptyList(),
    val seeds: List<SeedMemory> = emptyList(),
)

@Serializable
data class MemoryLifecycleState(
    val version: Int = 1,
    val config: DecayConfig = DecayConfig(),
    val stores: Map<String, StoreLifecycle> = emptyMap(),
)

/** 注入提示词时用的门控结果。 */
data class PromptMeta(
    val layer: MemoryLayer,
    val evidence: String,
    val archived: Boolean,
    val kept: Boolean,
    val score: Double,
    val createdAt: Long,
    val track: MemoryTrack = MemoryTrack.FACT,
    val valence: Float = 0f,
    val arousal: Float = 0f,
)

data class SeedResult(
    val seed: SeedMemory,
    val graduated: Boolean,
    val pending: PendingMemory? = null,
)

sealed interface ApproveResult {
    data class Approved(val file: MemoryFile?) : ApproveResult
    data class Conflict(val current: MemoryFile?) : ApproveResult
    data class Missing(val reason: String) : ApproveResult
    data class Rejected(val reason: String) : ApproveResult
}

/**
 * 记忆生命周期：待审、遗忘曲线衰减、分层权威与证据、Seed 毕业门槛。
 *
 * 不碰 Room，也不碰记忆文件本身；所有扩展状态放在
 * `filesDir/memory_lifecycle/state.json`，同步读写、调用方应在 IO 线程。
 * 读不到 Context（如单元测试）时只在内存缓存里工作；坏档先另存 `.bad` 两份再回落默认值。
 */
object MemoryLifecycle {
    private const val TAG = "MemoryLifecycle"
    const val DIR_NAME = "memory_lifecycle"
    const val FILE_NAME = "state.json"
    const val MODE_CREATE = "create"
    const val MODE_APPEND = "append"
    const val SEED_MIN_SIGHTINGS = 3
    const val SEED_MIN_DAYS = 2
    const val DEFAULT_LEGACY_EVIDENCE = "历史记忆（默认）"
    const val DEFAULT_ASSISTANT_EVIDENCE = "助手写入（默认摘要）"
    const val USER_CREATED_EVIDENCE = "用户手动创建"
    const val USER_EDITED_EVIDENCE = "用户手动编辑"
    const val USER_LAYER_EVIDENCE = "用户手动标注层级"
    const val APPROVED_EVIDENCE = "用户审核通过"
    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L
    private const val MAX_EVIDENCE_LENGTH = 240
    private const val MAX_SEEN_DAYS = 60

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
    private val lock = Any()

    @Volatile
    private var cache: MemoryLifecycleState? = null

    // 情绪词表：纯本地统计，情绪强度 = min(1, 命中词数 × 0.2 + 感叹号数 × 0.1)
    private val emotionWords = listOf(
        "开心", "高兴", "快乐", "幸福", "兴奋", "激动", "期待", "感动", "温暖", "治愈", "释然", "喜欢", "热爱",
        "难过", "伤心", "委屈", "生气", "愤怒", "焦虑", "紧张", "害怕", "担心", "崩溃", "压力", "孤独",
        "讨厌", "后悔", "失望", "痛苦", "绝望", "沮丧", "烦躁", "不安", "心碎", "泪目",
    )
    private val exclamationRegex = Regex("[!！]")

    private fun dir(): File? = runCatching {
        File(GlobalContext.get().get<Context>().filesDir, DIR_NAME)
    }.getOrNull()

    private fun stateFile(): File? = dir()?.let { File(it, FILE_NAME) }

    private fun loadLocked(): MemoryLifecycleState {
        cache?.let { return it }
        val file = stateFile()
        val state = runCatching {
            if (file != null && file.isFile && file.length() > 0) {
                json.decodeFromString<MemoryLifecycleState>(file.readText())
            } else {
                MemoryLifecycleState()
            }
        }.onFailure {
            Log.w(TAG, "记忆生命周期状态解码失败，先另存损坏副本再回落为默认", it)
            if (file != null) quarantine(file)
        }.getOrElse { MemoryLifecycleState() }
        cache = state
        return state
    }

    /** 坏档留两份 .bad 再删除，旧的坏档只保留最近两份，避免越积越多。 */
    private fun quarantine(file: File) {
        runCatching {
            val dir = file.parentFile ?: return@runCatching
            val stamp = System.currentTimeMillis()
            for (index in 1..2) {
                file.copyTo(File(dir, "$FILE_NAME.bad-$stamp-$index"), overwrite = false)
            }
            file.delete()
            dir.listFiles { item -> item.name.startsWith("$FILE_NAME.bad-") }
                ?.sortedByDescending { it.name }
                ?.drop(2)
                ?.forEach { it.delete() }
        }
    }

    private fun saveLocked(state: MemoryLifecycleState) {
        cache = state
        val file = stateFile() ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val text = json.encodeToString(state)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "记忆生命周期状态写盘失败", it) }
    }

    private fun MemoryLifecycleState.store(memoryId: String): StoreLifecycle = stores[memoryId] ?: StoreLifecycle()

    private fun MemoryLifecycleState.withStore(memoryId: String, store: StoreLifecycle): MemoryLifecycleState =
        if (store == this.store(memoryId)) this else copy(stores = stores + (memoryId to store))

    private fun String.cleanEvidence(): String =
        replace(Regex("[\\r\\n]+"), " ")
            .replace('|', '/')
            .trim()
            .take(MAX_EVIDENCE_LENGTH)

    // ---------- 配置 ----------

    fun config(): DecayConfig = synchronized(lock) { loadLocked().config.sanitized() }

    fun updateConfig(config: DecayConfig): DecayConfig = synchronized(lock) {
        val clean = config.sanitized()
        val state = loadLocked()
        saveLocked(state.copy(config = clean))
        clean
    }

    // ---------- 遗忘曲线 ----------

    fun emotionIntensity(content: String): Double {
        if (content.isBlank()) return 0.0
        val hits = emotionWords.count { content.contains(it) }
        val exclamations = exclamationRegex.findAll(content).count().coerceAtMost(5)
        return min(1.0, hits * 0.2 + exclamations * 0.1)
    }

    private fun scoreSince(
        createdAt: Long,
        content: String,
        config: DecayConfig,
        now: Long,
    ): Double {
        val clean = config.sanitized()
        val ageDays = (now - createdAt).coerceAtLeast(0L).toDouble() / DAY_MILLIS
        val intensity = emotionIntensity(content)
        val effectiveHalfLife = clean.halfLifeDays * (1.0 + clean.emotionWeight * intensity)
        if (effectiveHalfLife <= 0.0) return 0.0
        return 2.0.pow(-ageDays / effectiveHalfLife).coerceIn(0.0, 1.0)
    }

    /** 某条记忆当前的重要度（0-1）：按创建时间指数衰减，情绪强度拉长半衰期。 */
    fun score(
        file: MemoryFile,
        meta: MemoryMeta?,
        config: DecayConfig = config(),
        now: Long = System.currentTimeMillis(),
    ): Double {
        val createdAt = meta?.createdAt?.takeIf { it > 0L }
            ?: file.updatedAt.takeIf { it > 0L }
            ?: now
        return scoreSince(createdAt, file.body, config, now)
    }

    fun scoreOf(
        memoryId: String,
        file: MemoryFile,
        now: Long = System.currentTimeMillis(),
    ): Double {
        val state = synchronized(lock) { loadLocked() }
        return score(file, resolveMeta(state, memoryId, file), state.config, now)
    }

    private fun resolveMeta(
        state: MemoryLifecycleState,
        memoryId: String,
        file: MemoryFile,
    ): MemoryMeta? {
        val meta = state.store(memoryId).metas[file.path] ?: return null
        return meta.takeIf { it.contentVersion == file.version || it.contentVersion.isEmpty() }
    }

    /**
     * 扫一遍某个记忆库：补齐旧记忆的 meta（默认摘要、创建时间取文件更新时间），
     * 内容变过的解除归档，低分且没被恢复过的归档（只改状态，不删文件）。
     */
    fun refreshDecay(
        memoryId: String,
        files: List<MemoryFile>,
        now: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        // 列表还在加载时可能是空表：此时不能清掉已有 meta，否则会丢创建时间/归档状态
        if (files.isEmpty()) return@synchronized false
        val state = loadLocked()
        val config = state.config.sanitized()
        val store = state.store(memoryId)
        val livePaths = files.map { it.path }.toSet()
        val existing = store.metas.filterKeys { it in livePaths }
        var changed = existing.size != store.metas.size
        val updated = LinkedHashMap<String, MemoryMeta>(files.size)
        files.forEach { file ->
            val old = existing[file.path]
            var meta = when {
                old == null -> {
                    changed = true
                    MemoryMeta(
                        path = file.path,
                        layer = MemoryLayer.SUMMARY.id,
                        evidence = DEFAULT_LEGACY_EVIDENCE,
                        createdAt = file.updatedAt.takeIf { it > 0L } ?: now,
                        contentVersion = file.version,
                    )
                }

                old.contentVersion != file.version -> {
                    changed = true
                    old.copy(
                        contentVersion = file.version,
                        archived = false,
                        archivedAt = 0L,
                        kept = false,
                        createdAt = now,
                    )
                }

                else -> old
            }
            val createdAt = meta.createdAt.takeIf { it > 0L } ?: file.updatedAt.takeIf { it > 0L } ?: now
            val score = scoreSince(createdAt, file.body, config, now)
            if (config.archiveEnabled && !meta.archived && !meta.kept && score < config.archiveThreshold) {
                meta = meta.copy(archived = true, archivedAt = now)
                changed = true
            }
            updated[file.path] = meta
        }
        if (changed) {
            saveLocked(state.withStore(memoryId, store.copy(metas = updated)))
        }
        changed
    }

    /** 用户手动恢复被归档的记忆：在内容再变之前不再自动归档。 */
    fun revive(memoryId: String, path: String): Boolean = synchronized(lock) {
        val normalized = MemoryFile.normalizePath(path) ?: return@synchronized false
        val state = loadLocked()
        val store = state.store(memoryId)
        val meta = store.metas[normalized] ?: return@synchronized false
        val updated = meta.copy(archived = false, archivedAt = 0L, kept = true)
        if (updated == meta) return@synchronized true
        saveLocked(state.withStore(memoryId, store.copy(metas = store.metas + (normalized to updated))))
        true
    }

    // ---------- 层级 / 证据 ----------

    fun metas(memoryId: String): Map<String, MemoryMeta> = synchronized(lock) {
        loadLocked().store(memoryId).metas
    }

    /** 取某条记忆的 meta；内容版本对不上时视为旧状态，回落默认值。 */
    fun metaFor(memoryId: String, path: String): MemoryMeta? = synchronized(lock) {
        loadLocked().store(memoryId).metas[path]
    }

    fun metaFor(memoryId: String, file: MemoryFile): MemoryMeta? = synchronized(lock) {
        resolveMeta(loadLocked(), memoryId, file)
    }

    /** 设置层级、证据和/或轨道；全部为空时不改动。返回更新后的 meta。 */
    fun setMeta(
        memoryId: String,
        path: String,
        layer: MemoryLayer? = null,
        evidence: String? = null,
        track: MemoryTrack? = null,
        valence: Float? = null,
        arousal: Float? = null,
    ): MemoryMeta? = synchronized(lock) {
        if (layer == null && evidence == null && track == null && valence == null && arousal == null) {
            return@synchronized null
        }
        val normalized = MemoryFile.normalizePath(path) ?: return@synchronized null
        val state = loadLocked()
        val store = state.store(memoryId)
        val now = System.currentTimeMillis()
        val old = store.metas[normalized]
        val base = old ?: MemoryMeta(
            path = normalized,
            layer = MemoryLayer.SUMMARY.id,
            evidence = DEFAULT_ASSISTANT_EVIDENCE,
            createdAt = now,
        )
        val nextTrack = track ?: MemoryTrack.parse(base.track)
        val emotion = nextTrack == MemoryTrack.EMOTION
        val meta = base.copy(
            layer = layer?.id ?: base.layer,
            evidence = evidence?.cleanEvidence()?.takeIf { it.isNotEmpty() } ?: base.evidence,
            track = nextTrack.id,
            valence = if (emotion) safeValence(valence, base.valence) else 0f,
            arousal = if (emotion) safeArousal(arousal, base.arousal) else 0f,
        )
        if (meta != old) {
            saveLocked(state.withStore(memoryId, store.copy(metas = store.metas + (normalized to meta))))
        }
        meta
    }

    private fun safeValence(value: Float?, fallback: Float): Float =
        value?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: fallback.coerceIn(-1f, 1f)

    private fun safeArousal(value: Float?, fallback: Float): Float =
        value?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: fallback.coerceIn(0f, 1f)

    // ---------- 记忆库写入钩子 ----------

    /** 记忆文件成功写入后同步 meta：新文件默认摘要，内容版本刷新，归档解除。 */
    fun onFileWritten(memoryId: String, path: String, content: String) {
        val normalized = MemoryFile.normalizePath(path) ?: return
        val version = MemoryFile(normalized, content, 0L).version
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val state = loadLocked()
            val store = state.store(memoryId)
            val old = store.metas[normalized]
            val base = old?.copy(
                path = normalized,
                contentVersion = version,
                archived = false,
                archivedAt = 0L,
                kept = false,
                createdAt = now,
            ) ?: MemoryMeta(
                path = normalized,
                layer = MemoryLayer.SUMMARY.id,
                evidence = DEFAULT_ASSISTANT_EVIDENCE,
                createdAt = now,
                contentVersion = version,
            )
            val track = MemoryTrack.parse(base.track)
            val signal = if (track == MemoryTrack.EMOTION && base.valence == 0f && base.arousal == 0f) {
                track.signalFor(content)
            } else {
                null
            }
            val meta = if (signal != null) {
                base.copy(valence = signal.valence, arousal = signal.arousal)
            } else {
                base
            }
            if (meta != old) {
                saveLocked(state.withStore(memoryId, store.copy(metas = store.metas + (normalized to meta))))
            }
        }
    }

    fun onFileDeleted(memoryId: String, path: String) {
        val normalized = MemoryFile.normalizePath(path) ?: return
        synchronized(lock) {
            val state = loadLocked()
            val store = state.store(memoryId)
            if (!store.metas.containsKey(normalized)) return@synchronized
            saveLocked(state.withStore(memoryId, store.copy(metas = store.metas - normalized)))
        }
    }

    fun clearStore(memoryId: String) {
        synchronized(lock) {
            val state = loadLocked()
            if (!state.stores.containsKey(memoryId)) return
            saveLocked(state.copy(stores = state.stores - memoryId))
        }
    }

    // ---------- 待审 ----------

    fun listPending(memoryId: String): List<PendingMemory> = synchronized(lock) {
        loadLocked().store(memoryId).pending.sortedByDescending { it.updatedAt }
    }

    fun pendingFor(memoryId: String, path: String): PendingMemory? {
        val normalized = MemoryFile.normalizePath(path) ?: return null
        return synchronized(lock) { loadLocked().store(memoryId).pending.firstOrNull { it.path == normalized } }
    }

    /**
     * 记录一条待审记忆：同一路径已待审时合并（create 覆盖正文；append 追加行；
     * 追加到完整文件上仍是完整文件模式）。
     */
    fun recordPending(
        memoryId: String,
        path: String,
        content: String,
        layer: MemoryLayer = MemoryLayer.SUMMARY,
        evidence: String = "",
        source: String = "",
        mode: String = MODE_CREATE,
        seedKey: String = "",
        track: MemoryTrack? = null,
        valence: Float? = null,
        arousal: Float? = null,
    ): PendingMemory? {
        val normalized = MemoryFile.normalizePath(path) ?: return null
        val cleanContent = content.trimEnd()
        if (cleanContent.isBlank()) return null
        return synchronized(lock) {
            val state = loadLocked()
            val store = state.store(memoryId)
            val now = System.currentTimeMillis()
            val existing = store.pending.firstOrNull { it.path == normalized }
            val pending = mergePending(
                existing = existing,
                path = normalized,
                content = cleanContent,
                layer = layer,
                evidence = evidence,
                source = source.ifBlank { existing?.source ?: "" },
                mode = mode,
                seedKey = seedKey,
                track = track,
                valence = valence,
                arousal = arousal,
                now = now,
            )
            saveLocked(
                state.withStore(
                    memoryId,
                    store.copy(pending = store.pending.filterNot { it.path == normalized } + pending),
                )
            )
            pending
        }
    }

    private fun mergePending(
        existing: PendingMemory?,
        path: String,
        content: String,
        layer: MemoryLayer,
        evidence: String,
        source: String,
        mode: String,
        seedKey: String,
        track: MemoryTrack?,
        valence: Float?,
        arousal: Float?,
        now: Long,
    ): PendingMemory {
        val append = mode == MODE_APPEND
        val alreadyThere = existing != null && append && existing.content.contains(content)
        val merged = when {
            existing == null -> content
            alreadyThere -> existing.content
            append -> existing.content + "\n" + content
            else -> content
        }.trimEnd()
        val resolvedTrack = track ?: existing?.let { MemoryTrack.parse(it.track) } ?: MemoryTrack.FACT
        val signal = if (resolvedTrack == MemoryTrack.EMOTION) {
            resolvedTrack.signalFor(merged)
        } else {
            EmotionSignal(0f, 0f)
        }
        val finalValence = if (resolvedTrack == MemoryTrack.EMOTION) safeValence(valence, signal.valence) else 0f
        val finalArousal = if (resolvedTrack == MemoryTrack.EMOTION) safeArousal(arousal, signal.arousal) else 0f
        if (existing == null) {
            return PendingMemory(
                id = UUID.randomUUID().toString(),
                path = path,
                content = merged,
                layer = layer.id,
                evidence = evidence.cleanEvidence().ifBlank { DEFAULT_ASSISTANT_EVIDENCE },
                source = source,
                mode = mode,
                createdAt = now,
                updatedAt = now,
                seedKey = seedKey,
                track = resolvedTrack.id,
                valence = finalValence,
                arousal = finalArousal,
            )
        }
        val resultMode = if (existing.mode == MODE_APPEND && append) MODE_APPEND else MODE_CREATE
        return existing.copy(
            content = merged,
            layer = if (layer != MemoryLayer.SUMMARY) layer.id else existing.layer,
            evidence = evidence.cleanEvidence().ifBlank { existing.evidence },
            source = source,
            mode = resultMode,
            updatedAt = now,
            seedKey = seedKey.ifBlank { existing.seedKey },
            track = resolvedTrack.id,
            valence = finalValence,
            arousal = finalArousal,
        )
    }

    fun rejectPending(memoryId: String, id: String): Boolean = synchronized(lock) {
        val state = loadLocked()
        val store = state.store(memoryId)
        val remaining = store.pending.filterNot { it.id == id }
        if (remaining.size == store.pending.size) return@synchronized false
        saveLocked(state.withStore(memoryId, store.copy(pending = remaining)))
        true
    }

    /** 记忆文件已经被正式写入或删除后，同一路径的待审条目就过期了，直接清掉。 */
    fun clearPending(memoryId: String, path: String): Boolean {
        val normalized = MemoryFile.normalizePath(path) ?: return false
        return synchronized(lock) {
            val state = loadLocked()
            val store = state.store(memoryId)
            if (store.pending.none { it.path == normalized }) return@synchronized false
            saveLocked(state.withStore(memoryId, store.copy(pending = store.pending.filterNot { it.path == normalized })))
            true
        }
    }

    /**
     * 通过一条待审记忆：create 模式写入新文件（冲突时返回 [ApproveResult.Conflict]，
     * 用户确认覆盖后带 force=true 重试）；append 模式追加到已有文件，文件不存在则新建。
     */
    suspend fun approvePending(
        memoryId: String,
        id: String,
        editedContent: String?,
        force: Boolean,
        repository: MemoryRepository,
    ): ApproveResult {
        val pending = synchronized(lock) {
            loadLocked().store(memoryId).pending.firstOrNull { it.id == id }
        } ?: return ApproveResult.Missing("这条待审记忆已经处理过了")
        val normalized = MemoryFile.normalizePath(pending.path)
            ?: return ApproveResult.Rejected("路径不合法：${pending.path}")
        val content = (editedContent ?: pending.content).trimEnd()
        if (content.isBlank()) return ApproveResult.Rejected("内容不能为空")
        if (content != pending.content) {
            synchronized(lock) {
                val state = loadLocked()
                val store = state.store(memoryId)
                val updated = store.pending.map {
                    if (it.id == id) it.copy(content = content, updatedAt = System.currentTimeMillis()) else it
                }
                saveLocked(state.withStore(memoryId, store.copy(pending = updated)))
            }
        }
        val result = withContext(Dispatchers.IO) {
            if (pending.mode == MODE_APPEND) {
                val existing = repository.getFile(memoryId, normalized)
                if (existing != null) {
                    repository.appendToFile(memoryId, normalized, content, ifVersion = null)
                } else {
                    repository.writeFile(memoryId, normalized, content, MemoryRepository.NEW_FILE_VERSION)
                }
            } else {
                repository.writeFile(
                    memoryId,
                    normalized,
                    content,
                    ifVersion = if (force) null else MemoryRepository.NEW_FILE_VERSION,
                )
            }
        }
        return when (result) {
            is MemoryWriteResult.Success -> {
                val file = result.file
                synchronized(lock) {
                    val state = loadLocked()
                    val store = state.store(memoryId)
                    val now = System.currentTimeMillis()
                    val remaining = store.pending.filterNot { it.id == id }
                    val old = store.metas[normalized]
                    val version = file?.version ?: MemoryFile(normalized, content, now).version
                    val track = MemoryTrack.parse(pending.track)
                    val emotion = track == MemoryTrack.EMOTION
                    val meta = (old ?: MemoryMeta(path = normalized)).copy(
                        path = normalized,
                        layer = pending.layer,
                        evidence = pending.evidence.trim().ifBlank { APPROVED_EVIDENCE },
                        createdAt = old?.createdAt?.takeIf { it > 0L } ?: now,
                        contentVersion = version,
                        archived = false,
                        archivedAt = 0L,
                        kept = false,
                        track = track.id,
                        valence = if (emotion) safeValence(pending.valence, 0f) else 0f,
                        arousal = if (emotion) safeArousal(pending.arousal, 0f) else 0f,
                    )
                    saveLocked(
                        state.withStore(
                            memoryId,
                            store.copy(pending = remaining, metas = store.metas + (normalized to meta)),
                        )
                    )
                }
                ApproveResult.Approved(file)
            }

            is MemoryWriteResult.Conflict -> ApproveResult.Conflict(result.current)
            is MemoryWriteResult.Rejected -> ApproveResult.Rejected(result.reason)
        }
    }

    // ---------- Seed 毕业门槛 ----------

    fun listSeeds(memoryId: String): List<SeedMemory> = synchronized(lock) {
        loadLocked().store(memoryId).seeds.sortedByDescending { it.lastSeenAt }
    }

    /**
     * 记一次 Seed 观察：同一 key+path 累计出现次数与不同自然日。
     * 满「出现 3 次且跨 2 天」时转入待审（append 模式，等用户通过后入库），否则只记计数。
     */
    fun recordSeed(
        memoryId: String,
        key: String,
        path: String,
        content: String,
        layer: MemoryLayer = MemoryLayer.SUMMARY,
        evidence: String = "",
        now: Long = System.currentTimeMillis(),
        track: MemoryTrack? = null,
        valence: Float? = null,
        arousal: Float? = null,
    ): SeedResult? {
        val normalized = MemoryFile.normalizePath(path) ?: return null
        val cleanKey = key.trim().take(64)
        val cleanContent = content.trim()
        if (cleanKey.isEmpty() || cleanContent.isEmpty()) return null
        val today = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        return synchronized(lock) {
            val state = loadLocked()
            val store = state.store(memoryId)
            val existing = store.seeds.firstOrNull { it.key == cleanKey && it.path == normalized }
            val resolvedTrack = track ?: existing?.let { MemoryTrack.parse(it.track) } ?: MemoryTrack.FACT
            val effectiveContent = existing?.content?.ifBlank { cleanContent } ?: cleanContent
            val signal = if (resolvedTrack == MemoryTrack.EMOTION) {
                resolvedTrack.signalFor(effectiveContent)
            } else {
                EmotionSignal(0f, 0f)
            }
            val finalValence = if (resolvedTrack == MemoryTrack.EMOTION) safeValence(valence, signal.valence) else 0f
            val finalArousal = if (resolvedTrack == MemoryTrack.EMOTION) safeArousal(arousal, signal.arousal) else 0f
            val seed = if (existing == null) {
                SeedMemory(
                    key = cleanKey,
                    path = normalized,
                    content = cleanContent,
                    layer = layer.id,
                    evidence = evidence.cleanEvidence(),
                    count = 1,
                    seenDays = listOf(today),
                    firstSeenAt = now,
                    lastSeenAt = now,
                    track = resolvedTrack.id,
                    valence = finalValence,
                    arousal = finalArousal,
                )
            } else {
                existing.copy(
                    content = existing.content.ifBlank { cleanContent },
                    layer = if (layer != MemoryLayer.SUMMARY) layer.id else existing.layer,
                    evidence = evidence.cleanEvidence().ifBlank { existing.evidence },
                    count = existing.count + 1,
                    seenDays = (existing.seenDays + today).distinct().takeLast(MAX_SEEN_DAYS),
                    lastSeenAt = now,
                    track = resolvedTrack.id,
                    valence = finalValence,
                    arousal = finalArousal,
                )
            }
            val withoutSeed = store.seeds.filterNot { it.key == cleanKey && it.path == normalized }
            if (seed.count < SEED_MIN_SIGHTINGS || seed.seenDays.size < SEED_MIN_DAYS) {
                saveLocked(state.withStore(memoryId, store.copy(seeds = withoutSeed + seed)))
                return@synchronized SeedResult(seed, graduated = false)
            }
            val existingPending = store.pending.firstOrNull { it.path == normalized }
            val pending = mergePending(
                existing = existingPending,
                path = normalized,
                content = seed.content,
                layer = MemoryLayer.parse(seed.layer),
                evidence = "种子观察：出现 ${seed.count} 次 / 跨 ${seed.seenDays.size} 天",
                source = "seed:${seed.key}",
                mode = MODE_APPEND,
                seedKey = seed.key,
                track = MemoryTrack.parse(seed.track),
                valence = seed.valence,
                arousal = seed.arousal,
                now = now,
            )
            saveLocked(
                state.withStore(
                    memoryId,
                    store.copy(
                        seeds = withoutSeed,
                        pending = store.pending.filterNot { it.path == normalized } + pending,
                    ),
                )
            )
            SeedResult(seed, graduated = true, pending = pending)
        }
    }

    // ---------- 提示词门控 ----------

    /**
     * 给注入提示词用的门控表：按 path 返回层级、权威、证据、是否该隐藏。
     * 匹配不到对应版本 meta 的旧记忆一律视为「默认摘要、已通过、未归档」。
     * 归档条件：meta 标记已归档，或按当前配置算出的分数低于阈值（内容变化过或 kept 的除外）。
     */
    fun promptMetas(
        files: List<MemoryFile>,
        now: Long = System.currentTimeMillis(),
        memoryId: String? = null,
    ): Map<String, PromptMeta> {
        val state = synchronized(lock) { loadLocked() }
        val config = state.config.sanitized()
        val stores = if (memoryId != null) listOf(state.store(memoryId)) else state.stores.values.toList()
        return files.associate { file ->
            var matched: MemoryMeta? = null
            var fallback: MemoryMeta? = null
            stores.forEach { store ->
                val meta = store.metas[file.path] ?: return@forEach
                if (meta.contentVersion == file.version) {
                    if (matched == null) matched = meta
                } else if (meta.contentVersion.isEmpty() && fallback == null) {
                    fallback = meta
                }
            }
            val meta = matched ?: fallback
            val createdAt = meta?.createdAt?.takeIf { it > 0L }
                ?: file.updatedAt.takeIf { it > 0L }
                ?: now
            val score = scoreSince(createdAt, file.body, config, now)
            val kept = meta?.kept == true
            val autoArchive = config.archiveEnabled && !kept && score < config.archiveThreshold
            val archived = meta?.archived == true || autoArchive
            val track = MemoryTrack.parse(meta?.track)
            val emotion = track == MemoryTrack.EMOTION
            file.path to PromptMeta(
                layer = meta?.layerType ?: MemoryLayer.SUMMARY,
                evidence = meta?.evidence?.takeIf { it.isNotBlank() } ?: DEFAULT_LEGACY_EVIDENCE,
                archived = archived,
                kept = kept,
                score = score,
                createdAt = createdAt,
                track = track,
                valence = if (emotion) safeValence(meta?.valence, 0f) else 0f,
                arousal = if (emotion) safeArousal(meta?.arousal, 0f) else 0f,
            )
        }
    }

    /** 冲突检测用：去掉提示词门控里已经隐藏（归档）的记忆文件，与注入口径保持一致。 */
    fun activeFiles(
        memoryId: String,
        files: List<MemoryFile>,
        now: Long = System.currentTimeMillis(),
    ): List<MemoryFile> {
        if (files.isEmpty()) return files
        val metas = promptMetas(files, now, memoryId)
        return files.filterNot { metas[it.path]?.archived == true }
    }

    /** 冲突提醒用：按路径找层级（跨记忆库取第一条）。 */
    fun layerOfPath(path: String): MemoryLayer {
        val state = synchronized(lock) { loadLocked() }
        val meta = state.stores.values.firstNotNullOfOrNull { it.metas[path] }
        return meta?.layerType ?: MemoryLayer.SUMMARY
    }

    /** 已被标记归档的路径集合（跨记忆库），冲突提醒里用来跳过归档记忆。 */
    fun archivedPaths(): Set<String> {
        val state = synchronized(lock) { loadLocked() }
        return state.stores.values
            .flatMap { it.metas.values }
            .filter { it.archived }
            .map { it.path }
            .toSet()
    }
}
