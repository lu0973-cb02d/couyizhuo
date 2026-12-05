package com.kc.board.shared.party

import kotlin.random.Random
import kotlin.test.*

class PartyLedgerTest {
    private fun chips(vararg names: String = arrayOf("小王", "小李", "小张"), start: Int = 1000) =
        checkNotNull(PartyLedger.create(LedgerMode.CHIPS, names.toList(), start))

    private fun points(vararg names: String = arrayOf("小王", "小李", "小张")) =
        checkNotNull(PartyLedger.create(LedgerMode.POINTS, names.toList()))

    private fun balances(l: PartyLedger) = l.playerList.map { it.balance }

    private fun assertConserved(l: PartyLedger) {
        val have = l.playerList.sumOf { it.balance } + l.pot
        val want = l.playerList.sumOf { l.initialChips + it.borrowed }
        assertEquals(want, have)
    }

    @Test fun createValidatesPlayersAndChips() {
        assertNull(PartyLedger.create(LedgerMode.CHIPS, listOf("a")))
        assertNull(PartyLedger.create(LedgerMode.CHIPS, List(13) { "p$it" }))
        assertNull(PartyLedger.create(LedgerMode.CHIPS, listOf("a", "a")))
        assertNull(PartyLedger.create(LedgerMode.CHIPS, listOf("a", "  ")))
        assertNull(PartyLedger.create(LedgerMode.CHIPS, listOf("a", "b"), 0))
        assertNotNull(PartyLedger.create(LedgerMode.CHIPS, List(12) { "p$it" }))
    }

    @Test fun betCannotExceedBalanceAndTopUpAllowsMore() {
        val l = chips(start = 100)
        assertFalse(l.bet(1, 101))
        assertFalse(l.bet(1, 0))
        assertFalse(l.bet(1, -5))
        assertFalse(l.bet(9, 10))
        assertTrue(l.bet(1, 100))
        assertEquals(0, l.player(1)!!.balance)
        assertFalse(l.bet(1, 1))
        assertTrue(l.topUp(1, 50))
        assertTrue(l.bet(1, 50))
        assertEquals(150, l.pot)
        assertEquals(50, l.player(1)!!.borrowed)
        assertFalse(l.topUp(1, 0))
        assertFalse(l.topUp(1, -1))
    }

    @Test fun collectSplitsPotAndRemainderGoesToFirstWinners() {
        val l = chips()
        assertFalse(l.collect(listOf(1)))          // empty pot
        assertTrue(l.bet(1, 20)); assertTrue(l.bet(2, 20)); assertTrue(l.bet(3, 21))
        assertFalse(l.collect(emptyList()))
        assertFalse(l.collect(listOf(2, 2)))
        assertFalse(l.collect(listOf(2, 9)))
        assertTrue(l.collect(listOf(2, 3)))
        assertEquals(listOf(980, 1011, 1009), balances(l))
        assertEquals(0, l.pot)
        assertEquals(2, l.round)
        assertEquals("第 1 轮 · 小李、小张 平分底池 61", l.history.last().text)
        assertTrue(l.bet(1, 10)); assertTrue(l.bet(2, 10)); assertTrue(l.bet(3, 10))
        assertTrue(l.collect(listOf(3, 1)))        // 30 / 2 = 15 each, no remainder
        assertEquals(listOf(985, 1001, 1014), balances(l))
        // 3 winners of 10: remainder 1 goes to the first listed winner.
        assertTrue(l.bet(1, 5)); assertTrue(l.bet(2, 5))
        assertTrue(l.collect(listOf(3, 2, 1)))
        assertEquals(listOf(983, 999, 1018), balances(l))
        assertConserved(l)
    }

    @Test fun voidRoundRefundsBets() {
        val l = chips()
        assertFalse(l.voidRound())
        l.bet(1, 30); l.bet(3, 70)
        assertEquals(100, l.pot)
        assertTrue(l.voidRound())
        assertEquals(listOf(1000, 1000, 1000), balances(l))
        assertEquals(0, l.pot)
        assertEquals(2, l.round)
        assertEquals("第 1 轮 作废，退回 小王 30、小张 70", l.history.last().text)
    }

