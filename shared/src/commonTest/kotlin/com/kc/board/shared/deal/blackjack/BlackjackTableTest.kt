package com.kc.board.shared.deal.blackjack

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun cards(text: String): List<Card> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    .map { requireNotNull(Card.decode(it)) { "bad card $it" } }

/** Scripted shoe followed by plenty of filler so the shoe never runs out or hits penetration. */
private fun scripted(text: String): List<Card> = cards(text) + List(300) { Card.decode("2C")!! }

/** Position of the phase in an encoded view: BJV1, rules, viewer, revision, hand, phase. */
private const val VIEW_PHASE_FIELD = 5

private val base = BlackjackRules(insurance = false, doubleRule = DoubleRule.ANY_TWO)

private fun table(script: String, rules: BlackjackRules = base, seats: Int = 1) =
    BlackjackTable.withShoe(rules, seats, scripted(script))

private fun BlackjackTable.v(viewer: Int = 0) = requireNotNull(BlackjackViewCodec.decode(view(viewer)))

private fun BlackjackTable.ok(seat: Int, move: String) = assertTrue(act(seat, move), "move $move by $seat rejected")

/** Every seat the settled table waits for presses "next hand". */
private fun BlackjackTable.nextHand() {
    for (seat in waiting().toList()) ok(seat, "n")
}

private fun BlackjackTable.noChange(seat: Int, move: String) {
    val r = revision
    val before = encode()
    assertFalse(act(seat, move), "move $move should be illegal")
    assertEquals(r, revision)
    assertEquals(before, encode())
}

class BlackjackTableTest {

    @Test fun handValuesSoftAndHard() {
        fun v(s: String) = BlackjackMath.value(cards(s))
        assertEquals(HandValue(17, true), v("AS 6D"))
        assertEquals(HandValue(17, false), v("AS 6D TC"))
        assertEquals(HandValue(12, true), v("AS AD"))
        assertEquals(HandValue(21, true), v("AS AD 9C"))
        assertEquals(HandValue(21, true), v("AS KD"))
        assertTrue(v("KS QD 5C").bust)
        assertEquals(HandValue(13, false), v("AS AD AH TC"))
        assertEquals(10, BlackjackMath.point(Card.decode("KD")!!))
        assertEquals(11, BlackjackMath.point(Card.decode("AD")!!))
    }

    @Test fun startState() {
        val t = BlackjackTable(base, 3, Random(1))
        val view = t.v()
        assertEquals(BlackjackPhase.BETTING, view.phase)
        assertEquals(1, view.hand)
        assertEquals(base.decks * 52, view.shoeTotal)
        assertEquals(base.decks * 52, view.shoeRemaining)
        assertFalse(view.reshuffled)
        assertEquals(setOf(0, 1, 2), t.waiting())
        assertTrue(t.betweenHands)
        assertEquals(List(3) { 1000 }, (0 until 3).map { t.balance(it) })
        assertEquals(listOf(BlackjackMove.Bet(base.minBet)), view.actions)
    }

    @Test fun dealOrder() {
        val t = table("2C 3C 4C 5C 6C 7C", seats = 2)
        t.ok(0, "b10")
        assertTrue(t.betweenHands.not())
        assertEquals(setOf(1), t.waiting())
        t.ok(1, "b20")
        val view = t.v(1)
        assertEquals(BlackjackPhase.PLAYING, view.phase)
        assertEquals(cards("2C 5C"), view.seats[0].hands[0].cards)
        assertEquals(cards("3C 6C"), view.seats[1].hands[0].cards)
        assertEquals(listOf(Card.decode("4C"), null), view.dealer)
        assertEquals(0, view.activeSeat)
        assertEquals(setOf(0), t.waiting())
        assertEquals(990, t.balance(0))
        assertEquals(980, t.balance(1))
        // seats act in order
        t.noChange(1, "s")
        t.ok(0, "s"); assertEquals(setOf(1), t.waiting())
    }

    @Test fun blackjackPays() {
        fun run(pay: BlackjackPay, bet: Int): Int {
            val t = table("AS 9H KS 8D", base.copy(blackjackPay = pay))
            t.ok(0, "b$bet")
            val r = assertNotNull(t.takeSettlement())
            assertEquals(1, r.hand)
            assertEquals(listOf(t.balance(0) - 1000), r.deltas)
            return r.deltas[0]
        }
        assertEquals(150, run(BlackjackPay.THREE_TO_TWO, 100))
        assertEquals(120, run(BlackjackPay.SIX_TO_FIVE, 100))
        assertEquals(22, run(BlackjackPay.THREE_TO_TWO, 15))
        assertEquals(18, run(BlackjackPay.SIX_TO_FIVE, 15))
    }

    @Test fun settlementIsTakenOnceAndNextHandStarts() {
        val t = table("TS 9H 8S 9D")
        t.ok(0, "b50")
        t.ok(0, "s")
        val v = t.v()
        assertEquals(BlackjackPhase.SETTLED, v.phase)
        assertEquals(1, v.hand)
        assertEquals(listOf(0), v.lastResults)
        assertEquals(2, v.dealer.size)
        assertFalse(v.showingLast)
        assertTrue(t.betweenHands)
        val r = assertNotNull(t.takeSettlement())
        assertEquals("第 1 手：庄家 18 点", r.summary)
        assertNull(t.takeSettlement())
        t.nextHand()
        assertEquals(BlackjackPhase.BETTING, t.v().phase)
        assertEquals(2, t.v().hand)
    }

