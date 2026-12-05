package com.kc.board.shared.deal.blackjack

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.HandResult
import com.kc.board.shared.deal.shuffledWith
import kotlin.random.Random

/** Total of a hand; [soft] means an ace is currently counted as 11. */
data class HandValue(val total: Int, val soft: Boolean) {
    val bust: Boolean get() = total > 21
}

/** Blackjack point arithmetic. */
object BlackjackMath {
    /** A = 11 (see [value] for the soft/hard logic), J/Q/K = 10. */
    fun point(card: Card): Int = when {
        card.rank == 14 -> 11
        card.rank >= 10 -> 10
        else -> card.rank
    }

    fun value(cards: List<Card>): HandValue {
        var hard = 0
        var aces = 0
        for (c in cards) {
            if (c.rank == 14) { aces++; hard += 1 } else hard += point(c)
        }
        return if (aces > 0 && hard + 10 <= 21) HandValue(hard + 10, true) else HandValue(hard, false)
    }

    fun isNaturalBlackjack(cards: List<Card>): Boolean = cards.size == 2 && value(cards).total == 21
}

private class Hand(
    var cards: MutableList<Card>,
    var bet: Int,
    var doubled: Boolean = false,
    var fromSplit: Boolean = false,
    var finished: Boolean = false,
    var surrendered: Boolean = false,
    var outcome: HandOutcome? = null,
    var net: Int = 0,
) {
    fun isBlackjack(): Boolean = !fromSplit && BlackjackMath.isNaturalBlackjack(cards)
    fun busted(): Boolean = BlackjackMath.value(cards).bust

    fun encode(): String =
        "${Card.encodeAll(cards)}:$bet:${bit(doubled)}${bit(fromSplit)}${bit(finished)}${bit(surrendered)}:${outcome?.ordinal ?: "-"}:$net"

    private fun bit(b: Boolean) = if (b) "1" else "0"

    companion object {
        fun decode(text: String): Hand {
            val p = text.split(':')
            require(p.size == 5 && p[2].length == 4 && p[2].all { it == '0' || it == '1' })
            val bet = p[1].toInt()
            require(bet > 0)
            val cards = requireNotNull(Card.decodeAll(p[0]))
            require(cards.isNotEmpty())
            val f = p[2]
            val outcome = if (p[3] == "-") null else HandOutcome.entries[p[3].toInt()]
            return Hand(cards.toMutableList(), bet, f[0] == '1', f[1] == '1', f[2] == '1', f[3] == '1', outcome, p[4].toInt())
        }
    }
}

private class SeatState {
    var pendingBet: Int? = null
    /** null only while the seat still has to decide during the insurance phase. */
    var insurance: Int? = 0
    val hands = mutableListOf<Hand>()
}

/**
 * Blackjack against a computer dealer for 1..5 seats. The dealer is not a seat. All of a hand's
 * dealer play and settlement happen inside the move that finishes the hand; the table then stays in
 * [BlackjackPhase.SETTLED] showing the result until every seat that can play on has sent "next hand"
 * (computers and stand-ins do so automatically), and only then clears for the next betting round.
 */
