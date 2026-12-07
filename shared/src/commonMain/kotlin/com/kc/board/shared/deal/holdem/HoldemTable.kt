package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.FoldReveal
import com.kc.board.shared.deal.HandResult
import com.kc.board.shared.deal.shuffledWith
import kotlin.random.Random

/**
 * 德州扑克牌桌（2–9 座，无限注 / 底池限注 / 固定限注）。完整状态只存在于运行牌桌的设备上；
 * 各座位通过 [view] 只能看到自己有权看到的牌。
 *
 * 发牌约定：每手按座位序号从小到大给每位入局者连发 2 张底牌，之后公共牌依次取牌堆顶（不烧牌）：
 * 翻牌 3 张、转牌 1 张、河牌 1 张。每手结算时就预先洗好下一手的牌并存入存档，因此存档恢复后继续对局是确定的。
 * 入局者不足 2 人时停在 SETTLED，[waiting] 为空；补充筹码（[adjustBalance]）后恢复。
 */
class HoldemTable private constructor(
    val rules: HoldemRules,
    override val seats: Int,
    private val random: Random,
    scriptedDeck: List<Card>?,
    start: Boolean,
) : DealSession {

    constructor(rules: HoldemRules, seats: Int, random: Random) : this(rules, seats, random, null, true)

    private var scripted = scriptedDeck != null
    private var deck: MutableList<Card> = ArrayList()
    private var board: MutableList<Card> = ArrayList()

    private val stacks = IntArray(seats) { rules.initialBalance }
    private val inHand = BooleanArray(seats)
    private val folded = BooleanArray(seats)
    private val allIn = BooleanArray(seats)
    private val ready = BooleanArray(seats)
    private val revealed = BooleanArray(seats)
    /** 本街还必须行动的座位。 */
    private val needs = BooleanArray(seats)
    /** 该座位是否可以（再）加注；不足额全下不会为已行动过的座位重新开放加注。 */
    private val canRaise = BooleanArray(seats)
    private val streetBet = IntArray(seats)
    private val handBet = IntArray(seats)
    private val hole = Array<List<Card>>(seats) { emptyList() }
    private val lastAct = arrayOfNulls<String>(seats)

    private var rev = 0
    private var handNo = 0
    private var street = HoldemStreet.SETTLED
    private var dealer = -1
    private var sbSeat = -1
    private var bbSeat = -1
    private var active = -1
    private var curBet = 0
    private var lastRaise = 0
    private var raises = 0
    private var curSb = 0
    private var curBb = 0
    private var curAnte = 0
    private var results: List<String> = emptyList()
    private var lastResults: List<Int> = emptyList()
    private var settlement: HandResult? = null
    private val log = mutableListOf<String>()

    init {
        require(seats in 2..9)
        val first = blindsFor(1)
        curSb = first[0]; curBb = first[1]; curAnte = first[2]
        if (start) {
            deck = scriptedDeck?.toMutableList() ?: freshDeck()
            startHand()
        }
    }

    private fun freshDeck(): MutableList<Card> = Card.deck().shuffledWith(random).toMutableList()

    // ---------------------------------------------------------------- helpers

    private fun name(seat: Int) = "${seat + 1} 号位"
    private fun live(s: Int) = inHand[s] && !folded[s]
    private fun liveSeats() = (0 until seats).filter(::live)
    private fun cardText(c: Card) = "${c.label}${c.suit!!.symbol}"

    /** 第 [hand] 手的 [小盲, 大盲, 前注]。 */
    private fun blindsFor(hand: Int): IntArray {
        val level = if (rules.blindLevelHands > 0) minOf((hand - 1) / rules.blindLevelHands, 12) else 0
        val m = 1 shl level
        return intArrayOf(rules.smallBlind * m, rules.bigBlind * m, rules.ante * m)
    }

    private fun nextBigBlind() = blindsFor(handNo + 1)[1]
    private fun participants() = (0 until seats).filter { stacks[it] >= nextBigBlind() }

    private fun addLog(line: String) {
        log += line
        while (log.size > 12) log.removeAt(0)
    }

    private fun orderFromDealer(list: List<Int>): List<Int> =
        list.sortedBy { (it - dealer - 1 + seats * 2) % seats }

    private fun seatAfter(from: Int, pred: (Int) -> Boolean): Int {
        for (i in 1..seats) {
            val s = (from + i) % seats
            if (pred(s)) return s
        }
        return -1
    }

    private fun put(seat: Int, amount: Int): Int {
        val a = minOf(amount, stacks[seat]).coerceAtLeast(0)
        stacks[seat] -= a
        streetBet[seat] += a
        handBet[seat] += a
        if (stacks[seat] == 0) allIn[seat] = true
        return a
    }

    private fun potTotal() = handBet.sum()
    private fun toCallOf(seat: Int) = (curBet - streetBet[seat]).coerceAtLeast(0)
    private fun fixedBet() = if (street == HoldemStreet.TURN || street == HoldemStreet.RIVER) 2 * curBb else curBb

    // ---------------------------------------------------------------- hand flow

    private fun startHand(): Boolean {
        val b = blindsFor(handNo + 1)
        val ps = (0 until seats).filter { stacks[it] >= b[1] }
        if (ps.size < 2) return false
        if (deck.size < ps.size * 2 + 5) deck.addAll(freshDeck())
        handNo++
        curSb = b[0]; curBb = b[1]; curAnte = b[2]
        dealer = ps.firstOrNull { it > dealer } ?: ps[0]
        for (s in 0 until seats) {
            inHand[s] = false; folded[s] = false; allIn[s] = false; ready[s] = false; revealed[s] = false
            needs[s] = false; canRaise[s] = true; streetBet[s] = 0; handBet[s] = 0
            hole[s] = emptyList(); lastAct[s] = null
        }
        board = ArrayList()
        results = emptyList()
        lastResults = emptyList()
        for (s in ps) {
            inHand[s] = true
            hole[s] = List(2) { deck.removeAt(0) }
        }
        if (ps.size == 2) {
            sbSeat = dealer
            bbSeat = ps.first { it != dealer }
        } else {
            sbSeat = ps.firstOrNull { it > dealer } ?: ps[0]
            bbSeat = ps.firstOrNull { it > sbSeat } ?: ps[0]
        }
        addLog("第 $handNo 手开始：庄位 ${name(dealer)}，盲注 $curSb/$curBb" + if (curAnte > 0) "，前注 $curAnte" else "")
        if (curAnte > 0) for (s in ps) {
            put(s, curAnte)
            streetBet[s] = 0
        }
        val sbPaid = put(sbSeat, curSb)
        lastAct[sbSeat] = "小盲 $sbPaid"
        val bbPaid = put(bbSeat, curBb)
        lastAct[bbSeat] = "大盲 $bbPaid"
        addLog("${name(sbSeat)} 小盲 $sbPaid，${name(bbSeat)} 大盲 $bbPaid")
        curBet = ps.maxOf { streetBet[it] }
        lastRaise = curBb
        raises = 1
        street = HoldemStreet.PREFLOP
        for (s in ps) needs[s] = !allIn[s]
        active = -1
        advance(bbSeat)
        return true
    }

    private fun tryStartNext() {
        if (street != HoldemStreet.SETTLED) return
        val ps = participants()
        if (ps.size >= 2 && ps.all { ready[it] }) startHand()
    }

    /** 找下一位需要行动的座位；一街结束就发下一街，直到有人要行动或摊牌/赢下底池。 */
    private fun advance(fromSeat: Int) {
        var from = fromSeat
        while (true) {
            val alive = liveSeats()
            if (alive.size == 1) { finish(showdown = false); return }
            val canAct = alive.filter { !allIn[it] }
            if (canAct.size == 1 && toCallOf(canAct[0]) == 0) needs[canAct[0]] = false
            val next = seatAfter(from) { live(it) && !allIn[it] && needs[it] }
            if (next >= 0) { active = next; return }
            if (street == HoldemStreet.RIVER) { finish(showdown = true); return }
            nextStreet()
            from = dealer
        }
    }

    private fun nextStreet() {
        street = HoldemStreet.entries[street.ordinal + 1]
        val n = if (street == HoldemStreet.FLOP) 3 else 1
        val dealt = List(n) { deck.removeAt(0) }
        board.addAll(dealt)
        for (s in 0 until seats) { streetBet[s] = 0; lastAct[s] = null }
        curBet = 0
        lastRaise = curBb
        raises = 0
        for (s in 0 until seats) { needs[s] = live(s) && !allIn[s]; canRaise[s] = true }
        addLog("${street.title}：" + dealt.joinToString(" ") { cardText(it) })
    }

    /** 按整手投入额分层的底池（主池在前），含本街尚未完成的下注。 */
    private fun layers(): List<HoldemPot> {
        val contributors = (0 until seats).filter { handBet[it] > 0 }
        if (contributors.isEmpty()) return emptyList()
        val top = contributors.maxOf { handBet[it] }
        val levels = (contributors.filter { live(it) && allIn[it] }.map { handBet[it] } + top).distinct().sorted()
        var lo = 0
        val out = ArrayList<HoldemPot>()
        for (hi in levels) {
            if (hi <= lo) continue
            val amount = contributors.sumOf { (handBet[it] - lo).coerceIn(0, hi - lo) }
            val elig = (0 until seats).filter { live(it) && (!allIn[it] || handBet[it] >= hi) }
            if (out.isNotEmpty() && out.last().eligible == elig) {
                out[out.lastIndex] = HoldemPot(out.last().amount + amount, elig)
            } else out += HoldemPot(amount, elig)
            lo = hi
        }
        return out
    }

    private fun finish(showdown: Boolean) {
        val alive = liveSeats()
        val payouts = IntArray(seats)
        val lines = ArrayList<String>()
        val values = HashMap<Int, HoldemHandValue>()
        val winnersOfPot = ArrayList<List<Int>>()
        if (!showdown) {
            val w = alive[0]
            payouts[w] = potTotal()
            lines += "主池 ${payouts[w]}：${name(w)} 赢"
            winnersOfPot += listOf(w)
        } else {
            for (s in alive) { values[s] = HoldemHands.best(hole[s] + board); revealed[s] = true }
            layers().forEachIndexed { i, p ->
                val elig = p.eligible.ifEmpty { alive }
                val top = elig.map { values.getValue(it) }.reduce { a, b -> if (b > a) b else a }
                val winners = orderFromDealer(elig.filter { values.getValue(it).compareTo(top) == 0 })
                val share = p.amount / winners.size
                val rem = p.amount % winners.size
                winners.forEachIndexed { k, w -> payouts[w] += share + if (k == 0) rem else 0 }
                val title = if (i == 0) "主池 ${p.amount}" else "边池 $i ${p.amount}"
                val who = winners.sorted().joinToString("、") { name(it) }
                lines += "$title：$who ${top.name} " + if (winners.size > 1) "平分" else "赢"
                winnersOfPot += winners
            }
        }
        val deltas = IntArray(seats) { payouts[it] - handBet[it] }
        for (s in 0 until seats) stacks[s] += payouts[s]
        val gainers = (0 until seats).filter { deltas[it] > 0 }.sortedByDescending { deltas[it] }
        val summary = if (gainers.isNotEmpty()) {
            "第 $handNo 手：" + gainers.joinToString("；") { s ->
                val v = values[s]
                "${name(s)} ${if (v != null) v.name + " " else ""}赢得 ${deltas[s]}"
            }
        } else {
            val ws = winnersOfPot.firstOrNull().orEmpty()
            val v = ws.firstOrNull()?.let { values[it] }
            "第 $handNo 手：" + ws.sorted().joinToString("、") { name(it) } + " " +
                (if (v != null) v.name + " " else "") + "平分底池 ${deltas.indices.sumOf { handBet[it] }}"
        }
        results = lines
        lastResults = deltas.toList()
        settlement = HandResult(handNo, lastResults, summary)
        addLog(summary.substringAfter("：", summary))
        street = HoldemStreet.SETTLED
        active = -1
        for (s in 0 until seats) { ready[s] = false; needs[s] = false; streetBet[s] = 0 }
        if (!scripted) deck = freshDeck()
    }

    // ---------------------------------------------------------------- legality

    private fun othersCanRespond(seat: Int) = (0 until seats).any { it != seat && live(it) && !allIn[it] }

    private fun raiseAllowed(seat: Int) =
        canRaise[seat] && (rules.limit != BettingLimit.FIXED_LIMIT || raises < 4) && othersCanRespond(seat)

    private fun potMax(seat: Int) = curBet + potTotal() + toCallOf(seat)

    /** 当前座位可用的加注到（街总额）范围；不能加注则为 null。 */
    private fun raiseBounds(seat: Int): IntRange? {
        if (!raiseAllowed(seat)) return null
        val total = streetBet[seat] + stacks[seat]
        return when (rules.limit) {
            BettingLimit.FIXED_LIMIT -> (curBet + fixedBet()).let { if (total >= it) it..it else null }
            BettingLimit.NO_LIMIT -> (curBet + lastRaise).let { if (total >= it) it..total else null }
            BettingLimit.POT_LIMIT -> {
                val mn = curBet + lastRaise
                if (total >= mn) mn..minOf(total, maxOf(mn, potMax(seat))) else null
            }
        }
    }

    /** 全下时街总额不得超过的上限（不能加注时只能全下跟注）。 */
    private fun allowedMaxTo(seat: Int): Int {
        if (!raiseAllowed(seat)) return curBet
        val total = streetBet[seat] + stacks[seat]
        return when (rules.limit) {
            BettingLimit.NO_LIMIT -> total
            BettingLimit.POT_LIMIT -> maxOf(curBet + lastRaise, potMax(seat))
            BettingLimit.FIXED_LIMIT -> curBet + fixedBet()
        }
    }

    private fun legal(seat: Int): List<HoldemMove> {
        if (seat !in 0 until seats) return emptyList()
        if (street == HoldemStreet.SETTLED) {
            return if (stacks[seat] >= nextBigBlind() && !ready[seat] && participants().size >= 2)
                listOf(HoldemMove.Next) else emptyList()
        }
        if (seat != active) return emptyList()
        val out = mutableListOf<HoldemMove>()
        val need = toCallOf(seat)
        if (need > 0) out += HoldemMove.Fold
        if (need == 0) out += HoldemMove.Check else if (stacks[seat] >= need) out += HoldemMove.Call
        raiseBounds(seat)?.let { out += HoldemMove.Raise(it.first) }
        val total = streetBet[seat] + stacks[seat]
        if ((stacks[seat] > 0 || need > 0) && total <= allowedMaxTo(seat)) out += HoldemMove.AllIn
        return out
    }

    private fun raisedTo(seat: Int, to: Int) {
        val before = curBet
        put(seat, to - streetBet[seat])
        val total = streetBet[seat]
        val inc = total - before
        val full = inc >= if (rules.limit == BettingLimit.FIXED_LIMIT) fixedBet() else lastRaise
        lastAct[seat] = when {
            allIn[seat] -> "全下 $total"
            before == 0 -> "下注 $total"
            else -> "加注到 $total"
        }
        addLog("${name(seat)} ${lastAct[seat]}")
        curBet = total
        needs[seat] = false
        for (o in 0 until seats) {
            if (o == seat || !live(o) || allIn[o]) continue
            if (full) { needs[o] = true; canRaise[o] = true } else { if (!needs[o]) canRaise[o] = false; needs[o] = true }
        }
        if (full) { lastRaise = inc; raises++ }
    }

    override fun act(seat: Int, move: String): Boolean {
        if (seat !in 0 until seats) return false
        val m = HoldemMove.decode(move) ?: return false
        val legalNow = legal(seat)
        when (m) {
            is HoldemMove.Raise -> {
                if (legalNow.none { it is HoldemMove.Raise }) return false
                if (m.to !in raiseBounds(seat)!!) return false
            }
            else -> if (m !in legalNow) return false
        }
        when (m) {
            HoldemMove.Next -> {
                ready[seat] = true
                addLog("${name(seat)} 准备好了")
                tryStartNext()
            }
            HoldemMove.Fold -> {
                folded[seat] = true; needs[seat] = false
                lastAct[seat] = "弃牌"
                addLog("${name(seat)} 弃牌")
                advance(seat)
            }
            HoldemMove.Check -> {
                needs[seat] = false
                lastAct[seat] = "过牌"
                addLog("${name(seat)} 过牌")
                advance(seat)
            }
            HoldemMove.Call -> {
                val paid = put(seat, toCallOf(seat))
                needs[seat] = false
                lastAct[seat] = if (allIn[seat]) "全下 ${streetBet[seat]}" else "跟注 $paid"
                addLog("${name(seat)} ${lastAct[seat]}")
                advance(seat)
            }
            is HoldemMove.Raise -> {
                raisedTo(seat, m.to)
                advance(seat)
            }
            HoldemMove.AllIn -> {
                val total = streetBet[seat] + stacks[seat]
                if (total > curBet) raisedTo(seat, total) else {
                    put(seat, stacks[seat])
                    allIn[seat] = true
                    needs[seat] = false
                    lastAct[seat] = "全下 ${streetBet[seat]}"
                    addLog("${name(seat)} ${lastAct[seat]}")
                }
                advance(seat)
            }
        }
        rev++
        return true
    }

    override fun waiting(): Set<Int> = when (street) {
        HoldemStreet.SETTLED -> if (participants().size >= 2) participants().filter { !ready[it] }.toSet() else emptySet()
        else -> if (active >= 0) setOf(active) else emptySet()
    }

    override fun timeoutMove(seat: Int): String? {
        if (seat !in 0 until seats) return null
        val l = legal(seat)
        return when {
            l.isEmpty() -> null
            HoldemMove.Next in l -> HoldemMove.Next.encode()
            HoldemMove.Check in l -> HoldemMove.Check.encode()
            HoldemMove.Fold in l -> HoldemMove.Fold.encode()
            else -> null
        }
    }

    override fun computerMove(seat: Int, level: Int, random: Random): String? {
        if (seat !in 0 until seats) return null
        return HoldemComputer.decide(buildView(seat), level, random)?.encode()
    }

    override fun takeSettlement(): HandResult? = settlement.also { settlement = null }

    override fun adjustBalance(seat: Int, delta: Int): Boolean {
        if (seat !in 0 until seats) return false
        val next = stacks[seat].toLong() + delta
        if (next < 0 || next > Int.MAX_VALUE) return false
        if (delta == 0) return true
        stacks[seat] = next.toInt()
        if (street == HoldemStreet.SETTLED && stacks[seat] < nextBigBlind()) ready[seat] = false
        rev++
        tryStartNext()
        return true
    }

    override fun balance(seat: Int): Int = stacks[seat]

    override val betweenHands: Boolean get() = street == HoldemStreet.SETTLED

    override val revision: Int get() = rev

    // ---------------------------------------------------------------- view

    internal fun buildView(viewer: Int): HoldemView {
        val settled = street == HoldemStreet.SETTLED
        val nextBb = nextBigBlind()
        val seatViews = (0 until seats).map { s ->
            val foldShown = folded[s] && when (rules.foldReveal) {
                FoldReveal.NEVER -> false
                FoldReveal.AT_SETTLE -> settled
                FoldReveal.ON_FOLD -> true
            }
            // Once the hand is over every dealt-in hand is turned up (folded ones too) until the next hand.
            val visible = inHand[s] && hole[s].isNotEmpty() && (settled || viewer == s || revealed[s] || foldShown)
            HoldemSeatView(
                seat = s,
                stack = stacks[s],
                inHand = inHand[s],
                folded = folded[s],
                allIn = allIn[s],
                streetBet = streetBet[s],
                handBet = handBet[s],
                cards = if (visible) hole[s].toList() else null,
                handName = if (visible && board.size >= 3) HoldemHands.best(hole[s] + board).name else null,
                lastAction = lastAct[s],
                broke = stacks[s] < nextBb && (settled || !inHand[s]),
                ready = ready[s],
            )
        }
        val mine = viewer in 0 until seats && !settled && viewer == active
        val bounds = if (mine) raiseBounds(viewer) else null
        return HoldemView(
            rules = rules,
            viewer = viewer,
            revision = rev,
            hand = maxOf(handNo, 1),
            street = street,
            dealer = dealer.coerceAtLeast(0),
            smallBlindSeat = sbSeat.coerceAtLeast(0),
            bigBlindSeat = bbSeat.coerceAtLeast(0),
            smallBlind = curSb,
            bigBlind = curBb,
            board = board.toList(),
            seats = seatViews,
            active = if (settled) -1 else active,
            pots = layers(),
            toCall = if (mine) minOf(toCallOf(viewer), stacks[viewer]) else 0,
            minRaiseTo = bounds?.first ?: 0,
            maxRaiseTo = bounds?.last ?: 0,
            actions = legal(viewer),
            log = log.toList(),
            results = if (settled) results else emptyList(),
            lastResults = if (settled) lastResults else emptyList(),
        )
    }

    override fun view(viewer: Int): String = buildView(viewer).encode()

    // ---------------------------------------------------------------- save / restore

    override fun encode(): String {
        val w = DealText.Writer().raw("HET1").text(rules.encode()).int(seats).int(rev).int(handNo)
            .int(street.ordinal).int(dealer).int(sbSeat).int(bbSeat).int(active)
            .int(curBet).int(lastRaise).int(raises).int(curSb).int(curBb).int(curAnte).bool(scripted)
            .cards(deck).cards(board).ints(stacks.toList()).ints(lastResults)
            .text(results.joinToString("\n")).text(log.joinToString("\n"))
        val s = settlement
        w.bool(s != null).int(s?.hand ?: 0).ints(s?.deltas ?: emptyList()).text(s?.summary ?: "")
        for (i in 0 until seats) {
            w.bool(inHand[i]).bool(folded[i]).bool(allIn[i]).bool(ready[i]).bool(revealed[i])
                .bool(needs[i]).bool(canRaise[i]).int(streetBet[i]).int(handBet[i]).cards(hole[i])
                .bool(lastAct[i] != null).text(lastAct[i] ?: "")
        }
        return w.toString()
    }

    companion object {
        /** 指定牌序的牌桌（每手先按座位序给入局者各发 2 张，再依次取公共牌，不烧牌；用完自动补整副新牌）；用于测试与回放。 */
        fun withDeck(rules: HoldemRules, seats: Int, deck: List<Card>): HoldemTable =
            HoldemTable(rules, seats, Random(20240601), deck, true)

        fun decode(text: String, random: Random): HoldemTable? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "HET1")
            val rules = requireNotNull(HoldemRules.decode(r.text()))
            val seats = r.int(2..9)
            val t = HoldemTable(rules, seats, random, null, false)
            t.rev = r.int(0..Int.MAX_VALUE)
            t.handNo = r.int(0..Int.MAX_VALUE)
            t.street = HoldemStreet.entries[r.int(0..HoldemStreet.entries.lastIndex)]
            t.dealer = r.int(-1..seats - 1)
            t.sbSeat = r.int(-1..seats - 1)
            t.bbSeat = r.int(-1..seats - 1)
            t.active = r.int(-1..seats - 1)
            t.curBet = r.int(0..Int.MAX_VALUE)
            t.lastRaise = r.int(0..Int.MAX_VALUE)
            t.raises = r.int(0..Int.MAX_VALUE)
            t.curSb = r.int(1..Int.MAX_VALUE)
            t.curBb = r.int(1..Int.MAX_VALUE)
            t.curAnte = r.int(0..Int.MAX_VALUE)
            t.scripted = r.bool()
            t.deck = ArrayList(r.cards())
            t.board = ArrayList(r.cards())
            val bal = r.ints()
            require(bal.size == seats && bal.all { it >= 0 })
            bal.forEachIndexed { i, b -> t.stacks[i] = b }
            t.lastResults = r.ints()
            val resText = r.text()
            t.results = if (resText.isEmpty()) emptyList() else resText.split("\n")
            val logText = r.text()
            if (logText.isNotEmpty()) t.log += logText.split("\n")
            require(t.log.size <= 12)
            val has = r.bool()
            val sHand = r.int(0..Int.MAX_VALUE)
            val sDeltas = r.ints()
            val sSummary = r.text()
            if (has) {
                require(sDeltas.size == seats && sDeltas.sum() == 0)
                t.settlement = HandResult(sHand, sDeltas, sSummary)
            }
            for (i in 0 until seats) {
                t.inHand[i] = r.bool(); t.folded[i] = r.bool(); t.allIn[i] = r.bool(); t.ready[i] = r.bool()
                t.revealed[i] = r.bool(); t.needs[i] = r.bool(); t.canRaise[i] = r.bool()
                t.streetBet[i] = r.int(0..Int.MAX_VALUE)
                t.handBet[i] = r.int(0..Int.MAX_VALUE)
                t.hole[i] = r.cards()
                val has2 = r.bool()
                val act = r.text()
                t.lastAct[i] = if (has2) act else null
                require(has2 || act.isEmpty())
                require(t.hole[i].size == if (t.inHand[i]) 2 else 0)
                require(t.inHand[i] || (!t.folded[i] && !t.allIn[i] && !t.revealed[i] && !t.needs[i] &&
                    t.streetBet[i] == 0 && t.handBet[i] == 0))
                require(t.streetBet[i] <= t.handBet[i])
            }
            r.end()
            val expect = t.blindsFor(maxOf(t.handNo, 1))
            require(t.curSb == expect[0] && t.curBb == expect[1] && t.curAnte == expect[2])
            require(t.lastResults.isEmpty() || (t.lastResults.size == seats && t.lastResults.sum() == 0))
            if (!t.scripted && t.street != HoldemStreet.SETTLED) {
                val all = t.deck + t.board + t.hole.flatMap { it }
                require(all.toSet().size == all.size)
            }
            when (t.street) {
                HoldemStreet.SETTLED -> {
                    require(t.active == -1 && t.needs.none { it })
                    require(t.board.size <= 5)
                }
                else -> {
                    require(t.handNo >= 1 && t.dealer >= 0 && t.inHand[t.dealer])
                    require(t.sbSeat >= 0 && t.inHand[t.sbSeat] && t.bbSeat >= 0 && t.inHand[t.bbSeat])
                    require(t.board.size == when (t.street) {
                        HoldemStreet.PREFLOP -> 0; HoldemStreet.FLOP -> 3; HoldemStreet.TURN -> 4; else -> 5
                    })
                    require(t.liveSeats().size >= 2)
                    require(t.active >= 0 && t.live(t.active) && !t.allIn[t.active] && t.needs[t.active])
                    require(t.curBet == t.streetBet.max() && t.lastRaise >= 1)
                    require(t.lastResults.isEmpty() && t.results.isEmpty())
                    require((0 until seats).all { !t.needs[it] || (t.live(it) && !t.allIn[it]) })
                    require((0 until seats).all { !t.revealed[it] })
                }
            }
            t
        }.getOrNull()
    }
}
