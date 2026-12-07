package com.kc.board.server

import io.ktor.http.HttpStatusCode
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class AuthContext(val user: UserRow, val tokenHash: String)

/** [expiresAt] is [AuthService.NEVER]: identity tokens do not expire (the owner revokes them with `remove-member`). */
data class IssuedSession(val token: String, val expiresAt: Long, val user: UserRow)

/** Identity logic for the invite-code build. All methods block; call them from an IO dispatcher. */
class AuthService(
    private val db: Database,
    private val settings: Settings,
    private val limiter: RateLimiter,
    private val clock: () -> Long,
) {
    private val random = SecureRandom()

    // ---- rate limiting ---------------------------------------------------------------------

    /** Every join / identity-import attempt of an IP counts, right or wrong: at most [RateSettings.joinPerHour] per hour. */
    private fun limitJoin(ip: String) {
        val r = settings.rate
        if (!limiter.tryAcquire("join:ip:$ip", r.joinBurst, r.joinPerHour / 3600.0)) {
            throw ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "尝试次数过多，请稍后再试")
        }
    }

    // ---- sessions --------------------------------------------------------------------------

    private fun issue(user: UserRow): IssuedSession {
        val raw = ByteArray(32).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        db.insertSession(sha256Hex(token), user.id, clock(), NEVER)
        return IssuedSession(token, NEVER, user)
    }

    fun authenticate(token: String): AuthContext? {
        if (token.isEmpty() || token.length > 128) return null
        val hash = sha256Hex(token)
        val now = clock()
        val s = db.findSession(hash, now) ?: return null
        // Sessions of 1.5.0 still carry an expiry: make them permanent on first use.
        if (s.expiresAt != NEVER || now - s.lastUsed > TOUCH_INTERVAL_MS) db.touchSession(hash, now)
        return AuthContext(s.user, hash)
    }

    fun logout(ctx: AuthContext) = db.deleteSession(ctx.tokenHash)

    // ---- joining ---------------------------------------------------------------------------

    private fun inviteMatches(given: String?): Boolean {
        val expected = settings.inviteCode.trim()
        if (expected.isEmpty()) return false // fail closed: a server without a code lets nobody in
        val sha = MessageDigest.getInstance("SHA-256")
        val a = sha.digest(expected.toByteArray(Charsets.UTF_8))
        val b = sha.digest((given ?: "").trim().toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(a, b) // constant time; hashing first hides the length too
    }

    /** Joins with the server's invite code and a nickname (unique per server, case-insensitive). */
    fun join(ip: String, inviteCode: String?, nickname: String?): IssuedSession {
        limitJoin(ip)
        if (!inviteMatches(inviteCode)) throw ApiException(HttpStatusCode.Forbidden, "bad_invite", "邀请码不正确")
        val nick = Validation.nickname(nickname ?: "")
        val user = db.createMember(newUsername(), nick, clock())
            ?: throw ApiException(HttpStatusCode.Conflict, "nickname_taken", "这个昵称已被占用，换一个吧")
        return issue(user)
    }

    /** Takes over an existing identity from its identity code (the token itself); the member stays the same. */
    fun importIdentity(ip: String, identityCode: String): IssuedSession {
        limitJoin(ip)
        val token = identityCode.trim()
        val ctx = authenticate(token)
            ?: throw ApiException(HttpStatusCode.Forbidden, "bad_identity", "身份码无效，或这个身份已被移出")
        return IssuedSession(token, NEVER, ctx.user)
    }

    private fun newUsername(): String = "u" + ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    // ---- profile ---------------------------------------------------------------------------

    fun updateProfile(ctx: AuthContext, nickname: String?, avatar: Int?, photo: String? = null): UserRow {
        val u = ctx.user
        val nick = nickname?.let(Validation::nickname) ?: u.nickname
        val av = avatar?.let(Validation::avatar) ?: u.avatar
        val pic = when (photo) { null -> u.photo; "" -> null; else -> Validation.photo(photo) }
        if (!db.updateProfile(u.id, nick, av, pic)) {
            throw ApiException(HttpStatusCode.Conflict, "nickname_taken", "这个昵称已被占用，换一个吧")
        }
        return db.findUserById(u.id)!!
    }

    companion object {
        /** Expiry stored for identity tokens. */
        const val NEVER = Long.MAX_VALUE
        private const val TOUCH_INTERVAL_MS = 10L * 60 * 1000

        fun sha256Hex(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
