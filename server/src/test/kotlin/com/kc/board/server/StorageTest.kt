package com.kc.board.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StorageTest {
    @Test
    fun migrationsAreIdempotentAndVersioned() {
        val f = Files.createTempFile("kboard-mig", ".db")
        f.toFile().deleteOnExit()
        Database(f.toString()).use { db ->
            assertEquals(4, db.schemaVersion())
            assertNotNull(db.createMember("bob_user", "Bob", 1L))
        }
        Database(f.toString()).use { db ->
            assertEquals(4, db.schemaVersion())
            assertNotNull(db.findUserByName("BOB_user"))
            assertNull(db.createMember("other_name", "bOb", 2L))
        }
    }

    @Test
    fun concurrentJoinsWithSameNicknameYieldOneMember() {
        val f = Files.createTempFile("kboard-conc", ".db")
        f.toFile().deleteOnExit()
        Database(f.toString()).use { db ->
            val results = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
            val threads = (1..8).map { i ->
                Thread { results.add(db.createMember("user$i", if (i % 2 == 0) "Same" else "SAME", 1L) != null) }
            }
            threads.forEach(Thread::start)
            threads.forEach(Thread::join)
            assertEquals(1, results.count { it })
        }
    }
}
