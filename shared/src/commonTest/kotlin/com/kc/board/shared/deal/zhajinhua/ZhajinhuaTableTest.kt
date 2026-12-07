package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.FoldReveal
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun cards(text: String): List<Card> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    .map { requireNotNull(Card.decode(it)) { "bad card $it" } }

private val base = ZhajinhuaRules()

/** 三座：0 号散牌 742，1 号对 K，2 号豹子 A。庄位为 0 号，第一位行动者是 1 号。 */
private const val S3 = "7S 4H 2D  KS KH 2C  AS AH AD"

private fun table(script: String = S3, rules: ZhajinhuaRules = base, seats: Int = 3) =
    ZhajinhuaTable.withDeck(rules, seats, cards(script))

private fun ZhajinhuaTable.v(viewer: Int = DealSession.PUBLIC) = requireNotNull(ZhajinhuaViewCodec.decode(view(viewer)))

private fun ZhajinhuaTable.ok(seat: Int, move: String) {
    val r = revision
    assertTrue(act(seat, move), "move $move by $seat rejected")
    assertEquals(r + 1, revision)
}

private fun ZhajinhuaTable.noChange(seat: Int, move: String) {
    val r = revision
    val before = encode()
    assertFalse(act(seat, move), "move $move by $seat should be illegal")
    assertEquals(r, revision)
    assertEquals(before, encode())
}

private fun cat(s: String, rules: ZhajinhuaRules = base) = ZhajinhuaHands.category(cards(s), rules)
private fun cmp(a: String, b: String, rules: ZhajinhuaRules = base) =
    ZhajinhuaHands.compare(cards(a), cards(b), rules)

private fun ZhajinhuaTable.finishByFolding() {
    while (v().phase == ZhajinhuaPhase.BETTING) ok(v().active, "f")
}

private fun ZhajinhuaTable.allNext() {
    for (s in waiting().toList()) ok(s, "n")
}

class ZhajinhuaTableTest {

    // ------------------------------------------------------------ hands

    @Test fun categories() {
        assertEquals(ZhajinhuaCategory.TRIPS, cat("AS AH AD"))
        assertEquals(ZhajinhuaCategory.STRAIGHT_FLUSH, cat("5S 4S 3S"))
        assertEquals(ZhajinhuaCategory.FLUSH, cat("AS 9S 2S"))
        assertEquals(ZhajinhuaCategory.STRAIGHT, cat("5S 4H 3D"))
        assertEquals(ZhajinhuaCategory.STRAIGHT, cat("AS KH QD"))
        assertEquals(ZhajinhuaCategory.STRAIGHT, cat("AS 2H 3D"))
        assertEquals(ZhajinhuaCategory.STRAIGHT_FLUSH, cat("AS 2S 3S"))
        assertEquals(ZhajinhuaCategory.PAIR, cat("9S 9H 2D"))
        assertEquals(ZhajinhuaCategory.PAIR, cat("2S 9H 9D"))
        assertEquals(ZhajinhuaCategory.HIGH, cat("9S 7H 2D"))
        assertEquals(ZhajinhuaCategory.HIGH, cat("KS AH 2D")) // 不循环
        assertEquals(ZhajinhuaCategory.HIGH, cat("QS KH 2D"))
    }

    @Test fun categoryOrderAndSameCategory() {
        assertTrue(cmp("2S 2H 2D", "AS KS QS") > 0)   // 豹子 > 顺金
        assertTrue(cmp("5S 4S 3S", "AS 9S 2S") > 0)   // 顺金 > 金花
        assertTrue(cmp("3S 9S 2S", "AS KH QD") > 0)   // 金花 > 顺子
        assertTrue(cmp("4S 3H 2D", "AS AH KD") > 0)   // 顺子 > 对子
        assertTrue(cmp("2S 2H 3D", "AS KH 9D") > 0)   // 对子 > 散牌
        assertTrue(cmp("KS KH 2D", "QS QH AD") > 0)
        assertTrue(cmp("AS 3H 3D", "KS KH 2D") < 0)
        assertTrue(cmp("AS AH 2D", "AC AD 3S") < 0)   // 对相同比单张
        assertTrue(cmp("2S 3H 3D", "3S 2H 2D") > 0)
        assertTrue(cmp("AS 9H 2D", "AC 8H 7D") > 0)
        assertTrue(cmp("KS 9H 4D", "KC 9D 3S") > 0)
        assertTrue(cmp("AS KS 2S", "AH QH JH") > 0)   // 金花逐张比
        assertTrue(cmp("AS AH AD", "KS KH KD") > 0)
        assertTrue(cmp("AS KH QD", "KS QH JD") > 0)   // QKA 最大顺子
        assertTrue(cmp("5S 4H 3D", "4S 3H 2D") > 0)
    }