    @Test fun pushWinLoseBust() {
        // lose: 17 vs 20
        var t = table("TS 9H 7S KD")
        t.ok(0, "b10"); t.ok(0, "s")
        assertEquals(-10, t.takeSettlement()!!.deltas[0])
        // win vs dealer bust: dealer 6+T draws 9
        t = table("TS 6H 8S TD 9C")
        t.ok(0, "b10"); t.ok(0, "s")
        val r = t.takeSettlement()!!
        assertEquals(10, r.deltas[0])
        assertTrue("爆牌" in r.summary)
        // player bust, dealer does not draw
        t = table("TS 6H 6S 7D 9C")
        t.ok(0, "b10"); t.ok(0, "h")
        val after = t.v()
        assertEquals(BlackjackPhase.SETTLED, after.phase)
        assertEquals(after.shoeTotal - 5, after.shoeRemaining)
        val br = t.takeSettlement()!!
        assertEquals(-10, br.deltas[0])
        assertEquals("第 1 手：庄家 13 点", br.summary)
    }

    @Test fun dealerSoft17() {
        // dealer 6 up, A hole = soft 17
        val s17 = table("TS 6H 8S AD 3C", base.copy(dealerHitsSoft17 = false))
        s17.ok(0, "b10"); s17.ok(0, "s")
        assertEquals(10, s17.takeSettlement()!!.deltas[0])
        val h17 = table("TS 6H 8S AD 3C", base.copy(dealerHitsSoft17 = true))
        h17.ok(0, "b10"); h17.ok(0, "s")
        val r = h17.takeSettlement()!!
        assertEquals(-10, r.deltas[0])
        assertEquals("第 1 手：庄家 20 点", r.summary)
    }

    @Test fun doubleDown() {
        val t = table("5C 9C 6C 7C TC 2C")
        t.ok(0, "b50")
        assertTrue(BlackjackMove.Double in t.v().actions)
        t.ok(0, "d")
        assertEquals(BlackjackPhase.SETTLED, t.v().phase) // the settled hand stays on the table
        val r = t.takeSettlement()!!
        assertEquals(100, r.deltas[0]) // 21 doubled beats dealer 18
        assertEquals(1100, t.balance(0))
    }

    @Test fun doubleNineToElevenRestriction() {
        val rules = base.copy(doubleRule = DoubleRule.NINE_TO_ELEVEN)
        var t = table("5C 9C 3C 7C", rules)
        t.ok(0, "b10")
        assertFalse(BlackjackMove.Double in t.v().actions)
        t.noChange(0, "d")
        t = table("5C 9C 4C 7C", rules)
        t.ok(0, "b10")
        assertTrue(BlackjackMove.Double in t.v().actions)
        t = table("AC 9C 4C 7C", rules) // soft 15
        t.ok(0, "b10")
        assertFalse(BlackjackMove.Double in t.v().actions)
        // not after a hit
        t = table("2C 9C 3C 7C 4C", base)
        t.ok(0, "b10"); t.ok(0, "h")
        t.noChange(0, "d")
    }

    @Test fun doubleNeedsBalance() {
        val t = table("5C 9C 6C 7C", base.copy(initialBalance = 100))
        t.ok(0, "b60")
        assertFalse(BlackjackMove.Double in t.v().actions)
        t.noChange(0, "d")
    }

    @Test fun splitBasics() {
        val t = table("8C 6C 8D 7C 3C TC")
        t.ok(0, "b100")
        assertTrue(BlackjackMove.Split in t.v().actions)
        t.ok(0, "p")
        val v = t.v()
        assertEquals(2, v.seats[0].hands.size)
        assertEquals(cards("8C 3C"), v.seats[0].hands[0].cards)
        assertEquals(cards("8D TC"), v.seats[0].hands[1].cards)
        assertEquals(800, t.balance(0))
        assertEquals(0, v.activeHand)
        t.ok(0, "s")
        assertEquals(1, t.v().activeHand)
        t.ok(0, "s")
        // dealer 13 -> 15 -> 17 (filler 2C): hand 1 (11) loses, hand 2 (18) wins
        val r = t.takeSettlement()!!
        assertEquals(0, r.deltas[0])
        assertEquals(1000, t.balance(0))
    }

    @Test fun splitTenValuedCardsAllowedButNotMismatched() {
        var t = table("TC 6C KD 7C")
        t.ok(0, "b10")
        assertTrue(BlackjackMove.Split in t.v().actions)
        t = table("TC 6C 9D 7C")
        t.ok(0, "b10")
        assertFalse(BlackjackMove.Split in t.v().actions)
        t.noChange(0, "p")
    }

    @Test fun splitAcesOneCardEach() {
        val t = table("AC 6C AD 7C TC 9C")
        t.ok(0, "b10")
        t.ok(0, "p")
        // both hands finished automatically, round already settled: dealer 13->15->17
        val r = t.takeSettlement()!!
        // A+T = 21 not a blackjack (+10), A+9 = 20 beats 17 (+10)
        assertEquals(20, r.deltas[0])
        assertEquals(1020, t.balance(0))
    }

    @Test fun splitAcesCannotResplit() {
        val t = table("AC 6C AD 7C AH 9C")
        t.ok(0, "b10")
        t.ok(0, "p")
        assertEquals(BlackjackPhase.SETTLED, t.v().phase)
        assertNotNull(t.takeSettlement())
    }

    @Test fun maxHandsLimit() {
        val t = table("8C 6C 8D 7C 8H 8S 8C 8D", base.copy(maxHands = 2))
        t.ok(0, "b10")
        t.ok(0, "p")
        assertFalse(BlackjackMove.Split in t.v().actions)
        t.noChange(0, "p")
        val t3 = table("8C 6C 8D 7C 8H 8S 8C 8D", base.copy(maxHands = 3))
        t3.ok(0, "b10"); t3.ok(0, "p")
        t3.ok(0, "p")
        assertEquals(3, t3.v().seats[0].hands.size)
    }