    @Test fun transferMovesChipsWithinBalance() {
        val l = chips(start = 100)
        assertFalse(l.transfer(1, 1, 5))
        assertFalse(l.transfer(1, 2, 101))
        assertFalse(l.transfer(1, 2, 0))
        assertFalse(l.transfer(1, 8, 5))
        assertTrue(l.transfer(1, 2, 60))
        assertEquals(listOf(40, 160, 100), balances(l))
        assertFalse(l.transfer(1, 2, 41))
        assertEquals("小王 转给 小李 60", l.history.last().text)
        assertEquals(60, l.history.last().amount)
    }

    @Test fun historyHasChineseTextAndStructuredFields() {
        val l = chips()
        l.bet(1, 20, time = 111L)
        l.topUp(2, 500, time = 222L)
        val a = l.history[0]
        assertEquals(OpType.BET, a.type)
        assertEquals(listOf(1), a.playerIds)
        assertEquals(20, a.amount)
        assertEquals(1, a.round)
        assertEquals(111L, a.time)
        assertEquals("第 1 轮 · 小王 下注 20", a.text)
        assertEquals("小李 补码 500", l.history[1].text)
        assertEquals(222L, l.history[1].time)
    }

    @Test fun playerManagement() {
        val l = chips(start = 100)
        val id = l.addPlayer("小赵")
        assertEquals(4, id)
        assertEquals(100, l.player(4)!!.balance)
        assertNull(l.addPlayer("小赵"))
        assertNull(l.addPlayer("   "))
        assertTrue(l.rename(4, "小钱"))
        assertFalse(l.rename(4, "小王"))
        assertTrue(l.rename(4, "小钱"))            // same name for itself is fine
        assertFalse(l.rename(77, "x"))
        // Cannot leave with an open bet or when not square.
        l.bet(4, 10)
        assertFalse(l.removePlayer(4))
        l.voidRound()
        assertTrue(l.removePlayer(4))
        assertNull(l.player(4))
        l.topUp(3, 20)
        assertTrue(l.removePlayer(3))               // balance == initial + borrowed
        l.transfer(1, 2, 5)
        assertFalse(l.removePlayer(1))              // not square, and only 2 left
        assertFalse(l.removePlayer(2))
        assertEquals(2, l.playerList.size)
        // Ids are not reused after removal within a replay-free run.
        assertEquals(5, l.addPlayer("新人"))
    }

    @Test fun playerCapIs12() {
        val l = chips(*Array(12) { "p$it" })
        assertNull(l.addPlayer("extra"))
    }

    @Test fun chipOpsRefusedInPointsModeAndViceVersa() {
        val p = points()
        assertFalse(p.bet(1, 5)); assertFalse(p.topUp(1, 5)); assertFalse(p.transfer(1, 2, 1))
        val c = chips()
        assertFalse(c.recordRound(mapOf(1 to 5, 2 to -5)))
        assertFalse(c.recordDoudizhu(1, true, 1, 1, listOf(1, 2, 3)))
    }

    @Test fun recordRoundNeedsZeroSumAndKnownPlayers() {
        val l = points()
        assertFalse(l.recordRound(mapOf(1 to 10, 2 to -5)))
        assertFalse(l.recordRound(mapOf(1 to 10, 9 to -10)))
        assertFalse(l.recordRound(emptyMap()))
        assertFalse(l.recordRound(mapOf(1 to 0, 2 to 0)))
        assertTrue(l.recordRound(mapOf(1 to 10, 2 to -4, 3 to -6), note = "麻将"))
        assertEquals(listOf(10, -4, -6), l.playerList.map { it.net })
        assertEquals("第 1 局 · 小王 +10、小李 -4、小张 -6 · 麻将", l.history.last().text)
        assertEquals(2, l.round)
    }