    @Test fun a23Rules() {
        val low = base.copy(a23 = A23Rule.LOWEST)
        assertTrue(cmp("AS 2H 3D", "2S 3H 4D", low) < 0)
        assertTrue(cmp("AS 2H 3D", "AS AH KD", low) > 0)
        val second = base.copy(a23 = A23Rule.SECOND)
        assertTrue(cmp("AS 2H 3D", "KS QH JD", second) > 0)
        assertTrue(cmp("AS 2H 3D", "AS KH QD", second) < 0)
        assertTrue(cmp("AS 2H 3D", "2S 3H 4D", second) > 0)
        assertTrue(cmp("AS 2H 3D", "3D 2C AH", second) == 0)
        assertTrue(cmp("AS 2S 3S", "AH 2H 3H", low) == 0)
    }

    @Test fun beats235() {
        assertTrue(cmp("2S 3H 5D", "AS AH AD") > 0)
        assertTrue(cmp("AS AH AD", "2S 3H 5D") < 0)
        assertTrue(cmp("2S 3H 5D", "9S 9H 2D") < 0)
        assertTrue(cmp("2S 3H 5D", "AS KH 4D") < 0)
        assertTrue(cmp("2S 3H 5D", "7S 4H 2D") < 0)
        assertTrue(cmp("2S 3H 5D", "5S 4S 3S") < 0)
        assertTrue(cmp("2S 3H 5D", "3S 3H 2D") < 0)
        assertTrue(cmp("2S 3S 5S", "AS AH AD") < 0) // 同花 235 不算杂色
        val off = base.copy(beats235 = false)
        assertTrue(cmp("2S 3H 5D", "AS AH AD", off) < 0)
        assertTrue(cmp("2S 2H 2D", "2S 3H 5D", off) > 0)
        assertTrue(cmp("2S 3H 5D", "2C 3D 5H") == 0)
    }

    @Test fun tiesIgnoreSuits() {
        assertEquals(0, cmp("AS KD 5C", "AH KS 5D"))
        assertEquals(0, cmp("9S 9H 2D", "9C 9D 2S"))
        assertEquals(0, cmp("5S 4S 3S", "5H 4H 3H"))
    }

    // ------------------------------------------------------------ betting basics

    @Test fun startAndBasicCalls() {
        val t = table()
        val v = t.v(1)
        assertEquals(1, v.hand)
        assertEquals(ZhajinhuaPhase.BETTING, v.phase)
        assertEquals(0, v.dealer)
        assertEquals(1, v.active)
        assertEquals(1, v.round)
        assertEquals(10, v.unit)
        assertEquals(30, v.pot)
        assertEquals(List(3) { 990 }, v.seats.map { it.balance })
        assertEquals(List(3) { 10 }, v.seats.map { it.stake })
        assertEquals(10, v.callCost)
        assertNull(v.seats[1].cards)
        assertEquals(setOf(1), t.waiting())
        assertFalse(t.betweenHands)
        assertEquals(
            listOf(
                ZhajinhuaMove.Look, ZhajinhuaMove.Call, ZhajinhuaMove.Raise(20), ZhajinhuaMove.Raise(30),
                ZhajinhuaMove.Raise(50), ZhajinhuaMove.Raise(100), ZhajinhuaMove.Fold,
            ),
            v.actions,
        )
        assertEquals(0, t.v(0).callCost)
        assertTrue(t.v(0).actions.isEmpty())
        assertTrue(t.v().actions.isEmpty())

        t.ok(1, "c")
        assertEquals(980, t.balance(1))
        assertEquals(40, t.v().pot)
        assertEquals(2, t.v().active)
        t.noChange(0, "c")
        t.noChange(1, "c")
        // 看牌不结束回合，之后跟注翻倍
        t.ok(2, "k")
        assertEquals(2, t.v().active)
        assertEquals(990, t.balance(2))
        val own = t.v(2)
        assertTrue(own.seats[2].seen)
        assertEquals(cards("AS AH AD"), own.seats[2].cards)
        assertEquals("豹子", own.seats[2].handName)
        assertEquals(20, own.callCost)
        assertNull(t.v(0).seats[2].cards)
        assertTrue(t.v(0).seats[2].seen)
        t.noChange(2, "k")
        t.ok(2, "c")
        assertEquals(970, t.balance(2))
        assertEquals(60, t.v().pot)
        t.ok(0, "c")
        assertEquals(2, t.v().round)
        assertEquals(1, t.v().active)
        assertEquals(70, t.v().pot)
        assertTrue(t.v().log.any { "第 2 轮" in it })
        assertTrue(t.v().log.size <= 12)
    }