    @Test fun doubleAfterSplitSwitch() {
        val script = "8C 6C 8D 7C 3C 2C"
        var t = table(script, base.copy(doubleAfterSplit = true))
        t.ok(0, "b10"); t.ok(0, "p")
        assertTrue(BlackjackMove.Double in t.v().actions)
        t = table(script, base.copy(doubleAfterSplit = false))
        t.ok(0, "b10"); t.ok(0, "p")
        assertFalse(BlackjackMove.Double in t.v().actions)
        t.noChange(0, "d")
    }

    @Test fun splitNeedsBalance() {
        val t = table("8C 6C 8D 7C", base.copy(initialBalance = 100))
        t.ok(0, "b60")
        assertFalse(BlackjackMove.Split in t.v().actions)
    }

    @Test fun twentyOneAfterSplitIsOrdinary() {
        val t = table("8C 6C 8D 7C 3C 2C TC", base)
        // 8C+3C=11, 8D+2C=10; no twenty-one here; just make sure 21 via hit ends the hand
        t.ok(0, "b10"); t.ok(0, "p")
        t.ok(0, "h") // 8C 3C TC = 21 -> finished automatically
        assertEquals(1, t.v().activeHand)
    }

    @Test fun surrender() {
        val t = table("TS TH 6S 7D")
        t.ok(0, "b25")
        assertTrue(BlackjackMove.Surrender in t.v().actions)
        t.ok(0, "r")
        assertEquals(-13, t.takeSettlement()!!.deltas[0])
        assertEquals(987, t.balance(0))
    }

    @Test fun surrenderUnavailableAfterHitOrWhenDisabled() {
        var t = table("2S TH 3S 7D 2C")
        t.ok(0, "b10"); t.ok(0, "h")
        t.noChange(0, "r")
        t = table("TS TH 6S 7D", base.copy(lateSurrender = false))
        t.ok(0, "b10")
        t.noChange(0, "r")
        // a split hand cannot surrender
        t = table("8S TH 8D 7D 3C 3D")
        t.ok(0, "b10"); t.ok(0, "p")
        assertFalse(BlackjackMove.Surrender in t.v().actions)
    }

    private val insRules = BlackjackRules(insurance = true)

    @Test fun insuranceAgainstDealerBlackjack() {
        // player 18; dealer A + K
        var t = table("TS AH 8S KD", insRules)
        t.ok(0, "b100")
        assertEquals(BlackjackPhase.INSURANCE, t.v().phase)
        assertEquals(setOf(0), t.waiting())
        assertEquals(listOf(BlackjackMove.Insurance(true), BlackjackMove.Insurance(false)), t.v().actions)
        t.ok(0, "i1")
        val r = t.takeSettlement()!!
        assertEquals(0, r.deltas[0]) // -100 + 100
        assertEquals(1000, t.balance(0))
        assertEquals("第 1 手：庄家黑杰克", r.summary)
        // no insurance
        t = table("TS AH 8S KD", insRules)
        t.ok(0, "b100"); t.ok(0, "i0")
        assertEquals(-100, t.takeSettlement()!!.deltas[0])
        // player blackjack takes insurance: push on hand + 2:1
        t = table("AS AH KS KD", insRules)
        t.ok(0, "b100"); t.ok(0, "i1")
        assertEquals(100, t.takeSettlement()!!.deltas[0])
    }

    @Test fun insuranceWhenDealerHasNoBlackjack() {
        val t = table("TS AH 8S 6D", insRules)
        t.ok(0, "b100"); t.ok(0, "i1")
        assertEquals(850, t.balance(0))
        val v = t.v()
        assertEquals(BlackjackPhase.PLAYING, v.phase)
        assertEquals(50, v.seats[0].insurance)
        t.ok(0, "s") // dealer soft 17 stands; player 18 wins 100, insurance lost 50
        assertEquals(50, t.takeSettlement()!!.deltas[0])
        assertEquals(1050, t.balance(0))
    }

    @Test fun insuranceRestrictions() {
        val t = table("TS AH 8S 6D", insRules.copy(initialBalance = 100, minBet = 50), seats = 1)
        t.ok(0, "b100")
        // 0 chips left: cannot buy
        assertEquals(listOf(BlackjackMove.Insurance(false)), t.v().actions)
        t.noChange(0, "i1")
        t.ok(0, "i0")
        // moves from other phases are rejected during insurance
        val t2 = table("TS AH 8S 6D", insRules)
        t2.ok(0, "b100")
        t2.noChange(0, "h"); t2.noChange(0, "s"); t2.noChange(0, "b10")
    }

    @Test fun simultaneousInsurance() {
        val t = table("TS 9S AH 8S 7D KD", insRules, seats = 2)
        t.ok(0, "b20"); t.ok(1, "b20")
        assertEquals(BlackjackPhase.INSURANCE, t.v().phase)
        assertEquals(setOf(0, 1), t.waiting())
        t.ok(1, "i1")
        assertEquals(setOf(0), t.waiting())
        assertEquals(BlackjackPhase.INSURANCE, t.v().phase)
        t.ok(0, "i0")
        // dealer A + K hole -> blackjack: seat0 -20, seat1 -20 + 20
        val r = t.takeSettlement()!!
        assertEquals(listOf(-20, 0), r.deltas)
    }

    @Test fun peekEndsHandOnDealerTenBlackjack() {
        // dealer T up, A hole
        val t = table("TS TH 8S AD")
        t.ok(0, "b10")
        val r = assertNotNull(t.takeSettlement())
        assertEquals(-10, r.deltas[0])
        assertEquals(BlackjackPhase.SETTLED, t.v().phase)
        // dealer T up, 9 hole: play continues
        val t2 = table("TS TH 8S 9D")
        t2.ok(0, "b10")
        assertEquals(BlackjackPhase.PLAYING, t2.v().phase)
    }

