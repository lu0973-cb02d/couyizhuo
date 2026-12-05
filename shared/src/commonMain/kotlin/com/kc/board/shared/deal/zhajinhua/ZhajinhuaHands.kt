package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card

/** 三张牌牌型评估与比较（花色只用于判定金花/顺金，不参与大小）。 */
object ZhajinhuaHands {

    /** 顺子的比较键：按最大牌 ×2；A23 按规则取 2（最小）或 27（仅次于 QKA 的 28）。非顺子返回 null。 */
    private fun straightKey(desc: List<Int>, rules: ZhajinhuaRules): Int? = when {
        desc[0] - desc[1] == 1 && desc[1] - desc[2] == 1 -> desc[0] * 2
        desc[0] == 14 && desc[1] == 3 && desc[2] == 2 -> if (rules.a23 == A23Rule.LOWEST) 2 else 27
        else -> null
    }

    fun category(cards: List<Card>, rules: ZhajinhuaRules): ZhajinhuaCategory {
        require(cards.size == 3)
        val r = cards.map { it.rank }.sortedDescending()
        val flush = cards.all { it.suit == cards[0].suit }
        val straight = straightKey(r, rules) != null
        return when {
            r[0] == r[2] -> ZhajinhuaCategory.TRIPS
            flush && straight -> ZhajinhuaCategory.STRAIGHT_FLUSH
            flush -> ZhajinhuaCategory.FLUSH
            straight -> ZhajinhuaCategory.STRAIGHT
            r[0] == r[1] || r[1] == r[2] -> ZhajinhuaCategory.PAIR
            else -> ZhajinhuaCategory.HIGH
        }
    }

    /** 比较键：首位是牌型序号，其后是同类内逐项比较的数值。 */
    fun key(cards: List<Card>, rules: ZhajinhuaRules): List<Int> {
        val cat = category(cards, rules)
        val r = cards.map { it.rank }.sortedDescending()
        return listOf(cat.ordinal) + when (cat) {
            ZhajinhuaCategory.TRIPS -> listOf(r[0])
            ZhajinhuaCategory.STRAIGHT_FLUSH, ZhajinhuaCategory.STRAIGHT -> listOf(straightKey(r, rules)!!)
            ZhajinhuaCategory.FLUSH, ZhajinhuaCategory.HIGH -> r
            ZhajinhuaCategory.PAIR -> listOf(r[1], if (r[0] == r[1]) r[2] else r[0])
        }
    }

    /** 杂色 2-3-5。 */
    fun isOffsuit235(cards: List<Card>): Boolean =
        cards.map { it.rank }.sorted() == listOf(2, 3, 5) && cards.any { it.suit != cards[0].suit }

    /** 大于 0 表示 a 大，小于 0 表示 b 大，0 为完全同点。 */
    fun compare(a: List<Card>, b: List<Card>, rules: ZhajinhuaRules): Int {
        if (rules.beats235) {
            val a235 = isOffsuit235(a)
            val b235 = isOffsuit235(b)
            if (a235 && category(b, rules) == ZhajinhuaCategory.TRIPS) return 1
            if (b235 && category(a, rules) == ZhajinhuaCategory.TRIPS) return -1
        }
        val ka = key(a, rules)
        val kb = key(b, rules)
        for (i in ka.indices) {
            val c = ka[i].compareTo(kb[i])
            if (c != 0) return c
        }
        return 0
    }
}
