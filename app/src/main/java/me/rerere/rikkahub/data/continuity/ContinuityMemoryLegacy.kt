package me.rerere.rikkahub.data.continuity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.localmemory.LocalMemoryEntry
import me.rerere.rikkahub.data.localmemory.LocalMemoryStatus
import me.rerere.rikkahub.data.localmemory.LocalMemoryStore
import me.rerere.rikkahub.data.repository.CloudMemory
import me.rerere.rikkahub.data.repository.CloudMemoryIdentity
import me.rerere.rikkahub.data.repository.MemoryLocalStore

/**
 * 旧数据一次性迁移（只读旧库，不写、不清空旧数据）。
 *
 * 来源：
 * 1. 旧本机库 `local_memory.db` 里指定 assistantId 的条目（`LocalMemoryStore`，只读）。
 * 2. 云端本地镜像 `memory_library.db` 里该 character 的条目（`MemoryLocalStore`，只读）。
 *
 * 规则：
 * - 旧本机条目没有 layer 字段，统一进 `experience`（原有 tags/时间/软删状态/pinned/important 保留）。
 * - 旧镜像条目按 `ContinuityLegacyLayerMap` 映射：daily/diary→experience，dream→experience+「梦」，
 *   play→experience+「游玩」，deep→deep，intimate→intimate，letter→信件表，note→自我观察表。
 * - 同 character 内，按规范化正文去重（跨来源/跨旧层）；命中现有行只合并标签与 pinned/important 等元数据。
 * - 每条成功迁移的旧条目在 `continuity_legacy_imports` 记 (legacy_key → 新表, 新 id)，重复调用不会重复写入。
 * - 任一来源读取失败、或任一候选写入失败：不写 done 标记，下次调用会重试；写失败由 SQLite 事务回滚，
 *   源库全程只读，不会被清空。
 * - 若旧条目被放入已存在的同正文行，metadata 合并时更新现有行并写一条 revision（"migrated_merged"）。
 *
 * ELO-002：只有被用户显式选为 `legacyOwnerAssistantId` 的助手才会得到
 * `CloudMemoryIdentity.JIAREN` 这个 scope；它认领旧本机库全部条目与旧云端镜像的全部旧 character，
 * 作为唯一继承者。其它助手的 scope 是 `assistant_<uuid>`，只认领自己 UUID 的旧本机条目，
 * 绝不认领旧共享池，也不会复制一份给多个助手。
 */
object ContinuityMemoryLegacy {
    private const val TAG = "ContinuityMemoryLegacy"

    private const val META_PREFIX = "legacy_migrated:"
    private const val TABLE_META = "continuity_meta"
    private const val TABLE_IMPORTS = "continuity_legacy_imports"
    private const val TABLE_MEMORY = "continuity_memory"
    private const val TABLE_LETTERS = "continuity_letters"
    private const val TABLE_NOTES = "continuity_self_notes"

    private const val SECONDS_THRESHOLD = 100_000_000_000L // 小于该值视为秒级时间戳

    private val mutex = Mutex()