    @Test fun playerBlackjackPushesDealerBlackjack() {
        val t = table("AS TH KS AD")
        t.ok(0, "b10")
        assertEquals(0, t.takeSettlement()!!.deltas[0])
    }

    @Test fun illegalMovesDoNotChangeState() {
        val t = table("TS 9H 6S 7D", seats = 2)
        t.noChange(0, "s")           // wrong phase
        t.noChange(0, "b5")          // below minimum
        t.noChange(0, "b501")        // above max
        t.noChange(0, "b1001")       // above balance
        t.noChange(0, "b0")
        t.noChange(0, "bx")
        t.noChange(0, "zzz")
        t.noChange(7, "b10")
        t.noChange(-1, "b10")
        t.ok(0, "b10")
        t.noChange(0, "b10")         // already bet
        t.ok(1, "b10")
        t.noChange(1, "h")           // not seat 1's turn
        t.noChange(0, "i1")          // wrong phase
        t.noChange(0, "p")           // not a pair
        t.noChange(0, "b10")
        val rev = t.revision
        t.ok(0, "h")
        assertEquals(rev + 1, t.revision)
    }

    @Test fun maxBetZeroMeansBalanceLimit() {
        val t = table("TS 9H 6S 7D", base.copy(maxBet = 0))
        t.ok(0, "b1000")
        assertEquals(0, t.balance(0))
    }

    @Test fun brokeSeatSkipped() {
        val rules = base.copy(initialBalance = 100, minBet = 100, maxBet = 100)
        val t = table("TS TH 9S 6H 8S 9D 9C 9C 9C 9C", rules, seats = 2)
        // seat0 T,6 vs dealer 9,9 ; seat1 T,8
        t.ok(0, "b100"); t.ok(1, "b100")
        t.ok(0, "s"); t.ok(1, "s")
        val r = t.takeSettlement()!!
        assertEquals(listOf(-100, 0), r.deltas)
        val v = t.v(1)
        assertEquals(0, t.balance(0))
        assertTrue(v.seats[0].broke)
        assertEquals(BlackjackPhase.SETTLED, v.phase)
        // the broke seat is not waited for
        assertEquals(setOf(1), t.waiting())
        assertEquals(listOf(-100, 0), v.lastResults)
        t.noChange(0, "n")
        t.ok(1, "n")
        val bet = t.v(1)
        assertEquals(BlackjackPhase.BETTING, bet.phase)
        assertEquals(0, bet.seats[0].pendingBet)
        assertEquals(setOf(1), t.waiting())
        t.ok(1, "b100")
        val v2 = t.v(1)
        assertEquals(BlackjackPhase.PLAYING, v2.phase)
        assertTrue(v2.seats[0].hands.isEmpty())
        assertEquals(1, v2.activeSeat)
        // top up seat 0: waits again next hand
        t.ok(1, "s")
        t.nextHand()
        assertTrue(t.adjustBalance(0, 100))
        assertEquals(setOf(0, 1), t.waiting())
    }

    @Test fun adjustBalanceBehaviour() {
        val t = table("TS 9H 6S 7D")
        val r = t.revision
        assertFalse(t.adjustBalance(0, -1001))
        assertEquals(r, t.revision)
        assertTrue(t.adjustBalance(0, -1000))
        assertEquals(0, t.balance(0))
        assertEquals(r + 1, t.revision)
        assertTrue(t.v().seats[0].broke)
        assertTrue(t.waiting().isEmpty())
        assertFalse(t.adjustBalance(3, 5))
    }

    @Test fun adjustingLastWaitingSeatToBrokeStartsDeal() {
        val t = table("TS 9H 6S 7D 5C 3C", seats = 2)
        t.ok(0, "b10")
        assertEquals(BlackjackPhase.BETTING, t.v().phase)
        assertTrue(t.adjustBalance(1, -1000))
        assertEquals(BlackjackPhase.PLAYING, t.v().phase)
    }

    @Test fun timeoutMoves() {
        val t = table("5C 9C 6C 7C", base.copy(initialBalance = 100, minBet = 100, maxBet = 100))
        assertEquals("b100", t.timeoutMove(0))
        t.ok(0, "b100")
        assertEquals("s", t.timeoutMove(0))
        val ti = table("TS AH 8S 6D", insRules)
        ti.ok(0, "b100")
        assertEquals("i0", ti.timeoutMove(0))
        // broke seat has no timeout move
        val tb = table("TS 9H 6S 7D")
        tb.adjustBalance(0, -1000)
        assertNull(tb.timeoutMove(0))
    }

    @Test fun reshuffleAtPenetration() {
        val rules = base.copy(decks = 1, penetration = 50)
        val t = BlackjackTable.withShoe(rules, 1, cards("TS 9H 7S 8D 2C 2C 2C 2C"))
        assertFalse(t.v().reshuffled)
        t.ok(0, "b10"); t.ok(0, "s")
        t.nextHand()
        val v = t.v()
        assertTrue(v.reshuffled)
        assertEquals(52, v.shoeTotal)
        assertEquals(52, v.shoeRemaining)
        t.ok(0, "b10")
        while (t.v().phase != BlackjackPhase.SETTLED) {
            val w = t.waiting().first()
            assertTrue(t.act(w, t.timeoutMove(w)!!))
        }
        t.nextHand()
        assertFalse(t.v().reshuffled)
        assertEquals(3, t.v().hand)
    }

    @Test fun shoeRunsOutReshufflesInHand() {
        val t = BlackjackTable.withShoe(base.copy(decks = 1), 1, cards("TS 9H 7S 8D"))
        t.ok(0, "b10")
        val rev = t.revision
        t.ok(0, "h") // shoe is empty: a fresh shoe is shuffled in
        assertEquals(rev + 1, t.revision)
        assertTrue(t.v().shoeTotal in listOf(4, 52))
        assertNotNull(BlackjackTable.decode(t.encode(), Random(1)))
    }

