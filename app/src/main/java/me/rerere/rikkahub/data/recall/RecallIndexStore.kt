package me.rerere.rikkahub.data.recall

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** 一条可被统一召回的资料。source 由调用方决定，例如 archive_summary / heartbeat_record。 */
data class RecallDoc(
    val id: String,
    val source: String,
    val sessionId: String = "",
    val assistantId: String = "",
    val ts: Long = 0L,
    val title: String = "",
    val text: String = "",
) {
    val hash: String get() = RecallIndexStore.hashOf(text)
}

/**
 * 本机统一召回索引。
 *
 * - `recall_docs`：原文可恢复的资料来源（摘要、心跳等）；往昔原文仍在 ArchiveStore。
 * - `recall_vectors`：bge-small-zh 文档向量，按 (source, doc_id) 落盘，hash 变了就重算。
 *
 * 索引只是派生数据：可以随清空重建，不会动原文；所有方法都可从后台线程调用。
 */
object RecallIndexStore {
    const val SOURCE_ARCHIVE = "archive"
    private const val DB_NAME = "recall_index.db"

    @Volatile
    private var cached: SQLiteDatabase? = null
    @Volatile
    private var cachedPath: String? = null

    private fun db(context: Context): SQLiteDatabase {
        val target = File(context.applicationContext.filesDir, "recall/$DB_NAME")
        val path = target.absolutePath
        cached?.let { if (it.isOpen && cachedPath == path) return it }
        synchronized(this) {
            val again = cached
            if (again != null && again.isOpen && cachedPath == path) return again
            target.parentFile?.mkdirs()
            val opened = SQLiteDatabase.openOrCreateDatabase(target, null)
            opened.execSQL(
                """
                CREATE TABLE IF NOT EXISTS recall_docs(
                    source TEXT NOT NULL,
                    doc_id TEXT NOT NULL,
                    assistant_id TEXT NOT NULL DEFAULT '',
                    ts INTEGER NOT NULL DEFAULT 0,
                    title TEXT NOT NULL DEFAULT '',
                    text TEXT NOT NULL,
                    hash TEXT NOT NULL,
                    updated_at INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(source, doc_id)
                )
                """.trimIndent()
            )
            opened.execSQL(
                """
                CREATE TABLE IF NOT EXISTS recall_vectors(
                    source TEXT NOT NULL,
                    doc_id TEXT NOT NULL,
                    hash TEXT NOT NULL,
                    dim INTEGER NOT NULL,
                    data BLOB NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY(source, doc_id)
                )
                """.trimIndent()
            )
            cached = opened
            cachedPath = path
            return opened
        }
    }

    fun hashOf(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        digest.forEach { b -> sb.append(String.format("%02x", b)) }
        return sb.toString()
    }

    /** 将同 source 的资料整批对齐；被移除的旧资料连同向量一起清掉。 */
    @Synchronized
    fun replaceSourceDocs(context: Context, source: String, docs: List<RecallDoc>) {
        val d = db(context)
        val now = System.currentTimeMillis()
        val keep = HashSet<String>(docs.size * 2)
        d.beginTransaction()
        try {
            docs.forEach { doc ->
                keep += doc.id
                val values = ContentValues().apply {
                    put("source", source)
                    put("doc_id", doc.id)
                    put("assistant_id", doc.assistantId)
                    put("ts", doc.ts)
                    put("title", doc.title)
                    put("text", doc.text)
                    put("hash", doc.hash)
                    put("updated_at", now)
                }
                d.insertWithOnConflict("recall_docs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            val stale = ArrayList<String>()
            d.rawQuery("SELECT doc_id FROM recall_docs WHERE source=?", arrayOf(source)).use { c ->
                while (c.moveToNext()) if (c.getString(0) !in keep) stale += c.getString(0)
            }
            stale.forEach { id ->
                d.delete("recall_docs", "source=? AND doc_id=?", arrayOf(source, id))
                d.delete("recall_vectors", "source=? AND doc_id=?", arrayOf(source, id))
            }
            d.rawQuery(
                "SELECT v.doc_id FROM recall_vectors v LEFT JOIN recall_docs d ON v.source=d.source AND v.doc_id=d.doc_id AND v.hash=d.hash WHERE v.source=? AND d.doc_id IS NULL",
                arrayOf(source),
            ).use { c ->
                val ids = ArrayList<String>()
                while (c.moveToNext()) ids += c.getString(0)
                ids.forEach { id ->
                    d.delete("recall_vectors", "source=? AND doc_id=?", arrayOf(source, id))
                }
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun loadDocs(context: Context, source: String): List<RecallDoc> {
        val out = ArrayList<RecallDoc>()
        db(context).rawQuery(
            "SELECT doc_id, assistant_id, ts, title, text FROM recall_docs WHERE source=? ORDER BY ts DESC",
            arrayOf(source),
        ).use { c ->
            while (c.moveToNext()) {
                out += RecallDoc(
                    id = c.getString(0),
                    source = source,
                    assistantId = c.getString(1),
                    ts = c.getLong(2),
                    title = c.getString(3),
                    text = c.getString(4),
                )
            }
        }
        return out
    }

    @Synchronized
    fun putVector(context: Context, source: String, docId: String, hash: String, vector: FloatArray) {
        val values = ContentValues().apply {
            put("source", source)
            put("doc_id", docId)
            put("hash", hash)
            put("dim", vector.size)
            put("data", encode(vector))
            put("updated_at", System.currentTimeMillis())
        }
        db(context).insertWithOnConflict("recall_vectors", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun vectorHash(context: Context, source: String, docId: String): String? {
        db(context).rawQuery(
            "SELECT hash FROM recall_vectors WHERE source=? AND doc_id=?",
            arrayOf(source, docId),
        ).use { c -> if (c.moveToFirst()) return c.getString(0) }
        return null
    }

    fun forEachVector(
        context: Context,
        source: String,
        block: (docId: String, hash: String, vector: FloatArray) -> Unit,
    ) {
        db(context).rawQuery(
            "SELECT doc_id, hash, data FROM recall_vectors WHERE source=?",
            arrayOf(source),
        ).use { c ->
            while (c.moveToNext()) {
                val bytes = c.getBlob(2) ?: continue
                val vector = decode(bytes) ?: continue
                block(c.getString(0), c.getString(1), vector)
            }
        }
    }

    @Synchronized
    fun clearSource(context: Context, source: String) {
        val d = db(context)
        d.delete("recall_vectors", "source=?", arrayOf(source))
        d.delete("recall_docs", "source=?", arrayOf(source))
    }

    private fun encode(vector: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vector) buf.putFloat(v)
        return buf.array()
    }

    private fun decode(bytes: ByteArray): FloatArray? {
        if (bytes.isEmpty() || bytes.size % 4 != 0) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(bytes.size / 4)
        for (i in out.indices) out[i] = buf.getFloat()
        return out
    }
}
