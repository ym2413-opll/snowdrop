package snowdrop.server

import snowdrop.shared.id.KoreanGlobalIdGenerator
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class Database(private val jdbcUrl: String) {

    private val writeLock = ReentrantLock()

    // Keep a single connection open when using SQLite in-memory databases in tests.
    private val anchorConnection: Connection? = if (jdbcUrl.contains(":memory:")) {
        DriverManager.getConnection(jdbcUrl).also { configureConnection(it) }
    } else {
        null
    }

    init {
        if (jdbcUrl.startsWith("jdbc:sqlite:") && !jdbcUrl.contains(":memory:")) {
            val filePath = jdbcUrl.removePrefix("jdbc:sqlite:")
            File(filePath).parentFile?.mkdirs()
        }
        initSchema()
    }

    private fun configureConnection(conn: Connection) {
        conn.createStatement().use { st ->
            st.execute("PRAGMA foreign_keys = ON;")
            st.execute("PRAGMA busy_timeout = 5000;")
        }
    }

    fun <T> withConnection(block: (Connection) -> T): T {
        val conn = anchorConnection ?: DriverManager.getConnection(jdbcUrl).also { configureConnection(it) }
        return if (anchorConnection != null) {
            synchronized(anchorConnection) {
                block(conn)
            }
        } else {
            conn.use(block)
        }
    }

    fun <T> inTransaction(block: (Connection) -> T): T {
        return writeLock.withLock {
            withConnection { conn ->
                conn.createStatement().use { it.execute("BEGIN IMMEDIATE;") }
                try {
                    val result = block(conn)
                    conn.createStatement().use { it.execute("COMMIT;") }
                    result
                } catch (t: Throwable) {
                    runCatching {
                        conn.createStatement().use { it.execute("ROLLBACK;") }
                    }
                    throw t
                }
            }
        }
    }

    fun allocateGlobalId(conn: Connection, entityType: String): String {
        val checkSql = "SELECT 1 FROM global_ids WHERE id = ?"
        val insertSql = "INSERT INTO global_ids (id, entity_type, created_at) VALUES (?, ?, ?)"

        val id = KoreanGlobalIdGenerator.generate(
            exists = { candidate ->
                conn.prepareStatement(checkSql).use { ps ->
                    ps.setString(1, candidate)
                    ps.executeQuery().use { rs -> rs.next() }
                }
            },
            random = Security.asKotlinRandom(),
        )

        conn.prepareStatement(insertSql).use { ps ->
            ps.setString(1, id)
            ps.setString(2, entityType)
            ps.setLong(3, System.currentTimeMillis())
            ps.executeUpdate()
        }
        return id
    }

    private fun initSchema() {
        if (!jdbcUrl.contains(":memory:")) {
            withConnection { conn ->
                conn.createStatement().use { it.execute("PRAGMA journal_mode = WAL;") }
            }
        }
        inTransaction { conn ->
            conn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS global_ids (
                        id TEXT PRIMARY KEY,
                        entity_type TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS server_settings (
                        id TEXT PRIMARY KEY,
                        singleton_key INTEGER NOT NULL UNIQUE CHECK (singleton_key = 1),
                        offset_minutes INTEGER NOT NULL,
                        is_writing_locked INTEGER NOT NULL,
                        last_moderation_slot TEXT,
                        pre_note_unlock_moderated INTEGER NOT NULL DEFAULT 0,
                        pre_reply_unlock_moderated INTEGER NOT NULL DEFAULT 0,
                        gemini_api_key TEXT,
                        gemini_model TEXT,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS users (
                        id TEXT PRIMARY KEY,
                        login_id TEXT NOT NULL UNIQUE,
                        display_name TEXT NOT NULL,
                        password_hash TEXT NOT NULL,
                        password_salt TEXT NOT NULL,
                        is_admin INTEGER NOT NULL,
                        must_change_password INTEGER NOT NULL DEFAULT 0,
                        early_unlock_notes INTEGER NOT NULL DEFAULT 0,
                        early_unlock_replies INTEGER NOT NULL DEFAULT 0,
                        notify_on_reply INTEGER NOT NULL DEFAULT 0,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS sessions (
                        id TEXT PRIMARY KEY,
                        token_hash TEXT NOT NULL UNIQUE,
                        user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        created_at INTEGER NOT NULL,
                        expires_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS recipients (
                        id TEXT PRIMARY KEY,
                        user_id TEXT NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
                        created_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS notes (
                        id TEXT PRIMARY KEY,
                        recipient_id TEXT NOT NULL REFERENCES recipients(id) ON DELETE CASCADE,
                        author_user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        content TEXT NOT NULL,
                        is_anonymous INTEGER NOT NULL,
                        paper_design TEXT NOT NULL,
                        font TEXT NOT NULL,
                        moderation_status TEXT NOT NULL DEFAULT 'PENDING',
                        moderation_reason TEXT,
                        moderated_at INTEGER,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS replies (
                        id TEXT PRIMARY KEY,
                        note_id TEXT NOT NULL UNIQUE REFERENCES notes(id) ON DELETE CASCADE,
                        author_user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        content TEXT NOT NULL,
                        paper_design TEXT NOT NULL,
                        font TEXT NOT NULL,
                        moderation_status TEXT NOT NULL DEFAULT 'PENDING',
                        moderation_reason TEXT,
                        moderated_at INTEGER,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                st.execute(
                    """
                    CREATE TABLE IF NOT EXISTS reply_notifications (
                        id TEXT PRIMARY KEY,
                        user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        note_id TEXT NOT NULL REFERENCES notes(id) ON DELETE CASCADE,
                        reply_id TEXT NOT NULL UNIQUE REFERENCES replies(id) ON DELETE CASCADE,
                        sender_display_name TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        read_at INTEGER
                    )
                    """.trimIndent(),
                )
            }

            ensureColumn(conn, "users", "early_unlock_notes", "INTEGER NOT NULL DEFAULT 0")
            ensureColumn(conn, "users", "early_unlock_replies", "INTEGER NOT NULL DEFAULT 0")
            ensureColumn(conn, "users", "notify_on_reply", "INTEGER NOT NULL DEFAULT 0")
            ensureColumn(conn, "notes", "moderation_status", "TEXT NOT NULL DEFAULT 'PENDING'")
            ensureColumn(conn, "notes", "moderation_reason", "TEXT")
            ensureColumn(conn, "notes", "moderated_at", "INTEGER")
            ensureColumn(conn, "replies", "moderation_status", "TEXT NOT NULL DEFAULT 'PENDING'")
            ensureColumn(conn, "replies", "moderation_reason", "TEXT")
            ensureColumn(conn, "replies", "moderated_at", "INTEGER")
            ensureColumn(conn, "server_settings", "last_moderation_slot", "TEXT")
            ensureColumn(conn, "server_settings", "pre_note_unlock_moderated", "INTEGER NOT NULL DEFAULT 0")
            ensureColumn(conn, "server_settings", "pre_reply_unlock_moderated", "INTEGER NOT NULL DEFAULT 0")
            ensureColumn(conn, "server_settings", "gemini_api_key", "TEXT")
            ensureColumn(conn, "server_settings", "gemini_model", "TEXT")

            val hasSettings = conn.prepareStatement("SELECT 1 FROM server_settings WHERE singleton_key = 1").use { ps ->
                ps.executeQuery().use { rs -> rs.next() }
            }
            if (!hasSettings) {
                val settingsId = allocateGlobalId(conn, "server_settings")
                conn.prepareStatement(
                    """
                    INSERT INTO server_settings (id, singleton_key, offset_minutes, is_writing_locked, updated_at)
                    VALUES (?, 1, 540, 0, ?)
                    """.trimIndent(),
                ).use { ps ->
                    ps.setString(1, settingsId)
                    ps.setLong(2, System.currentTimeMillis())
                    ps.executeUpdate()
                }
            }
        }
    }

    private fun ensureColumn(conn: Connection, table: String, column: String, definition: String) {
        val columns = HashSet<String>()
        conn.prepareStatement("PRAGMA table_info($table)").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    columns.add(rs.getString("name"))
                }
            }
        }
        if (column !in columns) {
            conn.createStatement().use {
                it.execute("ALTER TABLE $table ADD COLUMN $column $definition")
            }
        }
    }

    fun close() {
        anchorConnection?.close()
    }
}
