package me.rerere.rikkahub.data.localmemory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * 本机长期记忆存储：独立 SQLite 数据库 `local_memory.db`，与云端镜像（`memory_library.db` /
 * `MemoryLocalStore`）分离；本机为主库，云端副本由 `LocalMemorySync` 按助手增量同步。
 *
 * 表：
 * - `local_memory_entries`：当前条目（按 assistant_id 隔离；软删只是 status=deleted，行保留）。
 * - `local_memory_revisions`：每次 store/update/delete/restore 追加的版本快照（永久保留直到用户清空）。
 * - `local_memory_vectors`：bge-small ONNX 向量缓存（model_id + dim + 条目 version 三元组校验，
 *   条目内容变化后旧向量自动失效、不会被误用）。
 *
 * 所有写操作都在事务中完成并做规范化校验；ID 由本机生成（UUID），不接受外部任意 id 写入。
 */
object LocalMemoryStore {
    private const val TAG = "LocalMemoryStore"
    const val DB_NAME = "local_memory.db"
    const val DB_VERSION = 1

    private const val TABLE_ENTRIES = "local_memory_entries"
    private const val TABLE_REVISIONS = "local_memory_revisions"
    private const val TABLE_VECTORS = "local_memory_vectors"

    private const val CREATE_ENTRIES = """
        CREATE TABLE IF NOT EXISTS local_memory_entries (
            id TEXT PRIMARY KEY NOT NULL,
            assistant_id TEXT NOT NULL,
            content TEXT NOT NULL,
            summary TEXT NOT NULL,
            tags TEXT NOT NULL,
            pinned INTEGER NOT NULL DEFAULT 0,
            important INTEGER NOT NULL DEFAULT 0,
            version INTEGER NOT NULL DEFAULT 1,
            status TEXT NOT NULL,
            source TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            pinned_at INTEGER NOT NULL DEFAULT 0,
            hit_count INTEGER NOT NULL DEFAULT 0,
            last_hit_at INTEGER NOT NULL DEFAULT 0,
            deleted_at INTEGER,
            source_conversation_id TEXT,
            is_private INTEGER NOT NULL DEFAULT 0,
            restored_from_version INTEGER
        )
    """

    private const val CREATE_ENTRIES_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_lme_assistant ON $TABLE_ENTRIES (assistant_id, status, updated_at)"

    private const val CREATE_REVISIONS = """
        CREATE TABLE IF NOT EXISTS local_memory_revisions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            memory_id TEXT NOT NULL,
            assistant_id TEXT NOT NULL,
            version INTEGER NOT NULL,
            action TEXT NOT NULL,
            content TEXT NOT NULL,
            summary TEXT NOT NULL,
            tags TEXT NOT NULL,
            pinned INTEGER NOT NULL DEFAULT 0,
            important INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL,
            source TEXT NOT NULL,
            source_conversation_id TEXT,
            is_private INTEGER NOT NULL DEFAULT 0,
            restored_from_version INTEGER,
            actor TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )
    """

    private const val CREATE_REVISIONS_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_lmr_memory ON $TABLE_REVISIONS (assistant_id, memory_id, version DESC)"

    private const val CREATE_VECTORS = """
        CREATE TABLE IF NOT EXISTS local_memory_vectors (
            memory_id TEXT PRIMARY KEY NOT NULL,
            assistant_id TEXT NOT NULL,
            version INTEGER NOT NULL,
            model_id TEXT NOT NULL,
            dim INTEGER NOT NULL,
            values_blob BLOB NOT NULL,
            updated_at INTEGER NOT NULL
        )
    """

    private const val CREATE_VECTORS_INDEX =
        "CREATE INDEX IF NOT EXISTS idx_lmv_assistant ON $TABLE_VECTORS (assistant_id, model_id, dim)"

    private val json = Json { ignoreUnknownKeys = true }
    private val tagsSerializer = ListSerializer(String.serializer())

