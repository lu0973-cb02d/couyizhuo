package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.Suit
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.random.Random

/**
 * 德州扑克电脑决策。只使用该座位的 [HoldemView]（自己的底牌、公共牌、公开的下注与筹码信息），
 * 不接触他人底牌或牌堆。返回的动作一定取自 [HoldemView.actions]，加注额一定落在 minRaiseTo..maxRaiseTo 内。
 *
 * 等级 0 入门：宽松跟注，偶尔随机加注；
 * 等级 1 标准：翻前按起手牌强度分档，翻后按成牌/听牌强度与底池赔率决定过/跟/下注/加注/弃；
 * 等级 2 进阶：再加入位置、对手数、短码推或弃、适度诈唬与按牌力调整的下注大小。
 */
object HoldemComputer {

    fun decide(view: HoldemView, level: Int, random: Random): HoldemMove? {
        val actions = view.actions
        if (actions.isEmpty() || view.viewer !in view.seats.indices) return null
        if (HoldemMove.Next in actions) return HoldemMove.Next
        val me = view.seats[view.viewer]
        val hole = me.cards ?: return passive(actions)
        val c = Ctx(view, me, hole)
        val choice = when {
            level <= 0 -> level0(c, random)
            view.board.isEmpty() -> preflop(c, random, advanced = level >= 2)
            else -> postflop(c, random, advanced = level >= 2)
        }
        return normalize(choice, c)
    }

    // ------------------------------------------------------------ context

    private class Ctx(val view: HoldemView, val me: HoldemSeatView, val hole: List<Card>) {
        val toCall = view.toCall
        val stack = me.stack
        val bb = view.bigBlind
        val pot = view.pots.sumOf { it.amount }
        val curBet = me.streetBet + toCall
        val minTo = view.minRaiseTo
        val maxTo = view.maxRaiseTo
        val canRaise = view.actions.any { it is HoldemMove.Raise } && maxTo >= minTo && maxTo > 0
        val alive = view.seats.filter { it.inHand && !it.folded }
        val opps = (alive.size - 1).coerceAtLeast(1)

        /** 0 = 翻牌后最先行动，1 = 最后行动（按钮位）。 */
        val pos: Double = run {
            val n = view.seats.size
            val order = alive.sortedBy { (it.seat - view.dealer - 1 + n) % n }
            if (order.size <= 1) 1.0 else order.indexOfFirst { it.seat == me.seat }.toDouble() / (order.size - 1)
        }
    }

    private fun passive(actions: List<HoldemMove>): HoldemMove = when {
        HoldemMove.Check in actions -> HoldemMove.Check
        HoldemMove.Call in actions -> HoldemMove.Call
        HoldemMove.Fold in actions -> HoldemMove.Fold
        else -> actions.first()
    }

    /** 把意图落到合法动作上。 */
    private fun normalize(m: HoldemMove, c: Ctx): HoldemMove {
        val actions = c.view.actions
        return when (m) {
            is HoldemMove.Raise ->
                if (c.canRaise) HoldemMove.Raise(m.to.coerceIn(c.minTo, c.maxTo))
                else callOrCheck(actions)
            HoldemMove.AllIn -> when {
                HoldemMove.AllIn in actions -> m
                c.canRaise -> HoldemMove.Raise(c.maxTo)
                else -> callOrCheck(actions)
            }
            HoldemMove.Call -> when {
                HoldemMove.Check in actions -> HoldemMove.Check
                HoldemMove.Call in actions -> m
                HoldemMove.AllIn in actions -> HoldemMove.AllIn
                else -> passive(actions)
            }
            HoldemMove.Fold -> if (HoldemMove.Check in actions) HoldemMove.Check else if (m in actions) m else passive(actions)
            else -> if (m in actions) m else passive(actions)
        }
    }

    private fun callOrCheck(actions: List<HoldemMove>): HoldemMove = when {
        HoldemMove.Check in actions -> HoldemMove.Check
        HoldemMove.Call in actions -> HoldemMove.Call
        HoldemMove.AllIn in actions -> HoldemMove.AllIn
        else -> passive(actions)
    }

    private fun raiseTo(amount: Double): HoldemMove = HoldemMove.Raise(amount.toInt().coerceAtLeast(1))

    /** 按底池的 [fraction] 倍加注（含跟注后的底池）。 */
    private fun sized(c: Ctx, fraction: Double): HoldemMove =
        raiseTo(c.curBet + fraction * (c.pot + c.toCall))

    // ------------------------------------------------------------ level 0

