package com.kc.board.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PBKDF2-HMAC-SHA256 password hashing (JDK only).
 *
 * Stored format is self-describing: `pbkdf2-sha256$<iterations>$<salt b64>$<hash b64>`,
 * so the algorithm or cost can be raised later while old hashes keep verifying.
 */
class PasswordHasher(val iterations: Int = DEFAULT_ITERATIONS) {
    private val random = SecureRandom()

    init {
        require(iterations > 0)
    }

    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val dk = derive(password, salt, iterations)
        return listOf(ALGO, iterations.toString(), b64.encodeToString(salt), b64.encodeToString(dk)).joinToString("$")
    }

    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != ALGO) return false
        val iter = parts[1].toIntOrNull() ?: return false
        if (iter < 1 || iter > MAX_ITERATIONS) return false
        return try {
            val salt = Base64.getDecoder().decode(parts[2])
            val expected = Base64.getDecoder().decode(parts[3])
            val actual = derive(password, salt, iter, expected.size)
            MessageDigest.isEqual(expected, actual)
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    /** True when the stored hash uses fewer iterations than the current setting. */
    fun needsRehash(stored: String): Boolean {
        val iter = stored.split('$').getOrNull(1)?.toIntOrNull() ?: return true
        return iter < iterations
    }

    private val dummy: String by lazy { hash("dummy-password-for-timing") }

    /** Burns the same CPU as a real verification; used for unknown usernames. */
    fun verifyDummy(password: String) {
        verify(password, dummy)
    }

    private fun derive(password: String, salt: ByteArray, iter: Int, bytes: Int = HASH_BYTES): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iter, bytes * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        const val ALGO = "pbkdf2-sha256"
        const val DEFAULT_ITERATIONS = 600_000
        private const val MAX_ITERATIONS = 20_000_000
        private const val SALT_BYTES = 16
        private const val HASH_BYTES = 32
        private val b64 = Base64.getEncoder().withoutPadding()
    }
}
