package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.doudizhu.DoudizhuPlayType.*

/** 斗地主牌型识别、比较与提示。纯函数，不依赖牌桌状态。 */
object DoudizhuPatterns {

    /** ddzRank 降序，同点按花色固定次序（♠♥♣♦）。 */
    fun sortForDisplay(cards: List<Card>): List<Card> =
        cards.sortedWith(compareByDescending<Card> { it.ddzRank() }.thenBy { it.suit?.ordinal ?: -1 })

    // ------------------------------------------------------------------ classify

    /**
     * 识别一手牌；非法组合返回 null。有歧义时优先更长的连续机身（如 333444555666 视为 4 连飞机）。
     * 返回的 [DoudizhuPlay.cards] 已按 [sortForDisplay] 排序。
     */
    fun classify(cards: List<Card>): DoudizhuPlay? {
        val n = cards.size
        if (n == 0 || n > 20 || cards.toSet().size != n) return null
        val cnt = IntArray(18)
        for (c in cards) cnt[c.ddzRank()]++
        val sorted = sortForDisplay(cards)
        fun play(t: DoudizhuPlayType, rank: Int, len: Int = 1) = DoudizhuPlay(t, rank, len, sorted)
        val distinct = (3..17).filter { cnt[it] > 0 }

        if (n == 2 && cnt[16] == 1 && cnt[17] == 1) return play(ROCKET, 17)
        if (distinct.size == 1) {
            val r = distinct[0]
            return when (n) {
                1 -> play(SINGLE, r)
                2 -> play(PAIR, r)
                3 -> play(TRIPLE, r)
                4 -> play(BOMB, r)
                else -> null
            }
        }
        if (n == 4 && distinct.size == 2) {
            val t = distinct.firstOrNull { cnt[it] == 3 }
            if (t != null) return play(TRIPLE_SINGLE, t)
        }
        if (n == 5 && distinct.size == 2) {
            val t = distinct.firstOrNull { cnt[it] == 3 }
            if (t != null && distinct.any { cnt[it] == 2 }) return play(TRIPLE_PAIR, t)
        }
        fun consecutive(): Boolean =
            distinct.first() >= 3 && distinct.last() <= 14 && distinct.last() - distinct.first() == distinct.size - 1
        if (n >= 5 && distinct.size == n && consecutive()) return play(STRAIGHT, distinct.last(), n)
        if (n >= 6 && n % 2 == 0 && distinct.size == n / 2 && distinct.all { cnt[it] == 2 } && consecutive())
            return play(PAIR_STRAIGHT, distinct.last(), n / 2)

        // 飞机：先尝试更长的机身。
        for (k in minOf(n / 3, 12) downTo 2) {
            for (kind in listOf(PLANE, PLANE_SINGLES, PLANE_PAIRS)) {
                val need = when (kind) { PLANE -> 3 * k; PLANE_SINGLES -> 4 * k; else -> 5 * k }
                if (need != n) continue
                for (start in (14 - k + 1) downTo 3) {
                    if ((start until start + k).any { cnt[it] < 3 }) continue
                    val rem = cnt.copyOf()
                    for (r in start until start + k) rem[r] -= 3
                    val bodyClean = (start until start + k).all { rem[it] == 0 }
                    val ok = when (kind) {
                        PLANE -> rem.all { it == 0 }
                        PLANE_SINGLES -> bodyClean && !(rem[16] == 1 && rem[17] == 1)
                        else -> bodyClean && rem.all { it % 2 == 0 }
                    }
                    if (ok) return play(kind, start + k - 1, k)
                }
            }
        }

        // 四带二 / 四带两对。
        val fours = distinct.filter { cnt[it] == 4 }.sortedDescending()
        for (f in fours) {
            val rem = cnt.copyOf()
            rem[f] = 0
            val left = rem.sum()
            if (n == 6 && left == 2 && !(rem[16] == 1 && rem[17] == 1)) return play(FOUR_TWO_SINGLES, f)
            if (n == 8 && left == 4 && rem.all { it % 2 == 0 }) return play(FOUR_TWO_PAIRS, f)
        }
        return null
    }

    // ------------------------------------------------------------------ beats

    /** [play] 能否压过 [lead]。 */
    fun beats(play: DoudizhuPlay, lead: DoudizhuPlay): Boolean = when {
        play.type == ROCKET -> lead.type != ROCKET
        lead.type == ROCKET -> false
        play.type == BOMB -> lead.type != BOMB || play.rank > lead.rank
        lead.type == BOMB -> false
        else -> play.type == lead.type && play.length == lead.length &&
            play.cards.size == lead.cards.size && play.rank > lead.rank
    }

