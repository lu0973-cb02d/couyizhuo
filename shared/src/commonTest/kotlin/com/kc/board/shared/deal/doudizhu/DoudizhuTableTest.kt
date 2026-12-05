package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A full 54-card deck with the given opening hands (and kitty); unspecified cards fill the rest in deck order. */
private fun deckWith(h0: String = "", h1: String = "", h2: String = "", kitty: String = ""): List<Card> {
    val specs = listOf(cards(h0), cards(h1), cards(h2), cards(kitty))
    val used = specs.flatten()
    require(used.toSet().size == used.size) { "duplicate card in script" }
    val rest = ArrayDeque(Card.deck(true).filter { it !in used.toSet() })
    val sizes = listOf(17, 17, 17, 3)
    return specs.indices.flatMap { i ->
        require(specs[i].size <= sizes[i])
        specs[i] + List(sizes[i] - specs[i].size) { rest.removeFirst() }
    }
}

private val score = DoudizhuRules()
private val grabRules = DoudizhuRules(bidMode = BidMode.GRAB)

private fun table(rules: DoudizhuRules = score, starter: Int = 0, deck: List<Card> = deckWith()) =
    DoudizhuTable.withDeck(rules, deck, starter)

private fun DoudizhuTable.v(viewer: Int = 0): DoudizhuView =
    requireNotNull(DoudizhuViewCodec.decode(view(viewer))) { "view of $viewer does not decode" }

private fun DoudizhuTable.ok(seat: Int, move: String) = assertTrue(act(seat, move), "move $move by $seat rejected")

private fun DoudizhuTable.noChange(seat: Int, move: String) {
    val r = revision
    val before = encode()
    assertFalse(act(seat, move), "move $move by $seat should be illegal")
    assertEquals(r, revision)
    assertEquals(before, encode())
}

private fun enc(text: String) = "p" + Card.encodeAll(cards(text))

private val bombScript = deckWith(
    h0 = "3S 3H 3C 3D 4S 4H 4C 4D 5S 5H 5C 5D 6S 6H 6C 6D 7S", kitty = "7H 7C 7D",
)

/** Landlord (seat 0) bids 3 and then plays five bombs while both farmers pass: spring. */
private fun playBombs(t: DoudizhuTable) {
    t.ok(0, "b3")
    for (g in listOf("3S 3H 3C 3D", "4S 4H 4C 4D", "5S 5H 5C 5D", "6S 6H 6C 6D", "7S 7H 7C 7D")) {
        t.ok(0, enc(g))
        if (t.v(0).phase == DoudizhuPhase.SETTLED) return
        t.ok(1, "x")
        t.ok(2, "x")
    }
}

private fun expectedUnseen(excluded: Collection<Card>): List<Int> {
    val counts = IntArray(15) { if (it + 3 <= 15) 4 else 1 }
    for (c in excluded.toSet()) counts[c.ddzRank() - 3]--
    return counts.toList()
}

private fun visibleCards(v: DoudizhuView): Set<Card> = buildSet {
    addAll(v.myCards); addAll(v.kitty)
    v.lead?.let { addAll(it.cards) }
    for (s in v.seats) { s.lastPlay?.let { addAll(it) }; s.revealed?.let { addAll(it) } }
}

private fun assertNoLeak(t: DoudizhuTable) {
    val hands = (0..2).map { t.buildView(it).myCards.toSet() }
    for (viewer in listOf(DealSession.PUBLIC, 0, 1, 2)) {
        val v = requireNotNull(DoudizhuViewCodec.decode(t.view(viewer)))
        val visible = visibleCards(v)
        if (viewer == DealSession.PUBLIC) assertTrue(v.myCards.isEmpty())
        for (o in 0..2) {
            if (o == viewer) continue
            val leaked = visible.intersect(hands[o]) - v.kitty.toSet()
            if (v.phase == DoudizhuPhase.SETTLED) continue
            assertTrue(leaked.isEmpty(), "viewer $viewer sees seat $o's cards $leaked")
        }
        if (v.phase != DoudizhuPhase.SETTLED) assertTrue(v.seats.all { it.revealed == null })
        assertTrue(v.actions.none { it is DoudizhuMove.Play })
    }
}

class DoudizhuTableTest {

    // ---------------------------------------------------------------- start & bidding

    @Test fun startState() {
        val t = table(starter = 1)
        val v = t.v(0)
        assertEquals(DoudizhuPhase.BIDDING, v.phase)
        assertEquals(1, v.hand)
        assertEquals(3, t.seats)
        assertEquals(setOf(1), t.waiting())
        assertEquals(1, v.active)
        assertEquals(-1, v.landlord)
        assertEquals(17, v.myCards.size)
        assertEquals(DoudizhuPatterns.sortForDisplay(v.myCards), v.myCards)
        assertTrue(v.kitty.isEmpty())
        assertTrue(v.seats.all { it.cardCount == 17 && it.bid == null && !it.landlord })
        assertEquals(listOf(DoudizhuMove.Bid(0), DoudizhuMove.Bid(1), DoudizhuMove.Bid(2), DoudizhuMove.Bid(3)), t.v(1).actions)
        assertTrue(t.v(0).actions.isEmpty())
        assertTrue(t.v(DealSession.PUBLIC).myCards.isEmpty())
        assertFalse(t.betweenHands)
        assertEquals(0, t.balance(0))
        assertEquals(0, t.revision)
        assertNull(t.takeSettlement())
        // 三家手牌 + 底牌恰为一副 54 张
        val all = (0..2).flatMap { t.buildView(it).myCards }
        assertEquals(51, all.toSet().size)
    }

    @Test fun randomStarterComesFromRandom() {
        val starters = (1..30).map { DoudizhuTable(score, Random(it)).waiting().single() }.toSet()
        assertEquals(setOf(0, 1, 2), starters)
        assertEquals(DoudizhuTable(score, Random(5)).encode(), DoudizhuTable(score, Random(5)).encode())
    }