    @Test fun doudizhuScoresSumToZero() {
        val l = points()
        assertTrue(l.recordDoudizhu(1, true, 2, 4, listOf(1, 2, 3)))
        assertEquals(listOf(16, -8, -8), l.playerList.map { it.net })
        assertEquals("斗地主 · 地主 小王 胜 · 底分 2 ×4", l.history.last().text)
        assertTrue(l.recordDoudizhu(2, false, 1, 2, listOf(1, 2, 3)))
        assertEquals(listOf(18, -12, -6), l.playerList.map { it.net })
        assertEquals(0, l.playerList.sumOf { it.net })
        assertFalse(l.recordDoudizhu(4, true, 1, 1, listOf(1, 2, 3)))
        assertFalse(l.recordDoudizhu(1, true, 0, 1, listOf(1, 2, 3)))
        assertFalse(l.recordDoudizhu(1, true, 1, 0, listOf(1, 2, 3)))
        assertFalse(l.recordDoudizhu(1, true, 1, 1, listOf(1, 1, 3)))
        assertFalse(l.recordDoudizhu(1, true, 1_000_000, 1_000_000, listOf(1, 2, 3)))
        // Four players: landlord wins 3 x unit.
        val q = points("a", "b", "c", "d")
        assertTrue(q.recordDoudizhu(2, false, 3, 1, listOf(1, 2, 3, 4)))
        assertEquals(listOf(3, -9, 3, 3), q.playerList.map { it.net })
    }

    @Test fun undoWalksBackToStartAndMatchesReplay() {
        val l = chips()
        val start = l.encode()
        assertFalse(l.undo())
        val steps = mutableListOf(l.encode())
        l.bet(1, 10); steps += l.encode()
        l.bet(2, 10); steps += l.encode()
        l.collect(listOf(2)); steps += l.encode()
        l.topUp(3, 40); steps += l.encode()
        l.addPlayer("小赵"); steps += l.encode()
        l.transfer(4, 1, 30); steps += l.encode()
        for (i in steps.size - 2 downTo 0) {
            assertTrue(l.undo())
            assertEquals(steps[i], l.encode())
            // A ledger replayed from the encoded log has identical state.
            val twin = checkNotNull(PartyLedger.decode(l.encode()))
            assertEquals(l.playerList, twin.playerList)
            assertEquals(l.history, twin.history)
        }
        assertEquals(start, l.encode())
        assertFalse(l.canUndo)
        assertEquals(listOf(1000, 1000, 1000), balances(l))
        assertEquals(1, l.round)
    }

    @Test fun undoWorksAfterDecode() {
        val l = chips()
        l.bet(1, 10); l.bet(2, 10); l.collect(listOf(1))
        val d = checkNotNull(PartyLedger.decode(l.encode()))
        assertTrue(d.undo())
        assertEquals(20, d.pot)
        assertEquals(2, d.history.size)
        assertEquals(1, d.round)
    }

    @Test fun transfersConserveAndStayWithinNMinusOne() {
        val l = chips("a", "b", "c", "d", "e")
        l.transfer(1, 2, 300); l.transfer(3, 2, 100); l.topUp(4, 50); l.transfer(5, 4, 20)
        val plan = l.transfers()
        assertTrue(plan.size <= 4)
        assertEquals(plan.sumOf { it.amount }, l.nets().values.filter { it > 0 }.sum())
        val settled = l.nets().toMutableMap()
        for (p in plan) { settled[p.from] = settled.getValue(p.from) + p.amount; settled[p.to] = settled.getValue(p.to) - p.amount }
        assertTrue(settled.values.all { it == 0 })
        assertTrue(plan.all { it.amount > 0 && it.from != it.to })
        // Biggest debtor pays biggest creditor first.
        val n = l.nets()
        assertEquals(n.maxByOrNull { it.value }!!.key, plan.first().to)
    }

    @Test fun transfersRandomPointsAreSettledInAtMostNMinusOne() {
        val rnd = Random(7)
        repeat(50) {
            val n = rnd.nextInt(2, 9)
            val l = checkNotNull(PartyLedger.create(LedgerMode.POINTS, List(n) { "p$it" }))
            repeat(rnd.nextInt(1, 8)) {
                val ids = (1..n).shuffled(rnd).take(rnd.nextInt(2, n + 1))
                val ds = ids.dropLast(1).map { it to rnd.nextInt(-20, 21) }
                val last = ids.last() to -ds.sumOf { it.second }
                l.recordRound((ds + last).toMap())
            }
            val settled = l.nets().toMutableMap()
            val plan = l.transfers()
            assertTrue(plan.size <= maxOf(0, n - 1))
            for (p in plan) { settled[p.from] = settled.getValue(p.from) + p.amount; settled[p.to] = settled.getValue(p.to) - p.amount }
            assertTrue(settled.values.all { it == 0 })
        }
    }

