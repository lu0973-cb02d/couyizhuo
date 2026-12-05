package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card
import kotlin.math.pow
import kotlin.random.Random

/**
 * 炸金花电脑决策。只使用该座位的 [ZhajinhuaView]（自己的牌、公开的看牌/弃牌/筹码信息），不接触他人底牌或牌堆。
 * 等级 0：随机性大、常跟到底；1：按牌力与轮次决策；2：加入底池赔率、对手看牌情况与适度诈唬。
 * 返回的动作一定取自 [ZhajinhuaView.actions]。
 */
object ZhajinhuaComputer {

    fun decide(view: ZhajinhuaView, level: Int, random: Random): ZhajinhuaMove? {
        val actions = view.actions
        if (actions.isEmpty() || view.viewer !in view.seats.indices) return null
        if (ZhajinhuaMove.Next in actions) return ZhajinhuaMove.Next
        val choice = when {
            level <= 0 -> level0(view, random)
            level == 1 -> level1(view, random)
            else -> level2(view, random)
        }
        return choice.takeIf { it in actions }
            ?: actions.firstOrNull { it == ZhajinhuaMove.Call }
            ?: ZhajinhuaMove.Fold
    }

    // ------------------------------------------------------------ strength

    /** 本手牌在随机三张牌中大致的胜出比例（0..1）。 */
    fun strength(cards: List<Card>, rules: ZhajinhuaRules): Double {
        val key = ZhajinhuaHands.key(cards, rules)
        val cat = ZhajinhuaCategory.entries[key[0]]
        val lo: Double
        val hi: Double
        val within: Double
        when (cat) {
            ZhajinhuaCategory.HIGH -> {
                lo = 0.0; hi = 0.7439
                within = ((key[1] * 225 + key[2] * 15 + key[3] - 1172) / (3356.0 - 1172)).coerceIn(0.0, 1.0)
            }
            ZhajinhuaCategory.PAIR -> {
                lo = 0.7439; hi = 0.9133
                within = (((key[1] - 2) * 15 + key[2]) / (12.0 * 15 + 14)).coerceIn(0.0, 1.0)
            }
            ZhajinhuaCategory.STRAIGHT -> {
                lo = 0.9133; hi = 0.9459
                within = ((key[1] - 2) / 26.0).coerceIn(0.0, 1.0)
            }
            ZhajinhuaCategory.FLUSH -> {
                lo = 0.9459; hi = 0.9955
                within = ((key[1] * 225 + key[2] * 15 + key[3] - 1172) / (3356.0 - 1172)).coerceIn(0.0, 1.0)
            }
            ZhajinhuaCategory.STRAIGHT_FLUSH -> {
                lo = 0.9955; hi = 0.9977
                within = ((key[1] - 2) / 26.0).coerceIn(0.0, 1.0)
            }
            ZhajinhuaCategory.TRIPS -> {
                lo = 0.9977; hi = 1.0
                within = ((key[1] - 2) / 12.0).coerceIn(0.0, 1.0)
            }
        }
        return lo + (hi - lo) * within
    }

    // ------------------------------------------------------------ shared pieces

    private class Ctx(val view: ZhajinhuaView) {
        val actions = view.actions
        val me = view.seats[view.viewer]
        val canLook = ZhajinhuaMove.Look in actions
        val canCall = ZhajinhuaMove.Call in actions
        val raises = actions.filterIsInstance<ZhajinhuaMove.Raise>()
        val compares = actions.filterIsInstance<ZhajinhuaMove.Compare>()
        val opponents = view.seats.filter { it.seat != view.viewer && it.inHand && !it.folded && !it.lost }
        val n = opponents.size.coerceAtLeast(1)
        val strength: Double? = me.cards?.let { strength(it, view.rules) }
        val cost = view.callCost
    }

    private fun pickTarget(c: Ctx, random: Random, preferUnseen: Boolean): ZhajinhuaMove.Compare {
        val unseen = if (preferUnseen) c.compares.filter { !c.view.seats[it.target].seen } else emptyList()
        return (unseen.ifEmpty { c.compares }).let { it[random.nextInt(it.size)] }
    }

    // ------------------------------------------------------------ level 0

    private fun level0(view: ZhajinhuaView, random: Random): ZhajinhuaMove {
        val c = Ctx(view)
        if (c.canLook && random.nextInt(100) < 25) return ZhajinhuaMove.Look
        if (!c.canCall) {
            return if (c.compares.isNotEmpty() && random.nextInt(100) < 50) pickTarget(c, random, false)
            else ZhajinhuaMove.Fold
        }
        val roll = random.nextInt(100)
        return when {
            roll < 3 -> ZhajinhuaMove.Fold
            roll < 10 && c.raises.isNotEmpty() -> c.raises[random.nextInt(c.raises.size)]
            roll < 15 && c.compares.isNotEmpty() -> pickTarget(c, random, false)
            else -> ZhajinhuaMove.Call
        }
    }

