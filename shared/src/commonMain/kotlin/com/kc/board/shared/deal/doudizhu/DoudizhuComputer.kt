package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.doudizhu.DoudizhuPlayType.*
import kotlin.random.Random

/**
 * 手牌拆分：把手牌拆成尽量少的出牌组合（炸弹/王炸单独成手，三张和飞机尽量带上单牌或对子）。
 * 用以最低点优先的记忆化搜索求最少手数；搜索量超限时退回简单拆分。
 */
internal object DoudizhuPlanner {
    private class OutOfBudget : RuntimeException()

    private class Group(val kind: DoudizhuPlayType, val rank: Int, val len: Int, val cards: MutableList<Card>)

    private class Solver(val counts: IntArray) {
        val memo = HashMap<Int, Int>()
        val choice = HashMap<Int, Int>()
        var budget = 60_000

        fun key(): Int { var k = 0; for (r in 3..17) k = k * 4 + counts[r]; return k }
        fun lowest(): Int { for (r in 3..17) if (counts[r] > 0) return r; return -1 }

        fun apply(r: Int, code: Int, sign: Int) {
            val kind = code / 100
            val len = code % 100
            when (kind) {
                0 -> counts[r] -= sign * len
                1 -> for (i in 0 until len) counts[r + i] -= sign
                2 -> for (i in 0 until len) counts[r + i] -= 2 * sign
                else -> for (i in 0 until len) counts[r + i] -= 3 * sign
            }
        }

        fun run(r: Int, minCount: Int): Int {
            var l = 0
            while (r + l <= 14 && counts[r + l] >= minCount) l++
            return l
        }

        fun solve(): Int {
            val r = lowest()
            if (r < 0) return 0
            val k = key()
            memo[k]?.let { return it }
            if (--budget < 0) throw OutOfBudget()
            var best = Int.MAX_VALUE
            var bestCode = -1
            fun attempt(code: Int) {
                apply(r, code, 1)
                val cost = 1 + solve()
                apply(r, code, -1)
                if (cost < best) { best = cost; bestCode = code }
            }
            if (r <= 14) {
                for (l in run(r, 3) downTo 2) attempt(300 + l)
                for (l in run(r, 2) downTo 3) attempt(200 + l)
                for (l in run(r, 1) downTo 5) attempt(100 + l)
            }
            for (take in counts[r] downTo 1) attempt(take)
            memo[k] = best
            choice[k] = bestCode
            return best
        }
    }

    fun plan(cards: List<Card>): List<DoudizhuPlay> {
        val avail = Array(18) { r -> if (r < 3) mutableListOf() else DoudizhuPatterns.sortForDisplay(cards.filter { it.ddzRank() == r }).toMutableList() }
        val special = ArrayList<List<Card>>()
        if (avail[16].isNotEmpty() && avail[17].isNotEmpty()) {
            special += listOf(avail[16].removeAt(0), avail[17].removeAt(0))
        }
        for (r in 3..15) if (avail[r].size == 4) { special += avail[r].toList(); avail[r].clear() }

        val groups = ArrayList<Group>()
        val counts = IntArray(18) { avail[it].size }
        val solver = Solver(counts.copyOf())
        val solved = try { solver.solve(); true } catch (e: OutOfBudget) { false }
        if (solved) {
            val c = counts.copyOf()
            val s = Solver(c)
            while (true) {
                val r = s.lowest()
                if (r < 0) break
                val code = solver.choice[s.key()] ?: break
                val kind = code / 100
                val len = code % 100
                val g = Group(
                    when (kind) { 0 -> when (len) { 1 -> SINGLE; 2 -> PAIR; else -> TRIPLE }; 1 -> STRAIGHT; 2 -> PAIR_STRAIGHT; else -> PLANE },
                    if (kind == 0) r else r + len - 1, if (kind == 0) 1 else len, mutableListOf(),
                )
                val per = when (kind) { 0 -> len; 1 -> 1; 2 -> 2; else -> 3 }
                if (kind == 0) repeat(len) { g.cards += avail[r].removeAt(0) }
                else for (i in 0 until len) repeat(per) { g.cards += avail[r + i].removeAt(0) }
                s.apply(r, code, 1)
                groups += g
            }
        } else {
            for (r in 3..17) {
                while (avail[r].isNotEmpty()) {
                    val k = minOf(avail[r].size, 3)
                    val g = Group(when (k) { 1 -> SINGLE; 2 -> PAIR; else -> TRIPLE }, r, 1, mutableListOf())
                    repeat(k) { g.cards += avail[r].removeAt(0) }
                    groups += g
                }
            }
        }

        // 给三张和飞机配翅膀：优先单牌，其次对子；2 和王不做翅膀。
        val singles = groups.filter { it.kind == SINGLE && it.rank <= 14 }.sortedBy { it.rank }.toMutableList()
        val pairs = groups.filter { it.kind == PAIR && it.rank <= 14 }.sortedBy { it.rank }.toMutableList()
        val used = HashSet<Group>()
        val bodies = groups.filter { it.kind == PLANE }.sortedBy { it.rank } + groups.filter { it.kind == TRIPLE }.sortedBy { it.rank }
        for (b in bodies) {
            val need = if (b.kind == PLANE) b.len else 1
            val pool = when {
                singles.size >= need -> singles
                pairs.size >= need -> pairs
                else -> null
            } ?: continue
            repeat(need) {
                val w = pool.removeAt(0)
                b.cards += w.cards
                used += w
            }
        }
        val out = ArrayList<DoudizhuPlay>()
        for (g in groups) if (g !in used) {
            DoudizhuPatterns.classify(g.cards)?.let { out += it }
                ?: g.cards.forEach { c -> DoudizhuPatterns.classify(listOf(c))?.let { out += it } }
        }
        for (sp in special) DoudizhuPatterns.classify(sp)?.let { out += it }
        return out
    }
}