    @Test fun raiseStepsAndCap() {
        val t = table()
        t.noChange(1, "r10")
        t.noChange(1, "r40")
        t.noChange(1, "r200")
        t.ok(1, "r30")
        assertEquals(960, t.balance(1))
        assertEquals(30, t.v().unit)
        assertEquals(60, t.v().pot)
        assertEquals(30, t.v(2).callCost)
        assertEquals(
            listOf(
                ZhajinhuaMove.Look, ZhajinhuaMove.Call, ZhajinhuaMove.Raise(50), ZhajinhuaMove.Raise(100),
                ZhajinhuaMove.Fold,
            ),
            t.v(2).actions,
        )
        t.ok(2, "k")
        assertEquals(60, t.v(2).callCost)
        t.ok(2, "r50") // 看牌者加注到 50 付 100
        assertEquals(890, t.balance(2))
        assertEquals(160, t.v().pot)
        assertEquals(50, t.v().unit)
        assertEquals(listOf(100), t.v(0).actions.filterIsInstance<ZhajinhuaMove.Raise>().map { it.unit })
        t.ok(0, "r100") // 封顶
        assertEquals(890, t.balance(0))
        assertEquals(100, t.v().unit)
        assertEquals(260, t.v().pot)
        assertTrue(t.v(1).actions.none { it is ZhajinhuaMove.Raise })
        t.noChange(1, "r100")
        assertEquals(100, t.v(1).callCost)
        t.ok(1, "c")
        assertEquals(860, t.balance(1))
    }

    @Test fun mustStayBlindInBlindRounds() {
        val t = table(rules = base.copy(blindRounds = 2))
        assertTrue(ZhajinhuaMove.Look !in t.v(1).actions)
        t.noChange(1, "k")
        repeat(2) {
            for (s in listOf(1, 2, 0)) {
                assertEquals(s, t.v().active)
                assertTrue(ZhajinhuaMove.Look !in t.v(s).actions)
                t.noChange(s, "k")
                t.ok(s, "c")
            }
        }
        assertEquals(3, t.v().round)
        assertTrue(ZhajinhuaMove.Look in t.v(1).actions)
        t.ok(1, "k")
        assertTrue(t.v(1).seats[1].seen)
    }

    // ------------------------------------------------------------ compare

    @Test fun compareRoundLimitAndVisibility() {
        val t = table()
        assertTrue(t.v(1).actions.none { it is ZhajinhuaMove.Compare })
        t.noChange(1, "p0")
        for (s in listOf(1, 2, 0)) t.ok(s, "c")
        assertEquals(2, t.v().round)
        assertEquals(
            listOf(ZhajinhuaMove.Compare(0), ZhajinhuaMove.Compare(2)),
            t.v(1).actions.filterIsInstance<ZhajinhuaMove.Compare>(),
        )
        t.noChange(1, "p1")
        t.noChange(1, "p5")
        t.noChange(1, "p8")
        t.ok(1, "p2") // 对 K 对 豹子 A，发起者输；盲比付 10
        assertTrue(t.v().seats[1].lost)
        assertTrue(t.v(1).actions.isEmpty())
    }

    @Test fun compareOutcomeAndVisibility() {
        val t = table()
        for (s in listOf(1, 2, 0)) t.ok(s, "c")
        t.ok(1, "p2")
        assertEquals(990 - 10 - 10, t.balance(1))
        assertEquals(30 + 30 + 10, t.v().pot)
        val v1 = t.v(1)
        assertTrue(v1.seats[1].lost)
        assertFalse(v1.seats[2].lost)
        assertEquals(cards("AS AH AD"), v1.seats[2].cards)
        assertEquals("豹子", v1.seats[2].handName)
        assertEquals(cards("KS KH 2C"), v1.seats[1].cards) // 比牌输了：自己看得到自己的牌
        val v2 = t.v(2)
        assertEquals(cards("KS KH 2C"), v2.seats[1].cards)
        assertEquals("对子", v2.seats[1].handName)
        for (viewer in listOf(0, DealSession.PUBLIC)) {
            val v = t.v(viewer)
            assertTrue(v.seats.all { it.cards == null }, "viewer $viewer must not see compared cards")
        }
        assertEquals(2, t.v().active)
        assertTrue(t.v(1).actions.isEmpty())
        assertTrue(t.v().log.any { "比牌" in it && "2 号位" in it })
    }

