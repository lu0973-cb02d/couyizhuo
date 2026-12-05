package com.kc.board.server

import java.nio.file.Files
import java.nio.file.Paths
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class UserRow(
    val id: Long,
    val username: String,
    val pwdHash: String,
    val email: String?,
    val nickname: String,
    val avatar: Int,
    val createdAt: Long,
    /** A small JPEG portrait as the apps exchange it ("j" + Base64), or null for the preset [avatar]. */
    val photo: String? = null,
)

data class SessionRow(val user: UserRow, val tokenHash: String, val lastUsed: Long, val expiresAt: Long)

data class ResetCodeRow(val userId: Long, val codeHash: String, val expiresAt: Long, val attempts: Int)

/**
 * SQLite storage. One shared connection guarded by a lock: with a few dozen users this is
 * plenty, and it makes every operation trivially serialized and thread safe.
 */
class Database(path: String) : AutoCloseable {
    private val conn: Connection
    private val lock = ReentrantLock()

    init {
        if (path != ":memory:") {
            Paths.get(path).toAbsolutePath().parent?.let { Files.createDirectories(it) }
        }
        conn = DriverManager.getConnection("jdbc:sqlite:$path")
        conn.createStatement().use {
            it.execute("PRAGMA journal_mode=WAL")
            it.execute("PRAGMA busy_timeout=5000")
            it.execute("PRAGMA synchronous=NORMAL")
            it.execute("PRAGMA foreign_keys=ON")
        }
        migrate()
    }

    private fun <T> locked(block: () -> T): T = lock.withLock(block)

    private fun <T> transaction(block: () -> T): T = locked {
        conn.autoCommit = false
        try {
            val r = block()
            conn.commit()
            r
        } catch (e: Throwable) {
            conn.rollback()
            throw e
        } finally {
            conn.autoCommit = true
        }
    }

    // ---- schema ----------------------------------------------------------------------------