    private class LocalMemoryDb(context: Context) : SQLiteOpenHelper(
        context.applicationContext,
        DB_NAME,
        null,
        DB_VERSION,
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(CREATE_ENTRIES)
            db.execSQL(CREATE_ENTRIES_INDEX)
            db.execSQL(CREATE_REVISIONS)
            db.execSQL(CREATE_REVISIONS_INDEX)
            db.execSQL(CREATE_VECTORS)
            db.execSQL(CREATE_VECTORS_INDEX)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // 仅 v1；后续版本迁移请先备份 local_memory.db 再写迁移分支，不得重建丢数据。
            Log.w(TAG, "local_memory.db upgrade $oldVersion -> $newVersion not implemented")
        }
    }

    @Volatile
    private var helper: LocalMemoryDb? = null

    private fun database(context: Context): SQLiteDatabase {
        val existing = helper
        if (existing != null) return existing.writableDatabase
        return synchronized(this) {
            val h = helper ?: LocalMemoryDb(context.applicationContext).also { helper = it }
            h.writableDatabase
        }
    }

    // ---------------------------------------------------------------------
    // 读
    // ---------------------------------------------------------------------

    /** 列出某助手的条目；[includeDeleted] = false 时不返回软删条目。置顶在前、最近更新在前。 */
    fun list(context: Context, assistantId: String, includeDeleted: Boolean = false): List<LocalMemoryEntry> {
        val scope = requireAssistant(assistantId)
        return try {
            val where = if (includeDeleted) {
                "assistant_id = ?"
            } else {
                "assistant_id = ? AND status != 'deleted'"
            }
            val sql = "SELECT * FROM $TABLE_ENTRIES WHERE $where " +
                "ORDER BY CASE WHEN status = 'deleted' THEN 1 ELSE 0 END ASC, pinned DESC, updated_at DESC, id ASC"
            database(context).rawQuery(sql, arrayOf(scope)).use { c ->
                val out = ArrayList<LocalMemoryEntry>()
                while (c.moveToNext()) out.add(c.toEntry())
                out
            }
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /**
     * 列出旧本机库中全部助手的条目（只读）。
     *
     * 共享记忆库迁移时使用：旧版只有先生/小深各自的本机库，切到共享库时需要把各助手
     * 尚未迁过的旧条目一并认领，不能只迁移当前正在聊天的那个 assistantId。
     */
    fun listAll(context: Context, includeDeleted: Boolean = true): List<LocalMemoryEntry> {
        return try {
            val where = if (includeDeleted) "1=1" else "status != 'deleted'"
            val sql = "SELECT * FROM $TABLE_ENTRIES WHERE $where " +
                "ORDER BY CASE WHEN status = 'deleted' THEN 1 ELSE 0 END ASC, pinned DESC, updated_at DESC, id ASC"
            database(context).rawQuery(sql, null).use { c ->
                val out = ArrayList<LocalMemoryEntry>()
                while (c.moveToNext()) out.add(c.toEntry())
                out
            }
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /** 按 id 精确读取（仅当前助手）。软删条目仍可读到，便于 history/restore。 */
    fun find(context: Context, assistantId: String, id: String): LocalMemoryEntry? {
        val scope = requireAssistant(assistantId)
        val memoryId = LocalMemoryText.normalizeId(id)
        return try {
            database(context).rawQuery(
                "SELECT * FROM $TABLE_ENTRIES WHERE assistant_id = ? AND id = ? LIMIT 1",
                arrayOf(scope, memoryId),
            ).use { c -> if (c.moveToFirst()) c.toEntry() else null }
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    // ---------------------------------------------------------------------
    // 写（事务 + 版本快照）
    // ---------------------------------------------------------------------

    /**
     * 新建条目：v1，status=active，写一条 action=created 的修订快照。
     * 规范化（去空白、自动摘要、标签）在这里统一完成。
     */
    fun create(
        context: Context,
        assistantId: String,
        draft: LocalMemoryDraft,
        now: Long = System.currentTimeMillis(),
        source: String = LocalMemoryPolicy.SOURCE_MODEL,
        actor: String = LocalMemoryPolicy.ACTOR_MODEL,
    ): LocalMemoryEntry {
        val scope = requireAssistant(assistantId)
        val content = LocalMemoryText.normalizeContent(draft.content)
        val customSummary = LocalMemoryText.normalizeSummary(draft.summary)
        val summary = customSummary.ifBlank { LocalMemoryText.deriveSummary(content) }
        val tags = LocalMemoryText.normalizeTags(draft.tags)
        val entry = LocalMemoryEntry(
            id = UUID.randomUUID().toString(),
            assistantId = scope,
            content = content,
            summary = summary,
            tags = tags,
            pinned = draft.pinned,
            important = draft.important,
            version = 1,
            status = LocalMemoryStatus.ACTIVE,
            source = source,
            createdAt = now,
            updatedAt = now,
            pinnedAt = if (draft.pinned) now else 0L,
            sourceConversationId = draft.sourceConversationId?.trim()?.takeIf { it.isNotEmpty() },
            isPrivate = draft.isPrivate,
        )
        val db = database(context)
        db.beginTransaction()
        try {
            // 置顶会每轮固定以原文注入（预算上限 PIN_LIMIT 条）；超过时不允许再置顶，避免“置顶了却不注入”。
            if (draft.pinned) ensurePinCapacity(db, scope, excludeId = null)
            val rowId = db.insertOrThrow(TABLE_ENTRIES, null, entryValues(entry))
            if (rowId < 0) throw LocalMemoryException(LocalMemoryError.STORAGE_ERROR, "本机记忆保存失败")
            insertRevision(db, entry, LocalMemoryPolicy.REVISION_CREATED, actor, now)
            db.setTransactionSuccessful()
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        } finally {
            db.endTransaction()
        }
        return entry
    }

    /**
     * 更新条目：`applyPatch` 统一规范化；真有变化才 version+1 并写 action=updated 修订。
     * [expectedVersion] 非空时必须与当前版本一致，否则 conflict（乐观锁）。
     * 软删条目不能更新（先 restore）。
     */
    fun update(
        context: Context,
        assistantId: String,
        id: String,
        patch: LocalMemoryPatch,
        expectedVersion: Int? = null,
        now: Long = System.currentTimeMillis(),
        actor: String = LocalMemoryPolicy.ACTOR_MODEL,
        source: String? = null,
    ): LocalMemoryEntry {
        val scope = requireAssistant(assistantId)
        val memoryId = LocalMemoryText.normalizeId(id)
        val db = database(context)
        db.beginTransaction()
        try {
            val current = queryEntry(db, scope, memoryId) ?: throw notFound()
            if (expectedVersion != null && expectedVersion != current.version) throw conflict(current.version)
            val outcome = LocalMemoryMutations.applyPatch(current, patch)
            if (!outcome.changed) {
                db.setTransactionSuccessful()
                return current
            }
            // 新置顶同样受 PIN_LIMIT 约束；已是置顶的条目改正文/摘要不重复占位。
            if (outcome.pinned && !current.pinned) ensurePinCapacity(db, scope, excludeId = memoryId)
            val newVersion = current.version + 1
            val newPinnedAt = when {
                !outcome.pinned -> 0L
                !current.pinned -> now
                else -> current.pinnedAt
            }
            val updated = current.copy(
                content = outcome.content,
                summary = outcome.summary,
                tags = outcome.tags,
                pinned = outcome.pinned,
                important = outcome.important,
                isPrivate = outcome.isPrivate,
                status = outcome.status,
                version = newVersion,
                updatedAt = now,
                pinnedAt = newPinnedAt,
                deletedAt = null,
                source = source ?: current.source,
            )
            val rows = db.update(
                TABLE_ENTRIES,
                entryValues(updated),
                "assistant_id = ? AND id = ? AND version = ?",
                arrayOf(scope, memoryId, current.version.toString()),
            )
            if (rows != 1) throw conflict(current.version)
            insertRevision(db, updated, LocalMemoryPolicy.REVISION_UPDATED, actor, now)
            if (outcome.content != current.content) {
                db.delete(TABLE_VECTORS, "assistant_id = ? AND memory_id = ?", arrayOf(scope, memoryId))
            } else {
                db.update(
                    TABLE_VECTORS,
                    ContentValues().apply {
                        put("version", newVersion)
                        put("updated_at", now)
                    },
                    "assistant_id = ? AND memory_id = ?",
                    arrayOf(scope, memoryId),
                )
            }
            db.setTransactionSuccessful()
            return updated
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 软删：status=deleted、deletedAt=now、version+1，写 action=deleted 修订；内容保留以便 restore。
     * 已删除条目重复删除是幂等的（不再升版本）；[expectedVersion] 仍会校验。
     */
    fun delete(
        context: Context,
        assistantId: String,
        id: String,
        expectedVersion: Int? = null,
        now: Long = System.currentTimeMillis(),
        actor: String = LocalMemoryPolicy.ACTOR_MODEL,
    ): LocalMemoryEntry {
        val scope = requireAssistant(assistantId)
        val memoryId = LocalMemoryText.normalizeId(id)
        val db = database(context)
        db.beginTransaction()
        try {
            val current = queryEntry(db, scope, memoryId) ?: throw notFound()
            if (expectedVersion != null && expectedVersion != current.version) throw conflict(current.version)
            if (current.status == LocalMemoryStatus.DELETED) {
                db.setTransactionSuccessful()
                return current
            }
            val newVersion = current.version + 1
            val updated = current.copy(
                status = LocalMemoryStatus.DELETED,
                version = newVersion,
                updatedAt = now,
                deletedAt = now,
            )
            val rows = db.update(
                TABLE_ENTRIES,
                entryValues(updated),
                "assistant_id = ? AND id = ? AND version = ?",
                arrayOf(scope, memoryId, current.version.toString()),
            )
            if (rows != 1) throw conflict(current.version)
            insertRevision(db, updated, LocalMemoryPolicy.REVISION_DELETED, actor, now)
            db.update(
                TABLE_VECTORS,
                ContentValues().apply {
                    put("version", newVersion)
                    put("updated_at", now)
                },
                "assistant_id = ? AND memory_id = ?",
                arrayOf(scope, memoryId),
            )
            db.setTransactionSuccessful()
            return updated
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        } finally {
            db.endTransaction()
        }
    }

    /**
     * 从历史快照恢复软删条目：
     * - [version] == null：取最近一个「非 deleted」修订（通常是删除前最后一次修改）；
     * - [version] 指定某修订：若该修订本身是 deleted 快照，则回退到它之前最近的非 deleted 修订；
     * - 恢复结果不可变地产生新版本（version+1，action=restored，restoredFromVersion=来源版本）。
     * 未删除（active/paused）的条目调用 restore 会报 invalid_argument；暂停条目请用 update(status=active)。
     */
    fun restore(
        context: Context,
        assistantId: String,
        id: String,
        version: Int? = null,
        now: Long = System.currentTimeMillis(),
        actor: String = LocalMemoryPolicy.ACTOR_MODEL,
    ): LocalMemoryEntry {
        val scope = requireAssistant(assistantId)
        val memoryId = LocalMemoryText.normalizeId(id)
        if (version != null && version < 1) {
            throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "version 必须为正整数")
        }
        val db = database(context)
        db.beginTransaction()
        try {
            val current = queryEntry(db, scope, memoryId) ?: throw notFound()
            if (current.status != LocalMemoryStatus.DELETED) {
                throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "条目未删除，无需恢复；暂停的条目可用 update 改回 active")
            }
            val snapshot: LocalMemoryRevision? = if (version != null) {
                queryRevision(db, scope, memoryId, version)?.takeIf { it.status != LocalMemoryStatus.DELETED }
                    ?: queryRevisionBefore(db, scope, memoryId, version)
            } else {
                queryLatestLiveRevision(db, scope, memoryId)
            }
            val newVersion = current.version + 1
            val restored: LocalMemoryEntry
            if (snapshot != null) {
                // 恢复置顶快照但当前已有 PIN_LIMIT 条其他置顶时，降级为“不置顶的 active/important”，避免静默不注入。
                val pinAllowed = !snapshot.pinned ||
                    pinnedCount(db, scope, excludeId = memoryId) < LocalMemoryLimits.PIN_LIMIT
                restored = current.copy(
                    content = snapshot.content,
                    summary = snapshot.summary,
                    tags = snapshot.tags,
                    pinned = snapshot.pinned && pinAllowed,
                    important = snapshot.important,
                    isPrivate = snapshot.isPrivate,
                    source = snapshot.source,
                    sourceConversationId = snapshot.sourceConversationId,
                    status = LocalMemoryStatus.ACTIVE,
                    version = newVersion,
                    updatedAt = now,
                    pinnedAt = if (snapshot.pinned && pinAllowed) now else 0L,
                    deletedAt = null,
                    restoredFromVersion = snapshot.version,
                )
            } else {
                // 极端兜底：没有可用修订时保留软删时保存的字段，仅把状态恢复为 active。
                val pinAllowed = !current.pinned ||
                    pinnedCount(db, scope, excludeId = memoryId) < LocalMemoryLimits.PIN_LIMIT
                restored = current.copy(
                    status = LocalMemoryStatus.ACTIVE,
                    version = newVersion,
                    updatedAt = now,
                    pinned = current.pinned && pinAllowed,
                    pinnedAt = if (current.pinned && pinAllowed) now else 0L,
                    deletedAt = null,
                    restoredFromVersion = null,
                )
            }
            val rows = db.update(
                TABLE_ENTRIES,
                entryValues(restored),
                "assistant_id = ? AND id = ? AND version = ?",
                arrayOf(scope, memoryId, current.version.toString()),
            )
            if (rows != 1) throw conflict(current.version)
            insertRevision(db, restored, LocalMemoryPolicy.REVISION_RESTORED, actor, now)
            if (restored.content != current.content) {
                db.delete(TABLE_VECTORS, "assistant_id = ? AND memory_id = ?", arrayOf(scope, memoryId))
            } else {
                db.update(
                    TABLE_VECTORS,
                    ContentValues().apply {
                        put("version", newVersion)
                        put("updated_at", now)
                    },
                    "assistant_id = ? AND memory_id = ?",
                    arrayOf(scope, memoryId),
                )
            }
            db.setTransactionSuccessful()
            return restored
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        } finally {
            db.endTransaction()
        }
    }

    /** 某条目的修订历史（新→旧），最多 [limit] 条。软删条目仍可查。 */
    fun revisions(
        context: Context,
        assistantId: String,
        memoryId: String,
        limit: Int = LocalMemoryLimits.HISTORY_LIMIT_DEFAULT,
    ): List<LocalMemoryRevision> {
        val scope = requireAssistant(assistantId)
        val id = LocalMemoryText.normalizeId(memoryId)
        val safeLimit = limit.coerceIn(1, LocalMemoryLimits.HISTORY_LIMIT_MAX)
        return try {
            database(context).rawQuery(
                "SELECT * FROM $TABLE_REVISIONS WHERE assistant_id = ? AND memory_id = ? " +
                    "ORDER BY version DESC, id DESC LIMIT ?",
                arrayOf(scope, id, safeLimit.toString()),
            ).use { c ->
                val out = ArrayList<LocalMemoryRevision>()
                while (c.moveToNext()) out.add(c.toRevision())
                out
            }
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /**
     * 召回命中计数：只给非置顶的命中条目 +1；不升版本、不写修订。
     * 返回实际更新行数。ids 最多取 100 个（按传入顺序）。
     */
    fun touchHits(
        context: Context,
        assistantId: String,
        ids: Collection<String>,
        now: Long = System.currentTimeMillis(),
    ): Int {
        val scope = requireAssistant(assistantId)
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(100)
        if (clean.isEmpty()) return 0
        return try {
            val placeholders = clean.joinToString(",") { "?" }
            val args: Array<Any> = arrayOf<Any>(now, scope, *clean.toTypedArray())
            val db = database(context)
            db.execSQL(
                "UPDATE $TABLE_ENTRIES SET hit_count = hit_count + 1, last_hit_at = ? " +
                    "WHERE assistant_id = ? AND status = 'active' AND id IN ($placeholders)",
                args,
            )
            db.rawQuery("SELECT changes()", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /** 用户「清空当前助手的本机记忆」：条目、历史、向量全部删除。返回删除的条目数。 */
    fun purgeAssistant(context: Context, assistantId: String): Int {
        val scope = requireAssistant(assistantId)
        val db = database(context)
        db.beginTransaction()
        try {
            db.delete(TABLE_VECTORS, "assistant_id = ?", arrayOf(scope))
            db.delete(TABLE_REVISIONS, "assistant_id = ?", arrayOf(scope))
            val removed = db.delete(TABLE_ENTRIES, "assistant_id = ?", arrayOf(scope))
            db.setTransactionSuccessful()
            return removed
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        } finally {
            db.endTransaction()
        }
    }

    // ---------------------------------------------------------------------
    // 向量缓存
    // ---------------------------------------------------------------------

    /**
     * 读取某助手下、由指定模型与维度产生的向量缓存（memoryId -> 向量记录）。
     * 调用方仍需校验 `vector.version == entry.version`；版本不一致的行已被 update 清理或视为过期。
     */
    fun vectors(
        context: Context,
        assistantId: String,
        modelId: String,
        dim: Int,
    ): Map<String, LocalMemoryVector> {
        val scope = requireAssistant(assistantId)
        if (modelId.isBlank() || dim <= 0) return emptyMap()
        return try {
            val out = HashMap<String, LocalMemoryVector>()
            database(context).rawQuery(
                "SELECT memory_id, version, values_blob FROM $TABLE_VECTORS " +
                    "WHERE assistant_id = ? AND model_id = ? AND dim = ?",
                arrayOf(scope, modelId, dim.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val memoryId = c.getString(0)
                    val version = c.getInt(1)
                    val blob = c.getBlob(2) ?: continue
                    val values = decodeFloats(blob) ?: continue
                    if (values.size != dim) continue
                    out[memoryId] = LocalMemoryVector(memoryId = memoryId, version = version, values = values)
                }
            }
            out
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /** 写入/覆盖一条向量缓存；[values] 必须正好 [dim] 维且全部为有限数。 */
    fun putVector(
        context: Context,
        assistantId: String,
        memoryId: String,
        version: Int,
        modelId: String,
        dim: Int,
        values: FloatArray,
        now: Long = System.currentTimeMillis(),
    ) {
        val scope = requireAssistant(assistantId)
        val id = LocalMemoryText.normalizeId(memoryId)
        if (modelId.isBlank()) throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "缺少嵌入模型标识")
        if (dim <= 0 || values.size != dim) throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "向量维度不匹配")
        if (values.any { !it.isFinite() }) throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "向量包含无效数值")
        if (version < 1) throw LocalMemoryException(LocalMemoryError.INVALID_ARGUMENT, "version 必须为正整数")
        try {
            val cv = ContentValues().apply {
                put("memory_id", id)
                put("assistant_id", scope)
                put("version", version)
                put("model_id", modelId)
                put("dim", dim)
                put("values_blob", encodeFloats(values))
                put("updated_at", now)
            }
            database(context).insertWithOnConflict(TABLE_VECTORS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    fun deleteVector(context: Context, assistantId: String, memoryId: String) {
        val scope = requireAssistant(assistantId)
        val id = LocalMemoryText.normalizeId(memoryId)
        try {
            database(context).delete(TABLE_VECTORS, "assistant_id = ? AND memory_id = ?", arrayOf(scope, id))
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    /** 清空某助手的向量缓存（例如用户关闭语义召回或重建索引前）。不影响条目与历史。 */
    fun clearVectors(context: Context, assistantId: String) {
        val scope = requireAssistant(assistantId)
        try {
            database(context).delete(TABLE_VECTORS, "assistant_id = ?", arrayOf(scope))
        } catch (e: LocalMemoryException) {
            throw e
        } catch (e: Throwable) {
            throw storageError(e)
        }
    }

    // ---------------------------------------------------------------------
    // 内部：查询 / 映射 / 错误
    // ---------------------------------------------------------------------

    private fun queryEntry(db: SQLiteDatabase, assistantId: String, id: String): LocalMemoryEntry? =
        db.rawQuery(
            "SELECT * FROM $TABLE_ENTRIES WHERE assistant_id = ? AND id = ? LIMIT 1",
            arrayOf(assistantId, id),
        ).use { c -> if (c.moveToFirst()) c.toEntry() else null }

    private fun queryRevision(db: SQLiteDatabase, assistantId: String, memoryId: String, version: Int): LocalMemoryRevision? =
        db.rawQuery(
            "SELECT * FROM $TABLE_REVISIONS WHERE assistant_id = ? AND memory_id = ? AND version = ? ORDER BY id DESC LIMIT 1",
            arrayOf(assistantId, memoryId, version.toString()),
        ).use { c -> if (c.moveToFirst()) c.toRevision() else null }

    private fun queryRevisionBefore(db: SQLiteDatabase, assistantId: String, memoryId: String, version: Int): LocalMemoryRevision? =
        db.rawQuery(
            "SELECT * FROM $TABLE_REVISIONS WHERE assistant_id = ? AND memory_id = ? AND version < ? AND status != 'deleted' " +
                "ORDER BY version DESC, id DESC LIMIT 1",
            arrayOf(assistantId, memoryId, version.toString()),
        ).use { c -> if (c.moveToFirst()) c.toRevision() else null }

    private fun queryLatestLiveRevision(db: SQLiteDatabase, assistantId: String, memoryId: String): LocalMemoryRevision? =
        db.rawQuery(
            "SELECT * FROM $TABLE_REVISIONS WHERE assistant_id = ? AND memory_id = ? AND status != 'deleted' " +
                "ORDER BY version DESC, id DESC LIMIT 1",
            arrayOf(assistantId, memoryId),
        ).use { c -> if (c.moveToFirst()) c.toRevision() else null }

    private fun insertRevision(db: SQLiteDatabase, entry: LocalMemoryEntry, action: String, actor: String, createdAt: Long) {
        val cv = ContentValues().apply {
            put("memory_id", entry.id)
            put("assistant_id", entry.assistantId)
            put("version", entry.version)
            put("action", action)
            put("content", entry.content)
            put("summary", entry.summary)
            put("tags", encodeTags(entry.tags))
            put("pinned", if (entry.pinned) 1 else 0)
            put("important", if (entry.important) 1 else 0)
            put("status", entry.status.wire)
            put("source", entry.source)
            if (entry.sourceConversationId == null) putNull("source_conversation_id") else put("source_conversation_id", entry.sourceConversationId)
            put("is_private", if (entry.isPrivate) 1 else 0)
            if (entry.restoredFromVersion == null) putNull("restored_from_version") else put("restored_from_version", entry.restoredFromVersion)
            put("actor", actor)
            put("created_at", createdAt)
        }
        val rowId = db.insertOrThrow(TABLE_REVISIONS, null, cv)
        if (rowId < 0) throw LocalMemoryException(LocalMemoryError.STORAGE_ERROR, "本机记忆历史写入失败")
    }

    private fun entryValues(e: LocalMemoryEntry): ContentValues = ContentValues().apply {
        put("id", e.id)
        put("assistant_id", e.assistantId)
        put("content", e.content)
        put("summary", e.summary)
        put("tags", encodeTags(e.tags))
        put("pinned", if (e.pinned) 1 else 0)
        put("important", if (e.important) 1 else 0)
        put("version", e.version)
        put("status", e.status.wire)
        put("source", e.source)
        put("created_at", e.createdAt)
        put("updated_at", e.updatedAt)
        put("pinned_at", e.pinnedAt)
        put("hit_count", e.hitCount)
        put("last_hit_at", e.lastHitAt)
        if (e.deletedAt == null) putNull("deleted_at") else put("deleted_at", e.deletedAt)
        if (e.sourceConversationId == null) putNull("source_conversation_id") else put("source_conversation_id", e.sourceConversationId)
        put("is_private", if (e.isPrivate) 1 else 0)
        if (e.restoredFromVersion == null) putNull("restored_from_version") else put("restored_from_version", e.restoredFromVersion)
    }

    private fun Cursor.toEntry(): LocalMemoryEntry = LocalMemoryEntry(
        id = getString(getColumnIndexOrThrow("id")),
        assistantId = getString(getColumnIndexOrThrow("assistant_id")),
        content = getString(getColumnIndexOrThrow("content")),
        summary = getString(getColumnIndexOrThrow("summary")),
        tags = decodeTags(getString(getColumnIndexOrThrow("tags"))),
        pinned = getInt(getColumnIndexOrThrow("pinned")) != 0,
        important = getInt(getColumnIndexOrThrow("important")) != 0,
        version = getInt(getColumnIndexOrThrow("version")),
        status = LocalMemoryStatus.fromWire(getString(getColumnIndexOrThrow("status"))) ?: LocalMemoryStatus.ACTIVE,
        source = getString(getColumnIndexOrThrow("source")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
        pinnedAt = getLong(getColumnIndexOrThrow("pinned_at")),
        hitCount = getInt(getColumnIndexOrThrow("hit_count")),
        lastHitAt = getLong(getColumnIndexOrThrow("last_hit_at")),
        deletedAt = getLongOrNull("deleted_at"),
        sourceConversationId = getStringOrNull("source_conversation_id"),
        isPrivate = getInt(getColumnIndexOrThrow("is_private")) != 0,
        restoredFromVersion = getIntOrNull("restored_from_version"),
    )

    private fun Cursor.toRevision(): LocalMemoryRevision = LocalMemoryRevision(
        memoryId = getString(getColumnIndexOrThrow("memory_id")),
        assistantId = getString(getColumnIndexOrThrow("assistant_id")),
        version = getInt(getColumnIndexOrThrow("version")),
        action = getString(getColumnIndexOrThrow("action")),
        content = getString(getColumnIndexOrThrow("content")),
        summary = getString(getColumnIndexOrThrow("summary")),
        tags = decodeTags(getString(getColumnIndexOrThrow("tags"))),
        pinned = getInt(getColumnIndexOrThrow("pinned")) != 0,
        important = getInt(getColumnIndexOrThrow("important")) != 0,
        status = LocalMemoryStatus.fromWire(getString(getColumnIndexOrThrow("status"))) ?: LocalMemoryStatus.ACTIVE,
        source = getString(getColumnIndexOrThrow("source")),
        sourceConversationId = getStringOrNull("source_conversation_id"),
        isPrivate = getInt(getColumnIndexOrThrow("is_private")) != 0,
        restoredFromVersion = getIntOrNull("restored_from_version"),
        actor = getString(getColumnIndexOrThrow("actor")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
    )

    private fun Cursor.getStringOrNull(name: String): String? {
        val idx = getColumnIndexOrThrow(name)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun Cursor.getLongOrNull(name: String): Long? {
        val idx = getColumnIndexOrThrow(name)
        return if (isNull(idx)) null else getLong(idx)
    }

    private fun Cursor.getIntOrNull(name: String): Int? {
        val idx = getColumnIndexOrThrow(name)
        return if (isNull(idx)) null else getInt(idx)
    }

    private fun encodeTags(tags: List<String>): String =
        runCatching { json.encodeToString(tagsSerializer, tags) }.getOrDefault("[]")

    private fun decodeTags(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(tagsSerializer, raw) }.getOrDefault(emptyList())
    }

    private fun encodeFloats(values: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(values)
        return buffer.array()
    }

    private fun decodeFloats(bytes: ByteArray): FloatArray? {
        if (bytes.isEmpty() || bytes.size % 4 != 0) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(bytes.size / 4)
        buffer.asFloatBuffer().get(out)
        return out
    }

    private fun requireAssistant(assistantId: String?): String {
        val id = assistantId?.trim().orEmpty()
        if (id.isEmpty()) {
            throw LocalMemoryException(LocalMemoryError.ASSISTANT_SCOPE_REQUIRED, "未绑定当前助手，无法访问本机记忆")
        }
        return id
    }

    /** 当前助手仍有效的置顶条目数（软删的不占置顶名额）；[excludeId] 用于“本来就是置顶、只改内容”的场景。 */
    private fun pinnedCount(db: SQLiteDatabase, assistantId: String, excludeId: String?): Int {
        val sql = "SELECT COUNT(*) FROM $TABLE_ENTRIES WHERE assistant_id = ? AND pinned = 1 AND status != 'deleted'" +
            if (excludeId != null) " AND id != ?" else ""
        val args = if (excludeId != null) arrayOf(assistantId, excludeId) else arrayOf(assistantId)
        db.rawQuery(sql, args).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    /** 置顶容量检查：超过 [LocalMemoryLimits.PIN_LIMIT] 时拒绝，而不是让新置顶被注入规划静默跳过。 */
    private fun ensurePinCapacity(db: SQLiteDatabase, assistantId: String, excludeId: String?) {
        if (pinnedCount(db, assistantId, excludeId) >= LocalMemoryLimits.PIN_LIMIT) {
            throw LocalMemoryException(
                LocalMemoryError.INVALID_ARGUMENT,
                "置顶最多 ${LocalMemoryLimits.PIN_LIMIT} 条（注入预算限制）；请先取消一条置顶，或把重要但不必置顶的条目设为 important",
            )
        }
    }

    private fun notFound(): LocalMemoryException =
        LocalMemoryException(LocalMemoryError.NOT_FOUND, "找不到这条本机记忆（可能已删除，或不属于当前助手）")

    private fun conflict(currentVersion: Int): LocalMemoryException =
        LocalMemoryException(LocalMemoryError.CONFLICT, "条目已被修改（当前版本 v$currentVersion），请先 read 最新内容再操作")

    private fun storageError(e: Throwable): LocalMemoryException {
        Log.w(TAG, "local_memory.db operation failed", e)
        return LocalMemoryException(LocalMemoryError.STORAGE_ERROR, "本机记忆读写失败，请稍后重试")
    }
}
