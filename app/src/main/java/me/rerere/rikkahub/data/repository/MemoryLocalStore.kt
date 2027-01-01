package me.rerere.rikkahub.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import me.rerere.rikkahub.data.identity.AssistantIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 记忆库的本地完整快照：全量记忆 + 云端统计 + 同步完成时间。
 * 只存这些公开数据，不存云端地址、口令或任何密钥。
 */
data class LocalMemorySnapshot(
    val items: List<CloudMemory>,
    val stats: CloudMemoryStats,
    val syncedAt: Long,
)

private const val DB_NAME = "memory_library.db"
private const val DB_VERSION = 1
private const val TABLE_ITEMS = "memory_items"
private const val TABLE_META = "meta"
private const val COLUMN_ID = "id"
private const val COLUMN_JSON = "json"
private const val COLUMN_KEY = "key"
private const val COLUMN_VALUE = "value"
private const val META_STATS = "stats"
private const val META_SYNCED_AT = "synced_at"
private const val PAGE_SIZE = 200
private const val SQL_CREATE_ITEMS =
    "CREATE TABLE IF NOT EXISTS $TABLE_ITEMS ($COLUMN_ID TEXT PRIMARY KEY, $COLUMN_JSON TEXT NOT NULL)"
private const val SQL_CREATE_META =
    "CREATE TABLE IF NOT EXISTS $TABLE_META ($COLUMN_KEY TEXT PRIMARY KEY, $COLUMN_VALUE TEXT NOT NULL)"

/**
 * 记忆库本地 SQLite 的唯一建库入口（独立文件 `memory_library.db`，与主 Room 库无关）。
 * 只在建库 / 版本升级 / 降级时补建缺失的表，不删已有数据。
 */
private fun dbNameFor(scope: String): String =
    if (AssistantIdentity.requireScope(scope) == AssistantIdentity.LEGACY_CLOUD_SCOPE) {
        DB_NAME
    } else {
        "memory_library_${scope}.db"
    }

private class MemoryLibraryDbHelper(context: Context, scope: String) : SQLiteOpenHelper(
    context.applicationContext ?: context,
    dbNameFor(scope),
    null,
    DB_VERSION,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(SQL_CREATE_ITEMS)
        db.execSQL(SQL_CREATE_META)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 目前只有 v1；以后加字段时在这里按版本补表，不删已有数据。
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 降级不删库：只保证表存在，能读多少读多少。
        onCreate(db)
    }
}

/**
 * 云端记忆库的本地全量存储（独立 SQLite：`memory_library.db`）。
 *
 * - 与主 Room 数据库完全分开：自己建 [SQLiteOpenHelper]，不改动主库、不做数据库迁移。
 * - 供 App 内记忆库冷启动 / 断网时先展示上次同步的全量内容；联网后由 [sync] 整体刷新。
 * - 表 `memory_items(id TEXT PRIMARY KEY, json TEXT NOT NULL)` 一条记忆一行（json 为 [CloudMemory] 的 JSON）；
 *   表 `meta(key TEXT PRIMARY KEY, value TEXT)` 存 stats 与 synced_at。
 * - 所有读写都在 [Dispatchers.IO] 上执行，同一个对象内用 [Mutex] 串行：同步、保存、读取不会交叉。
 * - 只存云端公开数据，不存云端地址、口令或任何密钥。
 * - [load] 没有数据 / 缺字段 / 内容损坏都返回 null，不抛；[save] 在单个事务里整体替换，失败回滚保留旧数据；
 *   [sync] 抓完整分页并校验通过后才写本地，不完整或失败时抛错且不动本地。
 */