    @Test fun seenInitiatorPaysDoubleToCompare() {
        val t = table()
        for (s in listOf(1, 2, 0)) t.ok(s, "c")
        t.ok(1, "k")
        assertEquals(20, t.v(1).callCost)
        t.ok(1, "p2")
        assertEquals(990 - 10 - 20, t.balance(1))
        assertEquals(60 + 20, t.v().pot)
    }

    @Test fun compareTieInitiatorLoses() {
        val t = table("AS KD 5C AH KS 5D", seats = 2)
        // 庄位 0，1 号先行动
        t.ok(1, "c")
        t.ok(0, "c")
        t.ok(1, "p0")
        val v = t.v(1)
        assertEquals(ZhajinhuaPhase.SETTLED, v.phase)
        assertEquals(0, v.winner)
        assertEquals(listOf(30, -30), v.lastResults)
        assertTrue(v.seats[1].lost)
        assertEquals(cards("AS KD 5C"), v.seats[0].cards)
        assertTrue(t.v().seats.all { it.cards != null })   // 结束后所有人亮牌
        assertEquals(1000 + 30, t.balance(0))
    }

    @Test fun allInCompare() {
        val t = table()
        assertTrue(t.adjustBalance(1, -985))
        assertEquals(5, t.balance(1))
        assertEquals(10, t.v().seats[1].stake)
        assertEquals(
            listOf(ZhajinhuaMove.Look, ZhajinhuaMove.Compare(0), ZhajinhuaMove.Compare(2), ZhajinhuaMove.Fold),
            t.v(1).actions,
        )
        t.noChange(1, "c")
        t.noChange(1, "r20")
        t.ok(1, "p0") // 第 1 轮也可全押比牌；对子赢散牌
        assertEquals(0, t.balance(1))
        assertEquals(15, t.v().seats[1].stake)
        assertEquals(35, t.v().pot)
        assertTrue(t.v().seats[0].lost)
        assertEquals(2, t.v().active)
        t.ok(2, "f")
        val v = t.v()
        assertEquals(ZhajinhuaPhase.SETTLED, v.phase)
        assertEquals(1, v.winner)
        assertEquals(listOf(-10, 20, -10), v.lastResults)
        assertEquals(35, t.balance(1))
    }

    @Test fun exactCallThenOnlyAllIn() {
        val t = table()
        assertTrue(t.adjustBalance(1, -980)) // 恰好 10
        assertTrue(ZhajinhuaMove.Call in t.v(1).actions)
        t.ok(1, "c")
        assertEquals(0, t.balance(1))
        t.ok(2, "c")
        t.ok(0, "c")
        val a = t.v(1).actions
        assertTrue(ZhajinhuaMove.Call !in a)
        assertTrue(a.none { it is ZhajinhuaMove.Raise })
        assertTrue(ZhajinhuaMove.Fold in a)
        assertEquals(2, a.count { it is ZhajinhuaMove.Compare })
        t.ok(1, "p2") // 付 0
        assertEquals(0, t.balance(1))
        assertTrue(t.v().seats[1].lost)
    }

    // ------------------------------------------------------------ showdown / end of hand

    @Test fun maxRoundsForcedShowdown() {
        val rules = base.copy(maxRounds = 3)
        val t = table("7S 4H 2D KS KH 2C", rules, seats = 2)
        repeat(5) {
            assertEquals(ZhajinhuaPhase.BETTING, t.v().phase)
            t.ok(t.v().active, "c")
        }
        assertEquals(3, t.v().round)
        t.ok(t.v().active, "c")
        val v = t.v()
        assertEquals(ZhajinhuaPhase.SETTLED, v.phase)
        assertEquals(1, v.winner)
        assertEquals(80, v.pot)
        assertEquals(listOf(-40, 40), v.lastResults)
        assertEquals(cards("7S 4H 2D"), v.seats[0].cards)
        assertEquals("对子", v.seats[1].handName)
        assertEquals("散牌", v.seats[0].handName)
        assertTrue(v.log.any { "强制开牌" in it })
        assertTrue(t.betweenHands)
        val s = assertNotNull(t.takeSettlement())
        assertEquals(1, s.hand)
        assertTrue("对子" in s.summary && "赢得底池" in s.summary)
        assertNull(t.takeSettlement())
    }

