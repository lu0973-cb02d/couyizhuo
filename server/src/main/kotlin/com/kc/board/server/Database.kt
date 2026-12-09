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

data class MemberRow(val id: Long, val nickname: String, val createdAt: Long, val lastActive: Long)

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

    // ---- AI models -------------------------------------------------------------------------

    fun aiModels(): List<AiModelRow> = locked {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT * FROM ai_models ORDER BY position, id").use { rs ->
                buildList {
                    while (rs.next()) add(AiModelRow(
                        id = rs.getString("id"), position = rs.getInt("position"), name = rs.getString("name"),
                        baseUrl = rs.getString("base_url"), model = rs.getString("model"), keyEnc = rs.getString("key_enc"),
                        assist = rs.getString("assist"), dailyLimit = rs.getInt("daily_limit"),
                        timeoutSeconds = rs.getInt("timeout_seconds"),
                        temperature = rs.getDouble("temperature").takeUnless { rs.wasNull() },
                        maxTokens = rs.getInt("max_tokens"), updatedAt = rs.getLong("updated_at"), updatedBy = rs.getLong("updated_by"),
                        reasoningEffort = rs.getString("reasoning_effort"),
                    ))
                }
            }
        }
    }

    fun putAiModel(r: AiModelRow) = locked {
        conn.prepareStatement(
            """INSERT INTO ai_models(id, position, name, base_url, model, key_enc, assist, daily_limit, timeout_seconds,
                   temperature, max_tokens, updated_at, updated_by, reasoning_effort) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
               ON CONFLICT(id) DO UPDATE SET position=excluded.position, name=excluded.name, base_url=excluded.base_url,
                   model=excluded.model, key_enc=excluded.key_enc, assist=excluded.assist, daily_limit=excluded.daily_limit,
                   timeout_seconds=excluded.timeout_seconds, temperature=excluded.temperature, max_tokens=excluded.max_tokens,
                   updated_at=excluded.updated_at, updated_by=excluded.updated_by, reasoning_effort=excluded.reasoning_effort""",
        ).use { ps ->
            ps.setString(1, r.id); ps.setInt(2, r.position); ps.setString(3, r.name); ps.setString(4, r.baseUrl)
            ps.setString(5, r.model); ps.setString(6, r.keyEnc); ps.setString(7, r.assist); ps.setInt(8, r.dailyLimit)
            ps.setInt(9, r.timeoutSeconds)
            if (r.temperature == null) ps.setNull(10, java.sql.Types.REAL) else ps.setDouble(10, r.temperature)
            ps.setInt(11, r.maxTokens); ps.setLong(12, r.updatedAt); ps.setLong(13, r.updatedBy); ps.setString(14, r.reasoningEffort)
            ps.executeUpdate()
        }
    }

    fun deleteAiModel(id: String): Boolean = locked {
        conn.prepareStatement("DELETE FROM ai_models WHERE id = ?").use { ps -> ps.setString(1, id); ps.executeUpdate() > 0 }
    }

    // ---- users -----------------------------------------------------------------------------

    /**
     * Adds a member. The username is generated and never shown; the password column holds a value no
     * password can hash to ("!"). Returns null when the nickname is taken (case-insensitive).
     */
    fun createMember(username: String, nickname: String, now: Long): UserRow? = transaction {
        if (nicknameTaken(nickname, exceptId = -1)) return@transaction null
        conn.prepareStatement(
            "INSERT INTO users(username, pwd_hash, email, nickname, avatar, created_at) VALUES (?,?,NULL,?,0,?)",
        ).use { ps ->
            ps.setString(1, username)
            ps.setString(2, NO_PASSWORD)
            ps.setString(3, nickname)
            ps.setLong(4, now)
            ps.executeUpdate()
        }
        findUserByName(username)
    }

    private fun nicknameTaken(nickname: String, exceptId: Long): Boolean {
        val want = nickname.trim().lowercase()
        return conn.prepareStatement("SELECT nickname FROM users WHERE id <> ?").use { ps ->
            ps.setLong(1, exceptId)
            ps.executeQuery().use { rs ->
                var hit = false
                while (!hit && rs.next()) hit = rs.getString(1).trim().lowercase() == want
                hit
            }
        }
    }

    /** All members with their latest activity (last time a token of theirs was used), oldest first. */
    fun listMembers(): List<MemberRow> = locked {
        conn.prepareStatement(
            "SELECT u.id, u.nickname, u.created_at, COALESCE(MAX(s.last_used), u.created_at) AS active " +
                "FROM users u LEFT JOIN sessions s ON s.user_id = u.id GROUP BY u.id ORDER BY u.id",
        ).use { ps ->
            ps.executeQuery().use { rs ->
                buildList { while (rs.next()) add(MemberRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4))) }
            }
        }
    }

    /** Members whose nickname equals [nickname] (case-insensitive). Normally zero or one. */
    fun findMembersByNickname(nickname: String): List<MemberRow> {
        val want = nickname.trim().lowercase()
        return listMembers().filter { it.nickname.trim().lowercase() == want }
    }

    /** Removes a member: the row goes (sessions cascade), so every token of theirs stops working at once. */
    fun removeMember(id: Long): Boolean = locked {
        conn.prepareStatement("DELETE FROM users WHERE id = ?").use { ps ->
            ps.setLong(1, id)
            ps.executeUpdate() > 0
        }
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

    /** Returns false (and changes nothing) when the new nickname belongs to somebody else. */
    fun updateProfile(id: Long, nickname: String, avatar: Int, photo: String?): Boolean = transaction {
        if (nicknameTaken(nickname, exceptId = id)) return@transaction false
        conn.prepareStatement("UPDATE users SET nickname=?, avatar=?, photo=? WHERE id=?").use { ps ->
            ps.setString(1, nickname)
            ps.setInt(2, avatar)
            ps.setString(3, photo)
            ps.setLong(4, id)
            ps.executeUpdate()
        }
        true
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

    /** Marks a token as used now and makes it permanent. */
    fun touchSession(tokenHash: String, now: Long) = locked {
        conn.prepareStatement("UPDATE sessions SET last_used=?, expires_at=? WHERE token_hash=?").use { ps ->
            ps.setLong(1, now)
            ps.setLong(2, AuthService.NEVER)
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

        /** Stored in pwd_hash of invite-code members: never equals any hash, so password login cannot exist. */
        const val NO_PASSWORD = "!"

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
            // v4 (2.0.0): AI models the server's AI administrators add from the app; keys are encrypted.
            listOf(
                """CREATE TABLE ai_models (
                    id TEXT PRIMARY KEY,
                    position INTEGER NOT NULL,
                    name TEXT NOT NULL,
                    base_url TEXT NOT NULL,
                    model TEXT NOT NULL,
                    key_enc TEXT,
                    assist TEXT NOT NULL,
                    daily_limit INTEGER NOT NULL,
                    timeout_seconds INTEGER NOT NULL,
                    temperature REAL,
                    max_tokens INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    updated_by INTEGER NOT NULL,
                    reasoning_effort TEXT
                )""",
            ),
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

/** One AI model added by an administrator; [keyEnc] is the API key sealed by [AiKeyCipher]. */
data class AiModelRow(
    val id: String,
    val position: Int,
    val name: String,
    val baseUrl: String,
    val model: String,
    val keyEnc: String?,
    val assist: String,
    val dailyLimit: Int,
    val timeoutSeconds: Int,
    val temperature: Double?,
    val maxTokens: Int,
    val updatedAt: Long,
    val updatedBy: Long,
    /** low / medium / high; null sends none. */
    val reasoningEffort: String? = null,
) {
    override fun toString() = "AiModelRow($id, $name, $model)"
}
