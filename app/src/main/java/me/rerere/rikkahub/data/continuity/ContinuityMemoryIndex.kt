package me.rerere.rikkahub.data.continuity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingRuntime
import me.rerere.rikkahub.data.embedding.ArchiveEmbeddingSpec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * 检索索引（自动维护）：
 *
 * 1. 关键词倒排索引 `continuity_memory_terms` —— 在写入/修改记忆的同一个 SQLite 事务内同步更新，
 *    所以新写入立即可检索，不依赖任何后台任务/模型/网络。CJK 走二元组，无需分词库。
 * 2. 语义向量 `continuity_memory_vectors` —— 复用往昔已装的离线中文向量模型
 *    （[ArchiveEmbeddingRuntime] / bge-small-zh-v1.5 int8）。写入后由 [ContinuityMemoryIndexer]
 *    在后台异步补建；模型未安装、加载失败或超时都不影响关键词检索，检索会自动回退。
 *
 * 向量按 (memory_id, version, model_key, dim) 存；修改或状态变化会 bump version，
 * 旧向量自然失效，等后台重新建。
 */

internal object ContinuityMemoryVectorModel {
    val KEY: String = ArchiveEmbeddingSpec.SPEC.id + "@" + ArchiveEmbeddingSpec.SPEC.revision
    val DIM: Int = ArchiveEmbeddingSpec.SPEC.dim
}

internal object ContinuityMemoryIndex {
    const val WEIGHT_CONTENT = 1.0
    const val WEIGHT_TAG = 2.0
    const val SUBSTRING_HIT_BONUS = 0.5
    const val MAX_QUERY_TERMS = 64

    fun writeTerms(db: SQLiteDatabase, memoryId: Long, content: String, tags: List<String>) {
        db.delete("continuity_memory_terms", "memory_id=?", arrayOf(memoryId.toString()))
        val weights = LinkedHashMap<String, Double>()
        for (term in ContinuityMemoryTokens.tokenize(content)) {
            weights[term] = maxOf(weights[term] ?: 0.0, WEIGHT_CONTENT)
        }
        for (tag in tags) {
            val normalized = tag.trim().lowercase(Locale.ROOT)
            for (term in ContinuityMemoryTokens.tokenize(tag)) {
                weights[term] = maxOf(weights[term] ?: 0.0, WEIGHT_TAG)
            }
            if (normalized.isNotEmpty() && normalized.length <= 24) {
                weights[normalized] = maxOf(weights[normalized] ?: 0.0, WEIGHT_TAG)
            }
        }
        for ((term, weight) in weights) {
            val values = ContentValues().apply {
                put("memory_id", memoryId)
                put("term", term)
                put("weight", weight)
            }
            db.insertWithOnConflict("continuity_memory_terms", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun deleteTerms(db: SQLiteDatabase, memoryId: Long) {
        db.delete("continuity_memory_terms", "memory_id=?", arrayOf(memoryId.toString()))
    }

    /**
     * 关键词打分：倒排索引按命中词权重求和（标签权重更高），再用整串子串命中兜底
     * （单字、短语、索引缺失时也能命中）。只统计 active 且非私密的记忆。
     */
    fun keywordScores(
        db: SQLiteDatabase,
        character: String,
        query: String,
        limit: Int,
    ): Map<Long, Double> {
        val result = HashMap<Long, Double>()
        val cap = limit.coerceIn(1, 200)
        val terms = ContinuityMemoryTokens.tokenize(query).distinct().take(MAX_QUERY_TERMS)
        if (terms.isNotEmpty()) {
            val placeholders = terms.joinToString(",") { "?" }
            val args = arrayListOf(character)
            args.addAll(terms)
            args.add(cap.toString())
            db.rawQuery(
                "SELECT t.memory_id AS mid, SUM(t.weight) AS score FROM continuity_memory_terms t " +
                    "INNER JOIN continuity_memory m ON m.id = t.memory_id " +
                    "WHERE m.character = ? AND m.status = 'active' AND m.is_private = 0 " +
                    "AND t.term IN ($placeholders) " +
                    "GROUP BY t.memory_id ORDER BY score DESC LIMIT ?",
                args.toTypedArray()
            ).use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow("mid")
                val scoreIndex = cursor.getColumnIndexOrThrow("score")
                while (cursor.moveToNext()) {
                    result[cursor.getLong(idIndex)] = cursor.getDouble(scoreIndex)
                }
            }
        }
        // 整串子串兜底：单字/专名/索引缺失时也能命中
        val needle = ContinuityMemoryText.collapseWhitespace(query).lowercase(Locale.ROOT)
        if (needle.isNotEmpty()) {
            db.rawQuery(
                "SELECT id FROM continuity_memory WHERE character = ? AND status = 'active' AND is_private = 0 " +
                    "AND (instr(lower(content), ?) > 0 OR instr(lower(tags), ?) > 0 OR instr(lower(happened_at), ?) > 0) " +
                    "ORDER BY updated_at DESC, id DESC LIMIT ?",
                arrayOf(character, needle, needle, needle, cap.toString())
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    result[id] = (result[id] ?: 0.0) + SUBSTRING_HIT_BONUS
                }
            }
        }
        return result
    }

    fun floatArrayToBytes(values: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(values)
        return buffer.array()
    }

    fun bytesToFloatArray(bytes: ByteArray): FloatArray? {
        if (bytes.isEmpty() || bytes.size % 4 != 0) return null
        val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = FloatArray(floats.remaining())
        floats.get(out)
        return out
    }
}

internal object ContinuityMemoryIndexer {
    private const val TAG = "ContinuityMemoryIndexer"
    private const val READY_WAIT_MS = 1200L
    private const val ENCODE_TIMEOUT_MS = 3000L
    private const val DEFAULT_LIMIT = 120

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private data class PendingItem(val id: Long, val version: Int, val text: String)