object MemoryLocalStore {
    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        // 与缓存一致：自产 JSON 写全字段，便于以后增删字段时仍能读回
        encodeDefaults = true
    }

    /**
     * 读取本地快照。
     * 数据库不存在、没有 meta / 没有记忆行、缺 stats 或 synced_at、JSON 解析失败、
     * 条数与 stats.total 对不上，都视为没有可用数据并返回 null，不抛异常。
     * 云端为空库时（total == 0 且没有任何记忆行）返回 items 为空的合法快照。
     */
    suspend fun load(context: Context, character: String): LocalMemorySnapshot? = withContext(Dispatchers.IO) {
        val scope = AssistantIdentity.requireScope(character)
        mutex.withLock {
            runCatching { loadLocked(context, scope) }.getOrNull()
        }
    }

    private fun loadLocked(context: Context, scope: String): LocalMemorySnapshot? {
        val helper = MemoryLibraryDbHelper(context, scope)
        try {
            val db = helper.readableDatabase
            val meta = readMeta(db)
            val statsText = meta[META_STATS] ?: return null
            val syncedAt = meta[META_SYNCED_AT]?.toLongOrNull() ?: return null
            val stats = json.decodeFromString<CloudMemoryStats>(statsText)
            val items = readItems(db)
            // 同步成功时保证 items 条数 == stats.total；对不上说明库被改动过或只写了一半，按损坏处理
            if (items.size != stats.total) return null
            return LocalMemorySnapshot(items = items, stats = stats, syncedAt = syncedAt)
        } finally {
            runCatching { helper.close() }
        }
    }

    private fun readMeta(db: SQLiteDatabase): Map<String, String> {
        val meta = HashMap<String, String>()
        db.query(TABLE_META, arrayOf(COLUMN_KEY, COLUMN_VALUE), null, null, null, null, null).use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getString(0) ?: continue
                val value = cursor.getString(1) ?: continue
                meta[key] = value
            }
        }
        return meta
    }

    private fun readItems(db: SQLiteDatabase): List<CloudMemory> {
        val items = ArrayList<CloudMemory>()
        // rowid 顺序即写入顺序，读回来保持同步时云端返回的原始顺序
        db.query(TABLE_ITEMS, arrayOf(COLUMN_JSON), null, null, null, null, "rowid ASC").use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0) ?: throw IllegalStateException("memory_items.json 为空")
                items += json.decodeFromString<CloudMemory>(raw)
            }
        }
        return items
    }

    /**
     * 用一个快照整体替换本地数据：先删旧行，再写全部记忆与 meta，全部在同一个事务里完成。
     * 成功就全换、失败回滚保留旧数据；写库失败会抛出异常，由调用方决定怎么提示。
     * [sync] 只在校验通过后调用这里；[syncedAt] 按传入的快照原样保存，不自己改时间。
     */
    suspend fun save(context: Context, snapshot: LocalMemorySnapshot, character: String) {
        val scope = AssistantIdentity.requireScope(character)
        withContext(Dispatchers.IO) {
            mutex.withLock { saveLocked(context, snapshot, scope) }
        }
    }

    private fun saveLocked(context: Context, snapshot: LocalMemorySnapshot, scope: String) {
        val helper = MemoryLibraryDbHelper(context, scope)
        try {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                db.delete(TABLE_ITEMS, null, null)
                db.delete(TABLE_META, null, null)

                val insertSql = "INSERT OR REPLACE INTO $TABLE_ITEMS " +
                    "($COLUMN_ID, $COLUMN_JSON) VALUES (?, ?)"
                val statement = db.compileStatement(insertSql)
                try {
                    snapshot.items.forEach { item ->
                        statement.bindString(1, item.id)
                        statement.bindString(2, json.encodeToString(item))
                        statement.executeInsert()
                    }
                } finally {
                    statement.close()
                }

                val statsValues = ContentValues().apply {
                    put(COLUMN_KEY, META_STATS)
                    put(COLUMN_VALUE, json.encodeToString(snapshot.stats))
                }
                db.insertOrThrow(TABLE_META, null, statsValues)

                val syncedAtValues = ContentValues().apply {
                    put(COLUMN_KEY, META_SYNCED_AT)
                    put(COLUMN_VALUE, snapshot.syncedAt.toString())
                }
                db.insertOrThrow(TABLE_META, null, syncedAtValues)

                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            runCatching { helper.close() }
        }
    }

    /** 清空本地记忆库（记忆行与 meta 一起删，在一个事务里）；没有数据也算成功，失败不抛。 */
    suspend fun clear(context: Context, character: String) {
        val scope = AssistantIdentity.requireScope(character)
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching {
                    val helper = MemoryLibraryDbHelper(context, scope)
                    try {
                        val db = helper.writableDatabase
                        db.beginTransaction()
                        try {
                            db.delete(TABLE_ITEMS, null, null)
                            db.delete(TABLE_META, null, null)
                            db.setTransactionSuccessful()
                        } finally {
                            db.endTransaction()
                        }
                    } finally {
                        runCatching { helper.close() }
                    }
                }
            }
        }
    }

    /**
     * 从云端抓一份完整快照写到本地，并返回这份快照：
     * 1. 先调 [MemoryCloudClient.stats] 拿云端统计总数；
     * 2. 再以 q 为空、每页 200 条循环 [MemoryCloudClient.searchPage]，直到取完 total；
     * 3. 只有在 stats.total 与实际取到的条数一致时才整体替换本地；
     *    取不完整、重复页取不满或任一步请求失败都会抛错，本地旧数据原样保留。
     * 云端为空库（total == 0 且没有返回任何记忆）时保存空列表，这是合法结果。
     * 只落盘记忆内容、stats 与 synced_at，不存云端地址或口令。
     */
    suspend fun sync(context: Context, character: String): LocalMemorySnapshot = withContext(Dispatchers.IO) {
        val scope = AssistantIdentity.requireScope(character)
        mutex.withLock { syncLocked(context, scope) }
    }

    private suspend fun syncLocked(context: Context, scope: String): LocalMemorySnapshot {
        val stats = MemoryCloudClient.stats(scope)
        val items = ArrayList<CloudMemory>()
        val seenIds = HashSet<String>()
        var offset = 0
        var searchTotal: Int? = null
        while (true) {
            // ELO-002：只同步当前助手自己的 scope，不再用 * 拉全库。
            val page = MemoryCloudClient.searchPage(q = "", k = PAGE_SIZE, offset = offset, character = scope)
            if (searchTotal == null) searchTotal = page.total
            var added = 0
            page.items.forEach { item ->
                if (seenIds.add(item.id)) {
                    items += item
                    added++
                }
            }
            if (page.items.isEmpty()) break
            offset += page.items.size
            // 抓取目标取 stats.total 与搜索页给出的 total 中较大的那个，任一边偏小都不提前停
            val target = maxOf(stats.total, searchTotal ?: 0)
            if (items.size >= target) break
            // 服务端重复返回同一页（没有新 id）：再翻也拿不到新数据，交给下面的条数校验报不完整
            if (added == 0) break
        }
        if (items.size != stats.total) {
            throw IllegalStateException(
                "云端记忆不完整：统计 ${stats.total} 条，实际取到 ${items.size} 条；本地旧数据未改动"
            )
        }
        val snapshot = LocalMemorySnapshot(
            items = items,
            stats = stats,
            syncedAt = System.currentTimeMillis(),
        )
        saveLocked(context, snapshot, scope)
        return snapshot
    }
}