    @Test fun scoreBiddingMustRaise() {
        val t = table(starter = 0)
        t.noChange(1, "b1")        // not your turn
        t.noChange(0, "p3S")       // cannot play yet
        t.noChange(0, "x")
        t.ok(0, "b1")
        assertEquals(1, t.v(0).bid)
        assertEquals(listOf(DoudizhuMove.Bid(0), DoudizhuMove.Bid(2), DoudizhuMove.Bid(3)), t.v(1).actions)
        t.noChange(1, "b1")        // must be higher
        t.ok(1, "b2")
        t.noChange(2, "b2")
        t.ok(2, "b0")
        val v = t.v(0)
        assertEquals(DoudizhuPhase.PLAYING, v.phase)
        assertEquals(1, v.landlord)
        assertEquals(1, v.active)
        assertEquals(2, v.bid)
        assertEquals(2, v.multiple)
        assertEquals(20, t.v(1).myCards.size)
        assertEquals(listOf(17, 20, 17), v.seats.map { it.cardCount })
        assertEquals(listOf(true), v.seats.filter { it.landlord }.map { it.seat == 1 })
        assertEquals(3, v.kitty.size)
        assertTrue(t.v(1).myCards.containsAll(v.kitty))
        assertEquals(v.kitty, t.v(DealSession.PUBLIC).kitty)
    }

    @Test fun bidOfThreeEndsAtOnce() {
        val t = table(starter = 2)
        t.ok(2, "b3")
        val v = t.v(2)
        assertEquals(DoudizhuPhase.PLAYING, v.phase)
        assertEquals(2, v.landlord)
        assertEquals(3, v.bid)
        assertEquals(3, v.multiple)
        assertEquals(20, v.myCards.size)
        assertEquals(setOf(2), t.waiting())
        assertEquals(null, v.seats[0].bid)
    }

    @Test fun lastSeatBidOfOneWinsIfNobodyBidsHigher() {
        val t = table(starter = 0)
        t.ok(0, "b0"); t.ok(1, "b0"); t.ok(2, "b1")
        assertEquals(2, t.v(0).landlord)
        assertEquals(1, t.v(0).multiple)
    }

    @Test fun everyoneDeclinesThenRedealThenForced() {
        val t = table(starter = 1)
        val first = t.v(0).myCards
        repeat(3) { t.ok((1 + it) % 3, "b0") }
        var v = t.v(0)
        assertEquals(DoudizhuPhase.BIDDING, v.phase)
        assertEquals(1, v.hand)
        assertEquals(1, v.active)
        assertTrue(v.seats.all { it.bid == null })
        assertTrue(v.log.any { "流局重发" in it })
        assertNotEquals(first, v.myCards)
        assertEquals(3, (0..2).sumOf { t.v(it).myCards.size } / 17)
        repeat(3) { t.ok((1 + it) % 3, "b0") }
        v = t.v(0)
        assertEquals(DoudizhuPhase.BIDDING, v.phase)
        assertEquals(1, v.hand)
        // third time in a row: starter is forced to be landlord with 1 point
        repeat(3) { t.ok((1 + it) % 3, "b0") }
        v = t.v(0)
        assertEquals(DoudizhuPhase.PLAYING, v.phase)
        assertEquals(1, v.hand)
        assertEquals(1, v.landlord)
        assertEquals(1, v.bid)
        assertEquals(1, v.multiple)
        assertEquals(20, t.v(1).myCards.size)
        assertTrue(v.log.any { "强制" in it })
    }

    @Test fun redealCounterResetsAfterASuccessfulBid() {
        val t = table(starter = 0)
        repeat(3) { t.ok(it, "b0") }
        repeat(3) { t.ok(it, "b0") }
        t.ok(0, "b1"); t.ok(1, "b0"); t.ok(2, "b0")        // bid succeeds before the third pass
        assertEquals(DoudizhuPhase.PLAYING, t.v(0).phase)
        assertEquals(0, t.v(0).landlord)
    }

    @Test fun grabModeCallGrabAndExtraChance() {
        val t = table(grabRules, starter = 0)
        assertEquals(listOf(DoudizhuMove.Bid(0), DoudizhuMove.Bid(1)), t.v(0).actions)
        t.noChange(0, "b2")
        t.ok(0, "b1")                  // 叫地主
        assertEquals(0, t.v(0).bid)
        t.ok(1, "b1")                  // 抢
        assertEquals(1, t.v(0).bid)
        assertEquals(2, t.v(0).multiple)
        t.ok(2, "b0")
        // 叫地主的人在一圈后有一次再抢的机会
        assertEquals(DoudizhuPhase.BIDDING, t.v(0).phase)
        assertEquals(setOf(0), t.waiting())
        t.ok(0, "b1")
        val v = t.v(0)
        assertEquals(DoudizhuPhase.PLAYING, v.phase)
        assertEquals(0, v.landlord)
        assertEquals(2, v.bid)
        assertEquals(4, v.multiple)
        assertEquals(20, v.myCards.size)
    }

    @Test fun grabModeCallerDeclinesExtraChance() {
        val t = table(grabRules, starter = 0)
        t.ok(0, "b1"); t.ok(1, "b1"); t.ok(2, "b0"); t.ok(0, "b0")
        val v = t.v(0)
        assertEquals(1, v.landlord)
        assertEquals(1, v.bid)
        assertEquals(2, v.multiple)
    }

    @Test fun grabModeLaterCallerAndNoGrabEndsAtOnce() {
        val t = table(grabRules, starter = 0)
        t.ok(0, "b0"); t.ok(1, "b0")
        t.ok(2, "b1")                  // last seat calls: nobody left to grab
        val v = t.v(0)
        assertEquals(DoudizhuPhase.PLAYING, v.phase)
        assertEquals(2, v.landlord)
        assertEquals(1, v.multiple)
        val u = table(grabRules, starter = 0)
        u.ok(0, "b0"); u.ok(1, "b1"); u.ok(2, "b1")
        assertEquals(setOf(1), u.waiting())      // seat 1 called and was out-grabbed
        u.ok(1, "b1")
        assertEquals(1, u.v(0).landlord)
        assertEquals(4, u.v(0).multiple)
    }