class BlackjackTable private constructor(
    val rules: BlackjackRules,
    override val seats: Int,
    private val random: Random,
    initialShoe: List<Card>?,
    restore: Boolean,
) : DealSession {

    constructor(rules: BlackjackRules, seats: Int, random: Random) : this(rules, seats, random, null, false)

    private var shoe = ArrayList<Card>()
    private var shoeTotal = 0
    private val balances = IntArray(seats) { rules.initialBalance }
    private val seatStates = List(seats) { SeatState() }
    private val dealer = mutableListOf<Card>()
    private var phase = BlackjackPhase.BETTING
    private var handNo = 1
    private var rev = 0
    private var activeSeat = -1
    private var activeHand = -1
    private var reshuffled = false
    private var lastResults: List<Int> = emptyList()
    private var settlement: HandResult? = null
    private val ready = BooleanArray(seats)
    private var runningCount = 0
    private var holeCounted = false

    override val revision: Int get() = rev

    init {
        require(seats in 1..5) { "seats must be 1..5" }
        if (!restore) {
            if (initialShoe != null) {
                shoe = ArrayList(initialShoe)
                shoeTotal = shoe.size
            } else {
                reshuffleShoe()
            }
            reshuffled = false
            resetHand()
        }
    }

    // ---------------------------------------------------------------- shoe

    private fun reshuffleShoe() {
        val cards = buildList { repeat(rules.decks) { addAll(Card.deck()) } }
        shoe = ArrayList(cards.shuffledWith(random))
        shoeTotal = shoe.size
        reshuffled = true
        runningCount = 0
    }

    private fun draw(): Card {
        if (shoe.isEmpty()) reshuffleShoe()
        return shoe.removeAt(0)
    }

    private fun hiLo(c: Card): Int = when {
        c.rank in 2..6 -> 1
        c.rank in 7..9 -> 0
        else -> -1
    }

    /** Draws a card that is turned face up immediately, so it enters the public count. */
    private fun drawUp(): Card = draw().also { runningCount += hiLo(it) }

    // ---------------------------------------------------------------- flow

    private fun resetHand() {
        phase = BlackjackPhase.BETTING
        for (st in seatStates) st.pendingBet = null
        activeSeat = -1
        activeHand = -1
    }

    private fun clearTable() {
        dealer.clear()
        for (st in seatStates) { st.insurance = 0; st.hands.clear() }
        lastResults = emptyList()
        ready.fill(false)
    }

    /** Clears the settled hand off the table and opens the next betting round. */
    private fun beginHand() {
        clearTable()
        handNo++
        if (shoeTotal > 0 && (shoeTotal - shoe.size) * 100 >= rules.penetration * shoeTotal) reshuffleShoe()
        else reshuffled = false
        resetHand()
    }

    /** Seats the settled table waits for: everyone who can still afford the minimum bet. */
    private fun nextHandSeats(): List<Int> = (0 until seats).filter { balances[it] >= rules.minBet }

    private fun tryStartNext() {
        if (phase != BlackjackPhase.SETTLED) return
        val ps = nextHandSeats()
        if (ps.isNotEmpty() && ps.all { ready[it] }) beginHand()
    }

    private fun bettingWaiting(): List<Int> =
        (0 until seats).filter { seatStates[it].pendingBet == null && balances[it] >= rules.minBet }

    private fun checkBettingComplete() {
        if (phase != BlackjackPhase.BETTING) return
        if (bettingWaiting().isNotEmpty()) return
        if (seatStates.none { (it.pendingBet ?: 0) > 0 }) return
        deal()
    }

    private fun participants(): List<Int> = (0 until seats).filter { seatStates[it].hands.isNotEmpty() }

    private fun deal() {
        val ps = (0 until seats).filter { (seatStates[it].pendingBet ?: 0) > 0 }
        for (s in ps) seatStates[s].hands += Hand(mutableListOf(), seatStates[s].pendingBet!!)
        for (round in 0 until 2) {
            for (s in ps) seatStates[s].hands[0].cards += drawUp()
            dealer += if (round == 0) drawUp() else draw() // the hole card stays face down
        }
        if (dealer[0].rank == 14 && rules.insurance) {
            phase = BlackjackPhase.INSURANCE
            for (s in ps) seatStates[s].insurance = null
        } else {
            afterInsurance()
        }
    }

    private fun afterInsurance() {
        val up = dealer[0]
        if (up.rank == 14 || BlackjackMath.point(up) == 10) {
            if (BlackjackMath.isNaturalBlackjack(dealer)) { settle(true); return }
        }
        phase = BlackjackPhase.PLAYING
        for (s in participants()) for (h in seatStates[s].hands) if (h.isBlackjack()) h.finished = true
        nextActive()
    }

    private fun nextActive() {
        for (s in 0 until seats) {
            val hands = seatStates[s].hands
            for (i in hands.indices) {
                if (!hands[i].finished) { activeSeat = s; activeHand = i; return }
            }
        }
        activeSeat = -1
        activeHand = -1
        dealerPlay()
    }

    private fun dealerHits(): Boolean {
        val v = BlackjackMath.value(dealer)
        return v.total < 17 || (v.total == 17 && v.soft && rules.dealerHitsSoft17)
    }

    private fun dealerPlay() {
        phase = BlackjackPhase.DEALER
        val anyLive = seatStates.any { st -> st.hands.any { !it.busted() && !it.surrendered } }
        if (anyLive) {
            runningCount += hiLo(dealer[1]) // hole card turned over
            holeCounted = true
            while (dealerHits()) dealer += drawUp()
        }
        settle(false)
    }

    private fun settle(dealerBlackjack: Boolean) {
        phase = BlackjackPhase.SETTLED
        if (!holeCounted) runningCount += hiLo(dealer[1])
        holeCounted = false
        val dv = BlackjackMath.value(dealer)
        val pay = rules.blackjackPay
        val deltas = MutableList(seats) { 0 }
        for (s in 0 until seats) {
            val st = seatStates[s]
            var delta = 0
            for (h in st.hands) {
                val pv = BlackjackMath.value(h.cards)
                val (outcome, net) = when {
                    h.surrendered -> HandOutcome.SURRENDER to -(h.bet - h.bet / 2)
                    pv.bust -> HandOutcome.BUST to -h.bet
                    dealerBlackjack ->
                        if (h.isBlackjack()) HandOutcome.PUSH to 0 else HandOutcome.DEALER_BLACKJACK to -h.bet
                    h.isBlackjack() -> HandOutcome.BLACKJACK to h.bet * pay.numerator / pay.denominator
                    dv.bust -> HandOutcome.WIN to h.bet
                    pv.total > dv.total -> HandOutcome.WIN to h.bet
                    pv.total == dv.total -> HandOutcome.PUSH to 0
                    else -> HandOutcome.LOSE to -h.bet
                }
                h.outcome = outcome
                h.net = net
                balances[s] += h.bet + net
                delta += net
            }
            val ins = st.insurance ?: 0
            if (ins > 0) {
                if (dealerBlackjack) { balances[s] += ins * 3; delta += 2 * ins } else delta -= ins
            }
            deltas[s] = delta
        }
        val what = when {
            dealerBlackjack -> "庄家黑杰克"
            dv.bust -> "庄家爆牌（${dv.total} 点）"
            else -> "庄家 ${dv.total} 点"
        }
        lastResults = deltas
        settlement = HandResult(handNo, deltas, "第 $handNo 手：$what")
    }

    // ---------------------------------------------------------------- legality

    private fun betCap(seat: Int): Int = minOf(if (rules.maxBet == 0) Int.MAX_VALUE else rules.maxBet, balances[seat])

    private fun canDouble(seat: Int, h: Hand): Boolean {
        if (h.cards.size != 2 || h.finished) return false
        if (h.fromSplit && !rules.doubleAfterSplit) return false
        if (rules.doubleRule == DoubleRule.NINE_TO_ELEVEN && BlackjackMath.value(h.cards).total !in 9..11) return false
        return balances[seat] >= h.bet
    }

    private fun splitClass(c: Card): Int = BlackjackMath.point(c)

    private fun canSplit(seat: Int, h: Hand): Boolean {
        if (h.cards.size != 2 || h.finished) return false
        if (splitClass(h.cards[0]) != splitClass(h.cards[1])) return false
        if (h.fromSplit && h.cards[0].rank == 14) return false
        return seatStates[seat].hands.size < rules.maxHands && balances[seat] >= h.bet
    }

    private fun canSurrender(seat: Int, h: Hand): Boolean =
        rules.lateSurrender && seatStates[seat].hands.size == 1 && !h.fromSplit && h.cards.size == 2 && !h.finished

    private fun legal(seat: Int): List<BlackjackMove> {
        if (seat !in 0 until seats) return emptyList()
        val st = seatStates[seat]
        return when (phase) {
            BlackjackPhase.BETTING ->
                if (seat in bettingWaiting()) listOf(BlackjackMove.Bet(rules.minBet)) else emptyList()
            BlackjackPhase.INSURANCE ->
                if (st.hands.isNotEmpty() && st.insurance == null) buildList {
                    val amount = st.hands[0].bet / 2
                    if (amount > 0 && balances[seat] >= amount) add(BlackjackMove.Insurance(true))
                    add(BlackjackMove.Insurance(false))
                } else emptyList()
            BlackjackPhase.SETTLED ->
                if (balances[seat] >= rules.minBet && !ready[seat]) listOf(BlackjackMove.Next) else emptyList()
            BlackjackPhase.PLAYING ->
                if (seat == activeSeat) {
                    val h = st.hands[activeHand]
                    buildList {
                        add(BlackjackMove.Hit)
                        add(BlackjackMove.Stand)
                        if (canDouble(seat, h)) add(BlackjackMove.Double)
                        if (canSplit(seat, h)) add(BlackjackMove.Split)
                        if (canSurrender(seat, h)) add(BlackjackMove.Surrender)
                    }
                } else emptyList()
            else -> emptyList()
        }
    }

    // ---------------------------------------------------------------- DealSession

    override fun waiting(): Set<Int> = when (phase) {
        BlackjackPhase.BETTING -> bettingWaiting().toSet()
        BlackjackPhase.INSURANCE ->
            (0 until seats).filter { seatStates[it].hands.isNotEmpty() && seatStates[it].insurance == null }.toSet()
        BlackjackPhase.PLAYING -> setOf(activeSeat)
        BlackjackPhase.SETTLED -> nextHandSeats().filter { !ready[it] }.toSet()
        else -> emptySet()
    }

    override fun act(seat: Int, move: String): Boolean {
        val m = BlackjackMove.decode(move) ?: return false
        if (seat !in 0 until seats) return false
        val st = seatStates[seat]
        if (m is BlackjackMove.Bet) {
            if (phase != BlackjackPhase.BETTING || seat !in bettingWaiting()) return false
            if (m.amount < rules.minBet || m.amount > betCap(seat)) return false
            balances[seat] -= m.amount
            st.pendingBet = m.amount
            rev++
            checkBettingComplete()
            return true
        }
        if (m !in legal(seat)) return false
        when (m) {
            is BlackjackMove.Insurance -> {
                if (m.take) {
                    val amount = st.hands[0].bet / 2
                    balances[seat] -= amount
                    st.insurance = amount
                } else st.insurance = 0
                if (seatStates.none { it.hands.isNotEmpty() && it.insurance == null }) afterInsurance()
            }
            BlackjackMove.Hit -> {
                val h = st.hands[activeHand]
                h.cards += drawUp()
                if (BlackjackMath.value(h.cards).total >= 21) h.finished = true
                nextActive()
            }
            BlackjackMove.Stand -> { st.hands[activeHand].finished = true; nextActive() }
            BlackjackMove.Double -> {
                val h = st.hands[activeHand]
                balances[seat] -= h.bet
                h.bet *= 2
                h.doubled = true
                h.cards += drawUp()
                h.finished = true
                nextActive()
            }
            BlackjackMove.Split -> {
                val h = st.hands[activeHand]
                balances[seat] -= h.bet
                val second = Hand(mutableListOf(h.cards.removeAt(1)), h.bet, fromSplit = true)
                h.fromSplit = true
                st.hands.add(activeHand + 1, second)
                h.cards += drawUp()
                second.cards += drawUp()
                val aces = h.cards[0].rank == 14
                for (x in listOf(h, second)) {
                    if (aces || BlackjackMath.value(x.cards).total >= 21) x.finished = true
                }
                nextActive()
            }
            BlackjackMove.Surrender -> {
                val h = st.hands[activeHand]
                h.surrendered = true
                h.finished = true
                nextActive()
            }
            BlackjackMove.Next -> {
                ready[seat] = true
                rev++
                tryStartNext()
                return true
            }
            is BlackjackMove.Bet -> return false
        }
        rev++
        return true
    }

    override fun takeSettlement(): HandResult? = settlement.also { settlement = null }

    override fun adjustBalance(seat: Int, delta: Int): Boolean {
        if (seat !in 0 until seats) return false
        val next = balances[seat].toLong() + delta
        if (next < 0 || next > Int.MAX_VALUE) return false
        balances[seat] = next.toInt()
        if (phase == BlackjackPhase.SETTLED && balances[seat] < rules.minBet) ready[seat] = false
        rev++
        checkBettingComplete()
        tryStartNext()
        return true
    }

    override fun balance(seat: Int): Int = balances[seat]

    override val betweenHands: Boolean
        get() = phase == BlackjackPhase.SETTLED ||
            (phase == BlackjackPhase.BETTING && seatStates.none { it.pendingBet != null })

    override fun timeoutMove(seat: Int): String? {
        if (seat !in 0 until seats) return null
        return when (phase) {
            BlackjackPhase.BETTING ->
                if (seat in bettingWaiting()) BlackjackMove.Bet(rules.minBet).encode() else null
            BlackjackPhase.INSURANCE ->
                if (BlackjackMove.Insurance(false) in legal(seat)) BlackjackMove.Insurance(false).encode() else null
            BlackjackPhase.PLAYING -> if (seat == activeSeat) BlackjackMove.Stand.encode() else null
            BlackjackPhase.SETTLED -> if (BlackjackMove.Next in legal(seat)) BlackjackMove.Next.encode() else null
            else -> null
        }
    }

    override fun computerMove(seat: Int, level: Int, random: Random): String? {
        if (seat !in 0 until seats) return null
        return BlackjackComputer.decide(buildView(seat), level, random)?.encode()
    }

    // ---------------------------------------------------------------- view

    internal fun buildView(viewer: Int): BlackjackView {
        val holeHidden = phase == BlackjackPhase.INSURANCE || phase == BlackjackPhase.PLAYING
        val seatViews = (0 until seats).map { s ->
            val st = seatStates[s]
            val pending = when {
                phase == BlackjackPhase.BETTING && st.pendingBet == null ->
                    if (balances[s] >= rules.minBet) null else 0
                else -> st.pendingBet ?: 0
            }
            BlackjackSeatView(
                seat = s,
                balance = balances[s],
                pendingBet = pending,
                hands = st.hands.map {
                    BlackjackHandView(it.cards.toList(), it.bet, it.doubled, it.fromSplit, it.finished,
                        it.surrendered, it.outcome, it.net)
                },
                insurance = st.insurance,
                broke = balances[s] < rules.minBet,
                ready = phase == BlackjackPhase.SETTLED && ready[s],
            )
        }
        return BlackjackView(
            rules = rules,
            viewer = viewer,
            revision = rev,
            hand = handNo,
            phase = phase,
            dealer = dealer.mapIndexed { i, c -> if (i == 1 && holeHidden) null else c },
            seats = seatViews,
            activeSeat = if (phase == BlackjackPhase.PLAYING) activeSeat else -1,
            activeHand = if (phase == BlackjackPhase.PLAYING) activeHand else -1,
            shoeRemaining = shoe.size,
            shoeTotal = shoeTotal,
            reshuffled = reshuffled,
            actions = if (viewer in 0 until seats) legal(viewer) else emptyList(),
            lastResults = lastResults,
            showingLast = false,
            runningCount = runningCount,
        )
    }

    override fun view(viewer: Int): String = buildView(viewer).encode()

    // ---------------------------------------------------------------- save / restore

    override fun encode(): String {
        val w = DealText.Writer().raw("BJT1").text(rules.encode()).int(seats).int(rev).int(handNo)
            .int(phase.ordinal).int(shoeTotal).bool(reshuffled).bool(false).int(runningCount).int(activeSeat).int(activeHand)
            .cards(dealer).cards(shoe).ints(balances.toList()).ints(lastResults)
        val s = settlement
        w.bool(s != null).int(s?.hand ?: 0).ints(s?.deltas ?: emptyList()).text(s?.summary ?: "")
        for (st in seatStates) {
            w.int(st.pendingBet ?: -1).int(st.insurance ?: -1).int(st.hands.size)
            for (h in st.hands) w.raw(h.encode())
        }
        // Appended after the first release of the format: older saves simply end before it.
        w.ints(ready.map { if (it) 1 else 0 })
        return w.toString()
    }

    companion object {
        /** A table with a fixed card order (dealt from the head of [shoe]); for tests and replays. */
        fun withShoe(rules: BlackjackRules, seats: Int, shoe: List<Card>): BlackjackTable =
            BlackjackTable(rules, seats, Random(20240601), shoe, false)

        fun decode(text: String, random: Random): BlackjackTable? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "BJT1")
            val rules = requireNotNull(BlackjackRules.decode(r.text()))
            val seats = r.int(1..5)
            val t = BlackjackTable(rules, seats, random, null, true)
            t.rev = r.int(0..Int.MAX_VALUE)
            t.handNo = r.int(1..Int.MAX_VALUE)
            t.phase = BlackjackPhase.entries[r.int(0..BlackjackPhase.entries.lastIndex)]
            t.shoeTotal = r.int(0..100_000)
            t.reshuffled = r.bool()
            // Saves from before "next hand" parked the settled hand on the betting screen; see below.
            val legacyShowingLast = r.bool()
            t.runningCount = r.int()
            t.activeSeat = r.int(-1..4)
            t.activeHand = r.int(-1..3)
            t.dealer += r.cards()
            t.shoe = ArrayList(r.cards())
            val bal = r.ints()
            require(bal.size == seats && bal.all { it >= 0 })
            bal.forEachIndexed { i, b -> t.balances[i] = b }
            t.lastResults = r.ints().also { require(it.isEmpty() || it.size == seats) }
            val has = r.bool()
            val sHand = r.int(0..Int.MAX_VALUE)
            val sDeltas = r.ints()
            val sSummary = r.text()
            if (has) {
                require(sDeltas.size == seats)
                t.settlement = HandResult(sHand, sDeltas, sSummary)
            }
            for (st in t.seatStates) {
                val pb = r.int(-1..Int.MAX_VALUE)
                st.pendingBet = if (pb < 0) null else pb
                val ins = r.int(-1..Int.MAX_VALUE)
                st.insurance = if (ins < 0) null else ins
                val n = r.int(0..4)
                repeat(n) { st.hands += Hand.decode(r.raw()) }
            }
            if (r.more()) {
                val flags = r.ints()
                require(flags.size == seats && flags.all { it == 0 || it == 1 })
                flags.forEachIndexed { i, f -> t.ready[i] = f == 1 }
            }
            r.end()
            require(t.shoeTotal >= t.shoe.size)
            when (t.phase) {
                BlackjackPhase.BETTING -> {
                    if (legacyShowingLast) {
                        // Old saves: the previous hand was still on the table during betting. Bets already placed
                        // are kept; the leftover cards and results are dropped.
                        require(t.dealer.size >= 2 && t.seatStates.any { it.hands.isNotEmpty() })
                        t.clearTable()
                    } else {
                        require(t.dealer.isEmpty() && t.seatStates.all { it.hands.isEmpty() })
                    }
                    require(t.activeSeat == -1 && t.activeHand == -1)
                }
                BlackjackPhase.SETTLED -> {
                    require(!legacyShowingLast && t.dealer.size >= 2 && t.seatStates.any { it.hands.isNotEmpty() })
                    require(t.seatStates.all { st -> st.hands.all { it.outcome != null } })
                    require(t.activeSeat == -1 && t.activeHand == -1)
                }
                BlackjackPhase.INSURANCE, BlackjackPhase.PLAYING -> {
                    require(!legacyShowingLast && t.dealer.size == 2)
                    require(t.seatStates.any { it.hands.isNotEmpty() })
                    require(t.seatStates.all { st -> st.hands.all { it.cards.size >= 2 } })
                    if (t.phase == BlackjackPhase.PLAYING) {
                        require(t.activeSeat in 0 until seats)
                        val hs = t.seatStates[t.activeSeat].hands
                        require(t.activeHand in hs.indices && !hs[t.activeHand].finished)
                    } else {
                        require(t.activeSeat == -1)
                    }
                }
                BlackjackPhase.DEALER -> error("transient phase")
            }
            t
        }.getOrNull()
    }
}
