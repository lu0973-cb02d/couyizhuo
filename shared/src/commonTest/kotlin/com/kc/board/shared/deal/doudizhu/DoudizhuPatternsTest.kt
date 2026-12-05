package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.shuffledWith
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.kc.board.shared.deal.doudizhu.DoudizhuPlayType as T

internal fun cards(text: String): List<Card> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    .map { requireNotNull(Card.decode(it)) { "bad card $it" } }

private fun cls(text: String) = DoudizhuPatterns.classify(cards(text))

private fun assertPlay(text: String, type: T, rank: Int, length: Int = 1) {
    val p = assertNotNull(cls(text), "should classify: $text")
    assertEquals(type, p.type, text)
    assertEquals(rank, p.rank, "rank of $text")
    assertEquals(length, p.length, "length of $text")
    assertEquals(cards(text).toSet(), p.cards.toSet())
}

private fun assertIllegal(text: String) = assertNull(cls(text), "should be illegal: $text")

class DoudizhuPatternsTest {

    @Test fun singlesPairsTriplesBombsRocket() {
        assertPlay("3S", T.SINGLE, 3)
        assertPlay("2S", T.SINGLE, 15)
        assertPlay("XJ", T.SINGLE, 16)
        assertPlay("DJ", T.SINGLE, 17)
        assertPlay("5S 5H", T.PAIR, 5)
        assertPlay("2S 2H", T.PAIR, 15)
        assertPlay("5S 5H 5C", T.TRIPLE, 5)
        assertPlay("9S 9H 9C 9D", T.BOMB, 9)
        assertPlay("XJ DJ", T.ROCKET, 17)
        assertIllegal("3S 4H")
        assertIllegal("XJ 3S")
        assertIllegal("3S 3S")
        assertIllegal("")
        assertIllegal("3S 3H 4C 4D 4S 4H 4H")
    }

    @Test fun tripleWithWings() {
        assertPlay("3S 3H 3C 7D", T.TRIPLE_SINGLE, 3)
        assertPlay("3S 3H 3C XJ", T.TRIPLE_SINGLE, 3)
        assertPlay("3S 3H 3C 5D 5H", T.TRIPLE_PAIR, 3)
        assertPlay("KS KH KC 2D 2H", T.TRIPLE_PAIR, 13)
        assertIllegal("3S 3H 3C 5D 6H")
        assertIllegal("3S 3H 3C XJ DJ")
        assertIllegal("3S 3H 3C 3D 3H")
    }

    @Test fun straights() {
        assertPlay("3S 4H 5C 6D 7S", T.STRAIGHT, 7, 5)
        assertPlay("TS JH QC KD AS", T.STRAIGHT, 14, 5)
        assertPlay("3S 4H 5C 6D 7S 8H 9C TD JS QH KC AD", T.STRAIGHT, 14, 12)
        assertIllegal("3S 4H 5C 6D")
        assertIllegal("JS QH KC AD 2S")
        assertIllegal("QS KH AC 2D 3S")
        assertIllegal("TS JH QC KD XJ")
        assertIllegal("3S 4H 5C 6D 8S")
        assertIllegal("3S 4H 5C 6D 7S 7H")
    }

    @Test fun pairStraights() {
        assertPlay("3S 3H 4S 4H 5S 5H", T.PAIR_STRAIGHT, 5, 3)
        assertPlay("QS QH KS KH AS AH", T.PAIR_STRAIGHT, 14, 3)
        assertPlay("5S 5H 6S 6H 7S 7H 8S 8H", T.PAIR_STRAIGHT, 8, 4)
        assertIllegal("3S 3H 4S 4H")
        assertIllegal("KS KH AS AH 2S 2H")
        assertIllegal("3S 3H 4S 4H 6S 6H")
        assertIllegal("3S 3H 4S 4H 5S 5H 5C")
    }

