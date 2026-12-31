package me.rerere.rikkahub.data.reunion

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.sqrt

/**
 * 重逢档案的独立仓库：不修改 Conversation 树，不改往昔 archive，不与 Continuity 长期记忆混表。
 * 所有查询都带 assistantId/character，调用方无需再手工过滤。
 */
object ReunionStore {
    const val STAGE_PARSED = "PARSED"
    const val STAGE_CHUNKING = "CHUNKING"
    const val STAGE_INDEXING = "INDEXING"
    const val STAGE_SUMMARIZING = "SUMMARIZING"
    const val STAGE_READY = "READY"
    const val STAGE_ERROR = "ERROR"

    private const val TARGET_CHUNK_CHARS = 1200
    private const val MIN_CHUNK_CHARS = 700
    private const val OVERLAP_CHARS = 120
    private const val MAX_SNIPPET = 1200
    private const val DEFAULT_VECTOR_DIM = 512

    private class Db(context: Context) : SQLiteOpenHelper(context.applicationContext, "reunion.db", null, 1) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS archives (
                    id TEXT PRIMARY KEY,
                    assistant_id TEXT NOT NULL,
                    character TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL,
                    source_id TEXT NOT NULL DEFAULT '',
                    source_name TEXT NOT NULL DEFAULT '',
                    schema TEXT NOT NULL DEFAULT '',
                    exported_at TEXT NOT NULL DEFAULT '',
                    imported_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    message_count INTEGER NOT NULL DEFAULT 0,
                    stage TEXT NOT NULL DEFAULT 'PARSED',
                    progress INTEGER NOT NULL DEFAULT 0,
                    progress_total INTEGER NOT NULL DEFAULT 0,
                    status_message TEXT NOT NULL DEFAULT '',
                    conversation_id TEXT,
                    final_memory TEXT NOT NULL DEFAULT '',
                    final_model TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    archive_id TEXT NOT NULL,
                    order_index INTEGER NOT NULL,
                    seq INTEGER NOT NULL,
                    role TEXT NOT NULL,
                    timestamp TEXT NOT NULL DEFAULT '',
                    content TEXT NOT NULL DEFAULT '',
                    thinking TEXT NOT NULL DEFAULT '',
                    toolcalls TEXT NOT NULL DEFAULT '',
                    UNIQUE(archive_id, order_index)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_reunion_messages_archive ON messages(archive_id, order_index)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS chunks (
                    archive_id TEXT NOT NULL,
                    idx INTEGER NOT NULL,
                    first_seq INTEGER NOT NULL,
                    last_seq INTEGER NOT NULL,
                    day TEXT NOT NULL DEFAULT '',
                    text TEXT NOT NULL,
                    vector BLOB,
                    PRIMARY KEY(archive_id, idx)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS summaries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    archive_id TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    seq_start INTEGER NOT NULL,
                    seq_end INTEGER NOT NULL,
                    content TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    model_name TEXT NOT NULL DEFAULT '',
                    UNIQUE(archive_id, kind, seq_start, seq_end)
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_reunion_summaries_archive ON summaries(archive_id, kind)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    // 整个进程共用一条 SQLite 连接。以前每次查询都 new 一个 helper，界面刷新/导入会泄漏大量
    // 连接，18k 条记录时还可能互相等锁，后台写入进度看起来就像卡死。
    @Volatile private var dbHelper: Db? = null
    @Volatile private var dbInstance: SQLiteDatabase? = null

    private fun db(context: Context): SQLiteDatabase {
        dbInstance?.takeIf { it.isOpen }?.let { return it }
        synchronized(this) {
            dbInstance?.takeIf { it.isOpen }?.let { return it }
            val helper = Db(context.applicationContext)
            dbHelper = helper
            val opened = helper.writableDatabase
            dbInstance = opened
            return opened
        }
    }

    private fun Cursor.toArchive(): ReunionArchive = ReunionArchive(
        id = getString(0),
        assistantId = getString(1),
        character = getString(2),
        title = getString(3),
        sourceId = getString(4),
        sourceName = getString(5),
        schema = getString(6),
        exportedAt = getString(7),
        importedAt = getLong(8),
        messageCount = getInt(10),
        stage = getString(11),
        progress = getInt(12),
        progressTotal = getInt(13),
        statusMessage = getString(14),
        conversationId = if (isNull(15)) null else getString(15),
        finalMemory = getString(16),
        finalModel = getString(17),
        enabled = getInt(18) != 0,
    )

    private const val ARCHIVE_COLUMNS =
        "id,assistant_id,character,title,source_id,source_name,schema,exported_at,imported_at,updated_at,message_count,stage,progress,progress_total,status_message,conversation_id,final_memory,final_model,enabled"

    fun listArchives(context: Context, assistantId: String): List<ReunionArchive> {
        val out = ArrayList<ReunionArchive>()
        db(context).query(
            "archives", ARCHIVE_COLUMNS.split(",").toTypedArray(),
            "assistant_id=?", arrayOf(assistantId), null, null, "imported_at DESC, id DESC",
        ).use { c -> while (c.moveToNext()) out += c.toArchive() }
        return out
    }

    fun getArchive(context: Context, id: String): ReunionArchive? {
        db(context).query("archives", ARCHIVE_COLUMNS.split(",").toTypedArray(), "id=?", arrayOf(id), null, null, null).use { c ->
            return if (c.moveToFirst()) c.toArchive() else null
        }
    }

    fun findArchiveByConversation(context: Context, conversationId: String): ReunionArchive? {
        if (conversationId.isBlank()) return null
        db(context).query(
            "archives",
            ARCHIVE_COLUMNS.split(",").toTypedArray(),
            "conversation_id=?",
            arrayOf(conversationId),
            null,
            null,
            "updated_at DESC, imported_at DESC, id DESC",
            "1",
        ).use { c ->
            return if (c.moveToFirst()) c.toArchive() else null
        }
    }

    /**
     * 当前会话启用中的重逢档案。只认 openReunionChat 写入的精确绑定，
     * 绝不能按助手回退到“最近档案”——旧 Elowen 对话或别的重逢对话都不该拿到这份档案。
     */
    fun boundEnabledArchive(context: Context, assistantId: String, conversationId: String?): ReunionArchive? {
        if (conversationId.isNullOrBlank()) return null
        return findArchiveByConversation(context, conversationId)
            ?.takeIf { it.assistantId == assistantId && it.enabled }
    }

    /**
     * 聊天注入入口：只返回当前会话绑定且启用的“重逢总记忆”。
     * 不自动附加上下文工具说明；未绑定的普通对话恒为 null。
     */
    fun finalMemoryFor(context: Context, assistantId: String, conversationId: String?): String? {
        val archive = boundEnabledArchive(context, assistantId, conversationId) ?: return null
        return archive.finalMemory.takeIf { it.isNotBlank() }
    }

    fun hasArchives(context: Context, assistantId: String): Boolean =
        db(context).rawQuery("SELECT 1 FROM archives WHERE assistant_id=? LIMIT 1", arrayOf(assistantId)).use { it.moveToFirst() }

    fun countMessages(context: Context, archiveId: String): Int =
        db(context).rawQuery("SELECT COUNT(*) FROM messages WHERE archive_id=?", arrayOf(archiveId)).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    /** 档案页用：offset=0 是最后（最新）的一页；返回结果按时间正序。 */
    fun messagesPage(context: Context, archiveId: String, offset: Int, limit: Int): List<ReunionMessage> {
        val out = ArrayList<ReunionMessage>()
        db(context).query(
            "messages",
            arrayOf("id", "archive_id", "order_index", "seq", "role", "timestamp", "content", "thinking", "toolcalls"),
            "archive_id=?", arrayOf(archiveId), null, null, "order_index DESC", "${offset.coerceAtLeast(0)},${limit.coerceIn(1, 200)}",
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionMessage(
                    id = c.getLong(0), archiveId = c.getString(1), orderIndex = c.getInt(2), seq = c.getInt(3),
                    role = c.getString(4), timestamp = c.getString(5), content = c.getString(6),
                    thinking = c.getString(7), toolCalls = c.getString(8),
                )
            }
        }
        out.reverse()
        return out
    }

    /**
     * 重逢对话顶部只读历史：按 order_index 从新到旧游标分页（limit+1 判断 hasMore），
     * 返回按时间从早到晚排序的一页。仅取展示所需的原始正文，不读 thinking/toolcalls，
     * 也不写入任何会话状态；空正文与 tool 角色不会出现在这里。
     * [beforeOrderIndex] 为 null 时取最新一页；否则只取 order_index 严格小于它的消息。
     */
    fun messagesBefore(
        context: Context,
        archiveId: String,
        beforeOrderIndex: Int?,
        limit: Int = 30,
    ): ReunionHistoryPage {
        if (archiveId.isBlank()) return ReunionHistoryPage(emptyList(), false)
        val pageSize = limit.coerceIn(1, 200)
        val selection = StringBuilder(
            "archive_id=? AND role IN ('user','assistant') AND " +
                "TRIM(REPLACE(REPLACE(REPLACE(COALESCE(content,''), char(10), ' '), char(13), ' '), char(9), ' ')) <> ''",
        )
        val args = ArrayList<String>(2)
        args += archiveId
        if (beforeOrderIndex != null) {
            selection.append(" AND order_index < ?")
            args += beforeOrderIndex.toString()
        }
        val out = ArrayList<ReunionMessage>(pageSize + 1)
        db(context).query(
            "messages",
            arrayOf("id", "archive_id", "order_index", "seq", "role", "timestamp", "content"),
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "order_index DESC",
            (pageSize + 1).toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionMessage(
                    id = c.getLong(0),
                    archiveId = c.getString(1),
                    orderIndex = c.getInt(2),
                    seq = c.getInt(3),
                    role = c.getString(4),
                    timestamp = c.getString(5) ?: "",
                    content = c.getString(6) ?: "",
                    thinking = "",
                    toolCalls = "",
                )
            }
        }
        val hasMore = out.size > pageSize
        if (hasMore) out.removeAt(out.size - 1)
        out.reverse()
        return ReunionHistoryPage(messages = out, hasMore = hasMore)
    }

