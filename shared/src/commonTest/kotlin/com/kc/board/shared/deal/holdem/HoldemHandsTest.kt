package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private fun cs(text: String): List<Card> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    .map { requireNotNull(Card.decode(it)) { "bad card $it" } }

private fun best(s: String) = HoldemHands.best(cs(s))
private fun cmp(a: String, b: String) = best(a).compareTo(best(b))

class HoldemHandsTest {

    @Test fun categories() {
        assertEquals(HoldemCategory.ROYAL_FLUSH, best("AS KS QS JS TS").category)
        assertEquals(HoldemCategory.STRAIGHT_FLUSH, best("KS QS JS TS 9S").category)
        assertEquals(HoldemCategory.STRAIGHT_FLUSH, best("5H 4H 3H 2H AH").category)
        assertEquals(HoldemCategory.QUADS, best("9S 9H 9D 9C 2S").category)
        assertEquals(HoldemCategory.FULL_HOUSE, best("9S 9H 9D 2C 2S").category)
        assertEquals(HoldemCategory.FLUSH, best("AS 9S 7S 4S 2S").category)
        assertEquals(HoldemCategory.STRAIGHT, best("9S 8H 7D 6C 5S").category)
        assertEquals(HoldemCategory.STRAIGHT, best("AS KH QD JC TS").category)
        assertEquals(HoldemCategory.STRAIGHT, best("AS 2H 3D 4C 5S").category)
        assertEquals(HoldemCategory.TRIPS, best("9S 9H 9D 7C 2S").category)
        assertEquals(HoldemCategory.TWO_PAIR, best("9S 9H 7D 7C 2S").category)
        assertEquals(HoldemCategory.PAIR, best("9S 9H 8D 7C 2S").category)
        assertEquals(HoldemCategory.HIGH_CARD, best("AS KH 8D 7C 2S").category)
        assertEquals(HoldemCategory.HIGH_CARD, best("KS QH JD TC 8S").category)   // 不是顺子
        assertEquals(HoldemCategory.HIGH_CARD, best("AS KH QD JC 9S").category)
        assertEquals(HoldemCategory.HIGH_CARD, best("QS KH AD 2C 3S").category)    // 不循环
        assertEquals("皇家同花顺", best("AD KD QD JD TD").name)
    }

    @Test fun orderOfCategories() {
        val ladder = listOf(
            "AS KH 8D 7C 2S", "9S 9H 8D 7C 2S", "9S 9H 7D 7C 2S", "9S 9H 9D 7C 2S", "9S 8H 7D 6C 5S",
            "AS 9S 7S 4S 2S", "9S 9H 9D 2C 2S", "9S 9H 9D 9C 2S", "KS QS JS TS 9S", "AS KS QS JS TS",
        )
        for (i in 0 until ladder.lastIndex) assertTrue(cmp(ladder[i + 1], ladder[i]) > 0, "$i")
    }

    @Test fun wheelIsLowestStraight() {
        assertTrue(cmp("6S 5H 4D 3C 2S", "AS 2H 3D 4C 5S") > 0)
        assertTrue(cmp("AS 2H 3D 4C 5S", "9S 9H 9D 7C 2S") > 0)   // 顺子仍大于三条
        assertEquals(5, best("AS 2H 3D 4C 5S").ranks[0])
        assertEquals(14, best("AS KH QD JC TS").ranks[0])
        assertEquals(14, best("AS 2H 3D 4C 5S").cards.last().rank)   // A 排在最后
        assertEquals(0, cmp("AS 2H 3D 4C 5S", "AH 2D 3C 4S 5H"))
        // 7 张里有 A 和 2-5 时，6 高顺子好于 A-5
        assertEquals(6, best("AS 2H 3D 4C 5S 6H 9D").ranks[0])
    }

    @Test fun straightFlushVsFlushAndRoyal() {
        assertTrue(cmp("5H 4H 3H 2H AH", "AS KS 9S 4S 2S") > 0)
        assertTrue(cmp("9H 8H 7H 6H 5H", "9S 8S 7S 6S 4D") > 0)
        assertTrue(cmp("AS KS QS JS TS", "KH QH JH TH 9H") > 0)
        assertEquals(HoldemCategory.ROYAL_FLUSH, best("AS KS QS JS TS 2D 2C").category)
        // 同花顺 K 高不是皇家
        assertEquals(HoldemCategory.STRAIGHT_FLUSH, best("KS QS JS TS 9S AD 2C").category)
        // 同花和顺子同时存在但不是同花顺
        assertEquals(HoldemCategory.FLUSH, best("9S 8S 7S 3S 2S 6H 5D").category)
        assertEquals(HoldemCategory.FLUSH, best("AS KS QS JS 9S TH 2D").category)
        assertTrue(cmp("AS KS QS JS 9S", "AH KH QH JH 8H") > 0)
    }