    fun schemaVersion(): Int = locked {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT version FROM schema_version").use { if (it.next()) it.getInt(1) else 0 }
        }
    }

    private fun migrate() {
        locked {
            conn.createStatement().use {
                it.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)")
            }
        }
        val current = schemaVersion()
        MIGRATIONS.forEachIndexed { idx, statements ->
            val target = idx + 1
            if (target > current) {
                transaction {
                    conn.createStatement().use { st ->
                        statements.forEach(st::execute)
                        st.execute("DELETE FROM schema_version")
                        st.execute("INSERT INTO schema_version(version) VALUES ($target)")
                    }
                }
            }
        }
    }

    // ---- users -----------------------------------------------------------------------------

    /** Returns the new user, or null when the username is already taken (case-insensitive). */
    fun createUser(username: String, pwdHash: String, email: String?, nickname: String, now: Long): UserRow? = locked {
        if (findUserByName(username) != null) return@locked null
        conn.prepareStatement(
            "INSERT INTO users(username, pwd_hash, email, nickname, avatar, created_at) VALUES (?,?,?,?,0,?)",
        ).use { ps ->
            ps.setString(1, username)
            ps.setString(2, pwdHash)
            ps.setString(3, email)
            ps.setString(4, nickname)
            ps.setLong(5, now)
            ps.executeUpdate()
        }
        findUserByName(username)
    }

    fun findUserByName(username: String): UserRow? = locked {
        conn.prepareStatement("SELECT * FROM users WHERE username = ?").use { ps ->
            ps.setString(1, username)
            ps.executeQuery().use { if (it.next()) it.toUser() else null }
        }
    }

    fun findUserById(id: Long): UserRow? = locked {
        conn.prepareStatement("SELECT * FROM users WHERE id = ?").use { ps ->
            ps.setLong(1, id)
            ps.executeQuery().use { if (it.next()) it.toUser() else null }
        }
    }

    fun updateProfile(id: Long, nickname: String, avatar: Int, email: String?, photo: String?) = locked {
        conn.prepareStatement("UPDATE users SET nickname=?, avatar=?, email=?, photo=? WHERE id=?").use { ps ->
            ps.setString(1, nickname)
            ps.setInt(2, avatar)
            ps.setString(3, email)
            ps.setString(4, photo)
            ps.setLong(5, id)
            ps.executeUpdate()
        }
        Unit
    }

    fun updatePassword(id: Long, pwdHash: String) = locked {
        conn.prepareStatement("UPDATE users SET pwd_hash=? WHERE id=?").use { ps ->
            ps.setString(1, pwdHash)
            ps.setLong(2, id)
            ps.executeUpdate()
        }
        Unit
    }

    // ---- sessions --------------------------------------------------------------------------

    fun insertSession(tokenHash: String, userId: Long, now: Long, expiresAt: Long) = transaction {
        conn.prepareStatement("DELETE FROM sessions WHERE expires_at < ?").use { ps ->
            ps.setLong(1, now)
            ps.executeUpdate()
        }
        conn.prepareStatement(
            "INSERT INTO sessions(token_hash, user_id, created_at, last_used, expires_at) VALUES (?,?,?,?,?)",
        ).use { ps ->
            ps.setString(1, tokenHash)
            ps.setLong(2, userId)
            ps.setLong(3, now)
            ps.setLong(4, now)
            ps.setLong(5, expiresAt)
            ps.executeUpdate()
        }
        // Keep at most MAX_SESSIONS_PER_USER; drop the least recently used ones.
        conn.prepareStatement(
            "DELETE FROM sessions WHERE user_id=? AND token_hash NOT IN " +
                "(SELECT token_hash FROM sessions WHERE user_id=? ORDER BY last_used DESC LIMIT ?)",
        ).use { ps ->
            ps.setLong(1, userId)
            ps.setLong(2, userId)
            ps.setInt(3, MAX_SESSIONS_PER_USER)
            ps.executeUpdate()
        }
        Unit
    }

    fun findSession(tokenHash: String, now: Long): SessionRow? = locked {
        conn.prepareStatement(
            "SELECT u.*, s.token_hash AS s_hash, s.last_used AS s_last, s.expires_at AS s_exp " +
                "FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash=? AND s.expires_at > ?",
        ).use { ps ->
            ps.setString(1, tokenHash)
            ps.setLong(2, now)
            ps.executeQuery().use {
                if (it.next()) SessionRow(it.toUser(), it.getString("s_hash"), it.getLong("s_last"), it.getLong("s_exp")) else null
            }
        }
    }

    fun touchSession(tokenHash: String, now: Long, expiresAt: Long) = locked {
        conn.prepareStatement("UPDATE sessions SET last_used=?, expires_at=? WHERE token_hash=?").use { ps ->
            ps.setLong(1, now)
            ps.setLong(2, expiresAt)
            ps.setString(3, tokenHash)
            ps.executeUpdate()
        }
        Unit
    }

    fun deleteSession(tokenHash: String) = locked {
        conn.prepareStatement("DELETE FROM sessions WHERE token_hash=?").use { ps ->
            ps.setString(1, tokenHash)
            ps.executeUpdate()
        }
        Unit
    }

    /** Deletes all sessions of a user, except [keepTokenHash] when given. Returns the number removed. */
    fun deleteSessionsOfUser(userId: Long, keepTokenHash: String? = null): Int = locked {
        conn.prepareStatement("DELETE FROM sessions WHERE user_id=? AND token_hash <> ?").use { ps ->
            ps.setLong(1, userId)
            ps.setString(2, keepTokenHash ?: "")
            ps.executeUpdate()
        }
    }

    // ---- online party ledgers ---------------------------------------------------------------

    fun saveParty(row: PartyRow) = locked {
        conn.prepareStatement(
            "INSERT OR REPLACE INTO parties(code, title, created_by, created_at, updated_at, ledger, members, actors) VALUES (?,?,?,?,?,?,?,?)",
        ).use { ps ->
            ps.setString(1, row.code); ps.setString(2, row.title); ps.setLong(3, row.createdBy)
            ps.setLong(4, row.createdAt); ps.setLong(5, row.updatedAt); ps.setString(6, row.ledger)
            ps.setString(7, row.members); ps.setString(8, row.actors)
            ps.executeUpdate()
        }
        Unit
    }

    fun loadParties(): List<PartyRow> = locked {
        conn.prepareStatement("SELECT * FROM parties").use { ps ->
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(PartyRow(rs.getString("code"), rs.getString("title"), rs.getLong("created_by"),
                        rs.getLong("created_at"), rs.getLong("updated_at"), rs.getString("ledger"), rs.getString("members"), rs.getString("actors")))
                }
            }
        }
    }

    fun deleteParty(code: String) = locked {
        conn.prepareStatement("DELETE FROM parties WHERE code=?").use { ps -> ps.setString(1, code); ps.executeUpdate() }
        Unit
    }

    fun countUsers(): Long = locked {
        conn.prepareStatement("SELECT COUNT(*) FROM users").use { ps -> ps.executeQuery().use { it.next(); it.getLong(1) } }
    }

    fun countSessions(userId: Long): Int = locked {
        conn.prepareStatement("SELECT COUNT(*) FROM sessions WHERE user_id=?").use { ps ->
            ps.setLong(1, userId)
            ps.executeQuery().use { it.next(); it.getInt(1) }
        }
    }

    // ---- reset codes -----------------------------------------------------------------------

    fun putResetCode(userId: Long, codeHash: String, expiresAt: Long) = locked {
        conn.prepareStatement(
            "INSERT OR REPLACE INTO reset_codes(user_id, code_hash, expires_at, attempts) VALUES (?,?,?,0)",
        ).use { ps ->
            ps.setLong(1, userId)
            ps.setString(2, codeHash)
            ps.setLong(3, expiresAt)
            ps.executeUpdate()
        }
        Unit
    }

    fun getResetCode(userId: Long): ResetCodeRow? = locked {
        conn.prepareStatement("SELECT * FROM reset_codes WHERE user_id=?").use { ps ->
            ps.setLong(1, userId)
            ps.executeQuery().use {
                if (it.next()) ResetCodeRow(it.getLong("user_id"), it.getString("code_hash"), it.getLong("expires_at"), it.getInt("attempts")) else null
            }
        }
    }

    fun bumpResetAttempts(userId: Long) = locked {
        conn.prepareStatement("UPDATE reset_codes SET attempts = attempts + 1 WHERE user_id=?").use { ps ->
            ps.setLong(1, userId)
            ps.executeUpdate()
        }
        Unit
    }

    fun deleteResetCode(userId: Long) = locked {
        conn.prepareStatement("DELETE FROM reset_codes WHERE user_id=?").use { ps ->
            ps.setLong(1, userId)
            ps.executeUpdate()
        }
        Unit
    }

    /** Sets a new password and revokes every session of the user in one transaction. */
    fun resetPassword(userId: Long, pwdHash: String) = transaction {
        updatePassword(userId, pwdHash)
        deleteSessionsOfUser(userId)
        deleteResetCode(userId)
    }

    override fun close() {
        locked { conn.close() }
    }

    private fun ResultSet.toUser() = UserRow(
        id = getLong("id"),
        username = getString("username"),
        pwdHash = getString("pwd_hash"),
        email = getString("email"),
        nickname = getString("nickname"),
        avatar = getInt("avatar"),
        createdAt = getLong("created_at"),
        photo = getString("photo"),
    )

    companion object {
        const val MAX_SESSIONS_PER_USER = 20

        /** Each entry is one schema version; append only, never edit an existing entry. */
        private val MIGRATIONS: List<List<String>> = listOf(
            listOf(
                """CREATE TABLE users (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                    pwd_hash TEXT NOT NULL,
                    email TEXT,
                    nickname TEXT NOT NULL,
                    avatar INTEGER NOT NULL DEFAULT 0,
                    created_at INTEGER NOT NULL
                )""",
                """CREATE TABLE sessions (
                    token_hash TEXT PRIMARY KEY,
                    user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                    created_at INTEGER NOT NULL,
                    last_used INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL
                )""",
                "CREATE INDEX idx_sessions_user ON sessions(user_id)",
                "CREATE INDEX idx_sessions_expires ON sessions(expires_at)",
                """CREATE TABLE reset_codes (
                    user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                    code_hash TEXT NOT NULL,
                    expires_at INTEGER NOT NULL,
                    attempts INTEGER NOT NULL DEFAULT 0
                )""",
            ),
            listOf(
                """CREATE TABLE parties (
                    code TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    created_by INTEGER NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    ledger TEXT NOT NULL,
                    members TEXT NOT NULL,
                    actors TEXT NOT NULL
                )""",
            ),
            // v3 (1.3.2): photo portraits travel with the account.
            listOf("ALTER TABLE users ADD COLUMN photo TEXT"),
        )
    }
}

/** One online party ledger as stored: the ledger encoding plus who is who and who did what. */
data class PartyRow(
    val code: String,
    val title: String,
    val createdBy: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val ledger: String,
    /** "playerId:userId,..." for players bound to an account. */
    val members: String,
    /** "userId,..." — the account behind each logged operation, in order. */
    val actors: String,
)