    @Test fun summaryAndHandNumberIncrease() {
        val t = table("TS 9H 8S 9D TS 9H 8S 9D")
        repeat(2) { i ->
            t.ok(0, "b10"); t.ok(0, "s")
            assertEquals("第 ${i + 1} 手：庄家 18 点", t.takeSettlement()!!.summary)
            t.nextHand()
        }
        assertEquals(3, t.v().hand)
    }

    @Test fun publicViewHidesHoleCardAndActions() {
        val t = table("TS 9H 6S KD")
        t.ok(0, "b10")
        for (viewer in listOf(DealSession.PUBLIC, 0)) {
            val enc = t.view(viewer)
            val v = requireNotNull(BlackjackViewCodec.decode(enc))
            assertEquals(listOf(Card.decode("9H"), null), v.dealer)
            assertFalse("KD" in enc)
            assertTrue("??" in enc)
        }
        assertTrue(t.v(DealSession.PUBLIC).actions.isEmpty())
        assertEquals(DealSession.PUBLIC, t.v(DealSession.PUBLIC).viewer)
        // everyone sees player cards
        assertEquals(cards("TS 6S"), t.v(DealSession.PUBLIC).seats[0].hands[0].cards)
    }

    @Test fun encodeDecodeRoundTripKeepsEverything() {
        val rules = insRules.copy(maxHands = 3)
        val steps = listOf("b30" to 0, "b20" to 1, "i1" to 0, "i0" to 1, "p" to 0, "h" to 0)
        val t = table("8S 8H AD 8C 3D 6S 5C 9C TC 7C 2D 4H", rules, seats = 2)
        fun compare(a: BlackjackTable, b: BlackjackTable) {
            assertEquals(a.revision, b.revision)
            assertEquals(a.waiting(), b.waiting())
            assertEquals(a.betweenHands, b.betweenHands)
            for (viewer in -1..1) assertEquals(a.view(viewer), b.view(viewer))
            for (s in 0..1) assertEquals(a.balance(s), b.balance(s))
            assertEquals(a.encode(), b.encode())
        }
        compare(t, requireNotNull(BlackjackTable.decode(t.encode(), Random(5))))
        for ((m, s) in steps) {
            if (!t.act(s, m)) continue
            val copy = requireNotNull(BlackjackTable.decode(t.encode(), Random(5)))
            compare(t, copy)
        }
        // decoded table continues identically
        val copy = requireNotNull(BlackjackTable.decode(t.encode(), Random(5)))
        val w = t.waiting().first()
        val move = t.timeoutMove(w)!!
        assertTrue(t.act(w, move)); assertTrue(copy.act(w, move))
        compare(t, copy)
    }

    @Test fun encodeDecodeKeepsPendingSettlement() {
        val t = table("TS 9H 8S 9D")
        t.ok(0, "b10"); t.ok(0, "s")
        val copy = requireNotNull(BlackjackTable.decode(t.encode(), Random(1)))
        assertEquals(t.takeSettlement(), copy.takeSettlement())
    }

    @Test fun decodeRejectsGarbage() {
        val t = table("TS 9H 8S 9D")
        val good = t.encode()
        assertNull(BlackjackTable.decode("", Random(1)))
        assertNull(BlackjackTable.decode("nonsense", Random(1)))
        assertNull(BlackjackTable.decode(good.substring(0, good.length / 2), Random(1)))
        assertNull(BlackjackTable.decode(good + "|x", Random(1)))
        assertNull(BlackjackTable.decode(good.replaceFirst("BJT1", "BJT2"), Random(1)))
        assertNotNull(BlackjackTable.decode(good, Random(1)))
    }

    @Test fun viewCodecRoundTrip() {
        val t = table("8S 8H AD 8C 3D 6S", insRules, seats = 2)
        for (step in listOf("b10" to 0, "b10" to 1, "i0" to 0, "i1" to 1, "p" to 0)) {
            for (viewer in -1..1) {
                val view = t.v(viewer)
                assertEquals(view, BlackjackViewCodec.decode(view.encode()))
            }
            t.act(step.second, step.first)
        }
        assertNull(BlackjackViewCodec.decode("BJV1"))
        assertNull(BlackjackViewCodec.decode(""))
        val enc = t.view(0)
        assertNull(BlackjackViewCodec.decode(enc.substring(0, enc.length - 3)))
    }

    @Test fun viewCodecKeepsRulesWithSeparators() {
        val rules = BlackjackRules(initialBalance = 777, minBet = 7, maxBet = 0, decks = 8, dealerHitsSoft17 = true,
            blackjackPay = BlackjackPay.SIX_TO_FIVE, doubleRule = DoubleRule.NINE_TO_ELEVEN, doubleAfterSplit = false,
            maxHands = 2, insurance = false, lateSurrender = false, penetration = 60, actionSeconds = 30)
        val view = BlackjackTable(rules, 5, Random(3)).v(DealSession.PUBLIC)
        assertEquals(rules, BlackjackViewCodec.decode(view.encode())!!.rules)
    }

    // ------------------------------------------------------------------ computer

    @Test fun basicStrategySpotChecks() {
        fun first(script: String, rules: BlackjackRules = base, bet: Int = 10): String {
            val t = table(script, rules)
            t.ok(0, "b$bet")
            return t.computerMove(0, 1, Random(1))!!
        }
        assertEquals("r", first("TS TH 6S 9D"))        // 16 vs 10 surrender
        assertEquals("d", first("5C 6H 6S 9D"))        // 11 vs 6 double
        assertEquals("p", first("8S 6H 8D 9D"))        // 8,8 split
        assertEquals("s", first("TS 6H 7S 9D"))        // 17 stand
        assertEquals("h", first("TS 9H 2S 8D"))        // 12 vs 9 hit
        assertEquals("s", first("TS 6H 2S 8D"))        // 12 vs 6 stand
        assertEquals("d", first("AS 5H 7S 8D"))        // soft 18 vs 5 double
        // double not available (bet 60 of 100 cannot be doubled): falls back to hit
        assertEquals("h", first("5S 9H 4S 8D", base.copy(initialBalance = 100, minBet = 50, maxBet = 100), 60))
    }