/**
 * 电脑玩家。只使用该座位的 [DoudizhuView]：自己的手牌、底牌、桌面和记牌信息，不看他人手牌或牌堆。
 *
 * 等级 0：入门，叫分凭感觉，出牌按“能压的最小一手”，常常乱拆牌，也会压队友。
 * 等级 1：标准，拆牌估算手数来叫分；队友出牌不压；对方报单/报双时顶大牌，首出避开对方能接的牌型；炸弹只在关键时刻用。
 * 等级 2：进阶，在标准上加入防春天、给队友送牌、按记牌器判断炸弹时机。
 */
object DoudizhuComputer {

    fun decide(view: DoudizhuView, level: Int, random: Random): DoudizhuMove? {
        val me = view.viewer
        if (me !in 0..2) return null
        val lv = level.coerceIn(0, 2)
        return when (view.phase) {
            DoudizhuPhase.BIDDING -> if (view.active == me) bid(view, lv, random) else null
            DoudizhuPhase.PLAYING -> if (view.active == me) play(view, lv, random) else null
            DoudizhuPhase.SETTLED -> if (DoudizhuMove.Next in view.actions) DoudizhuMove.Next else null
        }
    }

    // ------------------------------------------------------------------ bidding

    /** 手牌强度：王、2、炸弹、A 的数量，等级 1+ 再按拆牌手数修正。 */
    internal fun strength(cards: List<Card>, level: Int): Double {
        val c = IntArray(18)
        for (x in cards) c[x.ddzRank()]++
        var s = 0.0
        s += when {
            c[16] > 0 && c[17] > 0 -> 7.0
            c[17] > 0 -> 3.5
            c[16] > 0 -> 2.5
            else -> 0.0
        }
        s += 2.0 * c[15]
        s += 1.0 * c[14]
        for (r in 3..15) if (c[r] == 4) s += 5.0
        if (level >= 1) s += (8 - DoudizhuPlanner.plan(cards).size) * 0.7
        return s
    }

    private fun bid(view: DoudizhuView, level: Int, random: Random): DoudizhuMove {
        val legal = view.actions.filterIsInstance<DoudizhuMove.Bid>().map { it.value }
        val raw = strength(view.myCards, level) + if (level == 0) random.nextDouble(-1.5, 1.5) else 0.0
        val (t1, t2, t3) = if (level == 0) Triple(5.5, 8.5, 11.5) else Triple(5.0, 8.0, 11.0)
        val choice: Int = if (view.rules.bidMode == BidMode.SCORE) {
            val want = when { raw >= t3 -> 3; raw >= t2 -> 2; raw >= t1 -> 1; else -> 0 }
            if (want > view.bid) want else 0
        } else {
            val anyCaller = view.seats.any { it.bid == 1 }
            val iCalled = view.seats[view.viewer].bid == 1
            val need = when { iCalled -> t2 + 0.5; anyCaller -> t2 - 0.5; else -> t1 }
            if (raw >= need) 1 else 0
        }
        return DoudizhuMove.Bid(if (choice in legal) choice else 0)
    }

    // ------------------------------------------------------------------ playing

    private fun isBombLike(p: DoudizhuPlay) = p.type == BOMB || p.type == ROCKET

    private fun play(view: DoudizhuView, level: Int, random: Random): DoudizhuMove? {
        val hand = view.myCards
        if (hand.isEmpty()) return null
        val lead = view.lead
        val whole = DoudizhuPatterns.classify(hand)
        if (whole != null && (lead == null || DoudizhuPatterns.beats(whole, lead))) return DoudizhuMove.Play(hand)
        return if (level == 0) naive(view, random) else smart(view, level, random)
    }

