package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.HandResult
import com.kc.board.shared.deal.shuffledWith
import kotlin.random.Random

private const val LOG_LIMIT = 12
private const val NONE = "-"

/**
 * 斗地主牌桌（固定 3 座）。规则取舍：
 * - GRAB 模式：一圈内每人一次机会；若叫地主者之后有人抢，叫地主者在一圈结束后还有一次“再抢”机会。
 * - 连续 3 次无人叫牌时，不再重发，由起叫座位以 1 分强制当地主。
 */
class DoudizhuTable private constructor(
    val rules: DoudizhuRules,
    private val random: Random,
    initialDeck: List<Card>?,
    firstStarter: Int?,
    restore: Boolean,
) : DealSession {

    constructor(rules: DoudizhuRules, random: Random) : this(rules, random, null, null, false)

    override val seats: Int = 3

    private var rev = 0
    private var handNo = 1
    private var phase = DoudizhuPhase.BIDDING
    private var starter = 0
    private var passStreak = 0

    private val hands = Array(3) { mutableListOf<Card>() }
    private var kitty: List<Card> = emptyList()
    private var kittyPublic = false
    private var landlord = -1

    // bidding
    private val bids = IntArray(3) { -1 }
    private var bidTurn = 0
    private var curBid = 0
    private var curBidder = -1
    private var caller = -1
    private var grabs = 0
    private var candidate = -1

    // playing
    private var active = -1
    private var lead: DoudizhuPlay? = null
    private var leadSeat = -1
    private var passes = 0
    private val lastPlays = arrayOfNulls<List<Card>>(3)
    private val playedCards = mutableListOf<Card>()
    private val played = IntArray(3)
    private var bombs = 0

    // settlement
    private val balances = IntArray(3)
    private val ready = BooleanArray(3)
    private var lastResults: List<Int> = emptyList()
    private var landlordWon = false
    private var springFlag = false
    private var settlement: HandResult? = null
    private val log = mutableListOf<String>()

    override val revision: Int get() = rev

    private val grab: Boolean get() = rules.bidMode == BidMode.GRAB

    init {
        if (!restore) {
            starter = firstStarter ?: random.nextInt(3)
            deal(initialDeck)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun label(seat: Int) = "${seat + 1} 号位"

    private fun note(text: String) {
        log += text
        while (log.size > LOG_LIMIT) log.removeAt(0)
    }

    private fun showCards(cards: List<Card>) = cards.joinToString(" ") { it.label }

    private fun deal(deck: List<Card>?) {
        val d = deck ?: Card.deck(true).shuffledWith(random)
        for (i in 0 until 3) {
            hands[i].clear()
            hands[i].addAll(DoudizhuPatterns.sortForDisplay(d.subList(i * 17, i * 17 + 17)))
        }
        kitty = DoudizhuPatterns.sortForDisplay(d.subList(51, 54))
        kittyPublic = false
        landlord = -1
        phase = DoudizhuPhase.BIDDING
        bids.fill(-1)
        bidTurn = 0
        curBid = 0
        curBidder = -1
        caller = -1
        grabs = 0
        candidate = -1
        active = -1
        lead = null
        leadSeat = -1
        passes = 0
        lastPlays.fill(null)
        playedCards.clear()
        played.fill(0)
        bombs = 0
    }

    private fun bidSeat(): Int = if (grab && bidTurn == 3) caller else (starter + bidTurn) % 3

    private fun legalBids(): List<Int> = if (grab) listOf(0, 1) else listOf(0) + (curBid + 1..3).toList()

    private fun baseMultiple(): Int = if (grab) 1 shl grabs else maxOf(curBid, 1)

    private fun multipleNow(withSpring: Boolean): Int {
        var m = baseMultiple().toLong() shl minOf(bombs, 20)
        if (withSpring) m *= 2
        if (rules.capMultiple > 0) m = minOf(m, rules.capMultiple.toLong())
        return minOf(m, Int.MAX_VALUE.toLong()).toInt()
    }

    // ---------------------------------------------------------------- bidding

    private fun finishBidding(ls: Int) {
        landlord = ls
        hands[ls].addAll(kitty)
        val sorted = DoudizhuPatterns.sortForDisplay(hands[ls])
        hands[ls].clear()
        hands[ls].addAll(sorted)
        kittyPublic = true
        passStreak = 0
        phase = DoudizhuPhase.PLAYING
        active = ls
        lead = null
        leadSeat = -1
        passes = 0
        lastPlays.fill(null)
        note("${label(ls)} 成为地主，底牌 ${showCards(kitty)}")
    }

    private fun allPass() {
        passStreak++
        if (passStreak >= 3) {
            note("连续三次无人叫牌，${label(starter)} 以 1 分强制当地主")
            if (grab) { caller = starter; candidate = starter; grabs = 0 } else { curBid = 1; curBidder = starter }
            finishBidding(starter)
        } else {
            note("流局重发")
            deal(null)
        }
    }

    private fun applyBid(seat: Int, v: Int) {
        if (grab) {
            if (v == 1) {
                if (caller == -1) { caller = seat; note("${label(seat)} 叫地主") }
                else { grabs++; note("${label(seat)} ${if (bidTurn == 3) "再抢" else "抢"}地主") }
                candidate = seat
                bids[seat] = 1
            } else {
                if (bids[seat] != 1) bids[seat] = 0
                note("${label(seat)} ${if (caller == -1) "不叫" else "不抢"}")
            }
            bidTurn++
            when {
                bidTurn == 3 -> when {
                    caller == -1 -> allPass()
                    grabs == 0 -> finishBidding(candidate)
                    // otherwise the caller gets one more chance (seat = caller)
                }
                bidTurn >= 4 -> finishBidding(candidate)
            }
        } else {
            if (v == 0) { bids[seat] = 0; note("${label(seat)} 不叫") }
            else { curBid = v; curBidder = seat; bids[seat] = v; note("${label(seat)} 叫 $v 分") }
            if (v == 3) { finishBidding(seat); return }
            bidTurn++
            if (bidTurn == 3) { if (curBidder == -1) allPass() else finishBidding(curBidder) }
        }
    }

    // ---------------------------------------------------------------- playing

    private fun canPassNow(): Boolean = phase == DoudizhuPhase.PLAYING && lead != null

    private fun advanceTo(seat: Int) {
        active = seat
        lastPlays[seat] = null
    }

    private fun applyPlay(seat: Int, play: DoudizhuPlay) {
        hands[seat].removeAll(play.cards.toSet())
        playedCards.addAll(play.cards)
        played[seat]++
        lead = play
        leadSeat = seat
        passes = 0
        lastPlays[seat] = play.cards
        val bomb = play.type == DoudizhuPlayType.BOMB || play.type == DoudizhuPlayType.ROCKET
        if (bomb) bombs++
        note("${label(seat)} 出 ${play.type.title}：${showCards(play.cards)}${if (bomb) "（倍数翻倍）" else ""}")
        if (hands[seat].isEmpty()) { settle(seat); return }
        advanceTo((seat + 1) % 3)
    }

    private fun applyPass(seat: Int) {
        passes++
        lastPlays[seat] = emptyList()
        note("${label(seat)} 过")
        if (passes >= 2) {
            val winner = leadSeat
            lead = null
            leadSeat = -1
            passes = 0
            lastPlays.fill(null)
            active = winner
            note("两家都过，${label(winner)} 重新领出")
        } else {
            advanceTo((seat + 1) % 3)
        }
    }

    private fun settle(winner: Int) {
        phase = DoudizhuPhase.SETTLED
        active = -1
        val lw = winner == landlord
        val farmers = (0 until 3).filter { it != landlord }
        val spring = if (lw) farmers.all { played[it] == 0 } else played[landlord] == 1
        val sprung = rules.spring && spring
        springFlag = sprung
        landlordWon = lw
        val mult = multipleNow(sprung)
        val unit = rules.base * mult
        val deltas = MutableList(3) { 0 }
        for (f in farmers) deltas[f] = if (lw) -unit else unit
        deltas[landlord] = -deltas.sum()
        for (i in 0 until 3) balances[i] += deltas[i]
        lastResults = deltas
        ready.fill(false)
        val parts = buildList {
            add(if (grab) (if (grabs == 0) "叫地主" else "抢 $grabs 次") else "叫 ${maxOf(curBid, 1)} 分")
            if (bombs > 0) add("炸弹 ×$bombs")
            if (sprung) add(if (lw) "春天" else "反春")
            if (rules.capMultiple > 0 && baseMultiple().toLong() shl minOf(bombs, 20) > rules.capMultiple) add("封顶 ${rules.capMultiple} 倍")
        }
        val who = "地主 ${label(landlord)} ${if (lw) "胜" else "负"}"
        settlement = HandResult(handNo, deltas, "第 $handNo 手：$who，倍数 $mult（${parts.joinToString("、")}）")
        note("${label(winner)} 出完了牌，${if (lw) "地主胜" else "农民胜"}${if (sprung) "（${if (lw) "春天" else "反春"}）" else ""}")
    }

    private fun startNextHand() {
        handNo++
        starter = (starter + 1) % 3
        passStreak = 0
        lastResults = emptyList()
        landlordWon = false
        springFlag = false
        ready.fill(false)
        deal(null)
    }

    // ---------------------------------------------------------------- DealSession

    override fun waiting(): Set<Int> = when (phase) {
        DoudizhuPhase.BIDDING -> setOf(bidSeat())
        DoudizhuPhase.PLAYING -> setOf(active)
        DoudizhuPhase.SETTLED -> (0 until 3).filter { !ready[it] }.toSet()
    }

    /** True if [move] by [seat] would be accepted right now. */
    internal fun isLegal(seat: Int, move: DoudizhuMove): Boolean {
        if (seat !in 0 until 3) return false
        return when (move) {
            is DoudizhuMove.Bid -> phase == DoudizhuPhase.BIDDING && seat == bidSeat() && move.value in legalBids()
            is DoudizhuMove.Play -> {
                if (phase != DoudizhuPhase.PLAYING || seat != active) return false
                val cards = move.cards
                if (cards.toSet().size != cards.size || !hands[seat].containsAll(cards)) return false
                val p = DoudizhuPatterns.classify(cards) ?: return false
                val l = lead
                l == null || DoudizhuPatterns.beats(p, l)
            }
            DoudizhuMove.Pass -> seat == active && canPassNow()
            DoudizhuMove.Next -> phase == DoudizhuPhase.SETTLED && !ready[seat]
        }
    }

    override fun act(seat: Int, move: String): Boolean {
        val m = DoudizhuMove.decode(move) ?: return false
        if (!isLegal(seat, m)) return false
        when (m) {
            is DoudizhuMove.Bid -> applyBid(seat, m.value)
            is DoudizhuMove.Play -> applyPlay(seat, requireNotNull(DoudizhuPatterns.classify(m.cards)))
            DoudizhuMove.Pass -> applyPass(seat)
            DoudizhuMove.Next -> {
                ready[seat] = true
                if (ready.all { it }) startNextHand()
            }
        }
        rev++
        return true
    }

    override fun takeSettlement(): HandResult? = settlement.also { settlement = null }

    override fun adjustBalance(seat: Int, delta: Int): Boolean {
        if (seat !in 0 until 3) return false
        balances[seat] = (balances[seat].toLong() + delta).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        rev++
        return true
    }

    override fun balance(seat: Int): Int = balances[seat]

    override val betweenHands: Boolean get() = phase == DoudizhuPhase.SETTLED

    override fun timeoutMove(seat: Int): String? {
        if (seat !in 0 until 3) return null
        return when (phase) {
            DoudizhuPhase.BIDDING -> if (seat == bidSeat()) DoudizhuMove.Bid(0).encode() else null
            DoudizhuPhase.PLAYING -> when {
                seat != active -> null
                canPassNow() -> DoudizhuMove.Pass.encode()
                else -> DoudizhuMove.Play(listOf(hands[seat].last())).encode()
            }
            DoudizhuPhase.SETTLED -> if (!ready[seat]) DoudizhuMove.Next.encode() else null
        }
    }

    override fun computerMove(seat: Int, level: Int, random: Random): String? {
        if (seat !in 0 until 3 || seat !in waiting()) return null
        val move = DoudizhuComputer.decide(buildView(seat), level.coerceIn(0, 2), random)
        if (move != null && isLegal(seat, move)) return move.encode()
        return timeoutMove(seat)
    }

    // ---------------------------------------------------------------- view

    private fun unseenFor(viewer: Int): List<Int> {
        val seen = HashSet<Card>()
        if (viewer in 0 until 3) seen.addAll(hands[viewer])
        seen.addAll(playedCards)
        if (kittyPublic) seen.addAll(kitty)
        val counts = IntArray(15) { if (it + 3 <= 15) 4 else 1 }
        for (c in seen) counts[c.ddzRank() - 3]--
        return counts.toList()
    }

    internal fun buildView(viewer: Int): DoudizhuView {
        val settled = phase == DoudizhuPhase.SETTLED
        val seatViews = (0 until 3).map { s ->
            val n = hands[s].size
            DoudizhuSeatView(
                seat = s,
                score = balances[s],
                cardCount = if (rules.showCounts || n in 1..2) n else -1,
                landlord = s == landlord,
                bid = bids[s].takeIf { it >= 0 },
                lastPlay = lastPlays[s],
                revealed = if (settled) DoudizhuPatterns.sortForDisplay(hands[s]) else null,
                ready = settled && ready[s],
            )
        }
        val isPlayer = viewer in 0 until 3
        val actions: List<DoudizhuMove> = when {
            !isPlayer -> emptyList()
            phase == DoudizhuPhase.BIDDING && viewer == bidSeat() -> legalBids().map { DoudizhuMove.Bid(it) }
            phase == DoudizhuPhase.PLAYING && viewer == active && canPassNow() -> listOf(DoudizhuMove.Pass)
            settled && !ready[viewer] -> listOf(DoudizhuMove.Next)
            else -> emptyList()
        }
        return DoudizhuView(
            rules = rules,
            viewer = viewer,
            revision = rev,
            hand = handNo,
            phase = phase,
            seats = seatViews,
            myCards = if (isPlayer) DoudizhuPatterns.sortForDisplay(hands[viewer]) else emptyList(),
            kitty = if (kittyPublic) kitty else emptyList(),
            landlord = landlord,
            active = when (phase) {
                DoudizhuPhase.BIDDING -> bidSeat()
                DoudizhuPhase.PLAYING -> active
                DoudizhuPhase.SETTLED -> -1
            },
            bid = if (grab) grabs else curBid,
            multiple = multipleNow(settled && springFlag),
            bombs = bombs,
            lead = lead,
            leadSeat = leadSeat,
            unseen = if (rules.cardCounter) unseenFor(viewer) else emptyList(),
            actions = actions,
            canPass = isPlayer && viewer == active && canPassNow(),
            log = log.toList(),
            landlordWon = settled && landlordWon,
            spring = settled && springFlag,
            lastResults = if (settled) lastResults else emptyList(),
        )
    }

    override fun view(viewer: Int): String = buildView(viewer).encode()

    // ---------------------------------------------------------------- save / restore

    override fun encode(): String {
        val w = DealText.Writer().raw("DZT1").text(rules.encode()).int(rev).int(handNo).int(phase.ordinal)
            .int(starter).int(passStreak).int(landlord).bool(kittyPublic).cards(kitty)
        for (i in 0 until 3) w.cards(hands[i])
        w.int(bidTurn).ints(bids.toList()).int(curBid).int(curBidder).int(caller).int(grabs).int(candidate)
        w.int(active).int(leadSeat).int(passes).int(bombs).raw(lead?.let { Card.encodeAll(it.cards) } ?: NONE)
        for (i in 0 until 3) w.raw(lastPlays[i]?.let { Card.encodeAll(it) } ?: NONE)
        w.cards(playedCards).ints(played.toList()).ints(balances.toList()).ints(ready.map { if (it) 1 else 0 })
        w.ints(lastResults).bool(landlordWon).bool(springFlag)
        val s = settlement
        w.bool(s != null).int(s?.hand ?: 0).ints(s?.deltas ?: emptyList()).text(s?.summary ?: "")
        w.int(log.size)
        for (l in log) w.text(l)
        return w.toString()
    }

    companion object {
        /** A table whose first deal is [deck] (54 cards: seat 0, 1, 2 take 17 each, last 3 are the kitty); for tests and replays. */
        fun withDeck(rules: DoudizhuRules, deck: List<Card>, starter: Int, random: Random = Random(20240601)): DoudizhuTable {
            require(deck.size == 54 && deck.toSet().size == 54 && starter in 0..2)
            return DoudizhuTable(rules, random, deck, starter, false)
        }

        fun decode(text: String, random: Random): DoudizhuTable? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "DZT1")
            val rules = requireNotNull(DoudizhuRules.decode(r.text()))
            val t = DoudizhuTable(rules, random, null, null, true)
            t.rev = r.int(0..Int.MAX_VALUE)
            t.handNo = r.int(1..Int.MAX_VALUE)
            t.phase = DoudizhuPhase.entries[r.int(0..DoudizhuPhase.entries.lastIndex)]
            t.starter = r.int(0..2)
            t.passStreak = r.int(0..2)
            t.landlord = r.int(-1..2)
            t.kittyPublic = r.bool()
            t.kitty = r.cards()
            for (i in 0 until 3) t.hands[i].addAll(r.cards())
            t.bidTurn = r.int(0..4)
            val bs = r.ints()
            require(bs.size == 3 && bs.all { it in -1..3 })
            bs.forEachIndexed { i, b -> t.bids[i] = b }
            t.curBid = r.int(0..3)
            t.curBidder = r.int(-1..2)
            t.caller = r.int(-1..2)
            t.grabs = r.int(0..3)
            t.candidate = r.int(-1..2)
            t.active = r.int(-1..2)
            t.leadSeat = r.int(-1..2)
            t.passes = r.int(0..1)
            t.bombs = r.int(0..13)
            val leadText = r.raw()
            val leadCards = if (leadText == NONE) null else requireNotNull(Card.decodeAll(leadText))
            t.lead = leadCards?.let { requireNotNull(DoudizhuPatterns.classify(it)) }
            for (i in 0 until 3) {
                val lp = r.raw()
                t.lastPlays[i] = if (lp == NONE) null else requireNotNull(Card.decodeAll(lp))
            }
            t.playedCards.addAll(r.cards())
            val pl = r.ints()
            require(pl.size == 3 && pl.all { it in 0..20 })
            pl.forEachIndexed { i, v -> t.played[i] = v }
            val bal = r.ints()
            require(bal.size == 3)
            bal.forEachIndexed { i, v -> t.balances[i] = v }
            val rd = r.ints()
            require(rd.size == 3 && rd.all { it == 0 || it == 1 })
            rd.forEachIndexed { i, v -> t.ready[i] = v == 1 }
            t.lastResults = r.ints().also { require(it.isEmpty() || (it.size == 3 && it.sum() == 0)) }
            t.landlordWon = r.bool()
            t.springFlag = r.bool()
            val has = r.bool()
            val sHand = r.int(0..Int.MAX_VALUE)
            val sDeltas = r.ints()
            val sSummary = r.text()
            if (has) {
                require(sDeltas.size == 3)
                t.settlement = HandResult(sHand, sDeltas, sSummary)
            }
            val logN = r.int(0..LOG_LIMIT)
            repeat(logN) { t.log += r.text() }
            r.end()

            // consistency
            require(t.kitty.size == 3)
            val inHands = t.hands.flatMap { it }
            val all = inHands + t.playedCards + (if (t.kittyPublic) emptyList() else t.kitty)
            require(all.size == 54 && all.toSet().size == 54)
            require(t.hands.sumOf { it.size } + t.playedCards.size == (if (t.kittyPublic) 54 else 51))
            if (t.kittyPublic) require((t.kitty.toSet() - t.playedCards.toSet()).all { it in inHands.toSet() })
            when (t.phase) {
                DoudizhuPhase.BIDDING -> {
                    require(t.landlord == -1 && !t.kittyPublic && t.active == -1 && t.playedCards.isEmpty())
                    require(t.hands.all { it.size == 17 } && t.lead == null && t.leadSeat == -1)
                    require(if (t.grab) t.bidTurn <= 3 && (t.bidTurn < 3 || (t.caller in 0..2 && t.grabs > 0)) else t.bidTurn <= 2)
                }
                DoudizhuPhase.PLAYING, DoudizhuPhase.SETTLED -> {
                    require(t.landlord in 0..2 && t.kittyPublic)
                    require(t.hands.all { it.isNotEmpty() || t.phase == DoudizhuPhase.SETTLED })
                    if (t.phase == DoudizhuPhase.PLAYING) {
                        require(t.active in 0..2)
                        require((t.lead == null) == (t.leadSeat == -1))
                        t.lead?.let { l -> require(t.lastPlays[t.leadSeat] == l.cards) }
                    } else {
                        require(t.active == -1 && t.hands.count { it.isEmpty() } == 1 && t.lastResults.size == 3)
                    }
                }
            }
            t
        }.getOrNull()
    }
}