    @Test fun showdownTieSplitsWithRemainderToFirstAfterDealer() {
        val rules = base.copy(ante = 1, maxRounds = 3)
        val t = table("AS KD 5C AH KS 5D 7S 4H 2D", rules)
        t.ok(1, "k")
        repeat(9) { t.ok(t.v().active, "c") }
        val v = t.v()
        assertEquals(ZhajinhuaPhase.SETTLED, v.phase)
        assertEquals(15, v.pot) // 4 + 7 + 4
        assertEquals(listOf(3, 1, -4), v.lastResults)
        assertEquals(1, v.winner)
        assertEquals(1000 + 3, t.balance(0))
        assertEquals(1000 + 1, t.balance(1))
        assertEquals(1000 - 4, t.balance(2))
        assertTrue(assertNotNull(t.takeSettlement()).summary.contains("平分"))
    }

    @Test fun lastStandingWinsAndEveryoneIsShown() {
        val t = table()
        t.ok(1, "f")
        t.ok(2, "f")
        val v = t.v(0)
        assertEquals(ZhajinhuaPhase.SETTLED, v.phase)
        assertEquals(0, v.winner)
        assertEquals(listOf(20, -10, -10), v.lastResults)
        assertEquals(0, v.lastResults.sum())
        assertEquals(-1, v.active)
        assertTrue(v.seats[1].folded)
        for (viewer in -1..2) assertTrue(t.v(viewer).seats.all { it.cards != null }, "viewer $viewer")
        assertEquals(1020, t.balance(0))
        val s = assertNotNull(t.takeSettlement())
        assertEquals(1, s.hand)
        assertEquals(listOf(20, -10, -10), s.deltas)
        assertTrue("赢得底池 30" in s.summary)
        assertNull(t.takeSettlement())
        assertTrue(t.v().actions.isEmpty())
        t.noChange(0, "c")
        t.noChange(0, "f")
    }

    @Test fun nextHandAndDealerRotation() {
        val t = table()
        assertNull(t.takeSettlement())
        val dealers = mutableListOf<Int>()
        repeat(4) {
            dealers += t.v().dealer
            val dealer = t.v().dealer
            assertEquals((dealer + 1) % 3, t.v().active)
            t.finishByFolding()
            assertTrue(t.betweenHands)
            assertEquals(setOf(0, 1, 2), t.waiting())
            assertEquals(3000, (0 until 3).sumOf { t.balance(it) })
            t.ok(0, "n")
            t.noChange(0, "n")
            assertTrue(t.v(0).seats[0].ready)
            t.ok(1, "n")
            assertEquals(setOf(2), t.waiting())
            assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
            t.ok(2, "n")
            assertEquals(ZhajinhuaPhase.BETTING, t.v().phase)
        }
        assertEquals(listOf(0, 1, 2, 0), dealers)
        assertEquals(5, t.v().hand)
        assertEquals(30, t.v().pot)
        assertTrue(t.v().seats.none { it.ready || it.folded || it.lost || it.seen })
        t.noChange(0, "n")
    }

    @Test fun timeoutMoves() {
        val t = table()
        assertEquals("f", t.timeoutMove(1))
        assertNull(t.timeoutMove(0))
        t.ok(1, t.timeoutMove(1)!!)
        t.ok(2, t.timeoutMove(2)!!)
        assertEquals("n", t.timeoutMove(0))
        t.ok(0, "n")
        assertNull(t.timeoutMove(0))
        assertEquals("n", t.timeoutMove(1))
        assertNull(t.timeoutMove(9))
    }

    // ------------------------------------------------------------ broke seats

    @Test fun brokeSeatsAreSkippedAndRecover() {
        val t = table()
        t.finishByFolding() // 1、2 先后弃牌，0 号赢
        assertTrue(t.adjustBalance(2, -985))
        assertEquals(5, t.balance(2))
        assertTrue(t.v(2).seats[2].broke)
        assertEquals(setOf(0, 1), t.waiting())
        assertTrue(t.v(2).actions.isEmpty())
        t.noChange(2, "n")
        assertFalse(t.adjustBalance(2, -6))
        assertEquals(5, t.balance(2))
        t.ok(0, "n")
        t.ok(1, "n")
        val v = t.v()
        assertEquals(ZhajinhuaPhase.BETTING, v.phase)
        assertEquals(2, v.hand)
        assertEquals(20, v.pot)
        assertFalse(v.seats[2].inHand)
        assertTrue(v.seats[2].broke)
        assertEquals(5, t.balance(2))
        assertEquals(1, v.dealer)
        assertEquals(0, v.active)
        t.ok(0, "f")
        assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
        assertEquals(1, t.v().winner)
        assertEquals(setOf(0, 1), t.waiting())
        // 补充筹码后恢复
        assertTrue(t.adjustBalance(2, 100))
        assertFalse(t.v(2).seats[2].broke)
        assertEquals(setOf(0, 1, 2), t.waiting())
        t.allNext()
        assertEquals(ZhajinhuaPhase.BETTING, t.v().phase)
        assertTrue(t.v().seats[2].inHand)
        assertEquals(3, t.v().hand)
        assertEquals(2, t.v().dealer)
        assertEquals(95, t.balance(2))
    }