    /** 后台异步补建语义向量；立刻返回，不阻塞工具/聊天。任何失败都静默回退。 */
    fun schedule(context: Context, character: String) {
        val ch = character.trim()
        if (ch.isEmpty()) return
        val app = context.applicationContext
        try {
            scope.launch {
                try {
                    indexPending(app, ch, DEFAULT_LIMIT)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "semantic index failed; keyword index still works", t)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "schedule semantic index failed", t)
        }
    }

    /** 把该角色还没建向量的 active 记忆补齐；返回本次新建数量。 */
    suspend fun indexPending(context: Context, character: String, limit: Int = DEFAULT_LIMIT): Int =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val app = context.applicationContext
                val pending = loadPending(app, character, limit.coerceIn(1, 200))
                if (pending.isEmpty()) return@withContext 0
                // 只使用已安装/已就绪的本地模型；不触发下载、不联网。
                ArchiveEmbeddingRuntime.ensureStarted(app)
                var state = ArchiveEmbeddingRuntime.snapshot()
                if (state !is ArchiveEmbeddingRuntime.State.Ready) {
                    state = runCatching { ArchiveEmbeddingRuntime.awaitReady(READY_WAIT_MS) }.getOrNull()
                        ?: ArchiveEmbeddingRuntime.snapshot()
                }
                if (state !is ArchiveEmbeddingRuntime.State.Ready) return@withContext 0
                if (state.dim != ContinuityMemoryVectorModel.DIM) return@withContext 0
                var indexed = 0
                for (item in pending) {
                    val encoded = runCatching {
                        ArchiveEmbeddingRuntime.encodeDocument(item.text, timeoutMs = ENCODE_TIMEOUT_MS)
                    }.getOrNull() ?: continue
                    val vector = when (encoded) {
                        is ArchiveEmbeddingRuntime.EncodeResult.Success -> encoded.vector
                        is ArchiveEmbeddingRuntime.EncodeResult.Failure -> continue
                    }
                    if (vector.size != ContinuityMemoryVectorModel.DIM) continue
                    if (saveVector(app, item, character, vector)) indexed++
                }
                indexed
            }
        }

    private fun loadPending(app: Context, character: String, limit: Int): List<PendingItem> {
        val db = ContinuityMemoryDatabase.helper(app).readableDatabase
        val out = ArrayList<PendingItem>()
        db.rawQuery(
            "SELECT m.id, m.version, m.content, m.tags FROM continuity_memory m " +
                "LEFT JOIN continuity_memory_vectors v ON v.memory_id = m.id AND v.version = m.version " +
                "AND v.model_key = ? AND v.dim = ? " +
                "WHERE m.character = ? AND m.status = 'active' AND m.is_private = 0 AND v.memory_id IS NULL " +
                "ORDER BY m.updated_at DESC, m.id DESC LIMIT ?",
            arrayOf(
                ContinuityMemoryVectorModel.KEY,
                ContinuityMemoryVectorModel.DIM.toString(),
                character,
                limit.toString(),
            )
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val content = cursor.getString(2) ?: ""
                val tags = parseContinuityStringList(cursor.getString(3))
                val text = buildString {
                    append(content)
                    if (tags.isNotEmpty()) append("\n").append(tags.joinToString(" "))
                }
                out.add(PendingItem(cursor.getLong(0), cursor.getInt(1), text))
            }
        }
        return out
    }

    private fun saveVector(app: Context, item: PendingItem, character: String, vector: FloatArray): Boolean {
        val db = ContinuityMemoryDatabase.helper(app).writableDatabase
        // 编码期间条目可能被改/删：仅当版本仍一致且仍为 active 才写。
        var currentVersion = -1
        db.rawQuery(
            "SELECT version FROM continuity_memory WHERE id = ? AND character = ? AND status = 'active'",
            arrayOf(item.id.toString(), character)
        ).use { cursor ->
            if (cursor.moveToFirst()) currentVersion = cursor.getInt(0)
        }
        if (currentVersion != item.version) return false
        val values = ContentValues().apply {
            put("memory_id", item.id)
            put("character", character)
            put("version", item.version)
            put("model_key", ContinuityMemoryVectorModel.KEY)
            put("dim", vector.size)
            put("values_blob", ContinuityMemoryIndex.floatArrayToBytes(vector))
            put("updated_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("continuity_memory_vectors", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    /**
     * 读取该角色可用的向量（与当前模型/维度一致），并 JOIN 记忆表核对：
     * 只返回仍为 active 且 version 与向量一致的条目——修改后的旧向量不会被误用。
     */
    fun loadVectors(db: SQLiteDatabase, character: String): Map<Long, FloatArray> {
        val out = HashMap<Long, FloatArray>()
        db.rawQuery(
            "SELECT v.memory_id, v.values_blob FROM continuity_memory_vectors v " +
                "INNER JOIN continuity_memory m ON m.id = v.memory_id AND m.version = v.version " +
                "AND m.status = 'active' " +
                "WHERE v.character = ? AND v.model_key = ? AND v.dim = ?",
            arrayOf(character, ContinuityMemoryVectorModel.KEY, ContinuityMemoryVectorModel.DIM.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val blob = cursor.getBlob(1) ?: continue
                val values = ContinuityMemoryIndex.bytesToFloatArray(blob) ?: continue
                if (values.size == ContinuityMemoryVectorModel.DIM) out[id] = values
            }
        }
        return out
    }
}