    private fun level0(c: Ctx, random: Random): HoldemMove {
        fun smallRaise(): HoldemMove {
            if (!c.canRaise) return HoldemMove.Call
            return HoldemMove.Raise(c.minTo + random.nextInt((c.maxTo - c.minTo) / 8 + 1))
        }
        if (c.toCall == 0) return if (random.nextInt(100) < 12) smallRaise() else HoldemMove.Check
        val frac = c.toCall.toDouble() / maxOf(1, c.stack)
        val callPercent = if (frac <= 0.25) 85 else if (frac <= 0.6) 55 else 30
        if (random.nextInt(100) >= callPercent) return HoldemMove.Fold
        return if (random.nextInt(100) < 7) smallRaise() else HoldemMove.Call
    }

    // ------------------------------------------------------------ preflop

    /** Chen 公式起手牌分（AA = 20）。 */
    internal fun chenScore(a: Card, b: Card): Double {
        val hi = maxOf(a.rank, b.rank)
        val lo = minOf(a.rank, b.rank)
        fun pts(r: Int) = when (r) { 14 -> 10.0; 13 -> 8.0; 12 -> 7.0; 11 -> 6.0; 10 -> 5.0; else -> r / 2.0 }
        var s = pts(hi)
        if (hi == lo) {
            s = maxOf(5.0, s * 2)
        } else {
            if (a.suit == b.suit) s += 2
            val gap = hi - lo - 1
            s -= when (gap) { 0 -> 0.0; 1 -> 1.0; 2 -> 2.0; 3 -> 4.0; else -> 5.0 }
            if (gap <= 1 && hi < 12) s += 1
        }
        return ceil(s)
    }

    private fun preflop(c: Ctx, random: Random, advanced: Boolean): HoldemMove {
        val chen = chenScore(c.hole[0], c.hole[1])
        var eff = chen
        if (advanced) eff += (c.pos - 0.5) * 3 + (4 - c.opps).coerceIn(-3, 3) * 0.4
        val total = c.stack + c.me.streetBet
        val bbs = total.toDouble() / c.bb
        val facingRaise = c.toCall > c.bb
        val size = if (advanced) 2.5 + random.nextInt(11) / 10.0 else 3.0

        if (advanced && bbs <= 12) {
            return if (eff >= (if (bbs < 6) 5.0 else 6.5)) HoldemMove.AllIn
            else if (c.toCall == 0) HoldemMove.Check else HoldemMove.Fold
        }
        if (advanced && !facingRaise && c.pos >= 0.8 && eff >= 4 && chen < 8 && random.nextInt(100) < 70)
            return raiseTo(size * c.bb)
        if (advanced && facingRaise && eff in 5.0..8.0 && random.nextInt(100) < 6) return raiseTo(3.0 * c.curBet)
        return when {
            eff >= 10 -> when {
                facingRaise && c.curBet >= total * 0.25 ->
                    if (eff >= 12) HoldemMove.AllIn else HoldemMove.Call
                facingRaise -> raiseTo(3.0 * c.curBet)
                else -> raiseTo(size * c.bb)
            }
            eff >= 8 -> when {
                !facingRaise -> raiseTo(size * c.bb)
                c.toCall <= c.stack * 0.2 -> HoldemMove.Call
                else -> HoldemMove.Fold
            }
            eff >= 6 ->
                if (c.toCall == 0) HoldemMove.Check
                else if (c.toCall <= 3 * c.bb && c.toCall <= c.stack * 0.1) HoldemMove.Call else HoldemMove.Fold
            eff >= 4 ->
                if (c.toCall == 0) HoldemMove.Check
                else if (c.toCall <= c.bb && c.toCall <= c.stack * 0.05) HoldemMove.Call else HoldemMove.Fold
            else -> if (c.toCall == 0) HoldemMove.Check else HoldemMove.Fold
        }
    }

    // ------------------------------------------------------------ postflop

    internal class Strength(val made: Double, val draw: Double) {
        /** 对随机牌的大致胜率（听牌按补牌概率估算）。 */
        val equity: Double get() = maxOf(made, if (draw > 0) draw + 0.08 else 0.0).coerceAtMost(1.0)
        val drawing: Boolean get() = draw > 0 && draw + 0.08 > made
    }

    private fun hasStraight(ranks: Set<Int>): Boolean {
        val s = if (14 in ranks) ranks + 1 else ranks
        return (1..10).any { lo -> (lo until lo + 5).all { it in s } }
    }

