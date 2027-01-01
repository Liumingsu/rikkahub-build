package me.rerere.rikkahub.data.continuity

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Continuity 记忆主库：`continuity_memory.db`（独立于旧 `local_memory.db` / 云端镜像 `memory_library.db`）。
 *
 * 表：
 * - continuity_memory           三层记忆（experience / deep / intimate）
 * - continuity_letters          信件（与 memory 表分离）
 * - continuity_self_notes       九线自我观察
 * - continuity_revisions        修订/删除/归档留痕（旧版本快照）
 * - continuity_memory_terms     关键词倒排索引（写入事务内同步维护 → 新写入立即可检索）
 * - continuity_memory_vectors   语义向量缓存（异步补建，可缺失；检索时回退关键词）
 * - continuity_legacy_imports   旧数据迁移/去重映射（保证幂等）
 * - continuity_meta             杂项键值
 */
internal object ContinuityMemoryDatabase {
    const val NAME = "continuity_memory.db"
    /** v3：按助手 UUID 的 scope 隔离；撤销 v2 把所有旧角色合并到 JIAREN 的共享策略。 */
    const val VERSION = 3

    @Volatile
    private var instance: Helper? = null

    fun helper(context: Context): Helper {
        val existing = instance
        if (existing != null) return existing
        synchronized(this) {
            val again = instance
            if (again != null) return again
            val created = Helper(context.applicationContext).also {
                // 在首次打开连接前开启 WAL，读与写可并发；失败不影响主流程。
                runCatching { it.setWriteAheadLoggingEnabled(true) }
            }
            instance = created
            return created
        }
    }

    class Helper(context: Context) :
        SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

        override fun onCreate(db: SQLiteDatabase) {
            createSchema(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // ELO-002：v2 曾经把所有旧 character 合并到 liuxingzhou，原始归属已不可恢复。
            // 因此 v3 不再合并、也不猜继承者：保留旧共享池原样，等用户在 UI 里显式选择
            // legacyOwnerAssistantId 后，由该唯一继承者访问旧池；其余助手只访问自己的空 scope。
            db.beginTransaction()
            try {
                if (oldVersion < 3) {
                    if (!hasColumn(db, "continuity_revisions", "character")) {
                        db.execSQL("ALTER TABLE continuity_revisions ADD COLUMN character TEXT NOT NULL DEFAULT ''")
                    }
                    if (!hasColumn(db, "continuity_legacy_imports", "character")) {
                        db.execSQL("ALTER TABLE continuity_legacy_imports ADD COLUMN character TEXT NOT NULL DEFAULT ''")
                    }
                    // 旧修订/导入记录属于旧共享池；仅标记继承者可见时由调用方按 scope 核对。
                    db.execSQL(
                        "UPDATE OR IGNORE continuity_revisions SET character = ? WHERE character = ''",
                        arrayOf("liuxingzhou"),
                    )
                    db.execSQL(
                        "UPDATE OR IGNORE continuity_legacy_imports SET character = ? WHERE character = ''",
                        arrayOf("liuxingzhou"),
                    )
                }
                createSchema(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        private fun hasColumn(db: SQLiteDatabase, table: String, column: String): Boolean {
            db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                val idx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (cursor.getString(idx) == column) return true
                }
            }
            return false
        }
    }

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_memory (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                character TEXT NOT NULL,
                layer TEXT NOT NULL DEFAULT 'experience',
                content TEXT NOT NULL,
                summary TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]',
                happened_at TEXT NOT NULL DEFAULT '',
                mood TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'active',
                pinned INTEGER NOT NULL DEFAULT 0,
                important INTEGER NOT NULL DEFAULT 0,
                is_private INTEGER NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT '',
                source_conversation_id TEXT,
                legacy_key TEXT,
                version INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                archived_at INTEGER,
                deleted_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_continuity_memory_legacy_key " +
                "ON continuity_memory(legacy_key)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_memory_character_status " +
                "ON continuity_memory(character, status)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_memory_character_layer " +
                "ON continuity_memory(character, layer, status)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_letters (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                character TEXT NOT NULL,
                content TEXT NOT NULL,
                stationery TEXT NOT NULL DEFAULT '',
                flower TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]',
                pinned INTEGER NOT NULL DEFAULT 0,
                important INTEGER NOT NULL DEFAULT 0,
                is_read INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'active',
                version INTEGER NOT NULL DEFAULT 1,
                legacy_key TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                read_at INTEGER,
                deleted_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_continuity_letters_legacy_key " +
                "ON continuity_letters(legacy_key)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_letters_character " +
                "ON continuity_letters(character, status)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_self_notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                character TEXT NOT NULL,
                line TEXT NOT NULL DEFAULT 'ethics',
                content TEXT NOT NULL,
                stimulus TEXT NOT NULL DEFAULT '',
                cross_lines TEXT NOT NULL DEFAULT '[]',
                tags TEXT NOT NULL DEFAULT '[]',
                pinned INTEGER NOT NULL DEFAULT 0,
                important INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'active',
                version INTEGER NOT NULL DEFAULT 1,
                legacy_key TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_continuity_self_notes_legacy_key " +
                "ON continuity_self_notes(legacy_key)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_self_notes_character " +
                "ON continuity_self_notes(character, status)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_revisions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                character TEXT NOT NULL DEFAULT '',
                entity_type TEXT NOT NULL,
                entity_id INTEGER NOT NULL,
                action TEXT NOT NULL,
                snapshot TEXT NOT NULL DEFAULT '{}',
                actor TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_revisions_entity " +
                "ON continuity_revisions(character, entity_type, entity_id)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_memory_terms (
                memory_id INTEGER NOT NULL,
                term TEXT NOT NULL,
                weight REAL NOT NULL DEFAULT 1.0,
                PRIMARY KEY (memory_id, term)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_memory_terms_term " +
                "ON continuity_memory_terms(term)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_memory_vectors (
                memory_id INTEGER PRIMARY KEY,
                character TEXT NOT NULL,
                version INTEGER NOT NULL,
                model_key TEXT NOT NULL,
                dim INTEGER NOT NULL,
                values_blob BLOB NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_continuity_memory_vectors_character " +
                "ON continuity_memory_vectors(character)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_legacy_imports (
                legacy_key TEXT PRIMARY KEY,
                character TEXT NOT NULL DEFAULT '',
                entity_type TEXT NOT NULL,
                entity_id INTEGER NOT NULL DEFAULT 0,
                imported_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS continuity_meta (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
    }
}