    @Test fun grabModeNobodyCallsRedeals() {
        val t = table(grabRules, starter = 2)
        repeat(3) { t.ok((2 + it) % 3, "b0") }
        assertEquals(DoudizhuPhase.BIDDING, t.v(0).phase)
        assertEquals(1, t.v(0).hand)
        assertEquals(2, t.v(0).active)
        repeat(3) { t.ok((2 + it) % 3, "b0") }
        repeat(3) { t.ok((2 + it) % 3, "b0") }
        assertEquals(DoudizhuPhase.PLAYING, t.v(0).phase)
        assertEquals(2, t.v(0).landlord)
        assertEquals(1, t.v(0).multiple)
    }

    // ---------------------------------------------------------------- playing

    @Test fun landlordLeadsAndPassRules() {
        val t = table(starter = 0, deck = bombScript)
        t.ok(0, "b3")
        val v = t.v(0)
        assertEquals(null, v.lead)
        assertEquals(-1, v.leadSeat)
        assertFalse(v.canPass)
        assertTrue(v.actions.isEmpty())
        t.noChange(0, "x")                       // cannot pass a free lead
        t.noChange(1, "p" + Card.encodeAll(t.buildView(1).myCards.take(1)))   // not seat 1's turn
    }

    @Test fun illegalPlaysAreRejectedWithoutChange() {
        val t = table(starter = 0, deck = bombScript)
        t.ok(0, "b3")
        t.noChange(0, enc("3S 4S"))              // not a pattern
        t.noChange(0, enc("3S 3S"))              // duplicate card
        t.noChange(0, "p")                       // empty
        t.noChange(0, enc("8S"))                 // not in hand
        t.noChange(1, "p" + Card.encodeAll(t.buildView(1).myCards.take(1)))   // not seat 1's turn
    }

    @Test fun followMustBeatLead() {
        val deck = deckWith(h0 = "3S 3H 5S 6S 7S 8S 9S TS JS QS KS AS", h1 = "4S 4H 4C 6H 7H 2S 2H", h2 = "XJ DJ 9H")
        val t = table(starter = 0, deck = deck)
        t.ok(0, "b3")
        t.ok(0, enc("3S 3H"))
        assertEquals(DoudizhuPlayType.PAIR, t.v(1).lead?.type)
        assertEquals(0, t.v(1).leadSeat)
        assertTrue(t.v(1).canPass)
        assertEquals(listOf(DoudizhuMove.Pass), t.v(1).actions)
        t.noChange(1, enc("4S"))                 // wrong type
        t.noChange(1, enc("6H 7H"))              // not a pair
        t.noChange(1, enc("4S 4H 4C"))           // wrong type
        t.noChange(1, enc("4S 4H 4C 4D"))        // 4D not in hand
        t.ok(1, enc("4S 4H"))
        assertEquals(1, t.v(2).leadSeat)
        t.ok(2, "x")
        assertEquals(emptyList<Card>(), t.v(2).seats[2].lastPlay)
        // seat 0 to act again: its own slot is cleared, the passes stay visible
        assertEquals(null, t.v(0).seats[0].lastPlay)
        t.noChange(0, enc("3S"))
        t.ok(0, "x")
        // both others passed on seat 1's pair: seat 1 leads freely
        val v = t.v(1)
        assertEquals(1, v.active)
        assertNull(v.lead)
        assertFalse(v.canPass)
        assertTrue(v.seats.all { it.lastPlay == null })
        t.noChange(1, "x")
        t.ok(1, enc("6H"))
    }

    @Test fun twoPassesGiveLeadBackToTheLeader() {
        val t = table(starter = 0, deck = bombScript)
        t.ok(0, "b3")
        t.ok(0, enc("3S 3H 3C 3D"))
        t.ok(1, "x"); t.ok(2, "x")
        val v = t.v(0)
        assertEquals(0, v.active)
        assertNull(v.lead)
        assertFalse(v.canPass)
        assertTrue(v.actions.isEmpty())
        t.noChange(0, "x")
        assertEquals(setOf(0), t.waiting())
    }

    // ---------------------------------------------------------------- multiples & settlement