    @Test fun computerNeverBuysInsuranceBelowLevel2() {
        for (level in 0..1) {
            val t = table("TS AH 8S 6D", insRules)
            t.ok(0, "b10")
            assertEquals("i0", t.computerMove(0, level, Random(1)))
        }
    }

    @Test fun computerBetSizing() {
        val t = BlackjackTable(base, 1, Random(1))
        assertEquals("b10", t.computerMove(0, 0, Random(1)))
        val rnd = Random(9)
        repeat(50) {
            val b = BlackjackMove.decode(t.computerMove(0, 1, rnd)!!) as BlackjackMove.Bet
            assertTrue(b.amount in listOf(10, 20, 30))
        }
        // small balance: cap at max(minBet, 10% of balance)
        val small = BlackjackTable(base.copy(initialBalance = 100), 1, Random(1))
        repeat(50) {
            assertEquals("b10", small.computerMove(0, 1, rnd))
        }
        assertNull(t.computerMove(5, 1, rnd))
    }

    @Test fun computerReturnsNothingWhenNotWaiting() {
        val t = table("TS 9H 6S 7D", seats = 2)
        t.ok(0, "b10")
        assertNull(t.computerMove(0, 1, Random(1)))
        assertNotNull(t.computerMove(1, 1, Random(1)))
    }

    @Test fun settledHandStaysOnTableUntilEveryoneIsReady() {
        // both seats TS+8, dealer 9+9: everyone pushes
        val t = table("TS TH 9S 8S 8H 9D", seats = 2)
        t.ok(0, "b10"); t.ok(1, "b10")
        t.ok(0, "s"); t.ok(1, "s")
        assertEquals(setOf(0, 1), t.waiting())
        for (viewer in listOf(0, DealSession.PUBLIC)) {
            val v = t.v(viewer)
            assertEquals(BlackjackPhase.SETTLED, v.phase)
            assertEquals(1, v.hand)
            assertEquals(cards("9S 9D"), v.dealer.map { it!! })
            val h = v.seats[0].hands.single()
            assertEquals(cards("TS 8S"), h.cards)
            assertEquals(HandOutcome.PUSH, h.outcome)
            assertEquals(listOf(0, 0), v.lastResults)
            assertEquals(v, BlackjackViewCodec.decode(v.encode()))
        }
        assertEquals(listOf(BlackjackMove.Next), t.v(0).actions)
        t.noChange(0, "b10")
        t.noChange(0, "s")
        // one seat ready is not enough; pressing twice changes nothing
        t.ok(0, "n")
        assertEquals(setOf(1), t.waiting())
        assertTrue(t.v(1).seats[0].ready)
        assertFalse(t.v(1).seats[1].ready)
        assertTrue(t.v(0).actions.isEmpty())
        t.noChange(0, "n")
        assertEquals(BlackjackPhase.SETTLED, t.v().phase)
        // the saved game keeps the ready flags
        val copy = requireNotNull(BlackjackTable.decode(t.encode(), Random(1)))
        assertEquals(t.view(1), copy.view(1))
        assertEquals(setOf(1), copy.waiting())
        t.ok(1, "n")
        // everyone ready: the table is cleared and betting opens with nothing left over
        val d = t.v()
        assertEquals(BlackjackPhase.BETTING, d.phase)
        assertEquals(2, d.hand)
        assertTrue(d.dealer.isEmpty())
        assertTrue(d.seats.all { it.hands.isEmpty() })
        assertTrue(d.lastResults.isEmpty())
        assertFalse(d.showingLast)
        assertFalse(d.seats.any { it.ready })
        assertEquals(setOf(0, 1), t.waiting())
        t.ok(0, "b20")
        assertEquals(20, t.v().seats[0].pendingBet)
    }

    @Test fun computerSeatsReadyUpOnTheirOwn() {
        val t = table("TS 9H 8S 9D 7S", seats = 2)
        t.ok(0, "b10"); t.ok(1, "b10")
        t.ok(0, "s"); t.ok(1, "s")
        assertEquals(setOf(0, 1), t.waiting())
        t.ok(0, "n")
        // the other seat is driven by the computer at every level, and by the action timer
        for (level in 0..2) assertEquals("n", t.computerMove(1, level, Random(1)))
        assertEquals("n", t.timeoutMove(1))
        assertNull(t.computerMove(0, 1, Random(1)))
        assertNull(t.timeoutMove(0))
        t.ok(1, t.computerMove(1, 0, Random(1))!!)
        assertEquals(BlackjackPhase.BETTING, t.v().phase)
    }

    @Test fun topUpWhileSettledJoinsTheNextHand() {
        val rules = base.copy(initialBalance = 100, minBet = 100, maxBet = 100)
        val t = table("TS TH 9S 6H 8S 9D 9C 9C 9C 9C", rules, seats = 2)
        t.ok(0, "b100"); t.ok(1, "b100")
        t.ok(0, "s"); t.ok(1, "s")
        assertEquals(0, t.balance(0))
        // a broke seat is not waited for ...
        assertEquals(setOf(1), t.waiting())
        // ... but once it gets chips the table waits for it too
        assertTrue(t.adjustBalance(0, 100))
        assertEquals(setOf(0, 1), t.waiting())
        t.ok(1, "n")
        assertEquals(BlackjackPhase.SETTLED, t.v().phase)
        t.ok(0, "n")
        assertEquals(BlackjackPhase.BETTING, t.v().phase)
        assertEquals(setOf(0, 1), t.waiting())
    }