    @Test fun openPotIsVisibleInNetsAndTransfersTreatItAsReturned() {
        val l = chips()
        l.bet(1, 100)
        assertTrue(l.potOpen)
        assertEquals(-100, l.net(1))
        assertEquals(-100, l.nets()[1])
        assertEquals(0, l.nets(includePot = true)[1])
        assertTrue(l.transfers().isEmpty())
    }

    @Test fun netCountsBorrowedChips() {
        val l = chips(start = 100)
        l.topUp(1, 100)
        l.transfer(2, 1, 30)
        assertEquals(30, l.net(1))
        assertEquals(-30, l.net(2))
    }

    @Test fun encodeDecodeRoundTripWithSpecialNames() {
        val l = checkNotNull(PartyLedger.create(LedgerMode.CHIPS, listOf("A|B,C", "100%25 %7C", "小 王"), 500))
        l.bet(1, 5, 1L); l.bet(2, 7, 2L)
        l.rename(3, "x|y,z%0A")
        l.collect(listOf(2, 1), 3L)
        l.topUp(3, 9, Long.MAX_VALUE)
        val d = checkNotNull(PartyLedger.decode(l.encode()))
        assertEquals(l.encode(), d.encode())
        assertEquals(l.playerList, d.playerList)
        assertEquals(l.history, d.history)
        assertEquals("x|y,z%0A", d.player(3)!!.name)
        assertEquals("A|B,C", d.player(1)!!.name)
        assertEquals(Long.MAX_VALUE, d.history.last().time)
    }

    @Test fun controlCharactersInNamesAreRejected() {
        val l = chips()
        assertNull(l.addPlayer("a\nb"))
        assertFalse(l.rename(1, "a\tb"))
        assertNull(PartyLedger.create(LedgerMode.CHIPS, listOf("a\nb", "c")))
    }

    @Test fun emptyLogAndPointsRoundTrip() {
        val l = chips()
        assertEquals(l.encode(), checkNotNull(PartyLedger.decode(l.encode())).encode())
        val p = points()
        p.recordDoudizhu(3, true, 1, 8, listOf(1, 2, 3), 5L)
        p.recordRound(mapOf(1 to 3, 2 to -3), "note|with,sep")
        val d = checkNotNull(PartyLedger.decode(p.encode()))
        assertEquals(LedgerMode.POINTS, d.mode)
        assertEquals(p.playerList, d.playerList)
        assertEquals(p.history, d.history)
    }

    @Test fun longLogRoundTrip() {
        val l = chips(start = 100000)
        repeat(300) { i ->
            l.bet(1 + i % 3, 5, i.toLong())
            l.bet(1 + (i + 1) % 3, 5, i.toLong())
            if (i % 2 == 0) l.collect(listOf(1 + i % 3), i.toLong()) else l.voidRound(i.toLong())
        }
        assertEquals(900, l.history.size)
        val d = checkNotNull(PartyLedger.decode(l.encode()))
        assertEquals(l.encode(), d.encode())
        assertEquals(l.playerList, d.playerList)
        assertEquals(l.history.map { it.text }, d.history.map { it.text })
    }

    @Test fun invalidEncodingsDecodeToNull() {
        val good = chips().also { it.bet(1, 5) }.encode()
        assertNotNull(PartyLedger.decode(good))
        // A shared ledger starts with only its creator, so one player is a valid stored ledger.
        assertEquals(1, PartyLedger.decode("PL1|C|1000|1|a|0")?.playerList?.size)
        val bad = listOf(
            "", "PL1", "PL2|C|1000|2|a|b|0", "garbage", "|||",
            good.substring(0, good.length - 3),
            good.replace("PL1", "XX1"),
            "PL1|Z|1000|2|a|b|0",
            "PL1|C|1000|0|0",                           // no players at all
            "PL1|C|1000|2|a|a|0",                       // duplicate names
            "PL1|C|0|2|a|b|0",                          // zero chips
            "PL1|C|1000|2|a|b|1|0|B%7C1%7C99999",       // illegal bet (over balance)
            "PL1|C|1000|2|a|b|1|0|Q%7C1",               // unknown op
            "PL1|C|1000|2|a|b|1|zz|B%7C1%7C5",          // bad time
            "PL1|C|1000|2|a|b|5|0|B%7C1%7C5",           // count larger than data
            "PL1|C|1000|2|a|b|1|0|B%7C1%7C5%7C9",       // trailing op field
            "PL1|C|x|2|a|b|0",
        )
        for (t in bad) assertNull(PartyLedger.decode(t), t)
    }

