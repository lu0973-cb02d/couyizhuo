package com.kc.board.ui

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaRules
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaTable
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaViewCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BetBadgeTest {
    @Test fun betActionsAreShortened() {
        assertEquals("跟 20", shortBetAction("跟注 20"))
        assertEquals("加到 60", shortBetAction("加注到 60"))
        assertEquals("全下", shortBetAction("全下 300"))
        assertEquals("过牌", shortBetAction("过牌"))
        assertEquals("大盲 10", shortBetAction("大盲 10"))
    }

    @Test fun zhajinhuaLastActionComesFromThePublicLog() {
        val deck = "7S 4H 2D KS KH 2C AS AH AD".split(" ").map { requireNotNull(Card.decode(it)) }
        val t = ZhajinhuaTable.withDeck(ZhajinhuaRules(), 3, deck)
        fun view() = requireNotNull(ZhajinhuaViewCodec.decode(t.view(0)))
        // 新的一手：还没人行动
        for (s in 0..2) assertNull(zjLastAction(view(), s))
        assertEquals(true, t.act(1, "c"))
        assertEquals("跟注 10", zjLastAction(view(), 1))
        assertNull(zjLastAction(view(), 2))
        assertEquals(true, t.act(2, "k"))
        assertEquals("看牌", zjLastAction(view(), 2))
        assertEquals(true, t.act(2, "f"))
        assertEquals("弃牌", zjLastAction(view(), 2))
    }
}