    /**
     * 迁移该 character 的旧数据（幂等、并发安全）。
     *
     * @return true 表示本次结束后该 character 的旧数据已完整迁移（或此前已完成）；
     *         false 表示仍有来源读取失败/条目写入失败，下次调用会重试。
     */
    suspend fun ensureMigrated(
        context: Context,
        character: String,
        legacyAssistantId: String? = null,
    ): Boolean {
        val ch = character.trim()
        if (ch.isEmpty()) return false
        val app = context.applicationContext
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                migrateLocked(app, ch, legacyAssistantId)
            }
        }
    }

    private suspend fun migrateLocked(app: Context, ch: String, legacyAssistantId: String?): Boolean {
        return try {
            val db = ContinuityMemoryDatabase.helper(app).writableDatabase
            if (isDone(db, ch)) return true
            val assistantId = legacyAssistantId?.trim()?.takeIf { it.isNotEmpty() } ?: ch
            var hadFailure = false

            // 1) 只读来源：旧本机库与云端本地镜像。共享角色会认领所有旧角色/助手的条目，
            //    避免升级后只迁移当前助手、其他旧记忆永远留在旧库里。
            val shared = ch == CloudMemoryIdentity.JIAREN
            val localEntries: List<LocalMemoryEntry> = try {
                if (shared) {
                    LocalMemoryStore.listAll(app, includeDeleted = true)
                } else {
                    LocalMemoryStore.list(app, assistantId, includeDeleted = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "read legacy local_memory.db failed for assistant=$assistantId", t)
                hadFailure = true
                emptyList()
            }
            val cloudItems: List<CloudMemory> = try {
                MemoryLocalStore.load(app, ch)?.items ?: emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "read cloud mirror memory_library.db failed", t)
                hadFailure = true
                emptyList()
            }

            // 2) 构造候选：本机条目在前（新系统数据优先），云端镜像在后（可补充 layer/元数据）。
            val candidates = ArrayList<LegacyCandidate>()
            try {
                candidates += buildLocalCandidates(localEntries, ch)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "build local legacy candidates failed", t)
                hadFailure = true
            }
            try {
                candidates += buildCloudCandidates(cloudItems, ch)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "build cloud legacy candidates failed", t)
                hadFailure = true
            }

            // 3) 逐条写入：每条候选由 Store 自己的事务包住（成功才提交、异常自动回滚），
            //    因此单条失败不会影响其它已成功条目，也不会留下半写状态。
            //    不使用外层大事务：Android SQLite 的嵌套事务一旦有一条失败会把外层整体回滚，
            //    其它条目的成功写入也会白做。
            var inserted = 0
            var merged = 0
            for (candidate in candidates) {
                try {
                    when (importCandidate(db, candidate)) {
                        ImportResult.INSERTED -> inserted++
                        ImportResult.MERGED -> merged++
                        ImportResult.SKIPPED -> Unit
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "import legacy item failed: ${candidate.legacyKey}", t)
                    hadFailure = true
                }
            }
            // 只有全部候选都成功处理（或本来就没数据）才写完成标记；有失败时下次调用重试，
            // 已成功导入的条目通过 legacy_key / imports 表跳过，不会重复。
            if (!hadFailure) {
                runCatching { setDone(db, ch) }.onFailure {
                    Log.w(TAG, "write legacy migration done marker failed for $ch", it)
                    hadFailure = true
                }
            }

            if (inserted > 0 || merged > 0) {
                // 迁移进来的记忆补建语义向量（后台，不阻塞）；失败仍可用关键词检索。
                runCatching { ContinuityMemoryIndexer.schedule(app, ch) }
            }
            Log.i(
                TAG,
                "legacy migration for character=$ch assistant=$assistantId: " +
                    "inserted=$inserted merged=$merged candidates=${candidates.size} ok=${!hadFailure}"
            )
            !hadFailure
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "legacy migration failed for character=$ch", t)
            false
        }
    }

    // -----------------------------------------------------------------------
    // 候选构造
    // -----------------------------------------------------------------------

    private data class LegacyCandidate(
        val legacyKey: String,
        val target: ContinuityLegacyTarget,
        val character: String,
        val layer: ContinuityMemoryLayer = ContinuityMemoryLayer.EXPERIENCE,
        val noteLine: ContinuitySelfNoteLine = ContinuitySelfNoteLine.ETHICS,
        val content: String,
        val summary: String = "",
        val tags: List<String> = emptyList(),
        val happenedAt: String = "",
        val mood: String = "",
        val pinned: Boolean = false,
        val important: Boolean = false,
        val isPrivate: Boolean = false,
        val source: String = "",
        val sourceConversationId: String? = null,
        val version: Int = 1,
        val status: String = ContinuityStatus.ACTIVE,
        val createdAt: Long = 0L,
        val updatedAt: Long = 0L,
        val archivedAt: Long? = null,
        val deletedAt: Long? = null,
        val stationery: String = "",
        val flower: String = "",
        val isRead: Boolean = false,
        val stimulus: String = "",
    )

    private fun buildLocalCandidates(entries: List<LocalMemoryEntry>, character: String): List<LegacyCandidate> {
        val out = ArrayList<LegacyCandidate>()
        for (entry in entries) {
            val normalized = ContinuityMemoryText.normalizeContent(entry.content)
            if (normalized.isEmpty()) continue
            val content = capFor(ContinuityLegacyTarget.MEMORY, normalized)
            val keyContent = ContinuityMemoryText.compareKey(content)
            val legacyKey = "local:" + entry.id.ifBlank {
                "row:" + keyContent.hashCode().toString() + ":" + entry.createdAt
            }
            val status = when (entry.status) {
                LocalMemoryStatus.ACTIVE -> ContinuityStatus.ACTIVE
                LocalMemoryStatus.PAUSED -> ContinuityStatus.ARCHIVED
                LocalMemoryStatus.DELETED -> ContinuityStatus.DELETED
            }
            val tags = if (entry.status == LocalMemoryStatus.PAUSED) {
                entry.tags + "暂停"
            } else {
                entry.tags
            }
            val created = normalizeLegacyTimestamp(entry.createdAt)
            val updated = normalizeLegacyTimestamp(entry.updatedAt).let { if (it > 0L) it else created }
            out.add(
                LegacyCandidate(
                    legacyKey = legacyKey,
                    target = ContinuityLegacyTarget.MEMORY,
                    character = character,
                    layer = ContinuityMemoryLayer.EXPERIENCE,
                    content = content,
                    summary = entry.summary,
                    tags = ContinuityMemoryText.normalizeTags(tags),
                    pinned = entry.pinned,
                    important = entry.important,
                    isPrivate = entry.isPrivate,
                    source = ContinuityMemoryStore.SOURCE_MIGRATION,
                    sourceConversationId = entry.sourceConversationId,
                    version = entry.version.coerceAtLeast(1),
                    status = status,
                    createdAt = created,
                    updatedAt = updated,
                    archivedAt = if (status == ContinuityStatus.ARCHIVED) updated else null,
                    deletedAt = if (status == ContinuityStatus.DELETED) normalizeLegacyTimestamp(entry.deletedAt ?: 0L).let { if (it > 0L) it else updated } else null,
                )
            )
        }
        return out
    }

    private fun buildCloudCandidates(items: List<CloudMemory>, character: String): List<LegacyCandidate> {
        val out = ArrayList<LegacyCandidate>()
        val shared = character == CloudMemoryIdentity.JIAREN
        for (item in items) {
            if (!shared && item.character.trim() != character) continue
            val normalized = ContinuityMemoryText.normalizeContent(item.content)
            if (normalized.isEmpty()) continue
            val mapping = ContinuityLegacyLayerMap.map(item.layer, item.tags, item.content)
            val content = capFor(mapping.target, normalized)
            val keyContent = ContinuityMemoryText.compareKey(content)
            val legacyKey = "cloud:memory:" + item.id.ifBlank {
                "row:" + keyContent.hashCode().toString() + ":" + item.at
            }
            val tags = ContinuityMemoryText.normalizeTags(item.tags + mapping.extraTags)
            val at = normalizeLegacyTimestamp(item.at)
            val important = (item.importance ?: 0) >= 4
            out.add(
                LegacyCandidate(
                    legacyKey = legacyKey,
                    target = mapping.target,
                    character = character,
                    layer = mapping.layer,
                    noteLine = mapping.noteLine,
                    content = content,
                    summary = item.summary,
                    tags = tags,
                    happenedAt = item.happenedAt.trim(),
                    pinned = item.pinned,
                    important = important,
                    source = ContinuityMemoryStore.SOURCE_MIGRATION,
                    createdAt = at,
                    updatedAt = at,
                )
            )
        }
        return out
    }

    private fun capFor(target: ContinuityLegacyTarget, normalized: String): String = when (target) {
        ContinuityLegacyTarget.MEMORY -> ContinuityMemoryText.takeCodePoints(
            normalized, ContinuityMemoryText.MAX_CONTENT_CODEPOINTS, "…"
        )
        ContinuityLegacyTarget.LETTER -> ContinuityMemoryText.takeCodePoints(
            normalized, ContinuityMemoryText.MAX_LETTER_CODEPOINTS, "…"
        )
        ContinuityLegacyTarget.SELF_NOTE -> ContinuityMemoryText.takeCodePoints(
            normalized, ContinuityMemoryText.MAX_NOTE_CODEPOINTS, "…"
        )
    }

    private fun normalizeLegacyTimestamp(raw: Long): Long {
        if (raw <= 0L) return 0L
        return if (raw < SECONDS_THRESHOLD) raw * 1000L else raw
    }

    // -----------------------------------------------------------------------
    // 写入 / 合并
    // -----------------------------------------------------------------------

    private enum class ImportResult { INSERTED, MERGED, SKIPPED }

    private fun tableFor(target: ContinuityLegacyTarget): String = when (target) {
        ContinuityLegacyTarget.MEMORY -> TABLE_MEMORY
        ContinuityLegacyTarget.LETTER -> TABLE_LETTERS
        ContinuityLegacyTarget.SELF_NOTE -> TABLE_NOTES
    }

    private fun entityFor(target: ContinuityLegacyTarget): String = when (target) {
        ContinuityLegacyTarget.MEMORY -> ContinuityMemoryStore.ENTITY_MEMORY
        ContinuityLegacyTarget.LETTER -> ContinuityMemoryStore.ENTITY_LETTER
        ContinuityLegacyTarget.SELF_NOTE -> ContinuityMemoryStore.ENTITY_SELF_NOTE
    }

    private fun importCandidate(db: SQLiteDatabase, item: LegacyCandidate): ImportResult {
        if (findImportEntityId(db, item.character, item.legacyKey) != null) return ImportResult.SKIPPED
        if (findIdByLegacyKey(db, tableFor(item.target), item.character, item.legacyKey) != null) {
            markImported(db, item.character, item.legacyKey, entityFor(item.target), -1L)
            return ImportResult.SKIPPED
        }
        return when (item.target) {
            ContinuityLegacyTarget.MEMORY -> importMemory(db, item)
            ContinuityLegacyTarget.LETTER -> importLetter(db, item)
            ContinuityLegacyTarget.SELF_NOTE -> importSelfNote(db, item)
        }
    }

    private fun importMemory(db: SQLiteDatabase, item: LegacyCandidate): ImportResult {
        val key = ContinuityMemoryText.compareKey(item.content)
        val sameContent = ContinuityMemoryStore
            .listMemoryRows(db, item.character, statuses = null, includePrivate = true)
            .filter { ContinuityMemoryText.compareKey(it.content) == key }
        if (sameContent.isNotEmpty()) {
            val existing = sameContent.firstOrNull { it.layer == item.layer } ?: sameContent.first()
            val upgradeLayer = if (existing.layer == ContinuityMemoryLayer.EXPERIENCE && item.layer != ContinuityMemoryLayer.EXPERIENCE) {
                item.layer
            } else {
                null
            }
            val merged = ContinuityMemoryStore.mergeMemoryMetadataSync(
                db = db,
                character = item.character,
                id = existing.id,
                extraTags = item.tags,
                pinned = item.pinned,
                important = item.important,
                upgradeLayer = upgradeLayer,
            )
            markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_MEMORY, merged?.id ?: existing.id)
            return ImportResult.MERGED
        }
        val newId = ContinuityMemoryStore.createMemorySync(
            db = db,
            character = item.character,
            content = item.content,
            layer = item.layer,
            tags = item.tags,
            happenedAt = item.happenedAt,
            mood = item.mood,
            summary = item.summary,
            pinned = item.pinned,
            important = item.important,
            isPrivate = item.isPrivate,
            source = item.source.ifBlank { ContinuityMemoryStore.SOURCE_MIGRATION },
            conversationId = item.sourceConversationId,
            legacyKey = item.legacyKey,
            version = item.version,
            status = item.status,
            createdAt = item.createdAt,
            updatedAt = item.updatedAt,
            archivedAt = item.archivedAt,
            deletedAt = item.deletedAt,
            actor = ContinuityMemoryStore.SOURCE_MIGRATION,
        )
        if (newId <= 0L) return ImportResult.SKIPPED
        markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_MEMORY, newId)
        return ImportResult.INSERTED
    }

    private fun importLetter(db: SQLiteDatabase, item: LegacyCandidate): ImportResult {
        val key = ContinuityMemoryText.compareKey(item.content)
        val sameContent = ContinuityMemoryStore
            .listAllLetterRows(db, item.character, includeDeleted = true)
            .filter { ContinuityMemoryText.compareKey(it.content) == key }
        if (sameContent.isNotEmpty()) {
            val existing = sameContent.first()
            val merged = ContinuityMemoryStore.mergeLetterMetadataSync(
                db = db,
                character = item.character,
                id = existing.id,
                extraTags = item.tags,
                pinned = item.pinned,
                important = item.important,
                isRead = item.isRead,
            )
            markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_LETTER, merged?.id ?: existing.id)
            return ImportResult.MERGED
        }
        val newId = ContinuityMemoryStore.createLetterSync(
            db = db,
            character = item.character,
            content = item.content,
            stationery = item.stationery,
            flower = item.flower,
            tags = item.tags,
            pinned = item.pinned,
            important = item.important,
            isRead = item.isRead,
            legacyKey = item.legacyKey,
            version = item.version,
            status = item.status,
            createdAt = item.createdAt,
            updatedAt = item.updatedAt,
            deletedAt = item.deletedAt,
            actor = ContinuityMemoryStore.SOURCE_MIGRATION,
        )
        if (newId <= 0L) return ImportResult.SKIPPED
        markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_LETTER, newId)
        return ImportResult.INSERTED
    }

    private fun importSelfNote(db: SQLiteDatabase, item: LegacyCandidate): ImportResult {
        val key = ContinuityMemoryText.compareKey(item.content)
        val sameContent = ContinuityMemoryStore
            .listSelfNoteRows(db, item.character, includeDeleted = true)
            .filter { ContinuityMemoryText.compareKey(it.content) == key }
        if (sameContent.isNotEmpty()) {
            val existing = sameContent.firstOrNull { it.line == item.noteLine } ?: sameContent.first()
            val upgradeLine = if (existing.line == ContinuitySelfNoteLine.ETHICS && item.noteLine != ContinuitySelfNoteLine.ETHICS) {
                item.noteLine
            } else {
                null
            }
            val merged = ContinuityMemoryStore.mergeSelfNoteMetadataSync(
                db = db,
                character = item.character,
                id = existing.id,
                extraTags = item.tags,
                pinned = item.pinned,
                important = item.important,
                upgradeLine = upgradeLine,
            )
            markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_SELF_NOTE, merged?.id ?: existing.id)
            return ImportResult.MERGED
        }
        val newId = ContinuityMemoryStore.createSelfNoteSync(
            db = db,
            character = item.character,
            line = item.noteLine,
            content = item.content,
            stimulus = item.stimulus,
            crossLines = emptyList(),
            tags = item.tags,
            pinned = item.pinned,
            important = item.important,
            legacyKey = item.legacyKey,
            version = item.version,
            status = item.status,
            createdAt = item.createdAt,
            updatedAt = item.updatedAt,
            deletedAt = item.deletedAt,
            actor = ContinuityMemoryStore.SOURCE_MIGRATION,
        )
        if (newId <= 0L) return ImportResult.SKIPPED
        markImported(db, item.character, item.legacyKey, ContinuityMemoryStore.ENTITY_SELF_NOTE, newId)
        return ImportResult.INSERTED
    }

    // -----------------------------------------------------------------------
    // imports 表 / meta
    // -----------------------------------------------------------------------

    private fun findImportEntityId(db: SQLiteDatabase, character: String, legacyKey: String): Long? {
        var id: Long? = null
        db.rawQuery(
            "SELECT entity_id FROM $TABLE_IMPORTS WHERE character = ? AND legacy_key = ? LIMIT 1",
            arrayOf(character, legacyKey)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val raw = cursor.getLong(0)
                id = if (raw > 0L) raw else -1L
            }
        }
        return id
    }

    private fun markImported(db: SQLiteDatabase, character: String, legacyKey: String, entityType: String, entityId: Long) {
        val values = ContentValues().apply {
            put("character", character)
            put("legacy_key", legacyKey)
            put("entity_type", entityType)
            put("entity_id", entityId)
            put("imported_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(TABLE_IMPORTS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun findIdByLegacyKey(db: SQLiteDatabase, table: String, character: String, legacyKey: String): Long? {
        var id: Long? = null
        db.rawQuery(
            "SELECT id FROM $table WHERE character = ? AND legacy_key = ? LIMIT 1",
            arrayOf(character, legacyKey)
        ).use { cursor ->
            if (cursor.moveToFirst()) id = cursor.getLong(0)
        }
        return id
    }

    private fun isDone(db: SQLiteDatabase, character: String): Boolean {
        var done = false
        db.rawQuery(
            "SELECT value FROM $TABLE_META WHERE key = ? LIMIT 1",
            arrayOf(META_PREFIX + character)
        ).use { cursor ->
            if (cursor.moveToFirst()) done = cursor.getString(0) == "1"
        }
        return done
    }

    private fun setDone(db: SQLiteDatabase, character: String) {
        val values = ContentValues().apply {
            put("key", META_PREFIX + character)
            put("value", "1")
        }
        db.insertWithOnConflict(TABLE_META, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

/**
 * 旧数据迁移入口。只读旧库、幂等、并发安全；返回 true 表示迁移完整完成（或此前已完成）。
 */
suspend fun ensureLegacyMigrated(
    context: Context,
    character: String,
    legacyAssistantId: String? = null,
): Boolean = ContinuityMemoryLegacy.ensureMigrated(context, character, legacyAssistantId)