    @Test fun planes() {
        assertPlay("3S 3H 3C 4S 4H 4C", T.PLANE, 4, 2)
        assertPlay("QS QH QC KS KH KC AS AH AC", T.PLANE, 14, 3)
        assertIllegal("KS KH KC AS AH AC 2S 2H 2C")
        assertIllegal("3S 3H 3C 5S 5H 5C")
        // 带单：翅膀张数 = 组数
        assertPlay("3S 3H 3C 4S 4H 4C 7S 9H", T.PLANE_SINGLES, 4, 2)
        assertPlay("3S 3H 3C 4S 4H 4C 7S 7H", T.PLANE_SINGLES, 4, 2)
        assertPlay("3S 3H 3C 4S 4H 4C XJ 2H", T.PLANE_SINGLES, 4, 2)
        assertPlay("3S 3H 3C 4S 4H 4C 5S 5H 5C 9S 8H 7D", T.PLANE_SINGLES, 5, 3)
        // 翅膀不能与机身同点
        assertIllegal("3S 3H 3C 3D 4S 4H 4C 7S")
        assertIllegal("3S 3H 3C 4S 4H 4C 4D 7S")
        // 两个王不能同时做翅膀
        assertIllegal("3S 3H 3C 4S 4H 4C XJ DJ")
        assertIllegal("3S 3H 3C 4S 4H 4C 5S")
        // 带对
        assertPlay("3S 3H 3C 4S 4H 4C 7S 7H 9S 9H", T.PLANE_PAIRS, 4, 2)
        assertPlay("3S 3H 3C 4S 4H 4C 2S 2H KS KH", T.PLANE_PAIRS, 4, 2)
        assertIllegal("3S 3H 3C 4S 4H 4C 7S 7H 9S 8H")
        assertIllegal("3S 3H 3C 4S 4H 4C XJ DJ 9S 9H")
        assertIllegal("3S 3H 3C 4S 4H 4C 4D 7S 7H 9S")
    }

    @Test fun planeAmbiguityPrefersLongerBody() {
        // 四连飞机而不是三连飞机带三张
        assertPlay("3S 3H 3C 4S 4H 4C 5S 5H 5C 6S 6H 6C", T.PLANE, 6, 4)
        // 三连飞机带 666 做翅膀：连续机身只有 444-555-666 / 555-666-777 ...，取点数最大的合法机身
        assertPlay("4S 4H 4C 5S 5H 5C 6S 6H 6C 7S 7H 7C", T.PLANE, 7, 4)
        val p = assertNotNull(cls("4S 4H 4C 5S 5H 5C 6S 6H 6C 9S 9H 9C"))
        assertEquals(T.PLANE_SINGLES, p.type)
        assertEquals(6, p.rank)
        assertEquals(3, p.length)
    }

    @Test fun fourWithTwo() {
        assertPlay("4S 4H 4C 4D 7S 9H", T.FOUR_TWO_SINGLES, 4)
        assertPlay("4S 4H 4C 4D 7S 7H", T.FOUR_TWO_SINGLES, 4)
        assertPlay("4S 4H 4C 4D XJ 2H", T.FOUR_TWO_SINGLES, 4)
        assertIllegal("4S 4H 4C 4D XJ DJ")
        assertIllegal("4S 4H 4C 4D 7S")
        assertPlay("4S 4H 4C 4D 7S 7H 9S 9H", T.FOUR_TWO_PAIRS, 4)
        assertPlay("4S 4H 4C 4D 7S 7H 7C 7D", T.FOUR_TWO_PAIRS, 7)
        assertIllegal("4S 4H 4C 4D 7S 7H 9S 8H")
        assertIllegal("4S 4H 4C 4D 7S 8H 9S TH")
        assertIllegal("4S 4H 4C 4D 7S 7H 9S")
    }