    // ------------------------------------------------------------------ hints

    /**
     * 提示按钮用的候选出牌。有 [lead] 时每个候选都能压过它：先是同牌型（尽量不拆牌，再按点数从小到大），
     * 然后炸弹，最后王炸；无 [lead] 时给出可首出的合理候选（多张组合优先，其次对子、单张，炸弹殿后）。
     */
    fun hints(hand: List<Card>, lead: DoudizhuPlay?): List<List<Card>> =
        rankedPlays(hand, lead).map { it.cards }

    /** 同 [hints]，但返回已分类的出牌。 */
    internal fun rankedPlays(hand: List<Card>, lead: DoudizhuPlay?): List<DoudizhuPlay> {
        val ix = Idx(hand)
        val seen = HashSet<List<Card>>()
        val out = ArrayList<DoudizhuPlay>()
        fun add(p: DoudizhuPlay) { if (seen.add(p.cards)) out += p }
        if (lead == null) {
            val groups = listOf(
                listOf(PLANE_PAIRS, PLANE_SINGLES, PLANE), listOf(PAIR_STRAIGHT), listOf(STRAIGHT),
                listOf(TRIPLE_PAIR), listOf(TRIPLE_SINGLE), listOf(TRIPLE), listOf(PAIR), listOf(SINGLE),
            )
            for (types in groups) {
                val plays = ArrayList<DoudizhuPlay>()
                for (t in types) {
                    for (len in lengthsOf(t)) {
                        val found = shape(ix, t, len, 2).mapNotNull { classify(it) }
                        if (t == STRAIGHT || t == PAIR_STRAIGHT || t == PLANE || t == PLANE_SINGLES || t == PLANE_PAIRS)
                            found.firstOrNull()?.let { plays += it }
                        else plays += found
                    }
                }
                plays.sortedWith(compareBy<DoudizhuPlay>({ cost(it, ix) }, { it.rank }, { -it.cards.size })).forEach(::add)
            }
            bombsAndRocket(ix, 0).forEach(::add)
            return out
        }
        for (p in following(ix, lead)) add(p)
        return out
    }

    /** 所有能压过 [lead] 的出牌：同牌型按点数从小到大，然后炸弹，最后王炸。 */
    internal fun beating(hand: List<Card>, lead: DoudizhuPlay): List<DoudizhuPlay> =
        sameTypeBeating(Idx(hand), lead).sortedBy { it.rank } + bombsAbove(Idx(hand), lead)

    private fun sameTypeBeating(ix: Idx, lead: DoudizhuPlay): List<DoudizhuPlay> =
        if (lead.type == BOMB || lead.type == ROCKET) emptyList()
        else shape(ix, lead.type, lead.length, lead.rank).mapNotNull { classify(it) }
            .filter { beats(it, lead) }.distinctBy { it.cards }

    private fun bombsAbove(ix: Idx, lead: DoudizhuPlay): List<DoudizhuPlay> = when (lead.type) {
        ROCKET -> emptyList()
        BOMB -> bombsAndRocket(ix, lead.rank)
        else -> bombsAndRocket(ix, 0)
    }

    private fun following(ix: Idx, lead: DoudizhuPlay): List<DoudizhuPlay> {
        val same = sameTypeBeating(ix, lead).sortedWith(compareBy<DoudizhuPlay>({ cost(it, ix) }, { it.rank }))
        return same + bombsAbove(ix, lead)
    }

    private fun bombsAndRocket(ix: Idx, above: Int): List<DoudizhuPlay> {
        val out = ArrayList<DoudizhuPlay>()
        for (r in maxOf(above + 1, 3)..15) if (ix.n(r) == 4) classify(ix.cards[r])?.let { out += it }
        if (ix.bothJokers) classify(listOf(ix.cards[16][0], ix.cards[17][0]))?.let { out += it }
        return out
    }

    private fun lengthsOf(t: DoudizhuPlayType): IntProgression = when (t) {
        STRAIGHT -> 5..12
        PAIR_STRAIGHT -> 3..10
        PLANE, PLANE_SINGLES, PLANE_PAIRS -> 2..6
        else -> 1..1
    }