    @Test fun lastSeatFallingBelowMinimumStartsTheNextHand() {
        val rules = base.copy(initialBalance = 100, minBet = 50, maxBet = 100)
        val t = table("TS 9H 8S 9D TS 9H 8S 9D", rules, seats = 2)
        t.ok(0, "b50"); t.ok(1, "b50")
        t.ok(0, "s"); t.ok(1, "s")
        t.ok(1, "n")
        assertTrue(t.adjustBalance(0, 10 - t.balance(0)))
        assertEquals(BlackjackPhase.BETTING, t.v().phase)
        assertEquals(setOf(1), t.waiting())
    }

    @Test fun savesFromBeforeNextHandStillLoad() {
        // The old format: after settling the table sat in BETTING (ordinal 0) with showingLast set, the
        // finished hand still on the felt, and the encoding ended after the seat states.
        val t = table("TS 9H 8S 9D", seats = 2)
        t.ok(0, "b10"); t.ok(1, "b10")
        t.ok(0, "s"); t.ok(1, "s")
        val parts = t.encode().split("|").toMutableList()
        // BJT1 | rules | seats | rev | handNo | phase | shoeTotal | reshuffled | showingLast | ...
        assertEquals(BlackjackPhase.SETTLED.ordinal.toString(), parts[5])
        parts[4] = (parts[4].toInt() + 1).toString()
        parts[5] = BlackjackPhase.BETTING.ordinal.toString()
        parts[8] = "1"
        parts.removeAt(parts.lastIndex) // the appended ready flags
        // old saves cleared the pending bets when the next round opened (per seat: bet|insurance|hands|hand)
        parts[parts.size - 8] = "-1"
        parts[parts.size - 4] = "-1"
        val old = requireNotNull(BlackjackTable.decode(parts.joinToString("|"), Random(1)))
        val v = old.v()
        assertEquals(BlackjackPhase.BETTING, v.phase)
        assertEquals(2, v.hand)
        assertTrue(v.dealer.isEmpty())
        assertTrue(v.seats.all { it.hands.isEmpty() })
        assertTrue(v.lastResults.isEmpty())
        assertFalse(v.showingLast)
        assertEquals(setOf(0, 1), old.waiting())
        // its settlement is still delivered to the score book
        assertNotNull(old.takeSettlement())
        old.ok(0, "b10"); old.ok(1, "b10")
        assertEquals(BlackjackPhase.PLAYING, old.v().phase)
        // and anything written by the new version reads back unchanged
        assertEquals(old.encode(), requireNotNull(BlackjackTable.decode(old.encode(), Random(1))).encode())
    }

    @Test fun savesWithoutReadyFlagsDecodeAsNobodyReady() {
        val t = table("TS 9H 8S 9D")
        t.ok(0, "b10"); t.ok(0, "s")
        val parts = t.encode().split("|").dropLast(1)
        val copy = requireNotNull(BlackjackTable.decode(parts.joinToString("|"), Random(1)))
        assertEquals(setOf(0), copy.waiting())
        assertEquals(BlackjackPhase.SETTLED, copy.v().phase)
    }

    @Test fun onlySettledViewsCarryReadyFlags() {
        val t = table("TS 9H 8S 9D")
        val betting = t.view(0).split("|")
        t.ok(0, "b10")
        val playing = t.view(0).split("|")
        // a betting/playing view has the same shape as before the ready flags existed: seats end with their hands
        assertEquals(BlackjackPhase.BETTING.ordinal.toString(), betting[VIEW_PHASE_FIELD])
        assertEquals(BlackjackPhase.PLAYING.ordinal.toString(), playing[VIEW_PHASE_FIELD])
        assertEquals(playing.size, t.view(0).split("|").size)
        t.ok(0, "s")
        val settled = t.view(0).split("|")
        assertEquals("0", settled.last())
        assertEquals(BlackjackPhase.SETTLED, requireNotNull(BlackjackViewCodec.decode(t.view(0))).phase)
        // a view whose ready list does not match the seat count is rejected
        assertNull(BlackjackViewCodec.decode(t.view(0) + ",1"))
    }

    @Test fun dealerBlackjackShowsHoleCardAfterwards() {
        val t = table("TS TH 8S AD")
        t.ok(0, "b10")
        val v = t.v()
        assertEquals(cards("TH AD"), v.dealer.map { it!! })
        assertEquals(HandOutcome.DEALER_BLACKJACK, v.seats[0].hands[0].outcome)
        assertEquals(-10, v.seats[0].hands[0].net)
    }

    @Test fun runningCountAccumulates() {
        val t = table("5C 6D TS 2H")
        assertEquals(0, t.v().runningCount)
        t.ok(0, "b10")
        // 5C +1, 6D +1, TS -1; the hole card 2H is not counted yet
        assertEquals(1, t.v().runningCount)
        assertEquals(1, t.v(DealSession.PUBLIC).runningCount)
        val copy = requireNotNull(BlackjackTable.decode(t.encode(), Random(1)))
        assertEquals(1, copy.v().runningCount)
        t.ok(0, "s")
        // dealer 8: hole 2H (+1), then five 2C (+5): 1 + 1 + 5
        assertEquals(7, t.v().runningCount)
        assertEquals(7, requireNotNull(BlackjackTable.decode(t.encode(), Random(1))).v().runningCount)
        val v = t.v()
        assertEquals(v, BlackjackViewCodec.decode(v.encode()))
    }

