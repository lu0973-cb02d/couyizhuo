package com.kc.board.shared.party

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartyTableTest {
    private fun table(): PartyTable = assertNotNull(PartyTable.create("  周五局\n", creator = 1L, nickname = "甲", mode = LedgerMode.CHIPS, chips = 500))

    @Test
    fun requestsApplyAndReportOnlyRefusals() {
        val t = table()
        assertEquals("周五局", t.title)
        assertNull(t.join(2L, "乙", 0L))
        val a = t.playerOf(1L)!!
        val b = t.playerOf(2L)!!
        // A successful operation answers null (no error) and moves the revision on.
        val before = t.revision
        assertNull(t.request(2L, "op\n" + LedgerOp.Bet(b, 100).encode(), 0L))
        assertEquals(before + 1, t.revision)
        assertEquals(100, t.ledger.pot)
        assertTrue(t.request(2L, "op\n" + LedgerOp.Bet(a, 50).encode(), 0L)!!.contains("自己"))
        assertTrue(t.request(2L, "op\nnonsense", 0L)!!.contains("无法识别"))
        assertTrue(t.request(2L, "dance", 0L)!!.contains("无法识别"))
        // Over the balance: the ledger refuses and nothing changes.
        assertEquals("这一步现在不能记，请刷新后再试", t.request(1L, "op\n" + LedgerOp.Bet(a, 501).encode(), 0L))
        assertEquals(100, t.ledger.pot)
    }

    @Test
    fun undoIsOwnStepOrCreator() {
        val t = table()
        t.join(2L, "乙", 0L)
        val a = t.playerOf(1L)!!
        val b = t.playerOf(2L)!!
        assertNull(t.act(1L, LedgerOp.Bet(a, 10), 0L))
        assertTrue(!t.canUndo(2L))
        assertTrue(t.request(2L, "undo", 0L)!!.contains("自己"))
        assertNull(t.act(2L, LedgerOp.Bet(b, 20), 0L))
        assertTrue(t.canUndo(2L) && t.canUndo(1L))
        assertNull(t.request(2L, "undo", 0L))
        assertEquals(10, t.ledger.pot)
        // The creator may take back anyone's step.
        assertNull(t.undo(1L))
        assertEquals(0, t.ledger.pot)
    }

    @Test
    fun joinsSurviveStorageAndStateParses() {
        val t = table()
        t.join(2L, "甲", 0L)
        assertEquals(listOf("甲", "甲2"), t.ledger.playerList.map { it.name })
        assertNull(t.join(2L, "又一次", 0L))
        assertEquals(2, t.ledger.playerList.size)
        val restored = assertNotNull(PartyTable.restore(t.title, t.createdBy, t.ledger.encode(), t.membersText(), t.actorsText()))
        assertEquals(t.playerOf(2L), restored.playerOf(2L))
        val view = assertNotNull(PartyView.parse(restored.state(2L, setOf(1L, 2L))))
        assertEquals(restored.playerOf(2L), view.me)
        assertTrue(!view.creator)
        assertEquals(2, view.online.size)
        assertEquals("周五局", view.title)
        assertNull(PartyView.parse("state\n1\n2"))
    }

    @Test
    fun portraitsTravelOnTheirOwnLine() {
        val t = table()
        assertNull(t.join(2L, "乙", 0L))
        assertEquals(mapOf(1 to 1L, 2 to 2L), t.bindings)
        val msg = PartyTable.face(2, "j/9j+4AA==")
        assertEquals(2 to "j/9j+4AA==", PartyTable.parseFace(msg))
        assertNull(PartyTable.parseFace("face\nx\np1"))
        assertNull(PartyTable.parseFace("face\n2"))
        // Older phones only look at the first line's kind; a face is never mistaken for a ledger.
        assertNull(PartyView.parse(msg))
        // A host (or the server) that predates portraits refuses them as an unknown request.
        assertEquals("无法识别的请求", t.request(2L, "face\np3", 0L))
    }
}