    private fun naive(view: DoudizhuView, random: Random): DoudizhuMove {
        val hand = view.myCards
        val lead = view.lead
        if (lead == null) {
            if (random.nextInt(10) < 7) return DoudizhuMove.Play(listOf(hand.minByOrNull { it.ddzRank() } ?: hand.last()))
            val opts = DoudizhuPatterns.rankedPlays(hand, null)
            return DoudizhuMove.Play((opts.getOrNull(random.nextInt(maxOf(1, opts.size))) ?: opts.first()).cards)
        }
        val opts = DoudizhuPatterns.beating(hand, lead)
        return if (opts.isEmpty()) DoudizhuMove.Pass else DoudizhuMove.Play(opts.first().cards)
    }

    private fun count(view: DoudizhuView, seat: Int): Int = view.seats[seat].cardCount

    private fun smart(view: DoudizhuView, level: Int, random: Random): DoudizhuMove {
        val me = view.viewer
        val hand = view.myCards
        val lead = view.lead
        val amLandlord = view.landlord == me
        val mate = if (amLandlord) -1 else (0..2).first { it != me && it != view.landlord }
        val opponents = (0..2).filter { it != me && it != mate }
        fun known(s: Int) = count(view, s).takeIf { it > 0 }
        val oneCardOpp = opponents.any { known(it) == 1 }
        val twoCardOpp = opponents.any { known(it) == 2 }
        val oppMin = opponents.mapNotNull { known(it) }.minOrNull() ?: 99
        // 春天风险：我是农民，农民都还没出过牌（余牌仍是 17 张）。
        val springRisk = level >= 2 && !amLandlord && (0..2).filter { it != view.landlord }.all { count(view, it) == 17 }

        if (lead == null) return DoudizhuMove.Play(chooseLead(view, level, mate, oneCardOpp, twoCardOpp))

        val ranked = DoudizhuPatterns.rankedPlays(hand, lead)
        if (ranked.isEmpty()) return DoudizhuMove.Pass
        if (view.leadSeat == mate) return DoudizhuMove.Pass
        val normal = ranked.filter { !isBombLike(it) }
        val bombsList = ranked.filter { isBombLike(it) }
        val leaderCount = known(view.leadSeat) ?: 99
        val urgent = oppMin <= 2 || leaderCount <= 3

        if (normal.isNotEmpty()) {
            if (lead.type == SINGLE && oneCardOpp) return DoudizhuMove.Play(normal.maxByOrNull { it.rank }!!.cards)
            if (lead.type == PAIR && (twoCardOpp || oneCardOpp)) return DoudizhuMove.Play(normal.maxByOrNull { it.rank }!!.cards)
            val cand = normal.first()
            val valuable = (cand.type == SINGLE || cand.type == PAIR) && cand.rank >= 15
            val cheapLead = lead.rank <= 10
            if (valuable && cheapLead && !urgent && !springRisk && hand.size > 6 && opponents.all { (known(it) ?: 99) > 5 })
                return DoudizhuMove.Pass
            return DoudizhuMove.Play(cand.cards)
        }

        // 只剩炸弹/王炸可压。
        val bomb = bombsList.first()
        val remaining = hand - bomb.cards.toSet()
        val handsAfter = DoudizhuPlanner.plan(remaining).size
        var use = urgent || handsAfter <= 2
        if (level >= 2) {
            val landlordCount = if (view.landlord >= 0) known(view.landlord) ?: 99 else 99
            if (springRisk && landlordCount <= 10) use = true
            // 对手手里可能还有更大的炸弹或王炸，且我并不紧迫时不贸然交出炸弹。
            val rocketThreat = view.unseen.size == 15 && view.unseen[13] > 0 && view.unseen[14] > 0
            if (rocketThreat && !urgent && handsAfter > 2 && !springRisk) use = false
        }
        return if (use) DoudizhuMove.Play(bomb.cards) else DoudizhuMove.Pass
    }

    private fun chooseLead(view: DoudizhuView, level: Int, mate: Int, oneCardOpp: Boolean, twoCardOpp: Boolean): List<Card> {
        val hand = view.myCards
        val plan = DoudizhuPlanner.plan(hand)
        val body = plan.filter { !isBombLike(it) }
        if (body.isEmpty()) {
            val bomb = plan.filter { isBombLike(it) }.minByOrNull { if (it.type == ROCKET) 99 else it.rank }
            return (bomb ?: plan.first()).cards
        }
        // 对方报单不出单张、报双不出对子；实在只能出时出最大的。
        val safe = body.filterNot { (oneCardOpp && it.type == SINGLE) || (twoCardOpp && it.type == PAIR) }
        if (safe.isEmpty()) return body.maxByOrNull { it.rank }!!.cards
        if (level >= 2 && mate >= 0) {
            val mateCount = count(view, mate)
            if (mateCount == 1 && !oneCardOpp) safe.filter { it.type == SINGLE }.minByOrNull { it.rank }?.let { return it.cards }
            if (mateCount == 2 && !twoCardOpp) safe.filter { it.type == PAIR }.minByOrNull { it.rank }?.let { return it.cards }
        }
        return safe.minByOrNull { it.rank - 0.8 * (it.cards.size - 1) }!!.cards
    }
}