    fun searchMessages(context: Context, archiveId: String, query: String, limit: Int = 50): List<ReunionMessage> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<ReunionMessage>()
        val like = "%${q.replace("%", "\\%").replace("_", "\\_")}%"
        db(context).query(
            "messages",
            arrayOf("id", "archive_id", "order_index", "seq", "role", "timestamp", "content", "thinking", "toolcalls"),
            "archive_id=? AND content LIKE ? ESCAPE '\\'", arrayOf(archiveId, like), null, null, "order_index DESC", "${limit.coerceIn(1, 200)}",
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionMessage(
                    id = c.getLong(0), archiveId = c.getString(1), orderIndex = c.getInt(2), seq = c.getInt(3),
                    role = c.getString(4), timestamp = c.getString(5), content = c.getString(6),
                    thinking = c.getString(7), toolCalls = c.getString(8),
                )
            }
        }
        return out
    }

    /** 返回 order_index 大于指定值的旧对话（按原顺序），用于取出最后一次滚动压缩之后尚未压缩的尾巴。 */
    fun messagesAfterOrderIndex(context: Context, archiveId: String, afterOrderIndex: Int): List<ReunionMessage> {
        val out = ArrayList<ReunionMessage>()
        db(context).query(
            "messages",
            arrayOf("id", "archive_id", "order_index", "seq", "role", "timestamp", "content", "thinking", "toolcalls"),
            "archive_id=? AND order_index>?", arrayOf(archiveId, afterOrderIndex.toString()), null, null, "order_index ASC",
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionMessage(
                    id = c.getLong(0), archiveId = c.getString(1), orderIndex = c.getInt(2), seq = c.getInt(3),
                    role = c.getString(4), timestamp = c.getString(5), content = c.getString(6),
                    thinking = c.getString(7), toolCalls = c.getString(8),
                )
            }
        }
        return out
    }

    /** seq <= [seq] 的消息里最大的 order_index；没有匹配时返回 0（表示此前没有任何原文进入上下文）。 */
    fun orderIndexAtSeq(context: Context, archiveId: String, seq: Int): Int {
        db(context).rawQuery(
            "SELECT MAX(order_index) FROM messages WHERE archive_id=? AND seq<=?",
            arrayOf(archiveId, seq.toString()),
        ).use { c -> return if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else 0 }
    }

    /** Worker 分块用：按原顺序读取整份档案（80MB 原文不进入内存，只在这里按条读出）。 */
    fun allMessages(context: Context, archiveId: String): List<ReunionMessage> {
        val out = ArrayList<ReunionMessage>()
        db(context).query(
            "messages",
            arrayOf("id", "archive_id", "order_index", "seq", "role", "timestamp", "content", "thinking", "toolcalls"),
            "archive_id=?", arrayOf(archiveId), null, null, "order_index ASC",
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionMessage(
                    id = c.getLong(0), archiveId = c.getString(1), orderIndex = c.getInt(2), seq = c.getInt(3),
                    role = c.getString(4), timestamp = c.getString(5), content = c.getString(6),
                    thinking = c.getString(7), toolCalls = c.getString(8),
                )
            }
        }
        return out
    }

    fun deleteArchive(context: Context, archiveId: String) {
        val d = db(context)
        d.beginTransaction()
        try {
            d.delete("messages", "archive_id=?", arrayOf(archiveId))
            d.delete("chunks", "archive_id=?", arrayOf(archiveId))
            d.delete("summaries", "archive_id=?", arrayOf(archiveId))
            d.delete("archives", "id=?", arrayOf(archiveId))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun setConversationId(context: Context, archiveId: String, conversationId: String) {
        db(context).update("archives", ContentValues().apply { put("conversation_id", conversationId); put("updated_at", System.currentTimeMillis()) }, "id=?", arrayOf(archiveId))
    }

    fun setEnabled(context: Context, archiveId: String, enabled: Boolean) {
        db(context).update("archives", ContentValues().apply { put("enabled", if (enabled) 1 else 0); put("updated_at", System.currentTimeMillis()) }, "id=?", arrayOf(archiveId))
    }

    fun updateStatus(context: Context, archiveId: String, stage: String, progress: Int = 0, total: Int = 0, message: String = "") {
        db(context).update("archives", ContentValues().apply {
            put("stage", stage); put("progress", progress); put("progress_total", total); put("status_message", message); put("updated_at", System.currentTimeMillis())
        }, "id=?", arrayOf(archiveId))
    }

    fun saveFinalMemory(context: Context, archiveId: String, memory: String, modelName: String) {
        db(context).update("archives", ContentValues().apply {
            put("final_memory", memory); put("final_model", modelName); put("updated_at", System.currentTimeMillis())
        }, "id=?", arrayOf(archiveId))
    }

    fun listChunks(context: Context, archiveId: String): List<ReunionChunk> {
        val out = ArrayList<ReunionChunk>()
        db(context).query("chunks", arrayOf("archive_id", "idx", "first_seq", "last_seq", "day", "text", "vector IS NOT NULL"), "archive_id=?", arrayOf(archiveId), null, null, "idx ASC").use { c ->
            while (c.moveToNext()) out += ReunionChunk(c.getString(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getString(4), c.getString(5), c.getInt(6) == 1)
        }
        return out
    }

    /** 语义索引补齐进度：返回 (已有向量的段数, 总段数)；只做 COUNT，不加载分段正文。 */
    fun vectorProgress(context: Context, archiveId: String): Pair<Int, Int> {
        db(context).rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(CASE WHEN vector IS NOT NULL THEN 1 ELSE 0 END), 0) FROM chunks WHERE archive_id=?",
            arrayOf(archiveId),
        ).use { c ->
            if (!c.moveToFirst()) return 0 to 0
            return c.getInt(1) to c.getInt(0)
        }
    }

    /**
     * 后台补齐语义索引时按小批读取缺少向量的分段（idx > afterIdx），避免把上万段正文一次性读进内存。
     * 返回的 ReunionChunk.hasVector 恒为 false。
     */
    fun listChunksWithoutVector(
        context: Context,
        archiveId: String,
        afterIdx: Int = -1,
        limit: Int = 8,
    ): List<ReunionChunk> {
        val out = ArrayList<ReunionChunk>()
        db(context).query(
            "chunks",
            arrayOf("archive_id", "idx", "first_seq", "last_seq", "day", "text"),
            "archive_id=? AND vector IS NULL AND idx>?",
            arrayOf(archiveId, afterIdx.toString()),
            null, null, "idx ASC", limit.coerceIn(1, 64).toString(),
        ).use { c ->
            while (c.moveToNext()) {
                out += ReunionChunk(
                    archiveId = c.getString(0),
                    idx = c.getInt(1),
                    firstSeq = c.getInt(2),
                    lastSeq = c.getInt(3),
                    day = c.getString(4),
                    text = c.getString(5),
                    hasVector = false,
                )
            }
        }
        return out
    }

    private data class ChunkVector(val chunkIdx: Int, val vector: FloatArray)
    private data class ReunionHit(val archive: ReunionArchive, val seq: Int, val score: Double, val text: String)

    private fun listChunkVectors(context: Context, archiveId: String): List<ChunkVector> {
        val out = ArrayList<ChunkVector>()
        db(context).query("chunks", arrayOf("idx", "vector"), "archive_id=? AND vector IS NOT NULL", arrayOf(archiveId), null, null, null).use { c ->
            while (c.moveToNext()) {
                val bytes = c.getBlob(1) ?: continue
                if (bytes.size % 4 != 0 || bytes.isEmpty()) continue
                val buf = ByteBuffer.wrap(bytes)
                val v = FloatArray(bytes.size / 4) { buf.float }
                out += ChunkVector(c.getInt(0), v)
            }
        }
        return out
    }

    fun listSummaries(context: Context, archiveId: String, kind: String? = null): List<ReunionSummary> {
        val out = ArrayList<ReunionSummary>()
        val where = if (kind == null) "archive_id=?" else "archive_id=? AND kind=?"
        val args = if (kind == null) arrayOf(archiveId) else arrayOf(archiveId, kind)
        db(context).query("summaries", arrayOf("archive_id", "kind", "seq_start", "seq_end", "content", "created_at", "model_name"), where, args, null, null, "seq_start ASC, id ASC").use { c ->
            while (c.moveToNext()) out += ReunionSummary(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getString(4), c.getLong(5), c.getString(6))
        }
        return out
    }

    fun latestRollingSummary(context: Context, archiveId: String): ReunionSummary? =
        listSummaries(context, archiveId, ReunionSummary.KIND_ROLLING).lastOrNull()

    /**
     * 删除指定类型的摘要（[kind] 为 null 时删除整份档案的全部摘要）。
     * 导入时旧版 chapter/final 会在滚动压缩开始时清掉，已经写好的 rolling 记忆则保留用于续跑。
     */
    fun deleteSummaries(context: Context, archiveId: String, kind: String? = null) {
        if (kind == null) {
            db(context).delete("summaries", "archive_id=?", arrayOf(archiveId))
        } else {
            db(context).delete("summaries", "archive_id=? AND kind=?", arrayOf(archiveId, kind))
        }
    }

    fun saveSummary(context: Context, summary: ReunionSummary) {
        val cv = ContentValues().apply {
            put("archive_id", summary.archiveId); put("kind", summary.kind); put("seq_start", summary.seqStart); put("seq_end", summary.seqEnd)
            put("content", summary.content); put("created_at", summary.createdAt); put("model_name", summary.modelName)
        }
        db(context).insertWithOnConflict("summaries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    internal fun saveChunks(context: Context, archiveId: String, chunks: List<ReunionChunk>) {
        val d = db(context)
        d.beginTransaction()
        try {
            d.delete("chunks", "archive_id=?", arrayOf(archiveId))
            for (ch in chunks) {
                d.insertWithOnConflict("chunks", null, ContentValues().apply {
                    put("archive_id", archiveId); put("idx", ch.idx); put("first_seq", ch.firstSeq); put("last_seq", ch.lastSeq); put("day", ch.day); put("text", ch.text)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    internal fun saveChunkVector(context: Context, archiveId: String, idx: Int, vector: FloatArray) {
        val bytes = ByteBuffer.allocate(vector.size * 4).also { buf -> for (f in vector) buf.putFloat(f) }.array()
        db(context).update("chunks", ContentValues().apply { put("vector", bytes) }, "archive_id=? AND idx=?", arrayOf(archiveId, idx.toString()))
    }

    /** 纯本地检索：全文匹配 + 已建好的向量余弦。返回给工具的可读文本，带档案名与轮次。 */
    suspend fun search(
        context: Context,
        assistantId: String,
        conversationId: String,
        query: String,
        limit: Int = 8,
    ): String {
        val q = query.trim()
        if (q.isEmpty()) return "没有提供检索词，未查找重逢档案。"
        // 一个助手可能导入过不止一份档案；每段重逢对话只能检索自己绑定且启用的那一份。
        val archives = listOfNotNull(boundEnabledArchive(context, assistantId, conversationId))
        if (archives.isEmpty()) return "当前对话没有绑定可用的重逢档案，无法检索。"
        val queryVector: FloatArray? = withContext(Dispatchers.IO) {
            runCatching {
                ArchiveEmbeddingRuntime.ensureStarted(context)
                when (val r = ArchiveEmbeddingRuntime.encodeQuery(q, 1500)) {
                    is ArchiveEmbeddingRuntime.EncodeResult.Success -> r.vector
                    else -> null
                }
            }.getOrNull()
        }
        val hits = ArrayList<ReunionHit>()
        for (a in archives) {
            val like = "%${q.replace("%", "\\%").replace("_", "\\_")}%"
            db(context).query("messages", arrayOf("seq", "content"), "archive_id=? AND content LIKE ? ESCAPE '\\'", arrayOf(a.id, like), null, null, "order_index DESC", "4").use { c ->
                while (c.moveToNext()) hits += ReunionHit(a, c.getInt(0), 1.0, c.getString(1).take(MAX_SNIPPET))
            }
            listSummaries(context, a.id).filter { it.content.contains(q, ignoreCase = true) }.take(2).forEach {
                hits += ReunionHit(a, it.seqStart, 0.9, it.content.take(MAX_SNIPPET))
            }
            if (queryVector != null) {
                val chunks = listChunks(context, a.id).associateBy { it.idx }
                val semantic = ArrayList<Pair<ReunionChunk, Double>>()
                for (cv in listChunkVectors(context, a.id)) {
                    if (cv.vector.size != queryVector.size) continue
                    val score = cosine(queryVector, cv.vector)
                    if (score >= 0.35) chunks[cv.chunkIdx]?.let { semantic += it to score }
                }
                semantic.sortedByDescending { it.second }.take(3).forEach { (ch, sc) ->
                    hits += ReunionHit(a, ch.firstSeq, sc, ch.text.take(MAX_SNIPPET))
                }
            }
            a.finalMemory.takeIf { it.isNotBlank() && it.contains(q, ignoreCase = true) }?.let {
                hits += ReunionHit(a, 0, 0.8, it.take(MAX_SNIPPET))
            }
        }
        if (hits.isEmpty()) return "重逢档案里没有找到与「$q」相关的内容。"
        return buildString {
            append("下面是从当前对话绑定的重逢档案检索到的内容（按相关度排序，原文引用格式 [档案《标题》 #轮次]）：")
            for ((a, seq, _, text) in hits.sortedByDescending { it.score }.distinctBy { Triple(it.archive.id, it.seq, it.text.take(80)) }.take(limit.coerceIn(1, 20))) {
                append("\n- [《").append(a.title).append("》 #").append(if (seq > 0) seq.toString() else "总记忆").append("] ")
                append(text.replace('\n', ' ').trim())
            }
        }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na <= 0.0 || nb <= 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    private data class Header(var schema: String = "", var scope: String = "", var exportedAt: String = "", var sourceId: String = "", var sourceName: String = "")

    /**
     * 导入 Continuity 导出（以及同格式的 Elowen 重逢导出）。流式读 rounds，避免 79MB JSON 整份进内存。
     * 同一助手+来源 id 再次导入时覆盖原档案消息、分块和摘要，保留 id 与已有重逢对话绑定。
     */
    suspend fun importContinuity(context: Context, uri: Uri, assistantId: String, character: String, fallbackName: String): ReunionArchive = withContext(Dispatchers.IO) {
        val d = db(context)
        val now = System.currentTimeMillis()
        var archiveId: String? = null
        var title = fallbackName.ifBlank { "重逢档案" }
        var count = 0
        var header = Header()
        d.beginTransaction()
        try {
            val input: InputStream = context.contentResolver.openInputStream(uri) ?: throw ReunionImportException("无法打开所选文件。")
            BufferedInputStream(input).use { buffered ->
                val reader = JsonReader(InputStreamReader(buffered, Charsets.UTF_8))
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "schema" -> header.schema = readScalar(reader)
                        "scope" -> header.scope = readScalar(reader)
                        "exportedAt" -> header.exportedAt = readScalar(reader)
                        "one" -> {
                            reader.beginObject()
                            while (reader.hasNext()) {
                                val n = reader.nextName()
                                if (n == "id") header.sourceId = readScalar(reader)
                                else if (n == "name") header.sourceName = readScalar(reader)
                                else reader.skipValue()
                            }
                            reader.endObject()
                        }
                        "rounds" -> {
                            if (header.schema.isNotEmpty() && !header.schema.startsWith("continuity-export") && !header.schema.startsWith("elowen-reunion")) {
                                throw ReunionImportException("不支持的文件格式：${header.schema}。请选择 Continuity 或 Elowen 的重逢导出 JSON。")
                            }
                            val sourceId = header.sourceId.ifBlank { fallbackName.ifBlank { "reunion-${now}" } }
                            title = header.sourceName.ifBlank { fallbackName.ifBlank { "重逢档案" } }
                            val existing = d.query("archives", arrayOf("id"), "assistant_id=? AND source_id=?", arrayOf(assistantId, sourceId), null, null, null).use { c ->
                                if (c.moveToFirst()) c.getString(0) else null
                            }
                            archiveId = existing ?: UUID.randomUUID().toString()
                            val oldConversation = d.query("archives", arrayOf("conversation_id"), "id=?", arrayOf(archiveId), null, null, null).use { c ->
                                if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                            }
                            d.delete("messages", "archive_id=?", arrayOf(archiveId))
                            d.delete("chunks", "archive_id=?", arrayOf(archiveId))
                            d.delete("summaries", "archive_id=?", arrayOf(archiveId))
                            d.insertWithOnConflict("archives", null, ContentValues().apply {
                                put("id", archiveId); put("assistant_id", assistantId); put("character", character)
                                put("title", title); put("source_id", sourceId); put("source_name", header.sourceName)
                                put("schema", header.schema); put("exported_at", header.exportedAt)
                                put("imported_at", now); put("updated_at", now); put("message_count", 0)
                                put("stage", STAGE_PARSED); put("progress", 0); put("progress_total", 0); put("status_message", "正在读取旧对话…")
                                put("conversation_id", oldConversation); put("enabled", 1)
                                put("final_memory", ""); put("final_model", "")
                            }, SQLiteDatabase.CONFLICT_REPLACE)
                            reader.beginArray()
                            while (reader.hasNext()) {
                                val idx = count
                                var seq = idx + 1; var role = "user"; var timestamp = ""; var content = ""; var thinking = ""; var toolCalls = ""
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    when (reader.nextName()) {
                                        "n" -> seq = readInt(reader, seq)
                                        "role" -> role = readScalar(reader).ifBlank { "user" }
                                        "timestamp" -> timestamp = readScalar(reader)
                                        "content" -> content = readScalar(reader)
                                        "thinking" -> thinking = readScalar(reader)
                                        "toolcalls", "tool_calls" -> toolCalls = readScalar(reader)
                                        else -> reader.skipValue()
                                    }
                                }
                                reader.endObject()
                                if (role == "user" || role == "assistant") {
                                    d.insertWithOnConflict("messages", null, ContentValues().apply {
                                        put("archive_id", archiveId); put("order_index", idx); put("seq", seq); put("role", role)
                                        put("timestamp", timestamp); put("content", content); put("thinking", thinking); put("toolcalls", toolCalls)
                                    }, SQLiteDatabase.CONFLICT_REPLACE)
                                    count++
                                }
                            }
                            reader.endArray()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }
            val id = archiveId ?: throw ReunionImportException("文件里没有找到 rounds 对话数组。")
            if (count == 0) throw ReunionImportException("文件里没有可导入的对话消息。")
            d.update("archives", ContentValues().apply {
                put("message_count", count); put("title", title); put("stage", STAGE_PARSED); put("progress", 0); put("progress_total", 0)
                put("status_message", "已导入 $count 条旧对话，等待整理"); put("updated_at", System.currentTimeMillis())
            }, "id=?", arrayOf(id))
            d.setTransactionSuccessful()
        } catch (e: ReunionImportException) {
            throw e
        } catch (e: Exception) {
            throw ReunionImportException("读取失败：${e.message ?: "JSON 格式不正确"}")
        } finally {
            d.endTransaction()
        }
        getArchive(context, archiveId!!) ?: throw ReunionImportException("导入失败，档案没有写入。")
    }

    private fun readScalar(reader: JsonReader): String = when (reader.peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
        JsonToken.BOOLEAN -> reader.nextBoolean().toString()
        JsonToken.NULL -> { reader.nextNull(); "" }
        else -> { reader.skipValue(); "" }
    }

    private fun readInt(reader: JsonReader, fallback: Int): Int = when (reader.peek()) {
        JsonToken.NUMBER -> runCatching { reader.nextInt() }.getOrElse { reader.skipValue(); fallback }
        JsonToken.STRING -> reader.nextString().toIntOrNull() ?: fallback
        JsonToken.NULL -> { reader.nextNull(); fallback }
        else -> { reader.skipValue(); fallback }
    }

    internal fun buildChunks(messages: List<ReunionMessage>): List<ReunionChunk> {
        val chunks = ArrayList<ReunionChunk>()
        val sb = StringBuilder()
        var firstSeq = 0; var lastSeq = 0; var currentDay = ""
        fun flush(flushDay: String) {
            if (sb.isBlank()) return
            val idx = chunks.size
            chunks += ReunionChunk(
                archiveId = messages.firstOrNull()?.archiveId.orEmpty(), idx = idx,
                firstSeq = firstSeq, lastSeq = lastSeq, day = flushDay,
                text = sb.toString().trim().take(9000), hasVector = false,
            )
            sb.clear()
            firstSeq = 0; lastSeq = 0
        }
        for (m in messages) {
            if (m.content.isBlank()) continue
            val day = m.timestamp.take(10)
            val text = "[#${m.seq} ${m.roleLabel}] ${m.content.trim()}"
            if (currentDay.isNotBlank() && day.isNotBlank() && day != currentDay && sb.length >= MIN_CHUNK_CHARS) {
                flush(currentDay); currentDay = day
            }
            if (sb.isNotEmpty() && sb.length + text.length + 2 > TARGET_CHUNK_CHARS * 1.35 && sb.length >= MIN_CHUNK_CHARS) {
                flush(currentDay)
                // 10% 重叠：带上一小段原文，不切分单条轮次；同一轮不重复出现在两块的 seq 范围里
                sb.append("[重叠片段，仅供承接] ").append(text.take(OVERLAP_CHARS)).append("\n")
            }
            if (currentDay.isBlank()) currentDay = day
            if (firstSeq == 0) firstSeq = m.seq
            lastSeq = m.seq
            sb.append(text).append('\n')
        }
        flush(currentDay)
        return chunks
    }
}