    @Test fun opEncodeDecodeRoundTripAndRejectsGarbage() {
        val ops = listOf(
            LedgerOp.AddPlayer("a|b,c%"), LedgerOp.Rename(2, "新名"), LedgerOp.RemovePlayer(3),
            LedgerOp.Bet(1, 20), LedgerOp.Collect(listOf(3, 1)), LedgerOp.Collect(emptyList()),
            LedgerOp.Transfer(1, 2, 3), LedgerOp.TopUp(1, 500), LedgerOp.VoidRound,
            LedgerOp.Round(listOf(1 to 5, 2 to -5), "n|ote"), LedgerOp.Round(emptyList(), ""),
            LedgerOp.Doudizhu(1, false, 2, 4, listOf(1, 2, 3)),
        )
        for (op in ops) assertEquals(op, LedgerOp.decode(op.encode()), op.encode())
        for (t in listOf("", "B", "B|x|1", "B|1|2|3", "Z", "D|1|2|1|1|1,2", "R||1,2|3", "C|a,b"))
            assertNull(LedgerOp.decode(t), t)
    }

    @Test fun decodedOpAppliesLikeTheOriginal() {
        val a = chips(); val b = chips()
        val op = LedgerOp.Bet(1, 40)
        assertTrue(a.apply(op))
        assertTrue(b.apply(checkNotNull(LedgerOp.decode(op.encode()))))
        assertEquals(a.encode(), b.encode())
        assertFalse(b.apply(LedgerOp.Bet(1, 5000)))
        assertEquals(a.encode(), b.encode())
    }

    @Test fun randomChipOperationsConserveTotal() {
        val rnd = Random(20240607)
        val l = chips(start = 200)
        var accepted = 0
        repeat(3000) { i ->
            val before = l.encode()
            val id = { rnd.nextInt(0, 15) }
            val ok = when (rnd.nextInt(10)) {
                0, 1, 2 -> l.bet(id(), rnd.nextInt(-5, 120), i.toLong())
                3 -> l.collect(List(rnd.nextInt(0, 4)) { id() }, i.toLong())
                4 -> l.transfer(id(), id(), rnd.nextInt(-5, 150), i.toLong())
                5 -> l.topUp(id(), rnd.nextInt(-5, 300), i.toLong())
                6 -> l.voidRound(i.toLong())
                7 -> if (rnd.nextInt(3) == 0) l.addPlayer("n$i") != null else l.rename(id(), "r${rnd.nextInt(40)}")
                8 -> l.removePlayer(id())
                else -> l.undo()
            }
            if (ok) accepted++ else assertEquals(before, l.encode())
            assertTrue(l.playerList.all { it.balance >= 0 && it.bet >= 0 })
            assertTrue(l.playerList.size in 2..12)
            assertConserved(l)
            assertEquals(0, l.nets(includePot = true).values.sum())
        }
        assertTrue(accepted > 300)
        val d = checkNotNull(PartyLedger.decode(l.encode()))
        assertEquals(l.playerList, d.playerList)
        assertEquals(l.history, d.history)
        while (l.undo()) assertConserved(l)
        assertEquals(listOf(200, 200, 200), balances(l))
    }

    @Test fun randomPointsOperationsStayZeroSum() {
        val rnd = Random(99)
        val l = points("a", "b", "c", "d")
        repeat(500) {
            val ids = (1..4).shuffled(rnd).take(3)
            if (rnd.nextBoolean()) l.recordDoudizhu(ids[0], rnd.nextBoolean(), rnd.nextInt(0, 5), rnd.nextInt(0, 9), ids)
            else l.recordRound(mapOf(ids[0] to 5, ids[1] to -2, ids[2] to rnd.nextInt(-5, 0)))
            assertEquals(0, l.playerList.sumOf { it.net })
        }
        assertTrue(l.history.isNotEmpty())
        val d = checkNotNull(PartyLedger.decode(l.encode()))
        assertEquals(l.playerList, d.playerList)
    }
}
