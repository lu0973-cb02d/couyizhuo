package com.kc.board.ui

import com.kc.board.shared.party.LedgerMode
import com.kc.board.shared.party.PartyLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyStoreTest {
    private fun ledger(): PartyLedger {
        val l = PartyLedger.create(LedgerMode.CHIPS, listOf("甲", "乙|丙"), 500)!!
        assertTrue(l.bet(1, 100, 5L))
        return l
    }

    @Test
    fun recordRoundTripKeepsMetaAndLedger() {
        val meta = PartyMeta("abc1", "12-03 21:30 聚会 | 测试,x", 1234L)
        val book = PartyRecord.decode(PartyRecord.encode(meta, ledger()))!!
        assertEquals(meta, book.meta)
        assertEquals(100, book.ledger.pot)
        assertEquals(listOf("甲", "乙|丙"), book.ledger.playerList.map { it.name })
    }

    @Test
    fun malformedRecordsDecodeToNull() {
        assertNull(PartyRecord.decode(""))
        assertNull(PartyRecord.decode("PB1|x"))
        assertNull(PartyRecord.decode("XX|a|1|t|PL1"))
        assertNull(PartyRecord.decode("PB1|a|1|t|garbage"))
    }

    @Test
    fun listIsNewestFirstAndCapped() {
        val books = (1..35).map { PartyBook(PartyMeta("i$it", "t$it", it.toLong()), ledger()) }
        val out = PartyBooks.newestFirst(books)
        assertEquals(PartyBooks.MAX_BOOKS, out.size)
        assertEquals("i35", out.first().meta.id)
        assertEquals("i6", out.last().meta.id)
    }

    @Test
    fun nameProblemsFlagEmptyDuplicateAndLong() {
        val p = nameProblems(listOf("a", " a ", "", "x".repeat(25), "ok"))
        assertNotNull(p[0]); assertNotNull(p[1]); assertNotNull(p[2]); assertNotNull(p[3]); assertNull(p[4])
    }

    @Test
    fun settlementTextMentionsOpenPotAndPayments() {
        val l = ledger()
        assertTrue(l.collect(listOf(2)))
        l.bet(1, 50)
        val t = settlementText("T", l)
        assertTrue(t.contains("底池 50 尚未收"))
        assertTrue(t.contains("付给"))
    }
}
