package com.kc.board.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class StorageTest {
    @Test
    fun passwordHashFormatAndVerify() {
        val h = PasswordHasher(iterations = 1000)
        val a = h.hash("correct horse")
        val b = h.hash("correct horse")
        assertNotEquals(a, b) // random salt per hash
        val parts = a.split('$')
        assertEquals(listOf("pbkdf2-sha256", "1000"), parts.take(2))
        assertEquals(4, parts.size)
        assertTrue(h.verify("correct horse", a))
        assertFalse(h.verify("correct horsf", a))
        assertFalse(h.verify("x", "garbage"))
        assertFalse(h.verify("x", "pbkdf2-sha256$1000$!!$!!"))
    }

    @Test
    fun defaultCostIsAtLeast600k() {
        assertTrue(PasswordHasher().iterations >= 600_000)
        val h = PasswordHasher()
        val stored = h.hash("a-long-enough-password")
        assertEquals("600000", stored.split('$')[1])
        assertTrue(h.verify("a-long-enough-password", stored))
        assertFalse(h.needsRehash(stored))
        assertTrue(h.needsRehash(PasswordHasher(1000).hash("x")))
    }

    @Test
    fun oldHashesAreUpgradedOnLogin() = runApi {
        registerToken("alice01")
        val old = env.db.findUserByName("alice01")!!
        assertEquals("1000", old.pwdHash.split('$')[1])
        // Simulate a server that raised the cost later.
        val stronger = PasswordHasher(iterations = 2000)
        val authService = AuthService(env.db, stronger, env.settings, false, RateLimiter(), { env.now.get() })
        authService.login("127.0.0.1", "alice01", "password123")
        assertEquals("2000", env.db.findUserByName("alice01")!!.pwdHash.split('$')[1])
    }

    @Test
    fun migrationsAreIdempotentAndVersioned() {
        val f = Files.createTempFile("kboard-mig", ".db")
        f.toFile().deleteOnExit()
        Database(f.toString()).use { db ->
            assertEquals(3, db.schemaVersion())
            assertNotNull(db.createUser("Bob", "h", null, "Bob", 1L))
        }
        Database(f.toString()).use { db ->
            assertEquals(3, db.schemaVersion())
            assertNotNull(db.findUserByName("bob"))
            assertNull(db.createUser("BOB", "h", null, "x", 2L))
        }
    }

    @Test
    fun concurrentRegistrationsOfSameNameYieldOneUser() {
        val f = Files.createTempFile("kboard-conc", ".db")
        f.toFile().deleteOnExit()
        Database(f.toString()).use { db ->
            val results = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
            val threads = (1..8).map { i ->
                Thread { results.add(db.createUser(if (i % 2 == 0) "Same" else "SAME", "h", null, "n", 1L) != null) }
            }
            threads.forEach(Thread::start)
            threads.forEach(Thread::join)
            assertEquals(1, results.count { it })
        }
    }
}