    @Test fun fullHouseComparison() {
        assertTrue(cmp("KS KH KD 2C 2S", "QS QH QD AC AS") > 0)   // 先比三条
        assertTrue(cmp("9S 9H 9D AC AS", "9C 9D 9H KC KS") > 0)   // 三条相同比对子
        assertEquals(0, cmp("9S 9H 9D AC AS", "9C 9D 9H AD AH"))
        // 两个三条取大的做三条
        val v = best("KS KH KD QC QS QH 2D")
        assertEquals(HoldemCategory.FULL_HOUSE, v.category)
        assertEquals(listOf(13, 12), v.ranks)
    }

    @Test fun kickersAndTwoPair() {
        assertTrue(cmp("AS AH KD 7C 2S", "AC AD QD JC TS") > 0)
        assertTrue(cmp("AS AH KD 7C 2S", "AC AD KH 6C 5S") > 0)
        assertTrue(cmp("AS KH QD 7C 2S", "AC KD QH 7S 3D") < 0)
        assertTrue(cmp("KS KH 2D 2C AS", "QS QH JD JC AH") > 0)
        assertTrue(cmp("KS KH 2D 2C AS", "KC KD 2H 2S QD") > 0)
        assertTrue(cmp("9S 9H 4D 4C 2S", "9C 9D 3H 3S AS") > 0)
        assertTrue(cmp("9S 9H 9D AC 2S", "9C 9D 9H KC QS") > 0)
        assertTrue(cmp("9S 9H 9D 9C 2S", "8C 8D 8H 8S AS") > 0)
        assertTrue(cmp("9S 9H 9D 9C KS", "9C 9D 9H 9S QS") > 0)
    }

    @Test fun bestOfSevenPicksTheBestFive() {
        // 手里 AA，公共牌 A K K Q 2：葫芦 AAA KK
        val v = best("AS AH AD KC KS QH 2D")
        assertEquals(HoldemCategory.FULL_HOUSE, v.category)
        assertEquals(5, v.cards.size)
        assertEquals(listOf(14, 13), v.ranks)
        // 两对 + 三个对子取最大两对和最大踢脚
        val tp = best("KS KH QD QC 5S 5H AD")
        assertEquals(HoldemCategory.TWO_PAIR, tp.category)
        assertEquals(listOf(13, 12, 14), tp.ranks)
        // 7 张里的顺子取最高
        assertEquals(9, best("5S 6H 7D 8C 9S 4H 2D").ranks[0])
        // 7 张里同花取最大五张
        assertEquals(listOf(14, 12, 9, 7, 5), best("AS QS 9S 7S 5S 3S 2D").ranks)
        // 5 张直接评估
        assertEquals(HoldemCategory.PAIR, best("2S 2H 5D 8C 9S").category)
    }

    @Test fun completeTieAndBoardPlays() {
        val board = "AS KD QH JC TD"
        assertEquals(0, cmp("$board 2S 3H", "$board 4C 5D"))
        assertEquals(best("$board 2S 3H"), best("$board 4C 5D"))
        // 点数相同花色不同完全平局
        assertEquals(0, cmp("AS KD 5C 3H 2D", "AH KS 5D 3C 2S"))
        // 公共牌顺子 9-K，对手手里 A 或 8 能超过
        assertTrue(cmp("9S TD JH QC KD AS 2H", "9S TD JH QC KD 2S 3H") > 0)
        assertEquals(0, cmp("9S TD JH QC KD 2S 3H", "9S TD JH QC KD 3D 4C"))
    }

    @Test fun rejectsBadSizes() {
        assertFailsWith<IllegalArgumentException> { HoldemHands.best(cs("AS KS QS JS")) }
        assertFailsWith<IllegalArgumentException> { HoldemHands.best(cs("AS KS QS JS TS 9S 8S 7S")) }
    }
}
