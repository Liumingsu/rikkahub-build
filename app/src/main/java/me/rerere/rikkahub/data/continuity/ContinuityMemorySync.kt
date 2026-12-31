package me.rerere.rikkahub.data.continuity

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.MemoryCloudClient
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/**
 * 本机 Continuity 记忆 → 云端备份（单向上传，云端变化绝不写回本机主库）。
 *
 * - 本机 `continuity_memory.db` 是唯一主库；云端只做备份/灾备。
 * - 只有 `trigger()` 时按 character 后台节流上传；`syncAll()` 供显式/定时同步。
 * - 失败静默（只记日志/报告），绝不阻塞工具与聊天。
 * - 映射（localId → cloudId + 内容 hash + 是否降级）保存在 SharedPreferences
 *   `continuity_memory_sync_links` 的 `links_v1:<character>` JSON 里；不写旧 LocalMemorySync 的 state。
 * - 本机软删（status=deleted）→ 删除云端副本；本机归档（archived）→ 给云端副本加「已归档」标签。
 * - 云端独有且本机没有对应条目的数据一律不删、不改（安全第一）。
 * - 旧云端条目（707 条等）迁移进本机后，按规范化正文认领已有云端条目，避免重复创建：
 *   memory 认领 experience/deep/intimate 以及旧层 daily/diary/dream/play；letter 只认领 layer=letter；
 *   note 只认领 layer=note。
 * - 上传层：memory → experience/deep/intimate；letters → `letter`；self_notes → `note`。
 *   `letter`/`note` 是现有 App 已在使用的云端层（MemoryCloudPage / MemoryContextBlockParser /
 *   BookSkillVM / ScreenTogetherDialog 都在用），服务端接受；若个别写入/更新仍失败，
 *   会降级到 `experience` 并在标签里加「信件」/「自我观察」标记，同时在映射里记 degraded 并在
 *   Report.downgraded 计数。本机数据本身不受影响。
 */
object ContinuityMemorySync {
    private const val TAG = "ContinuityMemorySync"

    private const val PREFS_LINKS = "continuity_memory_sync_links"
    private const val PREFS_TRIGGER = "continuity_memory_sync_trigger"
    private const val KEY_LINKS_PREFIX = "links_v1:"
    private const val KEY_LAST_PREFIX = "last_trigger_at:"

    /** 单角色触发节流：同一 character 最多每 2 分钟触发一次后台备份。 */
    const val MIN_TRIGGER_INTERVAL_MS = 2 * 60 * 1000L

    private const val KIND_MEMORY = "memory"
    private const val KIND_LETTER = "letter"
    private const val KIND_NOTE = "note"

    private const val LAYER_MEMORY_FALLBACK = "experience"
    private const val LAYER_LETTER = "letter"
    private const val LAYER_NOTE = "note"

    private const val PAGE_SIZE = 200
    private const val MAX_PAGES = 50
    private const val CLOUD_TITLE_CODEPOINTS = 20

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    // -----------------------------------------------------------------------
    // 公开 API
    // -----------------------------------------------------------------------

    data class Report(
        val uploaded: Int = 0,
        val updated: Int = 0,
        val claimed: Int = 0,
        val deleted: Int = 0,
        val unchanged: Int = 0,
        val downgraded: Int = 0,
        val duplicateSkipped: Int = 0,
        val errors: List<String> = emptyList(),
        val notConfigured: Boolean = false,
    ) {
        val ok: Boolean get() = errors.isEmpty()

        fun merge(other: Report): Report = Report(
            uploaded = uploaded + other.uploaded,
            updated = updated + other.updated,
            claimed = claimed + other.claimed,
            deleted = deleted + other.deleted,
            unchanged = unchanged + other.unchanged,
            downgraded = downgraded + other.downgraded,
            duplicateSkipped = duplicateSkipped + other.duplicateSkipped,
            errors = errors + other.errors,
            notConfigured = notConfigured || other.notConfigured,
        )
    }