    @Test fun lessThanTwoParticipantsWaitsWithoutDeadlock() {
        val t = table()
        t.finishByFolding()
        assertTrue(t.adjustBalance(0, -t.balance(0)))
        assertTrue(t.adjustBalance(1, -t.balance(1)))
        assertEquals(emptySet(), t.waiting())
        for (s in 0..2) assertTrue(t.v(s).actions.isEmpty())
        assertNull(t.timeoutMove(2))
        t.noChange(2, "n")
        assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
        assertTrue(t.betweenHands)
        // 存档也能保存这个状态
        assertNotNull(ZhajinhuaTable.decode(t.encode(), Random(1)))
        assertTrue(t.adjustBalance(1, 500))
        assertEquals(setOf(1, 2), t.waiting())
        t.allNext()
        assertEquals(ZhajinhuaPhase.BETTING, t.v().phase)
        assertFalse(t.v().seats[0].inHand)
        assertEquals(2, t.v().hand)
    }

    @Test fun adjustBalanceBoundsAndAnyPhase() {
        val t = table()
        val r = t.revision
        assertFalse(t.adjustBalance(0, -100000))
        assertFalse(t.adjustBalance(7, 1))
        assertEquals(r, t.revision)
        assertTrue(t.adjustBalance(0, 50))
        assertEquals(r + 1, t.revision)
        assertEquals(1040, t.balance(0))
        assertEquals(10, t.v().seats[0].stake)
        assertEquals(30, t.v().pot)
    }

    // ------------------------------------------------------------ save / restore

    @Test fun saveRestoreContinuesIdentically() {
        for (seed in 1..6) {
            val t = ZhajinhuaTable(base.copy(maxRounds = 6, blindRounds = 1), 4, Random(seed))
            val rnd = Random(seed * 31)
            repeat(10 + seed) {
                if (t.v().phase == ZhajinhuaPhase.BETTING) {
                    val s = t.waiting().single()
                    t.ok(s, t.computerMove(s, 1, rnd)!!)
                }
            }
            val enc = t.encode()
            val c = requireNotNull(ZhajinhuaTable.decode(enc, Random(999)))
            assertEquals(enc, c.encode())
            for (viewer in -1..3) assertEquals(t.view(viewer), c.view(viewer))
            val ra = Random(seed + 100)
            val rb = Random(seed + 100)
            while (t.v().phase == ZhajinhuaPhase.BETTING) {
                val s = t.waiting().single()
                assertEquals(s, c.waiting().single())
                val ma = t.computerMove(s, 1 + seed % 2, ra)!!
                val mb = c.computerMove(s, 1 + seed % 2, rb)!!
                assertEquals(ma, mb)
                t.ok(s, ma)
                c.ok(s, mb)
                if (t.v().phase == ZhajinhuaPhase.BETTING) assertEquals(t.encode(), c.encode())
            }
            for (viewer in -1..3) assertEquals(t.view(viewer), c.view(viewer))
            assertEquals(t.takeSettlement(), c.takeSettlement())
            for (s in 0..3) assertEquals(t.balance(s), c.balance(s))
        }
    }

    @Test fun saveRestoreWhileSettledKeepsSettlement() {
        val t = table()
        t.ok(1, "f")
        t.ok(2, "f")
        t.ok(0, "n")
        val c = requireNotNull(ZhajinhuaTable.decode(t.encode(), Random(5)))
        assertEquals(t.encode(), c.encode())
        assertEquals(setOf(1, 2), c.waiting())
        assertEquals(t.takeSettlement(), c.takeSettlement())
        c.ok(1, "n")
        c.ok(2, "n")
        assertEquals(2, c.v().hand)
    }

