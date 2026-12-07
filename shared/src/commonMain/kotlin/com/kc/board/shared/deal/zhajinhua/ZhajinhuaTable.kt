package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.FoldReveal
import com.kc.board.shared.deal.HandResult
import com.kc.board.shared.deal.shuffledWith
import kotlin.random.Random

/**
 * 炸金花牌桌（2–6 座）。完整状态只存在于运行牌桌的设备上；各座位通过 [view] 只能看到自己有权看到的牌。
 *
 * 一手牌：入底注 → 若干轮下注（每轮每个仍在局的座位各行动一次）→ 只剩一人，或达到最大轮数强制开牌 →
 * SETTLED（等待所有未破产座位提交 Next）→ 自动开下一手。
 * 每手结算时就预先洗好下一手的牌并存入存档，因此存档恢复后继续对局是确定的。
 * 参与人数不足 2 时停在 SETTLED，`waiting()` 为空；补充筹码（[adjustBalance]）后恢复。
 */
class ZhajinhuaTable private constructor(
    val rules: ZhajinhuaRules,
    override val seats: Int,
    private val random: Random,
    scriptedDeck: List<Card>?,
    start: Boolean,
) : DealSession {

    constructor(rules: ZhajinhuaRules, seats: Int, random: Random) : this(rules, seats, random, null, true)

    private val scripted = scriptedDeck != null
    private var deck: MutableList<Card> = ArrayList()

    private val balances = IntArray(seats) { rules.initialBalance }
    private val inHand = BooleanArray(seats)
    private val folded = BooleanArray(seats)
    private val lost = BooleanArray(seats)
    private val seen = BooleanArray(seats)
    private val ready = BooleanArray(seats)
    private val revealed = BooleanArray(seats)
    private val stake = IntArray(seats)
    private val hole = Array<List<Card>>(seats) { emptyList() }

    /** 每个座位的牌对哪些座位可见（比牌产生），位掩码。 */
    private val shown = IntArray(seats)

    private var rev = 0
    private var handNo = 0
    private var phase = ZhajinhuaPhase.SETTLED
    private var dealer = -1
    private var active = -1
    private var round = 1
    private var unit = rules.ante
    private var pot = 0
    private var winner = -1
    private var pending = mutableListOf<Int>()
    private var lastResults: List<Int> = emptyList()
    private var settlement: HandResult? = null
    private val log = mutableListOf<String>()

    init {
        require(seats in 2..6)
        if (start) {
            deck = scriptedDeck?.toMutableList() ?: freshDeck()
            startHand()
        }
    }

    private fun freshDeck(): MutableList<Card> = Card.deck().shuffledWith(random).toMutableList()

    // ---------------------------------------------------------------- helpers

    private fun name(seat: Int) = "${seat + 1} 号位"
    private fun live(s: Int) = inHand[s] && !folded[s] && !lost[s]
    private fun liveSeats() = (0 until seats).filter(::live)
    private fun participants() = (0 until seats).filter { balances[it] >= rules.ante }
    private fun cost(seat: Int, u: Int) = if (seen[seat]) 2 * u else u
    private fun callCost(seat: Int) = cost(seat, unit)

    private fun addLog(line: String) {
        log += line
        while (log.size > 12) log.removeAt(0)
    }

    private fun orderFromDealer(seatsList: List<Int>): List<Int> =
        seatsList.sortedBy { (it - dealer - 1 + seats * 2) % seats }

    private fun buildPending() = orderFromDealer(liveSeats()).toMutableList()

    private fun pay(seat: Int, amount: Int) {
        balances[seat] -= amount
        stake[seat] += amount
        pot += amount
    }

    // ---------------------------------------------------------------- hand flow

    private fun startHand(): Boolean {
        val ps = participants()
        if (ps.size < 2) return false
        if (deck.size < ps.size * 3) deck.addAll(freshDeck())
        handNo++
        dealer = ps.firstOrNull { it > dealer } ?: ps[0]
        for (s in 0 until seats) {
            inHand[s] = false; folded[s] = false; lost[s] = false; seen[s] = false
            ready[s] = false; revealed[s] = false; stake[s] = 0; hole[s] = emptyList(); shown[s] = 0
        }
        pot = 0
        unit = rules.ante
        round = 1
        winner = -1
        lastResults = emptyList()
        for (s in ps) {
            inHand[s] = true
            pay(s, rules.ante)
            hole[s] = List(3) { deck.removeAt(0) }
        }
        pending = buildPending()
        active = pending[0]
        phase = ZhajinhuaPhase.BETTING
        addLog("第 $handNo 手开始：庄位 ${name(dealer)}，底注 ${rules.ante}，${ps.size} 人入局")
        return true
    }

    private fun tryStartNext() {
        if (phase != ZhajinhuaPhase.SETTLED) return
        val ps = participants()
        if (ps.size >= 2 && ps.all { ready[it] }) startHand()
    }

    private fun endTurn(seat: Int) {
        pending.remove(seat)
        pending.removeAll { !live(it) }
        val alive = liveSeats()
        if (alive.size == 1) {
            settle(alive, showdown = false)
            return
        }
        if (pending.isEmpty()) {
            if (round >= rules.maxRounds) {
                showdown()
                return
            }
            round++
            pending = buildPending()
            addLog("进入第 $round 轮")
        }
        active = pending[0]
    }

    private fun showdown() {
        val alive = liveSeats()
        var champ = alive[0]
        for (s in alive.drop(1)) if (ZhajinhuaHands.compare(hole[s], hole[champ], rules) > 0) champ = s
        val winners = alive.filter { ZhajinhuaHands.compare(hole[it], hole[champ], rules) == 0 }
        for (s in alive) revealed[s] = true
        addLog("达到 ${rules.maxRounds} 轮，强制开牌")
        settle(winners, showdown = true)
    }

    private fun settle(winnersUnordered: List<Int>, showdown: Boolean) {
        val winners = orderFromDealer(winnersUnordered)
        val share = pot / winners.size
        val rem = pot % winners.size
        val deltas = IntArray(seats) { -stake[it] }
        winners.forEachIndexed { i, w ->
            val g = share + if (i == 0) rem else 0
            balances[w] += g
            deltas[w] += g
        }
        winner = winners[0]
        lastResults = deltas.toList()
        val who = winners.joinToString("、") { name(it) }
        val summary = when {
            winners.size > 1 ->
                "第 $handNo 手：$who ${ZhajinhuaHands.category(hole[winners[0]], rules).title} 平分底池 $pot"
            showdown ->
                "第 $handNo 手：$who ${ZhajinhuaHands.category(hole[winners[0]], rules).title} 赢得底池 $pot"
            else -> "第 $handNo 手：$who 其余玩家出局，赢得底池 $pot"
        }
        settlement = HandResult(handNo, lastResults, summary)
        addLog(summary.substringAfter("：", summary))
        phase = ZhajinhuaPhase.SETTLED
        active = -1
        pending = mutableListOf()
        for (s in 0 until seats) ready[s] = false
        if (!scripted) deck = freshDeck()
    }

    // ---------------------------------------------------------------- legality

    private fun compareTargets(seat: Int) = liveSeats().filter { it != seat }

    private fun legal(seat: Int): List<ZhajinhuaMove> {
        if (seat !in 0 until seats) return emptyList()
        if (phase == ZhajinhuaPhase.SETTLED) {
            return if (balances[seat] >= rules.ante && !ready[seat] && participants().size >= 2)
                listOf(ZhajinhuaMove.Next) else emptyList()
        }
        if (seat != active) return emptyList()
        val out = mutableListOf<ZhajinhuaMove>()
        if (!seen[seat] && round > rules.blindRounds) out += ZhajinhuaMove.Look
        val cost = callCost(seat)
        if (balances[seat] >= cost) {
            out += ZhajinhuaMove.Call
            for (u in rules.raiseSteps(unit)) if (cost(seat, u) <= balances[seat]) out += ZhajinhuaMove.Raise(u)
            if (round >= rules.compareFromRound) for (t in compareTargets(seat)) out += ZhajinhuaMove.Compare(t)
        } else {
            for (t in compareTargets(seat)) out += ZhajinhuaMove.Compare(t)
        }
        out += ZhajinhuaMove.Fold
        return out
    }

    override fun act(seat: Int, move: String): Boolean {
        if (seat !in 0 until seats) return false
        val m = ZhajinhuaMove.decode(move) ?: return false
        if (m !in legal(seat)) return false
        when (m) {
            ZhajinhuaMove.Look -> {
                seen[seat] = true
                addLog("${name(seat)} 看牌")
            }
            ZhajinhuaMove.Call -> {
                val c = callCost(seat)
                pay(seat, c)
                addLog("${name(seat)} 跟注 $c")
                endTurn(seat)
            }
            is ZhajinhuaMove.Raise -> {
                val c = cost(seat, m.unit)
                pay(seat, c)
                unit = m.unit
                addLog("${name(seat)} 加注到 ${m.unit}（付 $c）")
                endTurn(seat)
            }
            ZhajinhuaMove.Fold -> {
                folded[seat] = true
                addLog("${name(seat)} 弃牌")
                endTurn(seat)
            }
            is ZhajinhuaMove.Compare -> {
                val target = m.target
                val c = callCost(seat)
                val allIn = balances[seat] < c
                val paid = if (allIn) balances[seat] else c
                pay(seat, paid)
                val win = ZhajinhuaHands.compare(hole[seat], hole[target], rules) > 0
                val loser = if (win) target else seat
                lost[loser] = true
                shown[seat] = shown[seat] or (1 shl target)
                shown[target] = shown[target] or (1 shl seat)
                addLog("${name(seat)} ${if (allIn) "全押 $paid " else "付 $paid "}与 ${name(target)} 比牌，${name(loser)} 输")
                endTurn(seat)
            }
            ZhajinhuaMove.Next -> {
                ready[seat] = true
                addLog("${name(seat)} 准备好了")
                tryStartNext()
            }
        }
        rev++
        return true
    }

    override fun waiting(): Set<Int> = when (phase) {
        ZhajinhuaPhase.BETTING -> setOf(active)
        ZhajinhuaPhase.SETTLED ->
            if (participants().size >= 2) participants().filter { !ready[it] }.toSet() else emptySet()
    }

    override fun timeoutMove(seat: Int): String? {
        if (seat !in 0 until seats) return null
        return when (phase) {
            ZhajinhuaPhase.BETTING -> if (seat == active) ZhajinhuaMove.Fold.encode() else null
            ZhajinhuaPhase.SETTLED -> if (ZhajinhuaMove.Next in legal(seat)) ZhajinhuaMove.Next.encode() else null
        }
    }

    override fun computerMove(seat: Int, level: Int, random: Random): String? {
        if (seat !in 0 until seats) return null
        return ZhajinhuaComputer.decide(buildView(seat), level, random)?.encode()
    }

    override fun takeSettlement(): HandResult? = settlement.also { settlement = null }

    override fun adjustBalance(seat: Int, delta: Int): Boolean {
        if (seat !in 0 until seats) return false
        val next = balances[seat].toLong() + delta
        if (next < 0 || next > Int.MAX_VALUE) return false
        balances[seat] = next.toInt()
        if (balances[seat] < rules.ante) ready[seat] = false
        rev++
        tryStartNext()
        return true
    }

    override fun balance(seat: Int): Int = balances[seat]

    override val betweenHands: Boolean get() = phase == ZhajinhuaPhase.SETTLED

    override val revision: Int get() = rev

    // ---------------------------------------------------------------- view

    private fun foldShown(): Boolean = when (rules.foldReveal) {
        FoldReveal.NEVER -> false
        FoldReveal.AT_SETTLE -> phase == ZhajinhuaPhase.SETTLED
        FoldReveal.ON_FOLD -> true
    }

    internal fun buildView(viewer: Int): ZhajinhuaView {
        val seatViews = (0 until seats).map { s ->
            // Once the hand is over every dealt-in hand is turned up (folded ones too) until the next hand; mid-hand a
            // seat that is out of the hand may still see its own cards, and nobody else's.
            val visible = inHand[s] && hole[s].isNotEmpty() && (
                phase == ZhajinhuaPhase.SETTLED ||
                    revealed[s] || (folded[s] && foldShown()) ||
                    (viewer == s && (seen[s] || folded[s] || lost[s])) ||
                    (viewer in 0 until seats && ((shown[s] shr viewer) and 1) == 1)
                )
            ZhajinhuaSeatView(
                seat = s,
                balance = balances[s],
                inHand = inHand[s],
                folded = folded[s],
                lost = lost[s],
                seen = seen[s],
                stake = stake[s],
                cards = if (visible) hole[s].toList() else null,
                handName = if (visible) ZhajinhuaHands.category(hole[s], rules).title else null,
                broke = balances[s] < rules.ante,
                ready = ready[s],
            )
        }
        val betting = phase == ZhajinhuaPhase.BETTING
        return ZhajinhuaView(
            rules = rules,
            viewer = viewer,
            revision = rev,
            hand = maxOf(handNo, 1),
            phase = phase,
            dealer = dealer.coerceAtLeast(0),
            seats = seatViews,
            active = if (betting) active else -1,
            round = round,
            unit = unit,
            pot = pot,
            callCost = if (betting && viewer == active) callCost(viewer) else 0,
            actions = legal(viewer),
            log = log.toList(),
            winner = if (phase == ZhajinhuaPhase.SETTLED) winner else -1,
            lastResults = if (phase == ZhajinhuaPhase.SETTLED) lastResults else emptyList(),
        )
    }

    override fun view(viewer: Int): String = buildView(viewer).encode()

    // ---------------------------------------------------------------- save / restore

    override fun encode(): String {
        val w = DealText.Writer().raw("ZJT1").text(rules.encode()).int(seats).int(rev).int(handNo)
            .int(phase.ordinal).int(dealer).int(active).int(round).int(unit).int(pot).int(winner)
            .cards(deck).ints(balances.toList()).ints(pending).ints(lastResults)
            .text(log.joinToString("\n"))
        val s = settlement
        w.bool(s != null).int(s?.hand ?: 0).ints(s?.deltas ?: emptyList()).text(s?.summary ?: "")
        for (i in 0 until seats) {
            w.bool(inHand[i]).bool(folded[i]).bool(lost[i]).bool(seen[i]).bool(ready[i]).bool(revealed[i])
                .int(stake[i]).int(shown[i]).cards(hole[i])
        }
        return w.toString()
    }

    companion object {
        /** 指定牌序的牌桌（每手按座位顺序从牌头各发 3 张，用完自动补整副新牌）；用于测试与回放。 */
        fun withDeck(rules: ZhajinhuaRules, seats: Int, deck: List<Card>): ZhajinhuaTable =
            ZhajinhuaTable(rules, seats, Random(20240601), deck, true)

        fun decode(text: String, random: Random): ZhajinhuaTable? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "ZJT1")
            val rules = requireNotNull(ZhajinhuaRules.decode(r.text()))
            val seats = r.int(2..6)
            val t = ZhajinhuaTable(rules, seats, random, null, false)
            t.rev = r.int(0..Int.MAX_VALUE)
            t.handNo = r.int(0..Int.MAX_VALUE)
            t.phase = ZhajinhuaPhase.entries[r.int(0..ZhajinhuaPhase.entries.lastIndex)]
            t.dealer = r.int(-1..seats - 1)
            t.active = r.int(-1..seats - 1)
            t.round = r.int(1..rules.maxRounds)
            t.unit = r.int(rules.ante..rules.maxUnit)
            t.pot = r.int(0..Int.MAX_VALUE)
            t.winner = r.int(-1..seats - 1)
            t.deck = ArrayList(r.cards())
            val bal = r.ints()
            require(bal.size == seats && bal.all { it >= 0 })
            bal.forEachIndexed { i, b -> t.balances[i] = b }
            t.pending = r.ints().toMutableList()
            t.lastResults = r.ints()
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
                t.inHand[i] = r.bool(); t.folded[i] = r.bool(); t.lost[i] = r.bool(); t.seen[i] = r.bool()
                t.ready[i] = r.bool(); t.revealed[i] = r.bool()
                t.stake[i] = r.int(0..Int.MAX_VALUE)
                t.shown[i] = r.int(0..(1 shl seats) - 1)
                t.hole[i] = r.cards()
                require(t.hole[i].size == if (t.inHand[i]) 3 else 0)
                require(t.inHand[i] || (!t.folded[i] && !t.lost[i] && !t.seen[i] && !t.revealed[i] && t.stake[i] == 0))
            }
            r.end()
            require(t.lastResults.isEmpty() || (t.lastResults.size == seats && t.lastResults.sum() == 0))
            require(t.pot == t.stake.sum())
            require(t.pending.toSet().size == t.pending.size)
            when (t.phase) {
                ZhajinhuaPhase.BETTING -> {
                    require(t.handNo >= 1 && t.dealer >= 0 && t.inHand[t.dealer])
                    val alive = t.liveSeats()
                    require(alive.size >= 2)
                    require(t.pending.isNotEmpty() && t.pending.all { it in alive })
                    require(t.active == t.pending[0])
                    require(t.lastResults.isEmpty() && t.winner == -1)
                }
                ZhajinhuaPhase.SETTLED -> {
                    require(t.active == -1 && t.pending.isEmpty())
                    require(t.winner == -1 || t.lastResults.isNotEmpty())
                }
            }
            t
        }.getOrNull()
    }
}