    /**
     * 低频后台备份入口：立即返回，不阻塞调用方；同一 character 在 [MIN_TRIGGER_INTERVAL_MS]
     * 内只调度一次；云端未配置、无网络、任何异常都静默处理（只打日志）。
     */
    fun trigger(context: Context, character: String) {
        val ch = character.trim()
        if (ch.isEmpty()) return
        try {
            if (!MemoryCloudClient.isConfigured()) return
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS_TRIGGER, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val last = prefs.getLong(KEY_LAST_PREFIX + ch, 0L)
            if (last > 0L && now - last < MIN_TRIGGER_INTERVAL_MS) return
            prefs.edit().putLong(KEY_LAST_PREFIX + ch, now).apply()
            scope.launch {
                try {
                    mutex.withLock { syncCharacter(app, ch) }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "background sync failed for character=$ch", t)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "trigger failed for character=$ch", t)
        }
    }

    /**
     * 显式同步若干 character（串行、逐个返回合并报告）。不会抛出网络异常，错误进 Report.errors。
     * 云端未配置时返回 `Report(notConfigured = true)`。
     */
    suspend fun syncAll(context: Context, characters: List<String>): Report {
        val app = context.applicationContext
        if (!MemoryCloudClient.isConfigured()) return Report(notConfigured = true)
        val seen = LinkedHashSet<String>()
        for (raw in characters) {
            val ch = raw.trim()
            if (ch.isNotEmpty()) seen.add(ch)
        }
        if (seen.isEmpty()) return Report()
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                var total = Report()
                for (ch in seen) {
                    val one = try {
                        syncCharacter(app, ch)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.w(TAG, "sync failed for character=$ch", t)
                        Report(errors = listOf("$ch: ${t.message ?: "同步失败"}"))
                    }
                    total = total.merge(one)
                }
                total
            }
        }
    }

    // -----------------------------------------------------------------------
    // 单个 character 的同步
    // -----------------------------------------------------------------------

    private class Counter {
        var uploaded = 0
        var updated = 0
        var claimed = 0
        var deleted = 0
        var unchanged = 0
        var downgraded = 0
        var duplicateSkipped = 0
        val errors = ArrayList<String>()

        fun toReport(): Report = Report(
            uploaded = uploaded,
            updated = updated,
            claimed = claimed,
            deleted = deleted,
            unchanged = unchanged,
            downgraded = downgraded,
            duplicateSkipped = duplicateSkipped,
            errors = errors.toList(),
        )
    }

    private data class Link(
        val cloudId: Long,
        val hash: String,
        val degraded: Boolean = false,
    )

    private data class CloudPayload(
        val kind: String,
        val content: String,
        val layer: String,
        val title: String,
        val tags: List<String>,
        val importance: Int,
        val happenedAt: String?,
        val mood: String?,
        val pinned: Boolean,
        val source: String,
        val hash: String,
    )

    private suspend fun syncCharacter(app: Context, ch: String): Report {
        if (!MemoryCloudClient.isConfigured()) return Report(notConfigured = true)
        val counter = Counter()
        val db = ContinuityMemoryDatabase.helper(app).writableDatabase
        val memories = ContinuityMemoryStore.listMemoryRows(
            db = db, character = ch, statuses = null, includePrivate = true
        )
        val letters = ContinuityMemoryStore.listAllLetterRows(db, ch, includeDeleted = true)
        val notes = ContinuityMemoryStore.listSelfNoteRows(db, ch, includeDeleted = true)

        val cloud: List<CloudMemory> = try {
            fetchCloud(ch)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "fetch cloud failed for character=$ch", t)
            return Report(errors = listOf("读取云端记忆失败：${t.message ?: "未知错误"}"))
        }
        val cloudById = HashMap<Long, CloudMemory>()
        for (item in cloud) {
            val id = item.id.toLongOrNull() ?: continue
            cloudById[id] = item
        }
        // 有效笔记也可能只存在于云端（例如旧版/别的入口写入，本机尚无对应 note）。
        // 只认 active note：云端已归档（带“已归档”标签）的笔记不再压掉同正文记忆。
        val cloudNoteKeys = activeCloudNoteKeys(cloud)
        val activeNoteKeys = ContinuityMemorySyncPolicy.activeNoteKeys(notes) + cloudNoteKeys

        val prefs = app.getSharedPreferences(PREFS_LINKS, Context.MODE_PRIVATE)
        val links = loadLinks(prefs, ch)
        val memoryLinks = links.getValue(KIND_MEMORY)
        val letterLinks = links.getValue(KIND_LETTER)
        val noteLinks = links.getValue(KIND_NOTE)

        val used = HashSet<Long>()
        val linkedIds = HashSet<Long>()
        for (map in links.values) for (link in map.values) linkedIds.add(link.cloudId)

        // ---------------- 三层记忆 ----------------
        for (item in memories) {
            val payload = memoryPayload(item, ch)
            val link = memoryLinks[item.id]
            if (item.status == ContinuityStatus.DELETED) {
                handleDeletion(
                    kind = KIND_MEMORY,
                    content = item.content,
                    preferredLayer = payload.layer,
                    link = link,
                    cloud = cloud,
                    cloudById = cloudById,
                    used = used,
                    linkedIds = linkedIds,
                    linksOfKind = memoryLinks,
                    localId = item.id,
                    ch = ch,
                    counter = counter,
                    reason = "Continuity 本机记忆已删除",
                )
                continue
            }
            // 本机仍有同正文的 active 自我观察：这是历史迁移留下的经历副本，
            // 不上传、不认领、不改写云端笔记；等用户自行清理本机副本。
            if (ContinuityMemorySyncPolicy.isActiveDuplicateOfNote(item, activeNoteKeys)) {
                counter.duplicateSkipped++
                continue
            }
            if (link != null && cloudById.containsKey(link.cloudId)) {
                used.add(link.cloudId)
                if (link.hash == payload.hash && !link.degraded) {
                    counter.unchanged++
                    continue
                }
                val ok = updateCloud(link.cloudId, payload, ch, fallback = false)
                if (ok) {
                    memoryLinks[item.id] = Link(link.cloudId, payload.hash, degraded = false)
                    counter.updated++
                } else {
                    counter.errors.add("更新云端记忆 #${link.cloudId} 失败")
                }
                continue
            }
            val match = findClaimCloudItem(item.content, KIND_MEMORY, payload.layer, cloud, used, linkedIds)
            if (match != null) {
                val mid = match.id.toLongOrNull()
                if (mid != null) {
                    used.add(mid)
                    val ok = updateCloud(mid, payload, ch, fallback = false)
                    if (ok) {
                        memoryLinks[item.id] = Link(mid, payload.hash, degraded = false)
                        counter.claimed++
                    } else {
                        counter.errors.add("认领云端记忆 #$mid 失败")
                    }
                    continue
                }
            }
            val newId = writeCloud(payload, ch, fallback = false)
            if (newId != null) {
                used.add(newId)
                memoryLinks[item.id] = Link(newId, payload.hash, degraded = false)
                counter.uploaded++
            } else {
                counter.errors.add("上传记忆 #${item.id} 失败")
            }
        }

        // ---------------- 信件（layer=letter） ----------------
        for (item in letters) {
            val payload = letterPayload(item, ch)
            val link = letterLinks[item.id]
            if (item.status == ContinuityStatus.DELETED) {
                handleDeletion(
                    kind = KIND_LETTER,
                    content = item.content,
                    preferredLayer = LAYER_LETTER,
                    link = link,
                    cloud = cloud,
                    cloudById = cloudById,
                    used = used,
                    linkedIds = linkedIds,
                    linksOfKind = letterLinks,
                    localId = item.id,
                    ch = ch,
                    counter = counter,
                    reason = "Continuity 本机信件已删除",
                )
                continue
            }
            if (link != null && cloudById.containsKey(link.cloudId)) {
                used.add(link.cloudId)
                if (link.hash == payload.hash && !link.degraded) {
                    counter.unchanged++
                    continue
                }
                val result = updateWithFallback(link.cloudId, payload, ch, skipCanonical = link.degraded)
                if (result != null) {
                    if (result == FALLBACK_USED) counter.downgraded++
                    letterLinks[item.id] = Link(link.cloudId, payload.hash, degraded = result == FALLBACK_USED)
                    counter.updated++
                } else {
                    counter.errors.add("更新云端信件 #${link.cloudId} 失败")
                }
                continue
            }
            val match = findClaimCloudItem(item.content, KIND_LETTER, LAYER_LETTER, cloud, used, linkedIds)
            if (match != null) {
                val mid = match.id.toLongOrNull()
                if (mid != null) {
                    used.add(mid)
                    val result = updateWithFallback(mid, payload, ch, skipCanonical = false)
                    if (result != null) {
                        if (result == FALLBACK_USED) counter.downgraded++
                        letterLinks[item.id] = Link(mid, payload.hash, degraded = result == FALLBACK_USED)
                        counter.claimed++
                    } else {
                        counter.errors.add("认领云端信件 #$mid 失败")
                    }
                    continue
                }
            }
            val written = writeWithFallback(payload, ch)
            if (written != null) {
                used.add(written.cloudId)
                if (written.degraded) counter.downgraded++
                letterLinks[item.id] = Link(written.cloudId, payload.hash, degraded = written.degraded)
                counter.uploaded++
            } else {
                counter.errors.add("上传信件 #${item.id} 失败")
            }
        }

        // ---------------- 自我观察（layer=note） ----------------
        for (item in notes) {
            val payload = notePayload(item, ch)
            val link = noteLinks[item.id]
            if (item.status == ContinuityStatus.DELETED) {
                handleDeletion(
                    kind = KIND_NOTE,
                    content = item.content,
                    preferredLayer = LAYER_NOTE,
                    link = link,
                    cloud = cloud,
                    cloudById = cloudById,
                    used = used,
                    linkedIds = linkedIds,
                    linksOfKind = noteLinks,
                    localId = item.id,
                    ch = ch,
                    counter = counter,
                    reason = "Continuity 本机自我观察已删除",
                )
                continue
            }
            if (link != null && cloudById.containsKey(link.cloudId)) {
                used.add(link.cloudId)
                if (link.hash == payload.hash && !link.degraded) {
                    counter.unchanged++
                    continue
                }
                val result = updateWithFallback(link.cloudId, payload, ch, skipCanonical = link.degraded)
                if (result != null) {
                    if (result == FALLBACK_USED) counter.downgraded++
                    noteLinks[item.id] = Link(link.cloudId, payload.hash, degraded = result == FALLBACK_USED)
                    counter.updated++
                } else {
                    counter.errors.add("更新云端自我观察 #${link.cloudId} 失败")
                }
                continue
            }
            val match = findClaimCloudItem(item.content, KIND_NOTE, LAYER_NOTE, cloud, used, linkedIds)
            if (match != null) {
                val mid = match.id.toLongOrNull()
                if (mid != null) {
                    used.add(mid)
                    val result = updateWithFallback(mid, payload, ch, skipCanonical = false)
                    if (result != null) {
                        if (result == FALLBACK_USED) counter.downgraded++
                        noteLinks[item.id] = Link(mid, payload.hash, degraded = result == FALLBACK_USED)
                        counter.claimed++
                    } else {
                        counter.errors.add("认领云端自我观察 #$mid 失败")
                    }
                    continue
                }
            }
            val written = writeWithFallback(payload, ch)
            if (written != null) {
                used.add(written.cloudId)
                if (written.degraded) counter.downgraded++
                noteLinks[item.id] = Link(written.cloudId, payload.hash, degraded = written.degraded)
                counter.uploaded++
            } else {
                counter.errors.add("上传自我观察 #${item.id} 失败")
            }
        }

        // 本机已不存在的条目：只解除映射，不动云端数据。
        pruneLinks(memoryLinks, memories.mapTo(HashSet()) { it.id })
        pruneLinks(letterLinks, letters.mapTo(HashSet()) { it.id })
        pruneLinks(noteLinks, notes.mapTo(HashSet()) { it.id })
        saveLinks(prefs, ch, links)
        return counter.toReport()
    }

    private fun activeCloudNoteKeys(cloud: List<CloudMemory>): Set<String> =
        cloud.asSequence()
            .filter { it.layer.trim().equals(LAYER_NOTE, ignoreCase = true) }
            .filter { item -> item.tags.none { it.trim() == "已归档" } }
            .map { ContinuityMemoryText.compareKey(it.content) }
            .filter { it.isNotEmpty() }
            .toHashSet()

    private suspend fun handleDeletion(
        kind: String,
        content: String,
        preferredLayer: String,
        link: Link?,
        cloud: List<CloudMemory>,
        cloudById: Map<Long, CloudMemory>,
        used: MutableSet<Long>,
        linkedIds: Set<Long>,
        linksOfKind: MutableMap<Long, Link>,
        localId: Long,
        ch: String,
        counter: Counter,
        reason: String,
    ) {
        if (link != null) {
            val cloudItem = cloudById[link.cloudId]
            if (cloudItem == null) {
                // 云端已经不存在这条，映射作废即可。
                linksOfKind.remove(localId)
                return
            }
            used.add(link.cloudId)
            val ok = deleteCloud(link.cloudId, reason, ch)
            if (ok) {
                linksOfKind.remove(localId)
                counter.deleted++
            } else {
                counter.errors.add("删除云端副本 #${link.cloudId} 失败")
            }
            return
        }
        // 无映射（例如删除发生在首次备份之前）：只删正文完全相同的云端副本，绝不碰其它云端数据。
        val match = findClaimCloudItem(content, kind, preferredLayer, cloud, used, linkedIds)
        val mid = match?.id?.toLongOrNull() ?: return
        used.add(mid)
        val ok = deleteCloud(mid, reason, ch)
        if (ok) {
            counter.deleted++
            counter.claimed++
        } else {
            counter.errors.add("删除未映射的云端副本 #$mid 失败")
        }
    }

    // -----------------------------------------------------------------------
    // 云端读取 / 写入 / 更新 / 删除
    // -----------------------------------------------------------------------

    private suspend fun fetchCloud(ch: String): List<CloudMemory> {
        val out = ArrayList<CloudMemory>()
        val seen = HashSet<String>()
        var offset = 0
        var pageNo = 0
        while (pageNo < MAX_PAGES) {
            val page = MemoryCloudClient.searchPage(q = "", k = PAGE_SIZE, offset = offset, character = ch)
            val items = page.items
            for (item in items) {
                if (item.character == ch && seen.add(item.id)) out.add(item)
            }
            val got = items.size
            if (got <= 0) break
            offset += got
            pageNo++
            if (offset >= page.total) break
        }
        return out
    }

    private fun findClaimCloudItem(
        content: String,
        kind: String,
        preferredLayer: String,
        cloud: List<CloudMemory>,
        used: Set<Long>,
        linked: Set<Long>,
    ): CloudMemory? {
        val key = ContinuityMemoryText.compareKey(content)
        var best: CloudMemory? = null
        var bestPriority = Int.MAX_VALUE
        for (item in cloud) {
            val id = item.id.toLongOrNull() ?: continue
            if (id in used || id in linked) continue
            if (ContinuityMemoryText.compareKey(item.content) != key) continue
            val layer = item.layer.trim().lowercase(Locale.ROOT)
            val priority = when (kind) {
                KIND_MEMORY -> when {
                    layer == "letter" || layer == "note" -> -1
                    layer == preferredLayer -> 0
                    layer == "experience" || layer == "daily" || layer == "diary" ||
                        layer == "dream" || layer == "play" || layer == "memory" || layer.isEmpty() -> 1
                    else -> 2
                }
                KIND_LETTER -> if (layer == LAYER_LETTER) 0 else -1
                else -> if (layer == LAYER_NOTE) 0 else -1
            }
            if (priority < 0) continue
            if (priority < bestPriority) {
                best = item
                bestPriority = priority
                if (priority == 0) break
            }
        }
        return best
    }

    private suspend fun deleteCloud(cloudId: Long, reason: String, ch: String): Boolean = try {
        MemoryCloudClient.delete(id = cloudId, reason = reason, character = ch)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Log.w(TAG, "cloud delete #$cloudId failed: ${t.message}")
        false
    }

    /** 同步写入成功后返回 cloudId；失败返回 null（调用方决定是否降级重试）。 */
    private suspend fun writeCloud(payload: CloudPayload, ch: String, fallback: Boolean): Long? {
        val layer = if (fallback) LAYER_MEMORY_FALLBACK else payload.layer
        val tags = if (fallback) payload.tags + fallbackTag(payload.kind) else payload.tags
        return try {
            MemoryCloudClient.write(
                content = payload.content,
                layer = layer,
                title = payload.title,
                tags = tags,
                importance = payload.importance,
                happenedAt = payload.happenedAt.orEmpty(),
                mood = payload.mood.orEmpty(),
                source = payload.source,
                character = ch,
                pinned = payload.pinned,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "cloud write failed (layer=$layer): ${t.message}")
            null
        }
    }

    private suspend fun updateCloud(
        cloudId: Long,
        payload: CloudPayload,
        ch: String,
        fallback: Boolean,
    ): Boolean {
        val layer = if (fallback) LAYER_MEMORY_FALLBACK else payload.layer
        val tags = if (fallback) payload.tags + fallbackTag(payload.kind) else payload.tags
        return try {
            MemoryCloudClient.update(
                id = cloudId,
                content = payload.content,
                layer = layer,
                title = payload.title,
                tags = tags,
                importance = payload.importance,
                happenedAt = payload.happenedAt,
                mood = payload.mood,
                pinned = payload.pinned,
                reason = "Continuity 本机记忆备份",
                character = ch,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "cloud update #$cloudId failed (layer=$layer): ${t.message}")
            false
        }
    }

    private data class WriteOutcome(val cloudId: Long, val degraded: Boolean)

    private suspend fun writeWithFallback(payload: CloudPayload, ch: String): WriteOutcome? {
        if (payload.kind == KIND_MEMORY) {
            val id = writeCloud(payload, ch, fallback = false) ?: return null
            return WriteOutcome(id, degraded = false)
        }
        val id = writeCloud(payload, ch, fallback = false)
        if (id != null) return WriteOutcome(id, degraded = false)
        // letter/note 标准层被拒（理论上现有服务端支持）：降级到 experience + 标记标签。
        val fallbackId = writeCloud(payload, ch, fallback = true) ?: return null
        return WriteOutcome(fallbackId, degraded = true)
    }

    private const val FALLBACK_USED = 2
    private const val CANONICAL_OK = 1

    /**
     * 更新已映射/待认领的云端条目；成功返回 CANONICAL_OK 或 FALLBACK_USED，失败返回 null。
     * [skipCanonical] 为 true（映射里已标记降级）时直接用降级层更新。
     */
    private suspend fun updateWithFallback(
        cloudId: Long,
        payload: CloudPayload,
        ch: String,
        skipCanonical: Boolean,
    ): Int? {
        if (payload.kind == KIND_MEMORY) {
            return if (updateCloud(cloudId, payload, ch, fallback = false)) CANONICAL_OK else null
        }
        if (!skipCanonical && updateCloud(cloudId, payload, ch, fallback = false)) return CANONICAL_OK
        if (updateCloud(cloudId, payload, ch, fallback = true)) return FALLBACK_USED
        return null
    }

    private fun fallbackTag(kind: String): String = when (kind) {
        KIND_LETTER -> "信件"
        KIND_NOTE -> "自我观察"
        else -> "记忆"
    }

    private fun cloudSource(ch: String): String =
        if (ch == CloudMemoryIdentity.JIAREN) "jiaren" else "shen"

    // -----------------------------------------------------------------------
    // Payload 构造
    // -----------------------------------------------------------------------

    private fun memoryPayload(item: ContinuityMemoryEntry, ch: String): CloudPayload {
        val tags = if (item.status == ContinuityStatus.ARCHIVED) {
            (listOf("已归档") + item.tags).distinct()
        } else {
            item.tags
        }
        val summary = item.summary.ifBlank { ContinuityMemoryText.deriveSummary(item.content, 40) }
        val base = CloudPayload(
            kind = KIND_MEMORY,
            content = item.content,
            layer = item.layer.wire,
            title = ContinuityMemoryText.takeCodePoints(summary, CLOUD_TITLE_CODEPOINTS, "…"),
            tags = tags,
            importance = if (item.important) 4 else 3,
            happenedAt = item.happenedAt,
            mood = item.mood,
            pinned = item.pinned,
            source = cloudSource(ch),
            hash = "",
        )
        return base.copy(hash = computeHash(base))
    }

    private fun letterPayload(item: ContinuityLetterEntry, ch: String): CloudPayload {
        val extra = ArrayList<String>()
        if (item.stationery.isNotBlank()) {
            extra.add("信纸:" + ContinuityMemoryText.takeCodePoints(item.stationery, 16))
        }
        if (item.flower.isNotBlank()) {
            extra.add("花:" + ContinuityMemoryText.takeCodePoints(item.flower, 16))
        }
        if (item.isRead) extra.add("已读")
        if (item.status == ContinuityStatus.ARCHIVED) extra.add("已归档")
        val tags = (item.tags + extra).distinct()
        val summary = ContinuityMemoryText.deriveSummary(item.content, 40)
        val base = CloudPayload(
            kind = KIND_LETTER,
            content = item.content,
            layer = LAYER_LETTER,
            title = ContinuityMemoryText.takeCodePoints("信件｜$summary", CLOUD_TITLE_CODEPOINTS, "…"),
            tags = tags,
            importance = if (item.important) 4 else 3,
            happenedAt = null,
            mood = null,
            pinned = item.pinned,
            source = cloudSource(ch),
            hash = "",
        )
        return base.copy(hash = computeHash(base))
    }

    private fun notePayload(item: ContinuitySelfNoteEntry, ch: String): CloudPayload {
        val extra = ArrayList<String>()
        extra.add("线:" + item.line.wire)
        if (item.crossLines.isNotEmpty()) {
            extra.add("交叉线:" + item.crossLines.joinToString("+") { it.wire })
        }
        if (item.stimulus.isNotBlank()) {
            val stimulus = ContinuityMemoryText.collapseWhitespace(item.stimulus)
            extra.add("触发:" + ContinuityMemoryText.takeCodePoints(stimulus, 20))
        }
        if (item.status == ContinuityStatus.ARCHIVED) extra.add("已归档")
        val tags = (item.tags + extra).distinct()
        val summary = ContinuityMemoryText.deriveSummary(item.content, 40)
        val base = CloudPayload(
            kind = KIND_NOTE,
            content = item.content,
            layer = LAYER_NOTE,
            title = ContinuityMemoryText.takeCodePoints("自我观察｜$summary", CLOUD_TITLE_CODEPOINTS, "…"),
            tags = tags,
            importance = if (item.important) 4 else 3,
            happenedAt = null,
            mood = null,
            pinned = item.pinned,
            source = cloudSource(ch),
            hash = "",
        )
        return base.copy(hash = computeHash(base))
    }

    private fun computeHash(p: CloudPayload): String {
        val text = listOf(
            p.kind,
            p.content,
            p.layer,
            p.title,
            p.tags.joinToString("\u001f"),
            p.importance.toString(),
            p.happenedAt.orEmpty(),
            p.mood.orEmpty(),
            if (p.pinned) "1" else "0",
        ).joinToString("\u001e")
        return sha256(text)
    }

    // -----------------------------------------------------------------------
    // 映射持久化
    // -----------------------------------------------------------------------

    private fun loadLinks(
        prefs: SharedPreferences,
        ch: String,
    ): MutableMap<String, MutableMap<Long, Link>> {
        val out: MutableMap<String, MutableMap<Long, Link>> = mutableMapOf(
            KIND_MEMORY to mutableMapOf<Long, Link>(),
            KIND_LETTER to mutableMapOf<Long, Link>(),
            KIND_NOTE to mutableMapOf<Long, Link>(),
        )
        val raw = prefs.getString(KEY_LINKS_PREFIX + ch, null) ?: return out
        try {
            val root = JSONObject(raw)
            for ((kind, target) in out) {
                val obj = root.optJSONObject(kind) ?: continue
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val localId = key.toLongOrNull() ?: continue
                    val node = obj.optJSONObject(key) ?: continue
                    val cloudId = node.optLong("cloudId", -1L)
                    if (cloudId <= 0L) continue
                    target[localId] = Link(
                        cloudId = cloudId,
                        hash = node.optString("hash", ""),
                        degraded = node.optBoolean("degraded", false),
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "parse links failed for character=$ch", t)
        }
        return out
    }

    private fun saveLinks(
        prefs: SharedPreferences,
        ch: String,
        links: Map<String, Map<Long, Link>>,
    ) {
        try {
            val root = JSONObject()
            for ((kind, map) in links) {
                val obj = JSONObject()
                for ((localId, link) in map) {
                    val node = JSONObject().apply {
                        put("cloudId", link.cloudId)
                        put("hash", link.hash)
                        put("degraded", link.degraded)
                    }
                    obj.put(localId.toString(), node)
                }
                root.put(kind, obj)
            }
            prefs.edit().putString(KEY_LINKS_PREFIX + ch, root.toString()).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "save links failed for character=$ch", t)
        }
    }

    private fun pruneLinks(links: MutableMap<Long, Link>, keepLocalIds: Set<Long>) {
        links.keys.retainAll(keepLocalIds)
    }

    // -----------------------------------------------------------------------
    // 工具
    // -----------------------------------------------------------------------

    private const val HEX = "0123456789abcdef"

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return sb.toString()
    }
}