    @Test fun decodeRejectsDamagedSaves() {
        val t = table()
        t.ok(1, "c")
        val enc = t.encode()
        assertNotNull(ZhajinhuaTable.decode(enc, Random(1)))
        assertNull(ZhajinhuaTable.decode("", Random(1)))
        assertNull(ZhajinhuaTable.decode("ZJT1", Random(1)))
        assertNull(ZhajinhuaTable.decode(enc.replaceFirst("ZJT1", "ZJT2"), Random(1)))
        assertNull(ZhajinhuaTable.decode(enc.substringBeforeLast('|'), Random(1)))
        assertNull(ZhajinhuaTable.decode("$enc|0", Random(1)))
        assertNull(ZhajinhuaTable.decode(enc.replace("|AS", "|AX"), Random(1)))
    }

    // ------------------------------------------------------------ view codec

    @Test fun viewCodecRoundTripAndStrictness() {
        val t = table()
        fun check() {
            for (viewer in -1..2) {
                val text = t.view(viewer)
                val decoded = assertNotNull(ZhajinhuaViewCodec.decode(text))
                assertEquals(viewer, decoded.viewer)
                assertEquals(text, decoded.encode())
                assertEquals(t.buildView(viewer), decoded)
            }
        }
        check()
        t.ok(1, "k")
        t.ok(1, "c")
        check()
        t.ok(2, "c")
        t.ok(0, "c")
        t.ok(1, "p2")
        check()
        t.ok(2, "f")
        check()
        assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
        val text = t.view(2)
        assertNull(ZhajinhuaViewCodec.decode(""))
        assertNull(ZhajinhuaViewCodec.decode(text.replaceFirst("ZJV1", "ZJV2")))
        assertNull(ZhajinhuaViewCodec.decode(text.substringBeforeLast('|')))
        assertNull(ZhajinhuaViewCodec.decode("$text|1"))
        assertNull(ZhajinhuaViewCodec.decode(text.replace("|KS", "|KX")))
    }

    @Test fun moveCodecRoundTrip() {
        val moves = listOf(
            ZhajinhuaMove.Look, ZhajinhuaMove.Call, ZhajinhuaMove.Fold, ZhajinhuaMove.Next,
            ZhajinhuaMove.Raise(30), ZhajinhuaMove.Compare(4),
        )
        for (m in moves) assertEquals(m, ZhajinhuaMove.decode(m.encode()))
        assertNull(ZhajinhuaMove.decode("r0"))
        assertNull(ZhajinhuaMove.decode("x"))
    }

    // ------------------------------------------------------------ privacy + robustness

    private fun assertNoLeaks(t: ZhajinhuaTable, seats: Int) {
        val pub = t.v()
        if (pub.phase == ZhajinhuaPhase.BETTING) assertTrue(pub.seats.all { it.cards == null && it.handName == null })
        for (viewer in 0 until seats) {
            val v = t.v(viewer)
            for (s in v.seats) {
                if (s.cards == null) {
                    assertNull(s.handName)
                    continue
                }
                if (v.phase == ZhajinhuaPhase.BETTING) {
                    if (s.seat == viewer) assertTrue(s.seen || s.folded || s.lost, "own cards need a look or the seat is out")
                    else assertTrue(v.seats[viewer].lost || s.lost, "cards of seat ${s.seat} leaked to $viewer")
                }
            }
        }
    }

    private fun autoplay(levels: List<Int>, rules: ZhajinhuaRules, seed: Int, minHands: Int) {
        val seats = levels.size
        val t = ZhajinhuaTable(rules, seats, Random(seed))
        val rnd = Random(seed + 1)
        var total = seats * rules.initialBalance
        var settled = 0
        var steps = 0
        while (settled < minHands) {
            assertTrue(++steps < 400_000, "autoplay stuck (seed $seed)")
            val waiting = t.waiting()
            if (waiting.isEmpty()) {
                for (s in 0 until seats) if (t.balance(s) < rules.ante) {
                    assertTrue(t.adjustBalance(s, rules.initialBalance))
                    total += rules.initialBalance
                }
                continue
            }
            val seat = waiting.first()
            val before = t.v(seat)
            val move = assertNotNull(t.computerMove(seat, levels[seat], rnd), "no move for seat $seat")
            assertTrue(before.actions.any { it.encode() == move }, "move $move not in actions ${before.actions}")
            val r = t.revision
            assertTrue(t.act(seat, move), "computer move $move rejected")
            assertEquals(r + 1, t.revision)
            val after = t.v()
            val inPot = if (after.phase == ZhajinhuaPhase.BETTING) after.pot else 0
            assertEquals(total, (0 until seats).sumOf { t.balance(it) } + inPot, "chips not conserved")
            t.takeSettlement()?.let {
                settled++
                assertEquals(0, it.deltas.sum())
                assertEquals(seats, it.deltas.size)
            }
            assertNoLeaks(t, seats)
        }
    }

