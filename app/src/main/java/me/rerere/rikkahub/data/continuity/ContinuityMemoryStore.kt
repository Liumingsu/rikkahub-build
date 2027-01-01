package me.rerere.rikkahub.data.continuity

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Continuity 本机主库的读写入口（`continuity_memory.db`）。
 *
 * - 记忆只有三层：experience / deep / intimate。
 * - 所有写操作都在 SQLite 事务里完成，并同步维护关键词倒排索引
 *   （[ContinuityMemoryIndex.writeTerms]）；新写入立即可被检索。
 * - 语义向量由 [ContinuityMemoryIndexer] 异步补建；不可用时检索自动回退关键词。
 * - 每次新建/修改/归档/删除都会往 continuity_revisions 写一条快照（旧版本保留）。
 * - 所有查询都带 character 条件，禁止跨角色读写。
 */

// ---------------------------------------------------------------------------
// 结果类型
// ---------------------------------------------------------------------------

sealed class ContinuityMemoryUpdateResult {
    data class Updated(val entry: ContinuityMemoryEntry) : ContinuityMemoryUpdateResult()
    data class NotFound(val id: Long) : ContinuityMemoryUpdateResult()
    data class NotActive(val id: Long, val status: String) : ContinuityMemoryUpdateResult()
    data class NoChanges(val id: Long) : ContinuityMemoryUpdateResult()
    data class Invalid(val message: String) : ContinuityMemoryUpdateResult()
}

sealed class ContinuityMemoryStatusResult {
    data class Changed(val entry: ContinuityMemoryEntry) : ContinuityMemoryStatusResult()
    data class NotFound(val id: Long) : ContinuityMemoryStatusResult()
    data class NoChange(val entry: ContinuityMemoryEntry) : ContinuityMemoryStatusResult()
    data class InvalidState(val id: Long, val status: String) : ContinuityMemoryStatusResult()
}

sealed class ContinuityNoteUpdateResult {
    data class Updated(val entry: ContinuitySelfNoteEntry) : ContinuityNoteUpdateResult()
    data class NotFound(val id: Long) : ContinuityNoteUpdateResult()
    data class NotActive(val id: Long, val status: String) : ContinuityNoteUpdateResult()
    data class NoChanges(val id: Long) : ContinuityNoteUpdateResult()
    data class Invalid(val message: String) : ContinuityNoteUpdateResult()
}

sealed class ContinuityNoteDeleteResult {
    data class Deleted(val entry: ContinuitySelfNoteEntry, val remaining: Int) : ContinuityNoteDeleteResult()
    data class NotFound(val id: Long) : ContinuityNoteDeleteResult()
    data class NotActive(val id: Long, val status: String) : ContinuityNoteDeleteResult()
}

// ---------------------------------------------------------------------------
// Cursor / JSON 小工具（同包内共享）
// ---------------------------------------------------------------------------

private const val MEMORY_COLUMNS =
    "id, character, layer, content, summary, tags, happened_at, mood, status, pinned, important, " +
        "is_private, source, source_conversation_id, legacy_key, version, created_at, updated_at, archived_at, deleted_at"

private const val LETTER_COLUMNS =
    "id, character, content, stationery, flower, tags, pinned, important, is_read, status, version, " +
        "legacy_key, created_at, updated_at, read_at, deleted_at"

private const val NOTE_COLUMNS =
    "id, character, line, content, stimulus, cross_lines, tags, pinned, important, status, version, " +
        "legacy_key, created_at, updated_at, deleted_at"

private fun Cursor.textCol(name: String): String {
    val index = getColumnIndexOrThrow(name)
    return if (isNull(index)) "" else getString(index) ?: ""
}

private fun Cursor.optTextCol(name: String): String? {
    val index = getColumnIndexOrThrow(name)
    return if (isNull(index)) null else getString(index)
}

private fun Cursor.longCol(name: String): Long {
    val index = getColumnIndexOrThrow(name)
    return if (isNull(index)) 0L else getLong(index)
}

private fun Cursor.optLongCol(name: String): Long? {
    val index = getColumnIndexOrThrow(name)
    return if (isNull(index)) null else getLong(index)
}

private fun Cursor.intCol(name: String): Int {
    val index = getColumnIndexOrThrow(name)
    return if (isNull(index)) 0 else getInt(index)
}

private fun Cursor.boolCol(name: String): Boolean = intCol(name) != 0

internal fun parseContinuityStringList(raw: String?): List<String> {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return emptyList()
    return try {
        val array = JSONArray(value)
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optString(i, "").trim()
            if (item.isNotEmpty()) out.add(item)
        }
        out
    } catch (_: Throwable) {
        value.split(',', '，', '、', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }
}

internal fun continuityTagsToJson(tags: List<String>): String {
    val array = JSONArray()
    for (tag in tags) array.put(tag)
    return array.toString()
}

// ---------------------------------------------------------------------------
// 行读取
// ---------------------------------------------------------------------------

private fun readMemoryRow(cursor: Cursor): ContinuityMemoryEntry = ContinuityMemoryEntry(
    id = cursor.longCol("id"),
    character = cursor.textCol("character"),
    layer = ContinuityMemoryLayer.fromWireOrDefault(cursor.textCol("layer")),
    content = cursor.textCol("content"),
    summary = cursor.textCol("summary"),
    tags = parseContinuityStringList(cursor.textCol("tags")),
    happenedAt = cursor.textCol("happened_at"),
    mood = cursor.textCol("mood"),
    status = cursor.textCol("status").ifBlank { ContinuityStatus.ACTIVE },
    pinned = cursor.boolCol("pinned"),
    important = cursor.boolCol("important"),
    isPrivate = cursor.boolCol("is_private"),
    source = cursor.textCol("source"),
    sourceConversationId = cursor.optTextCol("source_conversation_id"),
    legacyKey = cursor.optTextCol("legacy_key"),
    version = cursor.intCol("version").coerceAtLeast(1),
    createdAt = cursor.longCol("created_at"),
    updatedAt = cursor.longCol("updated_at"),
    archivedAt = cursor.optLongCol("archived_at"),
    deletedAt = cursor.optLongCol("deleted_at"),
)