    internal fun strength(hole: List<Card>, board: List<Card>): Strength {
        val all = hole + board
        val v = HoldemHands.best(all)
        val boardMax = board.maxOf { it.rank }
        val holeMax = hole.maxOf { it.rank }
        val pocket = hole[0].rank == hole[1].rank
        val boardRanks = board.map { it.rank }.distinct().sortedDescending()
        val used = hole.any { it in v.cards }
        val made = when (v.category) {
            HoldemCategory.HIGH_CARD -> 0.10 + holeMax / 14.0 * 0.18
            HoldemCategory.PAIR -> {
                val pr = v.ranks[0]
                when {
                    hole.none { it.rank == pr } -> 0.18 + holeMax / 14.0 * 0.10
                    pocket -> if (pr > boardMax) 0.80 else if (pr > (boardRanks.getOrNull(1) ?: 0)) 0.50 else 0.42
                    pr == boardMax -> 0.62 + if (hole.first { it.rank != pr }.rank >= 10) 0.06 else 0.0
                    pr == boardRanks.getOrNull(1) -> 0.48
                    else -> 0.36
                }
            }
            HoldemCategory.TWO_PAIR -> when (v.ranks.take(2).count { r -> hole.any { it.rank == r } }) {
                2 -> 0.85; 1 -> 0.62; else -> 0.30
            }
            HoldemCategory.TRIPS -> when (hole.count { it.rank == v.ranks[0] }) { 2 -> 0.92; 1 -> 0.86; else -> 0.38 }
            HoldemCategory.STRAIGHT -> if (used) 0.92 else 0.35
            HoldemCategory.FLUSH -> if (used) 0.94 else 0.40
            HoldemCategory.FULL_HOUSE -> if (hole.any { it.rank in v.ranks }) 0.97 else 0.50
            else -> if (used) 0.99 else 0.50
        }
        var outs = 0
        if (board.size < 5) {
            if (v.category < HoldemCategory.FLUSH) {
                for (suit in Suit.entries) {
                    if (all.count { it.suit == suit } == 4 && hole.any { it.suit == suit }) outs += 9
                }
            }
            if (v.category < HoldemCategory.STRAIGHT) {
                val ranks = all.map { it.rank }.toSet()
                val boardSet = board.map { it.rank }.toSet()
                var ranksOut = 0
                for (r in 2..14) {
                    if (r in ranks) continue
                    if (hasStraight(ranks + r) && !hasStraight(boardSet + r)) ranksOut++
                }
                outs += minOf(ranksOut, 2) * 4
            }
        }
        outs = outs.coerceAtMost(15)
        val draw = outs * (if (board.size == 3) 0.042 else 0.022)
        return Strength(made, draw)
    }

    private fun postflop(c: Ctx, random: Random, advanced: Boolean): HoldemMove {
        val st = strength(c.hole, c.view.board)
        val eq = st.equity.pow(1.0 + 0.2 * (c.opps - 1).coerceAtMost(4))
        val river = c.view.board.size == 5
        val potOdds = if (c.toCall == 0) 0.0 else c.toCall.toDouble() / (c.pot + c.toCall)
        if (!advanced) {
            return if (c.toCall == 0) {
                if (eq >= 0.62) sized(c, 0.6) else HoldemMove.Check
            } else when {
                eq >= 0.82 -> sized(c, 0.75)
                eq >= potOdds + 0.05 -> HoldemMove.Call
                else -> HoldemMove.Fold
            }
        }
        val late = c.pos >= 0.7
        val spr = c.stack.toDouble() / maxOf(1, c.pot)
        val roll = random.nextInt(100)
        if (c.toCall == 0) {
            return when {
                eq >= 0.8 -> if (roll < 10 && c.opps == 1 && !river) HoldemMove.Check
                else sized(c, if (spr < 2) 1.0 else 0.75 + random.nextInt(26) / 100.0)
                eq >= 0.6 -> if (roll < 80) sized(c, 0.5 + random.nextInt(17) / 100.0) else HoldemMove.Check
                st.drawing && !river -> if (roll < 45) sized(c, 0.55) else HoldemMove.Check
                c.opps <= 2 && late && eq < 0.35 && roll < (if (river) 15 else 20) -> sized(c, 0.5)
                else -> HoldemMove.Check
            }
        }
        return when {
            eq >= 0.85 -> if (spr <= 1.2) HoldemMove.AllIn else if (roll < 85) sized(c, 0.8) else HoldemMove.Call
            eq >= potOdds + (if (c.opps > 2) 0.08 else 0.03) ->
                if (eq >= 0.65 && late && roll < 15) sized(c, 0.7) else HoldemMove.Call
            late && !river && eq < 0.3 && c.toCall <= c.pot * 0.4 && roll < 5 -> raiseTo(c.curBet * 3.0)
            else -> HoldemMove.Fold
        }
    }
}