    /** 拆牌代价：出这手牌会拆散多少手里的成组牌（拆炸弹、拆王炸代价最高）。 */
    private fun cost(p: DoudizhuPlay, ix: Idx): Int {
        val used = IntArray(18)
        for (c in p.cards) used[c.ddzRank()]++
        var cost = 0
        for (r in 3..17) {
            if (used[r] == 0 || used[r] >= ix.n(r)) continue
            val left = ix.n(r) - used[r]
            cost += left * (if (ix.n(r) == 4) 4 else 1)
            if (r >= 16 && ix.bothJokers) cost += 8
        }
        return cost
    }

    // ------------------------------------------------------------------ shape generation

    internal class Idx(hand: List<Card>) {
        val cards: Array<List<Card>> = Array(18) { r -> if (r < 3) emptyList() else sortForDisplay(hand.filter { it.ddzRank() == r }) }
        fun n(r: Int): Int = cards[r].size
        val bothJokers: Boolean get() = n(16) > 0 && n(17) > 0
    }

    /** 从牌里挑 k 张做单牌翅膀：优先落单的小牌，其次拆对子，最后才动三张、炸弹和王。 */
    private fun pickSingles(ix: Idx, exclude: Set<Int>, k: Int): List<Card>? {
        val pool = ArrayList<Pair<Int, Card>>()
        for (r in 3..17) if (r !in exclude) for (c in ix.cards[r]) pool += r to c
        if (pool.size < k) return null
        val ordered = pool.sortedWith(compareBy<Pair<Int, Card>>({ ix.n(it.first) + (if (it.first >= 16 && ix.bothJokers) 10 else 0) }, { it.first }))
        return ordered.take(k).map { it.second }
    }

    private fun pickPairs(ix: Idx, exclude: Set<Int>, k: Int): List<Card>? {
        val ranks = (3..15).filter { it !in exclude && ix.n(it) >= 2 }.sortedWith(compareBy<Int>({ ix.n(it) }, { it }))
        if (ranks.size < k) return null
        return ranks.take(k).flatMap { ix.cards[it].take(2) }
    }

    /** 指定牌型/长度、主点数高于 [above] 的出牌方案（未做分类校验）。 */
    private fun shape(ix: Idx, type: DoudizhuPlayType, len: Int, above: Int): List<List<Card>> {
        val out = ArrayList<List<Card>>()
        val lo = maxOf(above + 1, 3)
        when (type) {
            SINGLE -> for (r in lo..17) if (ix.n(r) >= 1) out += listOf(ix.cards[r][0])
            PAIR -> for (r in lo..15) if (ix.n(r) >= 2) out += ix.cards[r].take(2)
            TRIPLE -> for (r in lo..15) if (ix.n(r) >= 3) out += ix.cards[r].take(3)
            TRIPLE_SINGLE -> for (r in lo..15) if (ix.n(r) >= 3)
                pickSingles(ix, setOf(r), 1)?.let { out += ix.cards[r].take(3) + it }
            TRIPLE_PAIR -> for (r in lo..15) if (ix.n(r) >= 3)
                pickPairs(ix, setOf(r), 1)?.let { out += ix.cards[r].take(3) + it }
            STRAIGHT, PAIR_STRAIGHT, PLANE, PLANE_SINGLES, PLANE_PAIRS -> {
                val per = when (type) { STRAIGHT -> 1; PAIR_STRAIGHT -> 2; else -> 3 }
                for (top in maxOf(lo, 3 + len - 1)..14) {
                    val ranks = (top - len + 1..top)
                    if (ranks.any { ix.n(it) < per }) continue
                    val body = ranks.flatMap { ix.cards[it].take(per) }
                    when (type) {
                        PLANE_SINGLES -> pickSingles(ix, ranks.toSet(), len)?.let { out += body + it }
                        PLANE_PAIRS -> pickPairs(ix, ranks.toSet(), len)?.let { out += body + it }
                        else -> out += body
                    }
                }
            }
            FOUR_TWO_SINGLES -> for (r in lo..15) if (ix.n(r) == 4)
                pickSingles(ix, setOf(r), 2)?.let { out += ix.cards[r] + it }
            FOUR_TWO_PAIRS -> for (r in lo..15) if (ix.n(r) == 4)
                pickPairs(ix, setOf(r), 2)?.let { out += ix.cards[r] + it }
            BOMB -> for (r in lo..15) if (ix.n(r) == 4) out += ix.cards[r]
            ROCKET -> if (ix.bothJokers) out += listOf(ix.cards[16][0], ix.cards[17][0])
        }
        return out
    }
}