    @Test fun sortForDisplayOrder() {
        val sorted = DoudizhuPatterns.sortForDisplay(cards("3D 3S XJ 2C AH DJ 3H"))
        assertEquals(cards("DJ XJ 2C AH 3S 3H 3D"), sorted)
    }

    private fun play(text: String) = requireNotNull(cls(text)) { text }

    @Test fun beatsRules() {
        val b = DoudizhuPatterns::beats
        assertTrue(b(play("4S"), play("3S")))
        assertFalse(b(play("3S"), play("3H")))
        assertTrue(b(play("2S"), play("AS")))
        assertTrue(b(play("DJ"), play("XJ")))
        assertFalse(b(play("5S 5H"), play("3S")))
        assertTrue(b(play("5S 5H"), play("4S 4H")))
        // 炸弹压连对、顺子、飞机等所有非炸弹
        assertTrue(b(play("3S 3H 3C 3D"), play("QS QH KS KH AS AH")))
        assertTrue(b(play("3S 3H 3C 3D"), play("2S")))
        assertTrue(b(play("3S 3H 3C 3D"), play("4S 4H 4C 5S 5H 5C 7S 8H")))
        assertFalse(b(play("2S 2H"), play("3S 3H 3C 3D")))
        // 炸弹比点，同点不压
        assertTrue(b(play("5S 5H 5C 5D"), play("4S 4H 4C 4D")))
        assertFalse(b(play("4S 4H 4C 4D"), play("4S 4H 4C 4D")))
        assertFalse(b(play("3S 3H 3C 3D"), play("4S 4H 4C 4D")))
        // 王炸最大
        assertTrue(b(play("XJ DJ"), play("2S 2H 2C 2D")))
        assertFalse(b(play("2S 2H 2C 2D"), play("XJ DJ")))
        assertFalse(b(play("XJ DJ"), play("XJ DJ")))
        // 不同长度的顺子不能压
        assertFalse(b(play("4S 5H 6C 7D 8S 9H"), play("3S 4H 5C 6D 7S")))
        assertFalse(b(play("5S 6H 7C 8D 9S"), play("3S 4H 5C 6D 7S 8H")))
        assertTrue(b(play("5S 6H 7C 8D 9S"), play("4S 5H 6C 7D 8S")))
        // 不同牌型不能压
        assertFalse(b(play("5S 5H 5C 9S"), play("4S 4H 4C 5D 5H")))
        assertTrue(b(play("5S 5H 5C 9S"), play("4S 4H 4C 8D")))
        assertFalse(b(play("5S 5H 5C 6S 6H 6C"), play("3S 3H 3C 4S 4H 4C 7S 8H")))
        assertTrue(b(play("5S 5H 5C 6S 6H 6C"), play("3S 3H 3C 4S 4H 4C")))
        // 四带二按四张点数比较
        assertTrue(b(play("6S 6H 6C 6D 3S 4H"), play("5S 5H 5C 5D 2S XJ")))
    }

    // ------------------------------------------------------------------ hints

    private fun assertHintsValid(hand: List<Card>, lead: DoudizhuPlay?) {
        val hints = DoudizhuPatterns.hints(hand, lead)
        val seen = HashSet<List<Card>>()
        for (h in hints) {
            assertTrue(hand.containsAll(h), "hint not from hand: $h")
            assertEquals(h.size, h.toSet().size)
            val p = assertNotNull(DoudizhuPatterns.classify(h), "illegal hint $h")
            if (lead != null) assertTrue(DoudizhuPatterns.beats(p, lead), "hint $h does not beat ${lead.cards}")
            assertTrue(seen.add(DoudizhuPatterns.sortForDisplay(h)), "duplicate hint $h")
        }
    }