    @Test fun runningCountCountsAcesAndTensNegativeAndResetsOnReshuffle() {
        val t = table("AS KH TS QD")
        t.ok(0, "b10")
        // A, K, T, Q all -1 (hole Q counted when revealed): player blackjack, dealer 20
        assertEquals(-4, t.v().runningCount)
        val rules = base.copy(decks = 1, penetration = 50)
        val r = BlackjackTable.withShoe(rules, 1, cards("TS 9H 7S 8D 2C 2C 2C 2C"))
        r.ok(0, "b10"); r.ok(0, "s")
        r.nextHand()
        val v = r.v()
        assertTrue(v.reshuffled)
        assertEquals(0, v.runningCount)
    }

    @Test fun runningCountCountsHoleOnlyOnReveal() {
        // player busts: dealer never draws but the hole card is turned over at settlement
        val t = table("TS 9H 6S 3D 9C")
        t.ok(0, "b10"); t.ok(0, "h")
        // TS -1, 9H 0, 6S +1, 9C 0 (player bust), hole 3D +1 -> 1
        assertEquals(1, t.v().runningCount)
    }

    @Test fun levelTwoRaisesBetsAtHighTrueCount() {
        val rules = base.copy(decks = 1, penetration = 85)
        val t = BlackjackTable.withShoe(rules, 1, List(30) { Card.decode("2C")!! })
        t.ok(0, "b10"); t.ok(0, "s")
        t.nextHand()
        val v = t.v()
        assertTrue(v.runningCount >= 10)
        assertTrue(BlackjackComputer.trueCount(v) >= 2.0)
        val rnd = Random(4)
        repeat(40) {
            val a = (BlackjackMove.decode(t.computerMove(0, 2, rnd)!!) as BlackjackMove.Bet).amount
            assertTrue(a in listOf(20, 40, 60), "level 2 bet $a")
            val b = (BlackjackMove.decode(t.computerMove(0, 1, rnd)!!) as BlackjackMove.Bet).amount
            assertTrue(b in listOf(10, 20, 30), "level 1 bet $b")
        }
        // at a neutral count level 2 bets like level 1
        val fresh = BlackjackTable(base, 1, Random(1))
        repeat(20) {
            val a = (BlackjackMove.decode(fresh.computerMove(0, 2, rnd)!!) as BlackjackMove.Bet).amount
            assertTrue(a in listOf(10, 20, 30))
        }
    }

    @Test fun levelTwoBuysInsuranceAtTrueCountThree() {
        // hand 1 uses exactly eight 3C (player 3,3 stands; dealer 3,3 draws 3,3,3,3), count +8
        val script = List(8) { Card.decode("3C")!! } + cards("5C AH 6S 9D") + List(40) { Card.decode("2C")!! }
        val t = BlackjackTable.withShoe(base.copy(decks = 1, penetration = 85, insurance = true), 1, script)
        t.ok(0, "b10"); t.ok(0, "s")
        assertEquals(8, t.v().runningCount)
        t.nextHand()
        t.ok(0, "b10")
        assertEquals(BlackjackPhase.INSURANCE, t.v().phase)
        assertTrue(BlackjackComputer.trueCount(t.v()) >= 3.0)
        assertEquals("i1", t.computerMove(0, 2, Random(1)))
        assertEquals("i0", t.computerMove(0, 1, Random(1)))
    }

    private object BlackjackTableTestHelpers {
        fun noHoleHidden(v: BlackjackView) = v.dealer.none { it == null }
    }

    @Test fun selfPlayThousandHandsConservesChips() {
        for ((seatCount, seed) in listOf(1 to 1, 3 to 2, 5 to 3)) {
            val rules = BlackjackRules(
                initialBalance = 300, minBet = 10, maxBet = 100, decks = if (seed == 2) 2 else 4,
                dealerHitsSoft17 = seed == 3, blackjackPay = if (seed == 2) BlackjackPay.SIX_TO_FIVE else BlackjackPay.THREE_TO_TWO,
                doubleRule = if (seed == 1) DoubleRule.NINE_TO_ELEVEN else DoubleRule.ANY_TWO,
                doubleAfterSplit = seed != 3, maxHands = 3 + (seed % 2), insurance = true, lateSurrender = seed != 2,
            )
            val table = BlackjackTable(rules, seatCount, Random(seed))
            val rnd = Random(seed * 100)
            var total = seatCount * rules.initialBalance
            var settled = 0
            var guard = 0
            while (settled < 1000) {
                assertTrue(guard++ < 200_000, "stuck")
                val waiting = table.waiting()
                if (waiting.isEmpty()) {
                    // everyone is broke: top everyone up
                    assertTrue(table.betweenHands)
                    for (s in 0 until seatCount) { assertTrue(table.adjustBalance(s, 300)); total += 300 }
                    continue
                }
                val seat = waiting.min()
                val level = (seat + settled) % 3
                val move = assertNotNull(table.computerMove(seat, level, rnd), "no move for $seat phase ${table.v().phase}")
                val rev = table.revision
                assertTrue(table.act(seat, move), "computer move $move rejected")
                assertEquals(rev + 1, table.revision)
                val r = table.takeSettlement()
                if (r != null) {
                    settled++
                    total += r.deltas.sum()
                    assertEquals(total, (0 until seatCount).sumOf { table.balance(it) }, "chips not conserved at hand $settled")
                    assertEquals(settled, r.hand)
                    assertTrue((0 until seatCount).all { table.balance(it) >= 0 })
                }
                // the timeout move is always legal too, on a copy
                val copy = requireNotNull(BlackjackTable.decode(table.encode(), Random(1)))
                val w = copy.waiting()
                if (w.isNotEmpty()) {
                    val ws = w.first()
                    val tm = assertNotNull(copy.timeoutMove(ws))
                    assertTrue(copy.act(ws, tm), "timeout move $tm rejected")
                }
            }
        }
    }
}
