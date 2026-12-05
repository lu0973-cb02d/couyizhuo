package com.kc.board.server

import io.ktor.http.HttpStatusCode
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore

data class AuthContext(val user: UserRow, val tokenHash: String)

data class IssuedSession(val token: String, val expiresAt: Long, val user: UserRow)

/** A reset mail the caller should deliver (asynchronously). */
data class PendingMail(val to: String, val subject: String, val body: String)

/** Account logic. All methods block; call them from an IO dispatcher. */
class AuthService(
    private val db: Database,
    private val hasher: PasswordHasher,
    private val settings: Settings,
    private val mailEnabled: Boolean,
    private val limiter: RateLimiter,
    private val clock: () -> Long,
) {
    private val random = SecureRandom()

    /** Limits concurrent PBKDF2 runs so a burst of logins cannot starve the 2-core box. */
    private val hashSlots = Semaphore(2)

    private fun <T> hashing(block: () -> T): T {
        hashSlots.acquire()
        try {
            return block()
        } finally {
            hashSlots.release()
        }
    }

    // ---- rate limiting ---------------------------------------------------------------------

    private fun tooMany(): ApiException = ApiException(HttpStatusCode.TooManyRequests, "rate_limited", "请求过于频繁，请稍后再试")

    private fun limit(action: String, ip: String, username: String?) {
        val r = settings.rate
        if (!limiter.tryAcquire("$action:ip:$ip", r.ipBurst, r.ipPerMinute / 60.0)) throw tooMany()
        if (username != null) {
            val key = "$action:user:${username.trim().lowercase().take(64)}"
            val ok = if (action == "forgot") {
                limiter.tryAcquire(key, r.forgotBurst, r.forgotPerHour / 3600.0)
            } else {
                limiter.tryAcquire(key, r.userBurst, r.userPerMinute / 60.0)
            }
            if (!ok) throw tooMany()
        }
    }

    // ---- sessions --------------------------------------------------------------------------

    private fun issue(user: UserRow): IssuedSession {
        val raw = ByteArray(32).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val now = clock()
        val exp = now + SESSION_TTL_MS
        db.insertSession(sha256Hex(token), user.id, now, exp)
        return IssuedSession(token, exp, user)
    }

    fun authenticate(token: String): AuthContext? {
        if (token.isEmpty() || token.length > 128) return null
        val hash = sha256Hex(token)
        val now = clock()
        val s = db.findSession(hash, now) ?: return null
        if (now - s.lastUsed > TOUCH_INTERVAL_MS) db.touchSession(hash, now, now + SESSION_TTL_MS)
        return AuthContext(s.user, hash)
    }

    fun logout(ctx: AuthContext) = db.deleteSession(ctx.tokenHash)

    // ---- account flows ---------------------------------------------------------------------

    fun register(ip: String, username: String, password: String, nickname: String?, email: String?, invite: String?): IssuedSession {
        limit("register", ip, username)
        val invCode = settings.inviteCode
        if (invCode != null && !MessageDigest.isEqual(invCode.toByteArray(), (invite ?: "").toByteArray())) {
            throw ApiException(HttpStatusCode.Forbidden, "bad_invite", "邀请码不正确")
        }
        val name = Validation.username(username)
        Validation.password(password)
        val nick = nickname?.takeIf { it.isNotBlank() }?.let(Validation::nickname) ?: name
        val mail = email?.let(Validation::email)
        val hash = hashing { hasher.hash(password) }
        val user = db.createUser(name, hash, mail, nick, clock())
            ?: throw ApiException(HttpStatusCode.Conflict, "username_taken", "用户名已被占用")
        return issue(user)
    }

    fun login(ip: String, username: String, password: String): IssuedSession {
        limit("login", ip, username)
        val user = db.findUserByName(username.trim())
        val ok = hashing {
            if (user == null) {
                hasher.verifyDummy(password)
                false
            } else {
                hasher.verify(password, user.pwdHash)
            }
        }
        if (!ok || user == null) throw ApiException(HttpStatusCode.Unauthorized, "bad_credentials", "用户名或密码错误")
        if (hasher.needsRehash(user.pwdHash)) db.updatePassword(user.id, hashing { hasher.hash(password) })
        return issue(user)
    }

    fun updateProfile(ctx: AuthContext, nickname: String?, avatar: Int?, email: String?, photo: String? = null): UserRow {
        val u = ctx.user
        val nick = nickname?.let(Validation::nickname) ?: u.nickname
        val av = avatar?.let(Validation::avatar) ?: u.avatar
        val mail = if (email == null) u.email else Validation.email(email)
        val pic = when (photo) { null -> u.photo; "" -> null; else -> Validation.photo(photo) }
        db.updateProfile(u.id, nick, av, mail, pic)
        return db.findUserById(u.id)!!
    }

    fun changePassword(ctx: AuthContext, ip: String, oldPassword: String, newPassword: String) {
        limit("password", ip, ctx.user.username)
        Validation.password(newPassword)
        val ok = hashing { hasher.verify(oldPassword, ctx.user.pwdHash) }
        if (!ok) throw ApiException(HttpStatusCode.Forbidden, "wrong_password", "旧密码不正确")
        db.updatePassword(ctx.user.id, hashing { hasher.hash(newPassword) })
        db.deleteSessionsOfUser(ctx.user.id, keepTokenHash = ctx.tokenHash)
    }

    /**
     * Starts a password recovery. Returns the mail to send, or null when nothing is to be sent
     * (unknown user or no email); callers must answer identically in both cases.
     */
    fun forgot(ip: String, username: String): PendingMail? {
        if (!mailEnabled) throw ApiException(HttpStatusCode.ServiceUnavailable, "mail_disabled", "服务器未开启邮件找回")
        limit("forgot", ip, username)
        val user = db.findUserByName(username.trim()) ?: return null
        val email = user.email ?: return null
        val code = "%06d".format(random.nextInt(1_000_000))
        db.putResetCode(user.id, codeHash(user.id, code), clock() + RESET_TTL_MS)
        return PendingMail(
            to = email,
            subject = "凑一桌 · Fill the Table 密码找回验证码",
            body = "你的验证码是 $code，10 分钟内有效。\n如果这不是你本人的操作，请忽略这封邮件。",
        )
    }

    fun reset(ip: String, username: String, code: String, newPassword: String) {
        limit("reset", ip, username)
        Validation.password(newPassword)
        val invalid = ApiException(HttpStatusCode.BadRequest, "invalid_code", "验证码错误或已失效")
        val user = db.findUserByName(username.trim()) ?: throw invalid
        val row = db.getResetCode(user.id) ?: throw invalid
        if (row.expiresAt < clock() || row.attempts >= MAX_RESET_ATTEMPTS) {
            db.deleteResetCode(user.id)
            throw invalid
        }
        // Count the attempt first so a crash or race cannot give extra guesses.
        db.bumpResetAttempts(user.id)
        val given = codeHash(user.id, code.trim())
        if (!MessageDigest.isEqual(given.toByteArray(), row.codeHash.toByteArray())) {
            if (row.attempts + 1 >= MAX_RESET_ATTEMPTS) db.deleteResetCode(user.id)
            throw invalid
        }
        db.resetPassword(user.id, hashing { hasher.hash(newPassword) })
    }

    private fun codeHash(userId: Long, code: String) = sha256Hex("$userId:$code")

    companion object {
        const val SESSION_TTL_MS = 90L * 24 * 3600 * 1000
        const val RESET_TTL_MS = 10L * 60 * 1000
        const val MAX_RESET_ATTEMPTS = 5
        private const val TOUCH_INTERVAL_MS = 10L * 60 * 1000

        fun sha256Hex(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