    @Test fun computersNeverStallOrCheat() {
        val tight = base.copy(blindRounds = 1, compareFromRound = 2, maxRounds = 8)
        for (level in 0..2) {
            autoplay(List(4) { level }, tight, seed = 11 + level, minHands = 320)
            autoplay(List(3) { level }, base.copy(maxRounds = 6, a23 = A23Rule.SECOND, beats235 = false), 21 + level, 310)
        }
        autoplay(listOf(0, 1, 2, 2, 1, 0), base.copy(capMultiple = 3, maxRounds = 5), seed = 31, minHands = 320)
        autoplay(listOf(2, 0), base.copy(blindRounds = 0, compareFromRound = 1, maxRounds = 4), seed = 41, minHands = 320)
    }

    @Test fun illegalMovesAreRejectedEverywhere() {
        val t = ZhajinhuaTable(base, 4, Random(3))
        val moves = listOf("k", "c", "f", "n", "r20", "r30", "r1000", "p0", "p1", "p2", "p3", "p8", "", "zz", "r")
        repeat(300) { i ->
            val seat = i % 6 - 1
            val move = moves[(i * 7) % moves.size]
            val before = t.encode()
            val r = t.revision
            if (!t.act(seat, move)) {
                assertEquals(r, t.revision)
                assertEquals(before, t.encode())
            } else assertEquals(r + 1, t.revision)
        }
    }

    // ------------------------------------------------------------ fold reveal

    @Test fun foldRevealModes() {
        for (mode in FoldReveal.entries) {
            val t = table(rules = base.copy(foldReveal = mode))
            t.ok(1, "f")
            val midHand = t.v().seats[1].cards
            if (mode == FoldReveal.ON_FOLD) assertEquals(cards("KS KH 2C"), midHand) else assertNull(midHand, "$mode mid-hand")
            // Nobody else's hand leaks: seat 0 is still in and unseen.
            assertNull(t.v().seats[0].cards)
            t.finishByFolding()
            assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
            // 结束后无论规则如何，所有人的牌都亮出
            assertEquals(cards("KS KH 2C"), t.v().seats[1].cards, "$mode settled")
            assertTrue(t.v().seats.all { it.cards != null }, "$mode everyone shown")
            assertEquals(mode, ZhajinhuaViewCodec.decode(t.view(2))?.rules?.foldReveal)
        }
    }

    @Test fun settledHandShowsEveryoneUntilNextHandAndFoldedSeesOwnMidHand() {
        val t = table()
        t.ok(1, "f")
        // 进行中：弃牌者（即使没看牌）能看到自己的牌，看不到别人的；其他人看不到弃牌者的牌
        val mine = t.v(1)
        assertEquals(cards("KS KH 2C"), mine.seats[1].cards)
        assertNull(mine.seats[0].cards); assertNull(mine.seats[2].cards)
        assertNull(t.v(0).seats[1].cards); assertNull(t.v().seats[1].cards)
        t.finishByFolding()
        assertEquals(ZhajinhuaPhase.SETTLED, t.v().phase)
        for (viewer in -1..2) assertEquals(
            listOf(cards("7S 4H 2D"), cards("KS KH 2C"), cards("AS AH AD")), t.v(viewer).seats.map { it.cards }, "viewer $viewer")
        // 点「下一局」之后重新暗牌
        t.allNext()
        assertEquals(ZhajinhuaPhase.BETTING, t.v().phase)
        assertTrue(t.v().seats.all { it.cards == null })
        assertTrue(t.v(0).seats.filter { it.seat != 0 }.all { it.cards == null })
    }

    @Test fun foldRevealRulesStayReadableByOlderTables() {
        // The default encoding is unchanged, so 1.3.0 still reads it; other modes append one field.
        assertEquals("ZJ1|1000|10|10|0|2|15|0|1|0", ZhajinhuaRules().encode())
        for (mode in FoldReveal.entries) {
            val rules = ZhajinhuaRules(foldReveal = mode)
            assertEquals(rules, ZhajinhuaRules.decode(rules.encode()))
        }
        assertNull(ZhajinhuaRules.decode("ZJ1|1000|10|10|0|2|15|0|1|0|0"), "NEVER is never written out")
        assertNull(ZhajinhuaRules.decode("ZJ1|1000|10|10|0|2|15|0|1|0|3"))
    }
}