private fun readLetterRow(cursor: Cursor): ContinuityLetterEntry = ContinuityLetterEntry(
    id = cursor.longCol("id"),
    character = cursor.textCol("character"),
    content = cursor.textCol("content"),
    stationery = cursor.textCol("stationery"),
    flower = cursor.textCol("flower"),
    tags = parseContinuityStringList(cursor.textCol("tags")),
    pinned = cursor.boolCol("pinned"),
    important = cursor.boolCol("important"),
    isRead = cursor.boolCol("is_read"),
    status = cursor.textCol("status").ifBlank { ContinuityStatus.ACTIVE },
    version = cursor.intCol("version").coerceAtLeast(1),
    legacyKey = cursor.optTextCol("legacy_key"),
    createdAt = cursor.longCol("created_at"),
    updatedAt = cursor.longCol("updated_at"),
    readAt = cursor.optLongCol("read_at"),
    deletedAt = cursor.optLongCol("deleted_at"),
)

private fun readNoteRow(cursor: Cursor): ContinuitySelfNoteEntry {
    val crossLines = parseContinuityStringList(cursor.textCol("cross_lines"))
        .mapNotNull { ContinuitySelfNoteLine.fromWire(it) }
        .distinct()
    return ContinuitySelfNoteEntry(
        id = cursor.longCol("id"),
        character = cursor.textCol("character"),
        line = ContinuitySelfNoteLine.fromWireOrDefault(cursor.textCol("line")),
        content = cursor.textCol("content"),
        stimulus = cursor.textCol("stimulus"),
        crossLines = crossLines,
        tags = parseContinuityStringList(cursor.textCol("tags")),
        pinned = cursor.boolCol("pinned"),
        important = cursor.boolCol("important"),
        status = cursor.textCol("status").ifBlank { ContinuityStatus.ACTIVE },
        version = cursor.intCol("version").coerceAtLeast(1),
        legacyKey = cursor.optTextCol("legacy_key"),
        createdAt = cursor.longCol("created_at"),
        updatedAt = cursor.longCol("updated_at"),
        deletedAt = cursor.optLongCol("deleted_at"),
    )
}

// ---------------------------------------------------------------------------
// 快照（修订留痕）
// ---------------------------------------------------------------------------

private fun memorySnapshot(entry: ContinuityMemoryEntry): JSONObject = JSONObject().apply {
    put("id", entry.id)
    put("character", entry.character)
    put("layer", entry.layer.wire)
    put("content", entry.content)
    put("summary", entry.summary)
    put("tags", JSONArray(entry.tags))
    put("happened_at", entry.happenedAt)
    put("mood", entry.mood)
    put("status", entry.status)
    put("pinned", entry.pinned)
    put("important", entry.important)
    put("is_private", entry.isPrivate)
    put("legacy_key", entry.legacyKey ?: "")
    put("version", entry.version)
    put("created_at", entry.createdAt)
    put("updated_at", entry.updatedAt)
}

private fun letterSnapshot(entry: ContinuityLetterEntry): JSONObject = JSONObject().apply {
    put("id", entry.id)
    put("character", entry.character)
    put("content", entry.content)
    put("stationery", entry.stationery)
    put("flower", entry.flower)
    put("tags", JSONArray(entry.tags))
    put("pinned", entry.pinned)
    put("important", entry.important)
    put("is_read", entry.isRead)
    put("status", entry.status)
    put("version", entry.version)
    put("legacy_key", entry.legacyKey ?: "")
    put("created_at", entry.createdAt)
    put("updated_at", entry.updatedAt)
}

private fun noteSnapshot(entry: ContinuitySelfNoteEntry): JSONObject = JSONObject().apply {
    put("id", entry.id)
    put("character", entry.character)
    put("line", entry.line.wire)
    put("content", entry.content)
    put("stimulus", entry.stimulus)
    put("cross_lines", JSONArray(entry.crossLines.map { it.wire }))
    put("tags", JSONArray(entry.tags))
    put("status", entry.status)
    put("version", entry.version)
    put("legacy_key", entry.legacyKey ?: "")
    put("created_at", entry.createdAt)
    put("updated_at", entry.updatedAt)
}

private fun writeRevision(
    db: SQLiteDatabase,
    character: String,
    entityType: String,
    entityId: Long,
    action: String,
    snapshot: JSONObject,
    actor: String,
) {
    val values = ContentValues().apply {
        put("character", character)
        put("entity_type", entityType)
        put("entity_id", entityId)
        put("action", action)
        put("snapshot", snapshot.toString())
        put("actor", actor)
        put("created_at", System.currentTimeMillis())
    }
    db.insert("continuity_revisions", null, values)
}

// ---------------------------------------------------------------------------
// Store
// ---------------------------------------------------------------------------

object ContinuityMemoryStore {
    const val ENTITY_MEMORY = "memory"
    const val ENTITY_LETTER = "letter"
    const val ENTITY_SELF_NOTE = "self_note"

    const val SOURCE_TOOL = "continuity_tool"
    const val SOURCE_MIGRATION = "legacy_migration"
    const val ACTOR_MODEL = "model"

    // -----------------------------------------------------------------------
    // 内部同步实现（迁移可在同一事务里直接调用，避免跨线程事务）
    // -----------------------------------------------------------------------