    // ------------------------------------------------------------ level 1

    private fun level1(view: ZhajinhuaView, random: Random): ZhajinhuaMove {
        val c = Ctx(view)
        if (c.canLook) {
            val p = if (view.round >= 3) 80 else if (view.round == 2) 55 else 25
            if (random.nextInt(100) < p) return ZhajinhuaMove.Look
        }
        val s = c.strength
        if (!c.canCall) {
            val want = if (s != null) s >= 0.55 else random.nextInt(100) < 40
            return if (want && c.compares.isNotEmpty()) pickTarget(c, random, false) else ZhajinhuaMove.Fold
        }
        if (s == null) {
            // 闷牌：便宜地跟，偶尔加注；很晚还没看牌且注已很高时偶尔放弃。
            if (c.raises.isNotEmpty() && random.nextInt(100) < 10) return c.raises.first()
            if (c.compares.isNotEmpty() && c.n == 1 && random.nextInt(100) < 15) return pickTarget(c, random, false)
            if (view.round > 6 && view.unit > view.rules.ante * 3 && random.nextInt(100) < 12) return ZhajinhuaMove.Fold
            return ZhajinhuaMove.Call
        }
        var foldBelow = if (view.round <= 2) 0.15 else (0.15 + 0.03 * (view.round - 2)).coerceAtMost(0.5)
        if (view.unit > view.rules.ante * 3) foldBelow += 0.1
        if (s < foldBelow) return ZhajinhuaMove.Fold
        if (c.raises.isNotEmpty()) {
            if (s >= 0.93 && random.nextInt(100) < 60) return c.raises.first()
            if (s >= 0.85 && random.nextInt(100) < 25) return c.raises.first()
        }
        if (c.compares.isNotEmpty()) {
            if (c.n == 1 && s >= 0.5 && random.nextInt(100) < 40) return pickTarget(c, random, false)
            if (c.n <= 2 && s >= 0.8 && random.nextInt(100) < 30) return pickTarget(c, random, false)
        }
        return ZhajinhuaMove.Call
    }

    // ------------------------------------------------------------ level 2

    private fun level2(view: ZhajinhuaView, random: Random): ZhajinhuaMove {
        val c = Ctx(view)
        val seenOpp = c.opponents.count { it.seen }
        if (c.canLook) {
            val triggered = view.round >= 3 || seenOpp > 0 || view.unit > view.rules.ante
            val p = if (view.round >= 2 && triggered) 70 else 25
            if (random.nextInt(100) < p) return ZhajinhuaMove.Look
        }
        val s = c.strength
        val adj = 0.93.pow(seenOpp)
        val p = if (s != null) s.pow(c.n) * adj else 0.6.pow(c.n)
        val balance = c.me.balance

        if (!c.canCall) {
            // 全押比牌：付出的只是剩余筹码。
            val need = balance.toDouble() / (view.pot + balance).coerceAtLeast(1)
            val want = if (s != null) p > need else random.nextInt(100) < 35
            return if (want && c.compares.isNotEmpty()) pickTarget(c, random, true) else ZhajinhuaMove.Fold
        }

        val cost = c.cost.coerceAtLeast(1)
        var need = cost.toDouble() / (view.pot + cost)
        if (s == null) need *= 0.6 // 闷牌跟注便宜一半
        val bluff = s != null && view.round >= 2 && c.raises.isNotEmpty() && random.nextInt(100) < 5
        if (p < need * 1.15 && !bluff) {
            // 只剩一个对手且赔率便宜时，用比牌结束牌局也不亏。
            return ZhajinhuaMove.Fold
        }
        if (c.raises.isNotEmpty() && s != null) {
            if (p > 0.92 && random.nextInt(100) < 50) return c.raises[c.raises.size / 2]
            if (p > 0.75 && random.nextInt(100) < 40) return c.raises.first()
        }
        if (bluff) return c.raises.first()
        if (c.compares.isNotEmpty() && s != null) {
            val late = view.round >= view.rules.maxRounds - 2
            if (p > 0.55 && (c.n == 1 || late || (p > 0.8 && random.nextInt(100) < 40))) {
                return pickTarget(c, random, true)
            }
        }
        return ZhajinhuaMove.Call
    }
}