    @Test fun hintsSmallestFirstAndKeepGoodCards() {
        val hand = cards("2S AS KS KH 9S 9H 7S 5S 5H 4S")
        // 压 3：落单的小牌优先于拆对子
        val single = DoudizhuPatterns.hints(hand, play("3S"))
        assertEquals(cards("4S"), single.first())
        // 单张 5：4 不够，落单的 7 先于拆对子的 5 或 9
        val s5 = DoudizhuPatterns.hints(hand, play("5C"))
        assertEquals(cards("7S"), s5.first())
        // 对子
        val pairs = DoudizhuPatterns.hints(hand, play("4C 4D"))
        assertEquals(setOf("5S", "5H"), pairs.first().map { it.encode() }.toSet())
        // 没有炸弹就没有炸弹候选，最后一项是能压的最大单张
        assertTrue(DoudizhuPatterns.hints(hand, play("3S")).none { DoudizhuPatterns.classify(it)?.type == T.BOMB })
        // 自由出牌
        val open = DoudizhuPatterns.hints(hand, null)
        assertTrue(open.isNotEmpty())
        assertHintsValid(hand, null)
    }

    @Test fun hintsIncludeBombsAndRocketLast() {
        val hand = cards("3S 3H 3C 3D 9S XJ DJ")
        val hints = DoudizhuPatterns.hints(hand, play("KS KH"))
        assertEquals(2, hints.size)
        assertEquals(T.BOMB, DoudizhuPatterns.classify(hints[0])!!.type)
        assertEquals(T.ROCKET, DoudizhuPatterns.classify(hints[1])!!.type)
        // 压不过王炸
        assertTrue(DoudizhuPatterns.hints(hand, play("XJ DJ")).isEmpty())
        // 压更大的炸弹
        assertTrue(DoudizhuPatterns.hints(hand, play("5S 5H 5C 5D")).map { it.size }.let { it == listOf(2) })
        assertHintsValid(hand, play("5S 5H 5C 5D"))
    }

    @Test fun hintsForChainsAndWings() {
        val hand = cards("3S 4S 5S 6S 7S 8S 9S 9H 9C KS KH KC KD 2S XJ")
        for (lead in listOf("3C 4C 5C 6C 7C", "3C 4C 5C 6C 7C 8C", "3C 3D 3H 5D", "5C 5D 5H 4C 4D", "4S 4H 4C 4D 5C 7C", "7C 7D 7H")) {
            val l = play(lead)
            assertHintsValid(hand, l)
            assertTrue(DoudizhuPatterns.hints(hand, l).isNotEmpty(), "expected a hint against $lead")
        }
        assertTrue(DoudizhuPatterns.hints(hand, play("9C 9D 9H TS")).isNotEmpty())
        assertHintsValid(hand, play("3C 3D 3H 5D"))
    }

    @Test fun hintsAreLegalAndComplete() {
        val random = Random(7)
        val deck = Card.deck(true)
        repeat(300) {
            val shuffled = deck.shuffledWith(random)
            val hand = shuffled.take(5 + random.nextInt(8))
            // 领出牌：另一手牌中任意可识别的牌
            val other = shuffled.drop(20).take(2 + random.nextInt(8))
            val leads = subsets(other).mapNotNull { DoudizhuPatterns.classify(it) }
            val lead = if (leads.isEmpty() || random.nextInt(6) == 0) null else leads[random.nextInt(leads.size)]
            assertHintsValid(hand, lead)
            val hints = DoudizhuPatterns.hints(hand, lead)
            val exists = subsets(hand).mapNotNull { DoudizhuPatterns.classify(it) }.any { lead == null || DoudizhuPatterns.beats(it, lead) }
            if (lead != null && lead.type !in setOf(T.FOUR_TWO_PAIRS)) {
                assertEquals(exists, hints.isNotEmpty(), "hint existence mismatch hand=$hand lead=${lead.cards}")
            }
        }
    }

    private fun subsets(cards: List<Card>): List<List<Card>> {
        val out = ArrayList<List<Card>>()
        for (mask in 1 until (1 shl cards.size)) out += cards.filterIndexed { i, _ -> mask shr i and 1 == 1 }
        return out
    }
}