    internal fun listMemoryRows(
        db: SQLiteDatabase,
        character: String,
        statuses: List<String>? = null,
        includePrivate: Boolean = true,
        limit: Int? = null,
        orderBy: String = "updated_at DESC, id DESC",
    ): List<ContinuityMemoryEntry> {
        val where = StringBuilder("character = ?")
        val args = ArrayList<String>()
        args.add(character)
        if (statuses != null) {
            if (statuses.isEmpty()) return emptyList()
            where.append(" AND status IN (").append(statuses.joinToString(",") { "?" }).append(")")
            args.addAll(statuses)
        }
        if (!includePrivate) where.append(" AND is_private = 0")
        var sql = "SELECT $MEMORY_COLUMNS FROM continuity_memory WHERE $where ORDER BY $orderBy"
        if (limit != null && limit > 0) sql += " LIMIT ${limit.coerceAtMost(2000)}"
        val out = ArrayList<ContinuityMemoryEntry>()
        db.rawQuery(sql, args.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) out.add(readMemoryRow(cursor))
        }
        return out
    }

    internal fun findMemoryRow(db: SQLiteDatabase, character: String, id: Long): ContinuityMemoryEntry? {
        var row: ContinuityMemoryEntry? = null
        db.rawQuery(
            "SELECT $MEMORY_COLUMNS FROM continuity_memory WHERE id = ? AND character = ? LIMIT 1",
            arrayOf(id.toString(), character)
        ).use { cursor ->
            if (cursor.moveToFirst()) row = readMemoryRow(cursor)
        }
        return row
    }

    internal fun createMemorySync(
        db: SQLiteDatabase,
        character: String,
        content: String,
        layer: ContinuityMemoryLayer = ContinuityMemoryLayer.EXPERIENCE,
        tags: List<String> = emptyList(),
        happenedAt: String = "",
        mood: String = "",
        summary: String = "",
        pinned: Boolean = false,
        important: Boolean = false,
        isPrivate: Boolean = false,
        source: String = SOURCE_TOOL,
        conversationId: String? = null,
        legacyKey: String? = null,
        version: Int = 1,
        status: String = ContinuityStatus.ACTIVE,
        createdAt: Long? = null,
        updatedAt: Long? = null,
        archivedAt: Long? = null,
        deletedAt: Long? = null,
        actor: String = ACTOR_MODEL,
    ): Long {
        val ch = character.trim()
        val rawContent = ContinuityMemoryText.normalizeContent(content)
        if (ch.isEmpty() || rawContent.isEmpty()) return -1L
        val body = ContinuityMemoryText.takeCodePoints(
            rawContent, ContinuityMemoryText.MAX_CONTENT_CODEPOINTS, "…"
        )
        val now = System.currentTimeMillis()
        val created = (createdAt ?: now).let { if (it > 0L) it else now }
        val updated = (updatedAt ?: created).let { if (it > 0L) it else created }
        val cleanTags = ContinuityMemoryText.normalizeTags(tags)
        val cleanSummary = if (summary.isNotBlank()) {
            ContinuityMemoryText.takeCodePoints(ContinuityMemoryText.collapseWhitespace(summary), 240)
        } else {
            ContinuityMemoryText.deriveSummary(body)
        }
        val cleanHappenedAt = ContinuityMemoryText.takeCodePoints(happenedAt.trim(), 40)
        val cleanMood = ContinuityMemoryText.takeCodePoints(mood.trim(), ContinuityMemoryText.MAX_MOOD_CODEPOINTS)
        val safeVersion = version.coerceAtLeast(1)
        var id = -1L
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("character", ch)
                put("layer", layer.wire)
                put("content", body)
                put("summary", cleanSummary)
                put("tags", continuityTagsToJson(cleanTags))
                put("happened_at", cleanHappenedAt)
                put("mood", cleanMood)
                put("status", status)
                put("pinned", if (pinned) 1 else 0)
                put("important", if (important) 1 else 0)
                put("is_private", if (isPrivate) 1 else 0)
                put("source", source)
                if (conversationId != null) put("source_conversation_id", conversationId)
                if (legacyKey != null) put("legacy_key", legacyKey)
                put("version", safeVersion)
                put("created_at", created)
                put("updated_at", updated)
                if (archivedAt != null) put("archived_at", archivedAt)
                if (deletedAt != null) put("deleted_at", deletedAt)
            }
            id = db.insertOrThrow("continuity_memory", null, values)
            ContinuityMemoryIndex.writeTerms(db, id, body, cleanTags)
            val row = findMemoryRow(db, ch, id)
            if (row != null) writeRevision(db, ch, ENTITY_MEMORY, id, "created", memorySnapshot(row), actor)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return id
    }

    internal fun updateMemorySync(
        db: SQLiteDatabase,
        character: String,
        id: Long,
        content: String? = null,
        layer: ContinuityMemoryLayer? = null,
        tags: List<String>? = null,
        happenedAt: String? = null,
        mood: String? = null,
        actor: String = ACTOR_MODEL,
    ): ContinuityMemoryUpdateResult {
        val ch = character.trim()
        if (ch.isEmpty() || id <= 0L) return ContinuityMemoryUpdateResult.NotFound(id)
        var result: ContinuityMemoryUpdateResult = ContinuityMemoryUpdateResult.NotFound(id)
        var updated: ContinuityMemoryEntry? = null
        db.beginTransaction()
        try {
            val existing = findMemoryRow(db, ch, id)
            if (existing == null) {
                result = ContinuityMemoryUpdateResult.NotFound(id)
            } else if (existing.status != ContinuityStatus.ACTIVE) {
                result = ContinuityMemoryUpdateResult.NotActive(id, existing.status)
            } else if (content == null && layer == null && tags == null && happenedAt == null && mood == null) {
                result = ContinuityMemoryUpdateResult.NoChanges(id)
            } else {
                val rawContent = content?.let { ContinuityMemoryText.normalizeContent(it) }
                if (content != null && rawContent.isNullOrEmpty()) {
                    result = ContinuityMemoryUpdateResult.Invalid("content 不能为空")
                } else {
                    val newContent = if (rawContent != null) {
                        ContinuityMemoryText.takeCodePoints(
                            rawContent, ContinuityMemoryText.MAX_CONTENT_CODEPOINTS, "…"
                        )
                    } else {
                        existing.content
                    }
                    val newLayer = layer ?: existing.layer
                    val newTags = tags?.let { ContinuityMemoryText.normalizeTags(it) } ?: existing.tags
                    val newHappenedAt = happenedAt?.let {
                        ContinuityMemoryText.takeCodePoints(it.trim(), 40)
                    } ?: existing.happenedAt
                    val newMood = mood?.let {
                        ContinuityMemoryText.takeCodePoints(it.trim(), ContinuityMemoryText.MAX_MOOD_CODEPOINTS)
                    } ?: existing.mood
                    val wasAutoSummary = existing.summary == ContinuityMemoryText.deriveSummary(existing.content)
                    val newSummary = if (content != null && wasAutoSummary) {
                        ContinuityMemoryText.deriveSummary(newContent)
                    } else {
                        existing.summary
                    }
                    val now = System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("content", newContent)
                        put("layer", newLayer.wire)
                        put("tags", continuityTagsToJson(newTags))
                        put("happened_at", newHappenedAt)
                        put("mood", newMood)
                        put("summary", newSummary)
                        put("version", existing.version + 1)
                        put("updated_at", now)
                    }
                    db.update(
                        "continuity_memory", values, "id = ? AND character = ?",
                        arrayOf(id.toString(), ch)
                    )
                    ContinuityMemoryIndex.writeTerms(db, id, newContent, newTags)
                    val row = findMemoryRow(db, ch, id)
                    if (row != null) {
                        writeRevision(db, ch, ENTITY_MEMORY, id, "updated", memorySnapshot(row), actor)
                        updated = row
                        result = ContinuityMemoryUpdateResult.Updated(row)
                    } else {
                        result = ContinuityMemoryUpdateResult.NotFound(id)
                    }
                }
            }
            if (updated != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return result
    }

    internal fun changeMemoryStatusSync(
        db: SQLiteDatabase,
        character: String,
        id: Long,
        targetStatus: String,
        actor: String = ACTOR_MODEL,
    ): ContinuityMemoryStatusResult {
        val ch = character.trim()
        if (ch.isEmpty() || id <= 0L) return ContinuityMemoryStatusResult.NotFound(id)
        if (targetStatus != ContinuityStatus.ARCHIVED && targetStatus != ContinuityStatus.DELETED) {
            return ContinuityMemoryStatusResult.InvalidState(id, targetStatus)
        }
        var result: ContinuityMemoryStatusResult = ContinuityMemoryStatusResult.NotFound(id)
        var changed: ContinuityMemoryEntry? = null
        db.beginTransaction()
        try {
            val existing = findMemoryRow(db, ch, id)
            if (existing == null) {
                result = ContinuityMemoryStatusResult.NotFound(id)
            } else if (existing.status == targetStatus) {
                result = ContinuityMemoryStatusResult.NoChange(existing)
            } else if (existing.status == ContinuityStatus.DELETED) {
                // 已删除的条目不允许再改状态；删除本身是软删，数据仍在。
                result = ContinuityMemoryStatusResult.InvalidState(id, existing.status)
            } else {
                val now = System.currentTimeMillis()
                val values = ContentValues().apply {
                    put("status", targetStatus)
                    put("version", existing.version + 1)
                    put("updated_at", now)
                    if (targetStatus == ContinuityStatus.ARCHIVED) put("archived_at", now)
                    if (targetStatus == ContinuityStatus.DELETED) put("deleted_at", now)
                }
                db.update(
                    "continuity_memory", values, "id = ? AND character = ?",
                    arrayOf(id.toString(), ch)
                )
                val row = findMemoryRow(db, ch, id)
                if (row != null) {
                    val action = if (targetStatus == ContinuityStatus.ARCHIVED) "archived" else "deleted"
                    writeRevision(db, ch, ENTITY_MEMORY, id, action, memorySnapshot(row), actor)
                    changed = row
                    result = ContinuityMemoryStatusResult.Changed(row)
                } else {
                    result = ContinuityMemoryStatusResult.NotFound(id)
                }
            }
            if (changed != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return result
    }

    internal fun createLetterSync(
        db: SQLiteDatabase,
        character: String,
        content: String,
        stationery: String = "",
        flower: String = "",
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        isRead: Boolean = false,
        legacyKey: String? = null,
        version: Int = 1,
        status: String = ContinuityStatus.ACTIVE,
        createdAt: Long? = null,
        updatedAt: Long? = null,
        readAt: Long? = null,
        deletedAt: Long? = null,
        actor: String = ACTOR_MODEL,
    ): Long {
        val ch = character.trim()
        val rawContent = ContinuityMemoryText.normalizeContent(content)
        if (ch.isEmpty() || rawContent.isEmpty()) return -1L
        val body = ContinuityMemoryText.takeCodePoints(
            rawContent, ContinuityMemoryText.MAX_LETTER_CODEPOINTS, "…"
        )
        val now = System.currentTimeMillis()
        val created = (createdAt ?: now).let { if (it > 0L) it else now }
        val updated = (updatedAt ?: created).let { if (it > 0L) it else created }
        val cleanTags = ContinuityMemoryText.normalizeTags(tags)
        val cleanStationery = ContinuityMemoryText.takeCodePoints(
            ContinuityMemoryText.collapseWhitespace(stationery), ContinuityMemoryText.MAX_META_CODEPOINTS
        )
        val cleanFlower = ContinuityMemoryText.takeCodePoints(
            ContinuityMemoryText.collapseWhitespace(flower), ContinuityMemoryText.MAX_META_CODEPOINTS
        )
        val safeVersion = version.coerceAtLeast(1)
        var id = -1L
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("character", ch)
                put("content", body)
                put("stationery", cleanStationery)
                put("flower", cleanFlower)
                put("tags", continuityTagsToJson(cleanTags))
                put("pinned", if (pinned) 1 else 0)
                put("important", if (important) 1 else 0)
                put("is_read", if (isRead) 1 else 0)
                put("status", status)
                put("version", safeVersion)
                if (legacyKey != null) put("legacy_key", legacyKey)
                put("created_at", created)
                put("updated_at", updated)
                if (readAt != null) put("read_at", readAt)
                if (deletedAt != null) put("deleted_at", deletedAt)
            }
            id = db.insertOrThrow("continuity_letters", null, values)
            val row = findLetterRow(db, ch, id)
            if (row != null) writeRevision(db, ch, ENTITY_LETTER, id, "created", letterSnapshot(row), actor)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return id
    }

    internal fun findLetterRow(db: SQLiteDatabase, character: String, id: Long): ContinuityLetterEntry? {
        var row: ContinuityLetterEntry? = null
        db.rawQuery(
            "SELECT $LETTER_COLUMNS FROM continuity_letters WHERE id = ? AND character = ? LIMIT 1",
            arrayOf(id.toString(), character)
        ).use { cursor ->
            if (cursor.moveToFirst()) row = readLetterRow(cursor)
        }
        return row
    }

    internal fun createSelfNoteSync(
        db: SQLiteDatabase,
        character: String,
        line: ContinuitySelfNoteLine,
        content: String,
        stimulus: String = "",
        crossLines: List<ContinuitySelfNoteLine> = emptyList(),
        tags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        legacyKey: String? = null,
        version: Int = 1,
        status: String = ContinuityStatus.ACTIVE,
        createdAt: Long? = null,
        updatedAt: Long? = null,
        deletedAt: Long? = null,
        actor: String = ACTOR_MODEL,
    ): Long {
        val ch = character.trim()
        val rawContent = ContinuityMemoryText.normalizeContent(content)
        if (ch.isEmpty() || rawContent.isEmpty()) return -1L
        val body = ContinuityMemoryText.takeCodePoints(
            rawContent, ContinuityMemoryText.MAX_NOTE_CODEPOINTS, "…"
        )
        val now = System.currentTimeMillis()
        val created = (createdAt ?: now).let { if (it > 0L) it else now }
        val updated = (updatedAt ?: created).let { if (it > 0L) it else created }
        val cleanTags = ContinuityMemoryText.normalizeTags(tags)
        val cleanStimulus = ContinuityMemoryText.takeCodePoints(
            ContinuityMemoryText.collapseWhitespace(stimulus), ContinuityMemoryText.MAX_STIMULUS_CODEPOINTS
        )
        val cleanCross = crossLines.distinct().map { it.wire }
        val safeVersion = version.coerceAtLeast(1)
        var id = -1L
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("character", ch)
                put("line", line.wire)
                put("content", body)
                put("stimulus", cleanStimulus)
                put("cross_lines", continuityTagsToJson(cleanCross))
                put("tags", continuityTagsToJson(cleanTags))
                put("pinned", if (pinned) 1 else 0)
                put("important", if (important) 1 else 0)
                put("status", status)
                put("version", safeVersion)
                if (legacyKey != null) put("legacy_key", legacyKey)
                put("created_at", created)
                put("updated_at", updated)
                if (deletedAt != null) put("deleted_at", deletedAt)
            }
            id = db.insertOrThrow("continuity_self_notes", null, values)
            val row = findSelfNoteRow(db, ch, id)
            if (row != null) writeRevision(db, ch, ENTITY_SELF_NOTE, id, "created", noteSnapshot(row), actor)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return id
    }

    internal fun findSelfNoteRow(db: SQLiteDatabase, character: String, id: Long): ContinuitySelfNoteEntry? {
        var row: ContinuitySelfNoteEntry? = null
        db.rawQuery(
            "SELECT $NOTE_COLUMNS FROM continuity_self_notes WHERE id = ? AND character = ? LIMIT 1",
            arrayOf(id.toString(), character)
        ).use { cursor ->
            if (cursor.moveToFirst()) row = readNoteRow(cursor)
        }
        return row
    }

    internal fun updateSelfNoteSync(
        db: SQLiteDatabase,
        character: String,
        noteId: Long,
        content: String? = null,
        line: ContinuitySelfNoteLine? = null,
        stimulus: String? = null,
        crossLines: List<ContinuitySelfNoteLine>? = null,
        actor: String = ACTOR_MODEL,
    ): ContinuityNoteUpdateResult {
        val ch = character.trim()
        if (ch.isEmpty() || noteId <= 0L) return ContinuityNoteUpdateResult.NotFound(noteId)
        var result: ContinuityNoteUpdateResult = ContinuityNoteUpdateResult.NotFound(noteId)
        var updated: ContinuitySelfNoteEntry? = null
        db.beginTransaction()
        try {
            val existing = findSelfNoteRow(db, ch, noteId)
            if (existing == null) {
                result = ContinuityNoteUpdateResult.NotFound(noteId)
            } else if (existing.status != ContinuityStatus.ACTIVE) {
                result = ContinuityNoteUpdateResult.NotActive(noteId, existing.status)
            } else if (content == null && line == null && stimulus == null && crossLines == null) {
                result = ContinuityNoteUpdateResult.NoChanges(noteId)
            } else {
                val rawContent = content?.let { ContinuityMemoryText.normalizeContent(it) }
                if (content != null && rawContent.isNullOrEmpty()) {
                    result = ContinuityNoteUpdateResult.Invalid("content 不能为空")
                } else {
                    val newContent = if (rawContent != null) {
                        ContinuityMemoryText.takeCodePoints(
                            rawContent, ContinuityMemoryText.MAX_NOTE_CODEPOINTS, "…"
                        )
                    } else {
                        existing.content
                    }
                    val newLine = line ?: existing.line
                    val newStimulus = stimulus?.let {
                        ContinuityMemoryText.takeCodePoints(
                            ContinuityMemoryText.collapseWhitespace(it), ContinuityMemoryText.MAX_STIMULUS_CODEPOINTS
                        )
                    } ?: existing.stimulus
                    val newCross = crossLines?.distinct() ?: existing.crossLines
                    val now = System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("line", newLine.wire)
                        put("content", newContent)
                        put("stimulus", newStimulus)
                        put("cross_lines", continuityTagsToJson(newCross.map { it.wire }))
                        put("version", existing.version + 1)
                        put("updated_at", now)
                    }
                    db.update(
                        "continuity_self_notes", values, "id = ? AND character = ?",
                        arrayOf(noteId.toString(), ch)
                    )
                    val row = findSelfNoteRow(db, ch, noteId)
                    if (row != null) {
                        writeRevision(db, ch, ENTITY_SELF_NOTE, noteId, "updated", noteSnapshot(row), actor)
                        updated = row
                        result = ContinuityNoteUpdateResult.Updated(row)
                    } else {
                        result = ContinuityNoteUpdateResult.NotFound(noteId)
                    }
                }
            }
            if (updated != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return result
    }

    internal fun deleteSelfNoteSync(
        db: SQLiteDatabase,
        character: String,
        noteId: Long,
        actor: String = ACTOR_MODEL,
    ): ContinuityNoteDeleteResult {
        val ch = character.trim()
        if (ch.isEmpty() || noteId <= 0L) return ContinuityNoteDeleteResult.NotFound(noteId)
        var result: ContinuityNoteDeleteResult = ContinuityNoteDeleteResult.NotFound(noteId)
        var deleted: ContinuitySelfNoteEntry? = null
        var remaining = 0
        db.beginTransaction()
        try {
            val existing = findSelfNoteRow(db, ch, noteId)
            if (existing == null) {
                result = ContinuityNoteDeleteResult.NotFound(noteId)
            } else if (existing.status != ContinuityStatus.ACTIVE) {
                result = ContinuityNoteDeleteResult.NotActive(noteId, existing.status)
            } else {
                val now = System.currentTimeMillis()
                val values = ContentValues().apply {
                    put("status", ContinuityStatus.DELETED)
                    put("version", existing.version + 1)
                    put("updated_at", now)
                    put("deleted_at", now)
                }
                db.update(
                    "continuity_self_notes", values, "id = ? AND character = ?",
                    arrayOf(noteId.toString(), ch)
                )
                val row = findSelfNoteRow(db, ch, noteId)
                if (row != null) {
                    writeRevision(db, ch, ENTITY_SELF_NOTE, noteId, "deleted", noteSnapshot(row), actor)
                    deleted = row
                    remaining = countSelfNotesSync(db, ch)
                }
            }
            if (deleted != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val entry = deleted
        if (entry != null) {
            result = ContinuityNoteDeleteResult.Deleted(entry, remaining)
        }
        return result
    }

    internal fun countSelfNotesSync(db: SQLiteDatabase, character: String): Int {
        var count = 0
        db.rawQuery(
            "SELECT COUNT(*) FROM continuity_self_notes WHERE character = ? AND status = 'active'",
            arrayOf(character)
        ).use { cursor ->
            if (cursor.moveToFirst()) count = cursor.getInt(0)
        }
        return count
    }

    internal fun listSelfNoteRows(
        db: SQLiteDatabase,
        character: String,
        includeDeleted: Boolean = false,
    ): List<ContinuitySelfNoteEntry> {
        val where = if (includeDeleted) "character = ?" else "character = ? AND status = 'active'"
        val out = ArrayList<ContinuitySelfNoteEntry>()
        db.rawQuery(
            "SELECT $NOTE_COLUMNS FROM continuity_self_notes WHERE $where ORDER BY created_at ASC, id ASC",
            arrayOf(character)
        ).use { cursor ->
            while (cursor.moveToNext()) out.add(readNoteRow(cursor))
        }
        return out
    }

    internal fun listLetterRows(
        db: SQLiteDatabase,
        character: String,
        limit: Int,
        id: Long? = null,
        unreadOnly: Boolean = false,
        includeDeleted: Boolean = false,
    ): List<ContinuityLetterEntry> {
        val out = ArrayList<ContinuityLetterEntry>()
        if (id != null) {
            val deletedClause = if (includeDeleted) "" else " AND status != 'deleted'"
            db.rawQuery(
                "SELECT $LETTER_COLUMNS FROM continuity_letters WHERE id = ? AND character = ?$deletedClause LIMIT 1",
                arrayOf(id.toString(), character)
            ).use { cursor ->
                if (cursor.moveToFirst()) out.add(readLetterRow(cursor))
            }
            return out
        }
        val where = StringBuilder("character = ?")
        if (!includeDeleted) where.append(" AND status != 'deleted'")
        if (unreadOnly) where.append(" AND is_read = 0")
        db.rawQuery(
            "SELECT $LETTER_COLUMNS FROM continuity_letters WHERE $where " +
                "ORDER BY created_at DESC, id DESC LIMIT ?",
            arrayOf(character, limit.coerceIn(1, 100).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) out.add(readLetterRow(cursor))
        }
        return out
    }

    /** 迁移去重专用：取该 character 的全部信件（含已删除），不受分页上限影响。 */
    internal fun listAllLetterRows(
        db: SQLiteDatabase,
        character: String,
        includeDeleted: Boolean = true,
    ): List<ContinuityLetterEntry> {
        val where = if (includeDeleted) "character = ?" else "character = ? AND status != 'deleted'"
        val out = ArrayList<ContinuityLetterEntry>()
        db.rawQuery(
            "SELECT $LETTER_COLUMNS FROM continuity_letters WHERE $where ORDER BY created_at ASC, id ASC",
            arrayOf(character)
        ).use { cursor ->
            while (cursor.moveToNext()) out.add(readLetterRow(cursor))
        }
        return out
    }

    internal fun markLettersReadSync(db: SQLiteDatabase, character: String, ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        var changed = 0
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (id in ids) {
                val values = ContentValues().apply {
                    put("is_read", 1)
                    put("read_at", now)
                }
                changed += db.update(
                    "continuity_letters", values,
                    "id = ? AND character = ? AND is_read = 0",
                    arrayOf(id.toString(), character)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return changed
    }

    // -----------------------------------------------------------------------
    // 迁移合并：把旧库/旧镜像里同一条目的标签与置顶/重要等元数据并进现有行
    // -----------------------------------------------------------------------

    internal fun mergeMemoryMetadataSync(
        db: SQLiteDatabase,
        character: String,
        id: Long,
        extraTags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        upgradeLayer: ContinuityMemoryLayer? = null,
        actor: String = SOURCE_MIGRATION,
    ): ContinuityMemoryEntry? {
        val ch = character.trim()
        var merged: ContinuityMemoryEntry? = null
        db.beginTransaction()
        try {
            val existing = findMemoryRow(db, ch, id)
            if (existing != null) {
                val newTags = ContinuityMemoryText.normalizeTags(existing.tags + extraTags)
                val newPinned = existing.pinned || pinned
                val newImportant = existing.important || important
                val newLayer = upgradeLayer ?: existing.layer
                if (newTags == existing.tags && newPinned == existing.pinned &&
                    newImportant == existing.important && newLayer == existing.layer
                ) {
                    merged = existing
                } else {
                    val now = System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("layer", newLayer.wire)
                        put("tags", continuityTagsToJson(newTags))
                        put("pinned", if (newPinned) 1 else 0)
                        put("important", if (newImportant) 1 else 0)
                        put("version", existing.version + 1)
                        put("updated_at", now)
                    }
                    db.update(
                        "continuity_memory", values, "id = ? AND character = ?",
                        arrayOf(id.toString(), ch)
                    )
                    ContinuityMemoryIndex.writeTerms(db, id, existing.content, newTags)
                    val row = findMemoryRow(db, ch, id)
                    if (row != null) {
                        writeRevision(db, ch, ENTITY_MEMORY, id, "migrated_merged", memorySnapshot(row), actor)
                        merged = row
                    }
                }
            }
            if (merged != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return merged
    }

    internal fun mergeLetterMetadataSync(
        db: SQLiteDatabase,
        character: String,
        id: Long,
        extraTags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        isRead: Boolean = false,
        actor: String = SOURCE_MIGRATION,
    ): ContinuityLetterEntry? {
        val ch = character.trim()
        var merged: ContinuityLetterEntry? = null
        db.beginTransaction()
        try {
            val existing = findLetterRow(db, ch, id)
            if (existing != null) {
                val newTags = ContinuityMemoryText.normalizeTags(existing.tags + extraTags)
                val newPinned = existing.pinned || pinned
                val newImportant = existing.important || important
                val newRead = existing.isRead || isRead
                if (newTags == existing.tags && newPinned == existing.pinned &&
                    newImportant == existing.important && newRead == existing.isRead
                ) {
                    merged = existing
                } else {
                    val now = System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("tags", continuityTagsToJson(newTags))
                        put("pinned", if (newPinned) 1 else 0)
                        put("important", if (newImportant) 1 else 0)
                        if (newRead && !existing.isRead) {
                            put("is_read", 1)
                            put("read_at", existing.readAt ?: now)
                        }
                        put("version", existing.version + 1)
                        put("updated_at", now)
                    }
                    db.update(
                        "continuity_letters", values, "id = ? AND character = ?",
                        arrayOf(id.toString(), ch)
                    )
                    val row = findLetterRow(db, ch, id)
                    if (row != null) {
                        writeRevision(db, ch, ENTITY_LETTER, id, "migrated_merged", letterSnapshot(row), actor)
                        merged = row
                    }
                }
            }
            if (merged != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return merged
    }

    internal fun mergeSelfNoteMetadataSync(
        db: SQLiteDatabase,
        character: String,
        id: Long,
        extraTags: List<String> = emptyList(),
        pinned: Boolean = false,
        important: Boolean = false,
        upgradeLine: ContinuitySelfNoteLine? = null,
        actor: String = SOURCE_MIGRATION,
    ): ContinuitySelfNoteEntry? {
        val ch = character.trim()
        var merged: ContinuitySelfNoteEntry? = null
        db.beginTransaction()
        try {
            val existing = findSelfNoteRow(db, ch, id)
            if (existing != null) {
                val newTags = ContinuityMemoryText.normalizeTags(existing.tags + extraTags)
                val newPinned = existing.pinned || pinned
                val newImportant = existing.important || important
                val newLine = upgradeLine ?: existing.line
                if (newTags == existing.tags && newPinned == existing.pinned &&
                    newImportant == existing.important && newLine == existing.line
                ) {
                    merged = existing
                } else {
                    val now = System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("line", newLine.wire)
                        put("tags", continuityTagsToJson(newTags))
                        put("pinned", if (newPinned) 1 else 0)
                        put("important", if (newImportant) 1 else 0)
                        put("version", existing.version + 1)
                        put("updated_at", now)
                    }
                    db.update(
                        "continuity_self_notes", values, "id = ? AND character = ?",
                        arrayOf(id.toString(), ch)
                    )
                    val row = findSelfNoteRow(db, ch, id)
                    if (row != null) {
                        writeRevision(db, ch, ENTITY_SELF_NOTE, id, "migrated_merged", noteSnapshot(row), actor)
                        merged = row
                    }
                }
            }
            if (merged != null) db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return merged
    }

    // -----------------------------------------------------------------------
    // 公开 API（挂起，IO 线程执行）
    // -----------------------------------------------------------------------

    suspend fun createMemory(
        context: Context,
        character: String,
        content: String,
        layer: ContinuityMemoryLayer = ContinuityMemoryLayer.EXPERIENCE,
        tags: List<String> = emptyList(),
        happenedAt: String = "",
        mood: String = "",
        summary: String = "",
        pinned: Boolean = false,
        important: Boolean = false,
        isPrivate: Boolean = false,
        source: String = SOURCE_TOOL,
        conversationId: String? = null,
        scheduleSemanticIndex: Boolean = true,
    ): Long {
        val ch = character.trim()
        val id = withContext(Dispatchers.IO) {
            val db = ContinuityMemoryDatabase.helper(context).writableDatabase
            createMemorySync(
                db = db,
                character = ch,
                content = content,
                layer = layer,
                tags = tags,
                happenedAt = happenedAt,
                mood = mood,
                summary = summary,
                pinned = pinned,
                important = important,
                isPrivate = isPrivate,
                source = source,
                conversationId = conversationId,
                actor = ACTOR_MODEL,
            )
        }
        if (id > 0L && scheduleSemanticIndex) ContinuityMemoryIndexer.schedule(context, ch)
        return id
    }

    suspend fun updateMemory(
        context: Context,
        character: String,
        id: Long,
        content: String? = null,
        layer: ContinuityMemoryLayer? = null,
        tags: List<String>? = null,
        happenedAt: String? = null,
        mood: String? = null,
        actor: String = ACTOR_MODEL,
        scheduleSemanticIndex: Boolean = true,
    ): ContinuityMemoryUpdateResult {
        val ch = character.trim()
        val result = withContext(Dispatchers.IO) {
            val db = ContinuityMemoryDatabase.helper(context).writableDatabase
            updateMemorySync(
                db = db,
                character = ch,
                id = id,
                content = content,
                layer = layer,
                tags = tags,
                happenedAt = happenedAt,
                mood = mood,
                actor = actor,
            )
        }
        if (result is ContinuityMemoryUpdateResult.Updated && scheduleSemanticIndex) {
            ContinuityMemoryIndexer.schedule(context, ch)
        }
        return result
    }

    suspend fun changeMemoryStatus(
        context: Context,
        character: String,
        id: Long,
        targetStatus: String,
        actor: String = ACTOR_MODEL,
    ): ContinuityMemoryStatusResult {
        val ch = character.trim()
        return withContext(Dispatchers.IO) {
            val db = ContinuityMemoryDatabase.helper(context).writableDatabase
            changeMemoryStatusSync(db, ch, id, targetStatus, actor)
        }
    }

    suspend fun listMemories(
        context: Context,
        character: String,
        statuses: List<String>? = listOf(ContinuityStatus.ACTIVE),
        includePrivate: Boolean = true,
        limit: Int? = null,
    ): List<ContinuityMemoryEntry> = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).readableDatabase
        listMemoryRows(db, character.trim(), statuses, includePrivate, limit)
    }

    suspend fun getMemory(
        context: Context,
        character: String,
        id: Long,
    ): ContinuityMemoryEntry? = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).readableDatabase
        findMemoryRow(db, character.trim(), id)
    }

    suspend fun createLetter(
        context: Context,
        character: String,
        content: String,
        stationery: String = "",
        flower: String = "",
        tags: List<String> = emptyList(),
        legacyKey: String? = null,
    ): Long = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).writableDatabase
        createLetterSync(
            db = db,
            character = character.trim(),
            content = content,
            stationery = stationery,
            flower = flower,
            tags = tags,
            legacyKey = legacyKey,
            actor = ACTOR_MODEL,
        )
    }

    suspend fun listLetters(
        context: Context,
        character: String,
        limit: Int = 5,
        id: Long? = null,
        unreadOnly: Boolean = false,
    ): List<ContinuityLetterEntry> = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).readableDatabase
        listLetterRows(db, character.trim(), limit, id, unreadOnly)
    }

    suspend fun markLettersRead(
        context: Context,
        character: String,
        ids: List<Long>,
    ): Int = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).writableDatabase
        markLettersReadSync(db, character.trim(), ids)
    }

    suspend fun createSelfNote(
        context: Context,
        character: String,
        line: ContinuitySelfNoteLine,
        content: String,
        stimulus: String = "",
        crossLines: List<ContinuitySelfNoteLine> = emptyList(),
        legacyKey: String? = null,
    ): Long = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).writableDatabase
        createSelfNoteSync(
            db = db,
            character = character.trim(),
            line = line,
            content = content,
            stimulus = stimulus,
            crossLines = crossLines,
            legacyKey = legacyKey,
            actor = ACTOR_MODEL,
        )
    }

    suspend fun updateSelfNote(
        context: Context,
        character: String,
        noteId: Long,
        content: String? = null,
        line: ContinuitySelfNoteLine? = null,
        stimulus: String? = null,
        crossLines: List<ContinuitySelfNoteLine>? = null,
        actor: String = ACTOR_MODEL,
    ): ContinuityNoteUpdateResult = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).writableDatabase
        updateSelfNoteSync(
            db = db,
            character = character.trim(),
            noteId = noteId,
            content = content,
            line = line,
            stimulus = stimulus,
            crossLines = crossLines,
            actor = actor,
        )
    }

    suspend fun deleteSelfNote(
        context: Context,
        character: String,
        noteId: Long,
        actor: String = ACTOR_MODEL,
    ): ContinuityNoteDeleteResult = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).writableDatabase
        deleteSelfNoteSync(db, character.trim(), noteId, actor)
    }

    suspend fun listSelfNotes(
        context: Context,
        character: String,
        includeDeleted: Boolean = false,
    ): List<ContinuitySelfNoteEntry> = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).readableDatabase
        listSelfNoteRows(db, character.trim(), includeDeleted)
    }

    suspend fun countSelfNotes(
        context: Context,
        character: String,
    ): Int = withContext(Dispatchers.IO) {
        val db = ContinuityMemoryDatabase.helper(context).readableDatabase
        countSelfNotesSync(db, character.trim())
    }
}
