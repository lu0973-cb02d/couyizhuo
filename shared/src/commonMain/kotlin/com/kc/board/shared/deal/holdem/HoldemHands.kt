package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card

/**
 * 一手五张牌的评估结果。[ranks] 是同牌型内逐项比较用的数值（先比牌型，再依次比 ranks）；
 * [cards] 是选出的五张牌（按牌型组成排序，A-2-3-4-5 顺子的 A 排在最后）。
 * 比较只看牌型和点数，花色不影响大小，所以完全相同点数的两手牌 compareTo 为 0。
 */
class HoldemHandValue(
    val category: HoldemCategory,
    val ranks: List<Int>,
    val cards: List<Card>,
) : Comparable<HoldemHandValue> {

    val name: String get() = category.title

    override fun compareTo(other: HoldemHandValue): Int {
        val c = category.compareTo(other.category)
        if (c != 0) return c
        for (i in 0 until minOf(ranks.size, other.ranks.size)) {
            val d = ranks[i].compareTo(other.ranks[i])
            if (d != 0) return d
        }
        return ranks.size.compareTo(other.ranks.size)
    }

    override fun equals(other: Any?): Boolean = other is HoldemHandValue && compareTo(other) == 0
    override fun hashCode(): Int = category.ordinal * 31 + ranks.hashCode()
    override fun toString(): String = "${category.title}$ranks"
}

object HoldemHands {

    /** 从 5–7 张牌中选出最好的五张。 */
    fun best(cards: List<Card>): HoldemHandValue {
        require(cards.size in 5..7) { "need 5..7 cards" }
        require(cards.none { it.isJoker })
        var best: HoldemHandValue? = null
        val n = cards.size
        val pick = IntArray(5)
        fun rec(start: Int, depth: Int) {
            if (depth == 5) {
                val v = evaluate5(List(5) { cards[pick[it]] })
                val b = best
                if (b == null || v > b) best = v
                return
            }
            for (i in start..n - (5 - depth)) {
                pick[depth] = i
                rec(i + 1, depth + 1)
            }
        }
        rec(0, 0)
        return best!!
    }

    /** 恰好五张牌的评估。 */
    fun evaluate5(five: List<Card>): HoldemHandValue {
        require(five.size == 5)
        val sorted = five.sortedByDescending { it.rank }
        val ranks = sorted.map { it.rank }
        val flush = five.all { it.suit == five[0].suit }
        var straightHigh = 0
        if (ranks.distinct().size == 5) {
            if (ranks[0] - ranks[4] == 4) straightHigh = ranks[0]
            else if (ranks == listOf(14, 5, 4, 3, 2)) straightHigh = 5
        }
        val counts = ranks.groupingBy { it }.eachCount()
        val groups = counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })
        val groupRanks = groups.map { it.key }
        val ordered = sorted.sortedWith(compareByDescending<Card> { counts[it.rank]!! }.thenByDescending { it.rank })
        val shape = groups.map { it.value }
        fun straightCards(): List<Card> =
            if (straightHigh == 5) sorted.drop(1) + sorted[0] else sorted
        return when {
            straightHigh > 0 && flush -> HoldemHandValue(
                if (straightHigh == 14) HoldemCategory.ROYAL_FLUSH else HoldemCategory.STRAIGHT_FLUSH,
                listOf(straightHigh), straightCards(),
            )
            shape == listOf(4, 1) -> HoldemHandValue(HoldemCategory.QUADS, groupRanks, ordered)
            shape == listOf(3, 2) -> HoldemHandValue(HoldemCategory.FULL_HOUSE, groupRanks, ordered)
            flush -> HoldemHandValue(HoldemCategory.FLUSH, ranks, sorted)
            straightHigh > 0 -> HoldemHandValue(HoldemCategory.STRAIGHT, listOf(straightHigh), straightCards())
            shape == listOf(3, 1, 1) -> HoldemHandValue(HoldemCategory.TRIPS, groupRanks, ordered)
            shape == listOf(2, 2, 1) -> HoldemHandValue(HoldemCategory.TWO_PAIR, groupRanks, ordered)
            shape == listOf(2, 1, 1, 1) -> HoldemHandValue(HoldemCategory.PAIR, groupRanks, ordered)
            else -> HoldemHandValue(HoldemCategory.HIGH_CARD, ranks, sorted)
        }
    }
}