    @Test fun bombsDoubleAndSpring() {
        val t = table(starter = 0, deck = bombScript)
        t.ok(0, "b3")
        assertEquals(3, t.v(0).multiple)
        t.ok(0, enc("3S 3H 3C 3D"))
        assertEquals(1, t.v(1).bombs)
        assertEquals(6, t.v(1).multiple)
        t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("4S 4H 4C 4D"))
        assertEquals(12, t.v(1).multiple)
        t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("5S 5H 5C 5D")); t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("6S 6H 6C 6D")); t.ok(1, "x"); t.ok(2, "x")
        assertEquals(4, t.v(0).bombs)
        t.ok(0, enc("7S 7H 7C 7D"))
        val v = t.v(0)
        assertEquals(DoudizhuPhase.SETTLED, v.phase)
        assertTrue(v.landlordWon)
        assertTrue(v.spring)
        assertEquals(5, v.bombs)
        assertEquals(3 * 32 * 2, v.multiple)
        assertEquals(listOf(384, -192, -192), v.lastResults)
        assertEquals(-1, v.active)
        assertEquals(listOf(384, -192, -192), (0..2).map { t.balance(it) })
        val s = assertNotNull(t.takeSettlement())
        assertEquals(1, s.hand)
        assertEquals(listOf(384, -192, -192), s.deltas)
        assertEquals(0, s.deltas.sum())
        assertTrue("第 1 手" in s.summary && "地主 1 号位 胜" in s.summary && "倍数 192" in s.summary, s.summary)
        assertTrue("叫 3 分" in s.summary && "炸弹 ×5" in s.summary && "春天" in s.summary, s.summary)
        assertNull(t.takeSettlement())
        assertTrue(t.betweenHands)
    }

    @Test fun springDisabledAndBaseApplied() {
        val rules = DoudizhuRules(base = 5, spring = false)
        val t = table(rules, deck = bombScript)
        playBombs(t)
        val v = t.v(0)
        assertFalse(v.spring)
        assertEquals(3 * 32, v.multiple)
        assertEquals(listOf(5 * 96 * 2, -5 * 96, -5 * 96), v.lastResults)
        assertFalse("春天" in assertNotNull(t.takeSettlement()).summary)
    }

    @Test fun multipleCap() {
        val t = table(DoudizhuRules(capMultiple = 8), deck = bombScript)
        t.ok(0, "b3")
        t.ok(0, enc("3S 3H 3C 3D"))
        assertEquals(6, t.v(0).multiple)
        t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("4S 4H 4C 4D"))
        assertEquals(8, t.v(0).multiple)        // 12 capped
        t.ok(1, "x"); t.ok(2, "x")
        for (g in listOf("5S 5H 5C 5D", "6S 6H 6C 6D")) { t.ok(0, enc(g)); t.ok(1, "x"); t.ok(2, "x") }
        t.ok(0, enc("7S 7H 7C 7D"))
        assertEquals(8, t.v(0).multiple)
        assertEquals(listOf(16, -8, -8), t.v(0).lastResults)
        val s = assertNotNull(t.takeSettlement())
        assertTrue("封顶 8 倍" in s.summary && "倍数 8" in s.summary, s.summary)
    }

    private val antiSpringScript = deckWith(
        h0 = "4S", h1 = "5S 5H 5C 5D 6S 6H 6C 6D 7S 7H 7C 7D 8S 8H 8C 8D 9S",
    )

    @Test fun antiSpringWhenLandlordOnlyPlayedOnce() {
        val t = table(starter = 0, deck = antiSpringScript)
        t.ok(0, "b3")
        t.ok(0, enc("4S"))
        t.ok(1, enc("5S 5H 5C 5D"))
        t.ok(2, "x"); t.ok(0, "x")
        for (g in listOf("6S 6H 6C 6D", "7S 7H 7C 7D", "8S 8H 8C 8D")) { t.ok(1, enc(g)); t.ok(2, "x"); t.ok(0, "x") }
        assertEquals(DoudizhuPhase.PLAYING, t.v(0).phase)
        t.ok(1, enc("9S"))
        val v = t.v(0)
        assertEquals(DoudizhuPhase.SETTLED, v.phase)
        assertFalse(v.landlordWon)
        assertTrue(v.spring)
        assertEquals(4, v.bombs)
        assertEquals(3 * 16 * 2, v.multiple)
        assertEquals(listOf(-192, 96, 96), v.lastResults)
        val s = assertNotNull(t.takeSettlement())
        assertTrue("农民" !in s.summary || "地主 1 号位 负" in s.summary, s.summary)
        assertTrue("反春" in s.summary && "倍数 96" in s.summary, s.summary)
        assertEquals(0, s.deltas.sum())
    }

    @Test fun noAntiSpringWhenLandlordPlayedMoreThanOnce() {
        val deck = deckWith(h0 = "3S 2S 4S", h1 = "5S 5H 5C 5D 6S 6H 6C 6D 7S 7H 7C 7D 8S 8H 8C 8D 9S")
        val t = table(starter = 0, deck = deck)
        t.ok(0, "b3")
        t.ok(0, enc("3S"))
        t.ok(1, enc("9S")); t.ok(2, "x")
        t.ok(0, enc("2S")); t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("4S"))
        t.ok(1, enc("5S 5H 5C 5D")); t.ok(2, "x"); t.ok(0, "x")
        for (g in listOf("6S 6H 6C 6D", "7S 7H 7C 7D", "8S 8H 8C 8D")) {
            t.ok(1, enc(g))
            if (t.v(0).phase == DoudizhuPhase.SETTLED) break
            t.ok(2, "x"); t.ok(0, "x")
        }
        val v = t.v(0)
        assertEquals(DoudizhuPhase.SETTLED, v.phase)
        assertFalse(v.landlordWon)
        assertFalse(v.spring)
        assertEquals(4, v.bombs)
        assertEquals(3 * 16, v.multiple)
        assertEquals(listOf(-96, 48, 48), v.lastResults)
        assertTrue("地主 1 号位 负" in assertNotNull(t.takeSettlement()).summary)
    }

    // ---------------------------------------------------------------- next hand

    @Test fun nextHandNeedsEveryone_andRotatesStarter() {
        val t = table(starter = 0, deck = bombScript)
        playBombs(t)
        assertEquals(1, assertNotNull(t.takeSettlement()).hand)
        assertEquals(setOf(0, 1, 2), t.waiting())
        assertTrue(t.betweenHands)
        val settled = t.v(1)
        assertEquals(listOf(DoudizhuMove.Next), settled.actions)
        assertTrue(settled.seats.all { it.revealed != null })
        assertEquals(0, settled.seats[0].revealed!!.size)
        assertEquals(17, settled.seats[1].revealed!!.size)
        assertEquals(17, settled.seats[2].revealed!!.size)
        assertEquals(DoudizhuPatterns.sortForDisplay(t.buildView(1).myCards), settled.seats[1].revealed)
        t.noChange(0, "b1")
        t.noChange(0, "x")
        t.ok(0, "n")
        assertEquals(setOf(1, 2), t.waiting())
        assertTrue(t.v(0).seats[0].ready)
        assertTrue(t.v(0).actions.isEmpty())
        t.noChange(0, "n")
        t.ok(2, "n")
        assertEquals(DoudizhuPhase.SETTLED, t.v(0).phase)
        t.ok(1, "n")
        val v = t.v(0)
        assertEquals(DoudizhuPhase.BIDDING, v.phase)
        assertEquals(2, v.hand)
        assertEquals(1, v.active)            // starter moved from 0 to 1
        assertEquals(setOf(1), t.waiting())
        assertEquals(17, v.myCards.size)
        assertFalse(v.landlordWon)
        assertTrue(v.lastResults.isEmpty())
        assertEquals(listOf(384, -192, -192), (0..2).map { t.balance(it) })
        assertFalse(t.betweenHands)
        // the next hand's bidding starts from the new starter
        t.ok(1, "b1")
        t.ok(2, "b0"); t.ok(0, "b0")
        assertEquals(1, t.v(0).landlord)
        assertNull(t.takeSettlement())
    }

    @Test fun adjustBalanceAllowsNegative() {
        val t = table()
        val r = t.revision
        assertTrue(t.adjustBalance(1, -50))
        assertEquals(-50, t.balance(1))
        assertTrue(t.revision > r)
        assertTrue(t.adjustBalance(1, 20))
        assertEquals(-30, t.balance(1))
        assertEquals(-30, t.v(0).seats[1].score)
        assertFalse(t.adjustBalance(3, 1))
    }

    @Test fun timeoutMoves() {
        val t = table(starter = 0, deck = bombScript)
        assertEquals("b0", t.timeoutMove(0))
        assertNull(t.timeoutMove(1))
        assertNull(t.timeoutMove(7))
        t.ok(0, "b3")
        val lowest = t.v(0).myCards.last()
        assertEquals("p" + lowest.encode(), t.timeoutMove(0))
        assertNull(t.timeoutMove(1))
        t.ok(0, enc("3S 3H 3C 3D"))
        assertEquals("x", t.timeoutMove(1))
        t.ok(1, "x"); t.ok(2, "x")
        assertEquals("p" + t.v(0).myCards.last().encode(), t.timeoutMove(0))
        // timeout moves are always accepted
        for (i in 0 until 120) {
            if (t.v(0).phase == DoudizhuPhase.SETTLED) break
            val seat = t.waiting().single()
            t.ok(seat, assertNotNull(t.timeoutMove(seat)))
        }
        assertEquals(DoudizhuPhase.SETTLED, t.v(0).phase)
        assertEquals("n", t.timeoutMove(2))
        t.ok(2, "n")
        assertNull(t.timeoutMove(2))
    }

    // ---------------------------------------------------------------- views

    @Test fun cardCountVisibility() {
        val shown = table(DoudizhuRules(showCounts = true))
        assertTrue(shown.v(0).seats.all { it.cardCount == 17 })
        val hidden = table(DoudizhuRules(showCounts = false), deck = bombScript)
        assertTrue(hidden.v(0).seats.all { it.cardCount == -1 })
        hidden.ok(0, "b3")
        assertTrue(hidden.v(1).seats.all { it.cardCount == -1 })
        // 地主连出炸弹：剩 4 张时仍不显示，剩 1 张（出完 4 个炸弹加 7）时显示
        for (g in listOf("3S 3H 3C 3D", "4S 4H 4C 4D", "5S 5H 5C 5D", "6S 6H 6C 6D")) {
            hidden.ok(0, enc(g)); hidden.ok(1, "x"); hidden.ok(2, "x")
        }
        assertEquals(4, hidden.buildView(0).myCards.size)
        assertEquals(-1, hidden.v(1).seats[0].cardCount)
        hidden.ok(0, enc("7S 7H"))
        assertEquals(2, hidden.v(1).seats[0].cardCount)
        assertEquals(-1, hidden.v(1).seats[1].cardCount)
    }

    @Test fun cardCounterCountsUnseenCards() {
        val t = table(starter = 0, deck = bombScript)
        val own = t.buildView(1).myCards
        assertEquals(expectedUnseen(own), t.v(1).unseen)
        assertEquals(15, t.v(1).unseen.size)
        assertEquals(54, t.v(1).unseen.sum() + own.size)
        // 观众没有手牌：全部 54 张都算没见过
        assertEquals(expectedUnseen(emptyList()), t.v(DealSession.PUBLIC).unseen)
        t.ok(0, "b3")
        val kitty = t.v(0).kitty
        assertEquals(expectedUnseen(own + kitty), t.v(1).unseen)
        assertEquals(expectedUnseen(kitty), t.v(DealSession.PUBLIC).unseen)
        // 地主自己：底牌已在手里，不重复扣除
        assertEquals(expectedUnseen(t.buildView(0).myCards), t.v(0).unseen)
        t.ok(0, enc("3S 3H 3C 3D"))
        assertEquals(expectedUnseen(own + kitty + cards("3S 3H 3C 3D")), t.v(1).unseen)
        assertEquals(0, t.v(1).unseen[0])
        assertEquals(expectedUnseen(kitty + cards("3S 3H 3C 3D")), t.v(DealSession.PUBLIC).unseen)
        t.ok(1, "x"); t.ok(2, "x")
        t.ok(0, enc("4S 4H 4C 4D"))
        assertEquals(expectedUnseen(t.buildView(2).myCards + kitty + cards("3S 3H 3C 3D 4S 4H 4C 4D")), t.v(2).unseen)
        val off = table(DoudizhuRules(cardCounter = false))
        assertTrue(off.v(0).unseen.isEmpty())
        assertTrue(off.v(DealSession.PUBLIC).unseen.isEmpty())
    }

    @Test fun viewsNeverLeakOtherHands() {
        val t = table(starter = 0, deck = bombScript)
        assertNoLeak(t)
        t.ok(0, "b3")
        assertNoLeak(t)
        t.ok(0, enc("3S 3H 3C 3D"))
        assertNoLeak(t)
        t.ok(1, "x")
        assertNoLeak(t)
        // 底牌公开，但仅限底牌
        assertEquals(cards("7H 7C 7D").toSet(), t.v(DealSession.PUBLIC).kitty.toSet())
        // 观众视图的文本里也不含任何非公开牌
        val spectator = t.view(DealSession.PUBLIC)
        val hidden = t.buildView(1).myCards + t.buildView(2).myCards
        val v = requireNotNull(DoudizhuViewCodec.decode(spectator))
        assertTrue(visibleCards(v).none { it in hidden })
    }

    @Test fun logIsBoundedAndPublic() {
        val t = table(starter = 0, deck = bombScript)
        playBombs(t)
        val log = t.v(0).log
        assertTrue(log.size in 1..12)
        assertTrue(log.all { it.isNotBlank() })
        assertTrue(log.any { "号位" in it })
        assertTrue(log.last().contains("出完了牌"))
    }

    // ---------------------------------------------------------------- save / restore & codecs

    private fun driveOne(t: DoudizhuTable, levels: List<Int>, random: Random): Boolean {
        val seat = t.waiting().minOrNull() ?: return false
        val move = t.computerMove(seat, levels[seat], random) ?: return false
        return t.act(seat, move)
    }

    @Test fun saveAndRestoreRoundTrip() {
        val levels = listOf(0, 1, 2)
        val t = DoudizhuTable(grabRules.copy(capMultiple = 16), Random(11))
        val ai = Random(3)
        var checked = 0
        for (step in 0 until 400) {
            if (step % 5 == 0) {
                val text = t.encode()
                val r1 = requireNotNull(DoudizhuTable.decode(text, Random(1)))
                assertEquals(text, r1.encode())
                for (viewer in listOf(DealSession.PUBLIC, 0, 1, 2)) assertEquals(t.view(viewer), r1.view(viewer))
                assertEquals(t.revision, r1.revision)
                assertEquals(t.waiting(), r1.waiting())
                assertEquals(t.betweenHands, r1.betweenHands)
                assertEquals(t.takeSettlement()?.also { }, r1.takeSettlement())
                checked++
            }
            assertTrue(driveOne(t, levels, ai))
        }
        assertTrue(checked >= 80)
    }

    @Test fun restoredTableKeepsPlayingIdentically() {
        val levels = listOf(2, 1, 0)
        val t = DoudizhuTable(score, Random(21))
        val ai = Random(4)
        repeat(37) { assertTrue(driveOne(t, levels, ai)) }
        val text = t.encode()
        val a = requireNotNull(DoudizhuTable.decode(text, Random(5)))
        val b = requireNotNull(DoudizhuTable.decode(text, Random(5)))
        val ra = Random(99)
        val rb = Random(99)
        repeat(900) {
            assertTrue(driveOne(a, levels, ra))
            assertTrue(driveOne(b, levels, rb))
            assertEquals(a.encode(), b.encode())
        }
    }

    @Test fun restoreMidHandContinuesLikeTheOriginalUntilTheNextDeal() {
        val levels = listOf(1, 1, 1)
        val t = DoudizhuTable(score, Random(31))
        val ai = Random(8)
        while (t.v(0).phase != DoudizhuPhase.PLAYING) assertTrue(driveOne(t, levels, ai))
        repeat(10) { assertTrue(driveOne(t, levels, ai)) }
        val copy = requireNotNull(DoudizhuTable.decode(t.encode(), Random(1)))
        val r1 = Random(1234)
        val r2 = Random(1234)
        while (t.v(0).phase == DoudizhuPhase.PLAYING) {
            assertTrue(driveOne(t, levels, r1))
            assertTrue(driveOne(copy, levels, r2))
            assertEquals(t.encode(), copy.encode())
        }
        assertEquals(DoudizhuPhase.SETTLED, copy.v(0).phase)
        assertEquals(t.takeSettlement(), copy.takeSettlement())
    }

    @Test fun decodeRejectsDamagedSaves() {
        val t = DoudizhuTable(score, Random(2))
        t.act(t.waiting().single(), "b1")
        val text = t.encode()
        assertNotNull(DoudizhuTable.decode(text, Random(1)))
        assertNull(DoudizhuTable.decode("", Random(1)))
        assertNull(DoudizhuTable.decode("DZT1", Random(1)))
        assertNull(DoudizhuTable.decode(text + "|x", Random(1)))
        assertNull(DoudizhuTable.decode(text.substringBeforeLast('|'), Random(1)))
        assertNull(DoudizhuTable.decode(text.replaceFirst("DZT1", "DZT2"), Random(1)))
        val fields = text.split('|').toMutableList()
        val kittyIndex = 9
        fields[kittyIndex] = fields[kittyIndex + 1].take(6)           // duplicates cards of seat 0
        assertNull(DoudizhuTable.decode(fields.joinToString("|"), Random(1)))
        val phaseTampered = text.split('|').toMutableList().also { it[4] = "1" }
        assertNull(DoudizhuTable.decode(phaseTampered.joinToString("|"), Random(1)))
    }

    @Test fun viewCodecRoundTripsEveryPhase() {
        val levels = listOf(0, 1, 2)
        val t = DoudizhuTable(DoudizhuRules(bidMode = BidMode.GRAB), Random(41))
        val ai = Random(5)
        val phases = HashSet<DoudizhuPhase>()
        var nullLead = 0
        var withLead = 0
        for (step in 0 until 500) {
            for (viewer in listOf(DealSession.PUBLIC, 0, 1, 2)) {
                val v = t.buildView(viewer)
                phases += v.phase
                if (v.lead == null) nullLead++ else withLead++
                val text = v.encode()
                assertEquals(text, t.view(viewer))
                assertEquals(v, DoudizhuViewCodec.decode(text), "round trip at step $step viewer $viewer")
            }
            assertTrue(driveOne(t, levels, ai))
        }
        assertEquals(DoudizhuPhase.entries.toSet(), phases)
        assertTrue(nullLead > 0 && withLead > 0)
    }

    @Test fun viewCodecIsStrict() {
        val t = table(starter = 0, deck = bombScript)
        t.ok(0, "b3")
        t.ok(0, enc("3S 3H 3C 3D"))
        val text = t.view(1)
        assertNotNull(DoudizhuViewCodec.decode(text))
        assertNull(DoudizhuViewCodec.decode(""))
        assertNull(DoudizhuViewCodec.decode(text + "|0"))
        assertNull(DoudizhuViewCodec.decode(text.substringBeforeLast('|')))
        assertNull(DoudizhuViewCodec.decode(text.replaceFirst("DZV1", "DZV0")))
        val f = text.split('|').toMutableList()
        f[2] = "7"                                    // viewer out of range
        assertNull(DoudizhuViewCodec.decode(f.joinToString("|")))
        val g = text.split('|').toMutableList()
        g[3] = "-3"
        assertNull(DoudizhuViewCodec.decode(g.joinToString("|")))
        // 空列表与缺省值：旁观者没有手牌也没有动作
        val spec = requireNotNull(DoudizhuViewCodec.decode(t.view(DealSession.PUBLIC)))
        assertTrue(spec.myCards.isEmpty() && spec.actions.isEmpty() && !spec.canPass)
    }

    // ---------------------------------------------------------------- computer players

    private fun soak(levels: List<Int>, rules: DoudizhuRules, hands: Int, seed: Int): Int {
        val t = DoudizhuTable(rules, Random(seed))
        val ai = Random(seed + 1000)
        var done = 0
        var steps = 0
        var total = 0
        var landlordWins = 0
        while (done < hands) {
            val seat = t.waiting().minOrNull() ?: error("table is stuck: nobody to act")
            val view = t.buildView(seat)
            val own = view.myCards.size
            val expected = when { rules.showCounts -> own; own in 1..2 -> own; else -> -1 }
            assertEquals(expected, view.seats[seat].cardCount)
            val decided = assertNotNull(DoudizhuComputer.decide(view, levels[seat], ai),
                "computer level ${levels[seat]} has no move in ${view.phase}")
            assertTrue(t.isLegal(seat, decided), "computer level ${levels[seat]} chose illegal $decided in ${view.phase}, hand=${view.myCards} lead=${view.lead?.cards}")
            assertTrue(t.act(seat, decided.encode()))
            steps++
            assertTrue(steps < 700 * hands, "game does not progress")
            if (steps % 11 == 0) assertNoLeak(t)
            t.takeSettlement()?.let { r ->
                done++
                assertEquals(0, r.deltas.sum(), "hand not zero-sum: ${r.summary}")
                assertEquals(3, r.deltas.size)
                assertTrue(r.summary.startsWith("第 ${r.hand} 手"))
                assertTrue(r.deltas.count { it > 0 } in 1..2)
                total++
                if (t.v(0).landlordWon) landlordWins++
                assertEquals(0, (0..2).sumOf { t.balance(it) })
            }
        }
        return landlordWins
    }

    @Test fun computersNeverStallOrCheat() {
        var hands = 0
        for ((i, levels) in listOf(listOf(0, 1, 2), listOf(2, 0, 1), listOf(1, 2, 0)).withIndex()) {
            soak(levels, score, 110, 100 + i); hands += 110
        }
        soak(listOf(2, 2, 2), grabRules.copy(capMultiple = 32), 60, 200); hands += 60
        soak(listOf(1, 1, 1), DoudizhuRules(showCounts = false, spring = false, base = 2), 60, 300); hands += 60
        soak(listOf(0, 0, 0), score, 60, 400); hands += 60
        assertTrue(hands >= 300)
    }

    @Test fun computerMoveUsesOnlyTheWaitingSeat() {
        val t = table(starter = 0)
        assertNull(t.computerMove(1, 1, Random(1)))
        assertNotNull(t.computerMove(0, 2, Random(1)))
        assertNull(t.computerMove(5, 1, Random(1)))
        val m = t.computerMove(0, 1, Random(1))!!
        assertTrue(m.startsWith("b"))
    }

    @Test fun strongHandsBidHigherThanWeakOnes() {
        val strong = cards("DJ XJ 2S 2H 2C AS AH KS KH QS QH JS TS 9S 8S 7S 6S")
        val weak = cards("3S 4H 5C 7D 8S 9H TC JD QS KH 3D 4C 6S 8H 9C JS 7H")
        assertTrue(DoudizhuComputer.strength(strong, 1) > DoudizhuComputer.strength(weak, 1) + 6)
        fun view(rules: DoudizhuRules, hand: List<Card>): DoudizhuView {
            val t = table(rules, starter = 0, deck = deckWith(h0 = Card.encodeAll(hand).chunked(2).joinToString(" ")))
            return t.buildView(0)
        }
        val sv = view(score, strong)
        assertEquals(DoudizhuMove.Bid(3), DoudizhuComputer.decide(sv, 1, Random(1)))
        assertEquals(DoudizhuMove.Bid(0), DoudizhuComputer.decide(view(score, weak), 2, Random(1)))
        assertEquals(DoudizhuMove.Bid(1), DoudizhuComputer.decide(view(grabRules, strong), 2, Random(1)))
        assertEquals(DoudizhuMove.Bid(0), DoudizhuComputer.decide(view(grabRules, weak), 1, Random(1)))
    }

    /** A hand-made PLAYING view for [viewer]; the landlord is seat 0 unless stated. */
    private fun playingView(
        viewer: Int, hand: String, lead: String?, leadSeat: Int, counts: List<Int>, landlord: Int = 0,
    ): DoudizhuView {
        val base = table().buildView(viewer)
        val ld = lead?.let { requireNotNull(DoudizhuPatterns.classify(cards(it))) }
        return base.copy(
            phase = DoudizhuPhase.PLAYING,
            myCards = DoudizhuPatterns.sortForDisplay(cards(hand)),
            landlord = landlord,
            active = viewer,
            seats = base.seats.mapIndexed { i, s -> s.copy(cardCount = counts[i], landlord = i == landlord) },
            lead = ld,
            leadSeat = if (ld == null) -1 else leadSeat,
            canPass = ld != null,
            actions = if (ld != null) listOf(DoudizhuMove.Pass) else emptyList(),
            unseen = emptyList(),
        )
    }

    private fun playOf(text: String) = DoudizhuMove.Play(DoudizhuPatterns.sortForDisplay(cards(text)))

    @Test fun computerDoesNotBeatItsTeammate() {
        // 座位 2 是农民，队友（座位 1）出了 5，手里有 6
        val v = playingView(2, "6S 8H 9D JC KS 3H 3D 4C", "5S", 1, listOf(15, 12, 8))
        assertEquals(DoudizhuMove.Pass, DoudizhuComputer.decide(v, 1, Random(1)))
        assertEquals(DoudizhuMove.Pass, DoudizhuComputer.decide(v, 2, Random(1)))
        // 入门电脑不管队友，照样出最小能压的牌
        assertEquals(playOf("6S"), DoudizhuComputer.decide(v, 0, Random(1)))
        // 换成对手（地主）出的 5，标准电脑要压
        val w = playingView(2, "6S 8H 9D JC KS 3H 3D 4C", "5S", 0, listOf(15, 12, 8))
        val move = DoudizhuComputer.decide(w, 1, Random(1)) as DoudizhuMove.Play
        assertEquals(1, move.cards.size)
        assertTrue(move.cards.single().ddzRank() > 5)
    }

    @Test fun computerFinishesInOnePlayWhenItCan() {
        val v = playingView(1, "9S 9H", "4S 4H", 0, listOf(10, 2, 15))
        for (level in 0..2) assertEquals(playOf("9S 9H"), DoudizhuComputer.decide(v, level, Random(1)))
        val free = playingView(1, "3S 3H 3C 7D", null, -1, listOf(10, 4, 15))
        for (level in 0..2) assertEquals(playOf("3S 3H 3C 7D"), DoudizhuComputer.decide(free, level, Random(1)))
    }

    @Test fun computerTopsLastCardSingle() {
        // 地主只剩 1 张，却出了单张 5：农民顶最大的牌
        val v = playingView(2, "6S 9S KS 2S 3H 3D", "5C", 0, listOf(1, 12, 6))
        assertEquals(playOf("2S"), DoudizhuComputer.decide(v, 1, Random(1)))
        assertEquals(playOf("2S"), DoudizhuComputer.decide(v, 2, Random(1)))
    }

    @Test fun computerAvoidsLeadingSinglesAgainstLastCard() {
        val hand = "3S 8S 8H 9S KD KH QC"
        val calm = playingView(1, hand, null, -1, listOf(10, 7, 9))
        val calmMove = DoudizhuComputer.decide(calm, 1, Random(1)) as DoudizhuMove.Play
        assertEquals(1, calmMove.cards.size)
        val danger = playingView(1, hand, null, -1, listOf(1, 7, 9))
        val dangerMove = DoudizhuComputer.decide(danger, 1, Random(1)) as DoudizhuMove.Play
        assertTrue(dangerMove.cards.size >= 2, "must not lead a single into a one-card opponent: ${dangerMove.cards}")
        // 只剩单牌时出最大的
        val onlySingles = playingView(1, "3S 8S QD KD", null, -1, listOf(1, 4, 9))
        assertEquals(playOf("KD"), DoudizhuComputer.decide(onlySingles, 2, Random(1)))
    }

    @Test fun computerBombTiming() {
        val hand = "3S 4S 6S 6H 6C 6D 9H TD JH QD"
        // 地主出 A，但还有很多牌：不拿炸弹去换
        val calm = playingView(2, hand, "AS", 0, listOf(14, 12, 10))
        assertEquals(DoudizhuMove.Pass, DoudizhuComputer.decide(calm, 1, Random(1)))
        // 地主只剩 2 张：必须炸
        val urgent = playingView(2, hand, "AS", 0, listOf(2, 12, 10))
        assertEquals(playOf("6S 6H 6C 6D"), DoudizhuComputer.decide(urgent, 1, Random(1)))
        assertEquals(playOf("6S 6H 6C 6D"), DoudizhuComputer.decide(urgent, 2, Random(1)))
        // 进阶电脑防春天：农民都没出过牌（17 张）而地主已经出了不少，值得用炸弹拦截
        val spring = playingView(2, hand, "AS", 0, listOf(9, 17, 17))
        assertEquals(DoudizhuMove.Pass, DoudizhuComputer.decide(spring, 1, Random(1)))
        assertEquals(playOf("6S 6H 6C 6D"), DoudizhuComputer.decide(spring, 2, Random(1)))
    }

    @Test fun computerLevelTwoFeedsTeammate() {
        // 队友只剩 1 张：领出小单张让他接
        val hand = "3S 5S 5H 8D 8C JD JC"
        val v = playingView(2, hand, null, -1, listOf(12, 1, 7))
        assertEquals(playOf("3S"), DoudizhuComputer.decide(v, 2, Random(1)))
    }

    @Test fun computerFollowsWithNoLegalPlayByPassing() {
        val v = playingView(1, "3S 4H 5C", "2S 2H", 0, listOf(10, 3, 15))
        for (level in 0..2) assertEquals(DoudizhuMove.Pass, DoudizhuComputer.decide(v, level, Random(1)))
    }

    @Test fun plannerCoversTheWholeHandWithLegalGroups() {
        val random = Random(77)
        val deck = Card.deck(true)
        repeat(200) {
            val hand = deck.shuffled(random).take(if (it % 2 == 0) 17 else 20)
            val plan = DoudizhuPlanner.plan(hand)
            assertEquals(hand.toSet(), plan.flatMap { p -> p.cards }.toSet())
            assertEquals(hand.size, plan.sumOf { p -> p.cards.size })
            assertTrue(plan.size <= hand.size)
        }
        // 明显可以一手出完的牌
        assertEquals(1, DoudizhuPlanner.plan(cards("3S 4H 5C 6D 7S 8H")).size)
        assertEquals(2, DoudizhuPlanner.plan(cards("3S 3H 3C 9D 4S 4H 4C 5D 7S 7H")).size)
    }
}

