package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.FoldReveal
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun cards(text: String): List<Card> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    .map { requireNotNull(Card.decode(it)) { "bad card $it" } }

private val base = HoldemRules()

/** 脚本牌序：每手先按座位序给入局者各发 2 张，再是 5 张公共牌（不烧牌）。 */
private fun table(script: String, rules: HoldemRules = base, seats: Int = 3) =
    HoldemTable.withDeck(rules, seats, cards(script))

private const val BOARD = "7S 8S 9H TD 2H"
private const val S2 = "2C 3D 4C 4D $BOARD"
private const val S3 = "2C 3D 4C 4D 5C 6D $BOARD"
private const val S4 = "2C 3D 4C 4D 5C 6D 7C 3H $BOARD"

private fun HoldemTable.v(viewer: Int = DealSession.PUBLIC) = requireNotNull(HoldemViewCodec.decode(view(viewer)))

private fun HoldemTable.ok(seat: Int, move: String) {
    val r = revision
    assertTrue(act(seat, move), "move $move by $seat rejected")
    assertEquals(r + 1, revision)
}

private fun HoldemTable.noChange(seat: Int, move: String) {
    val r = revision
    val before = encode()
    assertFalse(act(seat, move), "move $move by $seat should be illegal")
    assertEquals(r, revision)
    assertEquals(before, encode())
}

private fun HoldemTable.av(): HoldemView = v(v().active)

/** 能过牌就过牌，否则弃牌，直到本手结束。 */
private fun HoldemTable.foldOut() {
    while (v().street != HoldemStreet.SETTLED) {
        val a = av()
        ok(a.viewer, if (HoldemMove.Check in a.actions) "k" else "f")
    }
}

private fun HoldemTable.allNext() {
    for (s in waiting().toList()) ok(s, "n")
}

private fun HoldemTable.checkDown() {
    while (v().street != HoldemStreet.SETTLED) ok(v().active, "k")
}

/** 桌上总筹码：各座位筹码加本手已投入底池的筹码（结算后已经回到各座位筹码里）。 */
private fun HoldemTable.chipsInPlay(): Int {
    val v = v()
    return (0 until seats).sumOf { balance(it) } + if (v.street == HoldemStreet.SETTLED) 0 else v.seats.sumOf { it.handBet }
}

class HoldemTableTest {

    // ------------------------------------------------------------ blinds and order

    @Test fun headsUpBlindsAndOrder() {
        val t = table(S2, seats = 2)
        var v = t.v()
        assertEquals(1, v.hand)
        assertEquals(HoldemStreet.PREFLOP, v.street)
        assertEquals(0, v.dealer)
        assertEquals(0, v.smallBlindSeat)   // 两人时按钮位是小盲
        assertEquals(1, v.bigBlindSeat)
        assertEquals(0, v.active)           // 翻前小盲先行动
        assertEquals(listOf(5, 10), v.seats.map { it.streetBet })
        assertEquals(15, v.pots.sumOf { it.amount })
        assertEquals("小盲 5", v.seats[0].lastAction)
        assertEquals("大盲 10", v.seats[1].lastAction)
        val sb = t.v(0)
        assertEquals(5, sb.toCall)
        assertEquals(20, sb.minRaiseTo)
        assertEquals(1000, sb.maxRaiseTo)
        assertEquals(listOf(HoldemMove.Fold, HoldemMove.Call, HoldemMove.Raise(20), HoldemMove.AllIn), sb.actions)
        assertEquals(0, t.v(1).toCall)
        assertTrue(t.v(1).actions.isEmpty())
        t.ok(0, "c")
        assertEquals(1, t.v().active)
        assertEquals(listOf(HoldemMove.Check, HoldemMove.Raise(20), HoldemMove.AllIn), t.v(1).actions)
        t.ok(1, "k")
        v = t.v()
        assertEquals(HoldemStreet.FLOP, v.street)
        assertEquals(3, v.board.size)
        assertEquals(1, v.active)           // 翻后大盲先行动
        assertEquals(10, t.v(1).minRaiseTo) // 最小下注 = 大盲
        assertTrue(v.seats.all { it.streetBet == 0 && it.lastAction == null })   // lastAction 每街重置
        t.ok(1, "k"); t.ok(0, "k")
        assertEquals(HoldemStreet.TURN, t.v().street)
        assertEquals(1, t.v().active)
        t.ok(1, "k"); t.ok(0, "k")
        assertEquals(HoldemStreet.RIVER, t.v().street)
        assertEquals(5, t.v().board.size)
    }

    @Test fun multiWayBlindsAndOrder() {
        val t = table(S4, seats = 4)
        val v = t.v()
        assertEquals(0, v.dealer)
        assertEquals(1, v.smallBlindSeat)
        assertEquals(2, v.bigBlindSeat)
        assertEquals(3, v.active)           // 大盲下家先行动
        t.ok(3, "c"); t.ok(0, "c"); t.ok(1, "c")
        assertEquals(2, t.v().active)       // 大盲有选择权
        assertEquals(HoldemStreet.PREFLOP, t.v().street)
        t.ok(2, "k")
        val f = t.v()
        assertEquals(HoldemStreet.FLOP, f.street)
        assertEquals(1, f.active)           // 按钮下家（小盲）先行动
        assertEquals(40, f.pots.sumOf { it.amount })
        t.ok(1, "k"); t.ok(2, "k"); t.ok(3, "k"); t.ok(0, "k")
        assertEquals(HoldemStreet.TURN, t.v().street)
        assertEquals(1, t.v().active)
    }

    @Test fun postflopFirstActorSkipsFolded() {
        val t = table(S4, seats = 4)
        t.ok(3, "c"); t.ok(0, "c"); t.ok(1, "f"); t.ok(2, "k")
        assertEquals(HoldemStreet.FLOP, t.v().street)
        assertEquals(2, t.v().active)       // 小盲已弃，大盲先行动
        t.ok(2, "k"); t.ok(3, "k"); t.ok(0, "k")
        assertEquals(HoldemStreet.TURN, t.v().street)
        assertEquals(2, t.v().active)
    }

    @Test fun buttonMovesEachHand() {
        val t = table(S4, seats = 4)
        t.foldOut()
        assertTrue(t.betweenHands)
        t.allNext()
        var v = t.v()
        assertEquals(2, v.hand)
        assertEquals(1, v.dealer)
        assertEquals(2, v.smallBlindSeat)
        assertEquals(3, v.bigBlindSeat)
        assertEquals(0, v.active)
        t.foldOut(); t.allNext()
        v = t.v()
        assertEquals(3, v.hand)
        assertEquals(2, v.dealer)
        t.foldOut(); t.allNext(); t.foldOut(); t.allNext()
        assertEquals(0, t.v().dealer)       // 绕回
        assertEquals(5, t.v().hand)
    }

    @Test fun anteAndShortBlinds() {
        val rules = base.copy(ante = 5)
        val t = table(S3, rules)
        val v = t.v()
        assertEquals(listOf(5, 5, 5), v.seats.map { it.handBet - it.streetBet })
        assertEquals(30, v.pots.sumOf { it.amount })
        assertEquals(15, v.seats.sumOf { it.streetBet })
        assertEquals(3000, t.chipsInPlay())
        // 筹码不足以付前注 + 大盲 → 大盲按剩余全下
        t.foldOut()
        t.adjustBalance(0, -(t.balance(0) - 12))     // 第 2 手 0 号位是大盲：前注 5，剩 7 全下
        t.adjustBalance(1, -(t.balance(1) - 30))
        t.adjustBalance(2, -(t.balance(2) - 30))
        val total = (0 until 3).sumOf { t.balance(it) }
        t.allNext()
        val v2 = t.v()
        assertEquals(2, v2.hand)
        assertEquals(1, v2.dealer)
        assertEquals(0, v2.bigBlindSeat)
        assertEquals(0, v2.seats[0].stack)
        assertTrue(v2.seats[0].allIn)
        assertEquals(12, v2.seats[0].handBet)
        assertEquals(7, v2.seats[0].streetBet)
        assertEquals(total, t.chipsInPlay())
    }

    // ------------------------------------------------------------ betting limits

    @Test fun noLimitMinRaise() {
        val t = table(S3)
        assertEquals(20, t.v(0).minRaiseTo)
        assertEquals(HoldemMove.Raise(20), t.v(0).actions.filterIsInstance<HoldemMove.Raise>().single())
        t.noChange(0, "r19")
        t.noChange(0, "r1001")
        t.noChange(0, "r0")
        t.noChange(0, "x")
        t.noChange(1, "c")          // 没轮到
        t.ok(0, "r50")              // 加注增量 40
        assertEquals(90, t.v(1).minRaiseTo)
        assertEquals(45, t.v(1).toCall)
        t.noChange(1, "r80")
        t.ok(1, "r90")              // 增量 40
        assertEquals(130, t.v(2).minRaiseTo)
        assertEquals(80, t.v(2).toCall)
        t.ok(2, "c")
        assertEquals(40, t.v(0).toCall)
        t.ok(0, "c")
        assertEquals(HoldemStreet.FLOP, t.v().street)
        assertEquals(270, t.v().pots.sumOf { it.amount })
        // 翻牌圈：最小下注 = 大盲，加注增量跟随上一次
        assertEquals(1, t.v().active)
        t.noChange(1, "r9")
        t.ok(1, "r30")
        assertEquals(60, t.v(2).minRaiseTo)
        assertEquals(1000 - 90, t.v(2).maxRaiseTo)
    }

    @Test fun potLimitMax() {
        val t = table(S3, base.copy(limit = BettingLimit.POT_LIMIT))
        val utg = t.v(0)
        assertEquals(20, utg.minRaiseTo)
        assertEquals(35, utg.maxRaiseTo)    // 跟注 10 后底池 25，加注到 10 + 25
        t.noChange(0, "r36")
        t.ok(0, "r35")
        val sb = t.v(1)
        assertEquals(115, sb.maxRaiseTo)    // 底池 50，跟注 30：到 35 + 50 + 30
        assertEquals(60, sb.minRaiseTo)
        t.ok(1, "c"); t.ok(2, "c")
        assertEquals(HoldemStreet.FLOP, t.v().street)
        assertEquals(105, t.v().pots.sumOf { it.amount })
        assertEquals(105, t.v(1).maxRaiseTo)   // 翻后首个下注最多为底池
        t.noChange(1, "r106")
        t.ok(1, "r105")
        assertEquals(105 + 210 + 105, t.v(2).maxRaiseTo)
        assertFalse(HoldemMove.AllIn in t.v(2).actions)   // 全下超过上限不可用
    }

    @Test fun potLimitHeadsUpFormula() {
        val t = table(S2, base.copy(limit = BettingLimit.POT_LIMIT), seats = 2)
        t.ok(0, "c"); t.ok(1, "k")
        assertEquals(20, t.v(1).maxRaiseTo)
        t.ok(1, "r20")
        // 底池 40，跟注 20 后 60，再加 60 → 到 80（= 跟注后底池 60 + 跟注额 20）
        assertEquals(80, t.v(0).maxRaiseTo)
        assertEquals(20, t.v(0).toCall)
    }

    @Test fun fixedLimitAmountsAndCap() {
        val t = table(S3, base.copy(limit = BettingLimit.FIXED_LIMIT))
        val u = t.v(0)
        assertEquals(20, u.minRaiseTo)
        assertEquals(20, u.maxRaiseTo)
        assertFalse(HoldemMove.AllIn in u.actions)       // 全部筹码远超允许的加注额
        t.noChange(0, "r30")
        t.noChange(0, "a")
        t.ok(0, "r20")                                   // 大盲算第一次下注，这是第 1 次加注
        assertEquals(30, t.v(1).minRaiseTo); assertEquals(30, t.v(1).maxRaiseTo)
        t.ok(1, "r30")                                   // 第 2 次
        assertEquals(40, t.v(2).minRaiseTo)
        t.ok(2, "r40")                                   // 第 3 次，封顶
        val capped = t.v(0)
        assertEquals(HoldemStreet.PREFLOP, capped.street)
        assertEquals(0, capped.minRaiseTo)
        assertEquals(listOf(HoldemMove.Fold, HoldemMove.Call), capped.actions)
        t.noChange(0, "r50")
        t.ok(0, "c"); t.ok(1, "c")
        assertEquals(HoldemStreet.FLOP, t.v().street)
        assertEquals(120, t.v().pots.sumOf { it.amount })
    }

    @Test fun fixedLimitPerStreetCapAndBetSizes() {
        val t = table(S2, base.copy(limit = BettingLimit.FIXED_LIMIT), seats = 2)
        t.ok(0, "c"); t.ok(1, "k")
        // 翻牌：1 次下注 + 3 次加注
        assertEquals(10, t.v(1).minRaiseTo); assertEquals(10, t.v(1).maxRaiseTo)
        t.ok(1, "r10")
        assertEquals(20, t.v(0).maxRaiseTo)
        t.ok(0, "r20")
        t.ok(1, "r30")
        t.ok(0, "r40")
        assertEquals(listOf(HoldemMove.Fold, HoldemMove.Call), t.v(1).actions)
        t.noChange(1, "r50")
        t.ok(1, "c")
        // 转牌 = 2 倍大盲，计数重新开始
        assertEquals(HoldemStreet.TURN, t.v().street)
        assertEquals(20, t.v(1).minRaiseTo); assertEquals(20, t.v(1).maxRaiseTo)
        t.ok(1, "r20")
        assertEquals(40, t.v(0).minRaiseTo)
        t.ok(0, "c")
        assertEquals(HoldemStreet.RIVER, t.v().street)
        assertEquals(20, t.v(1).maxRaiseTo)
    }

    @Test fun fixedLimitShortStackAllIn() {
        val t = table(S3, base.copy(limit = BettingLimit.FIXED_LIMIT))
        t.adjustBalance(0, -(1000 - 15))      // 枪口位只剩 15：不够一次完整加注（20）
        val u = t.v(0)
        assertEquals(0, u.minRaiseTo)
        assertContains(u.actions, HoldemMove.AllIn)
        t.ok(0, "a")
        assertEquals(15, t.v().seats[0].streetBet)
        assertEquals(10, t.v(1).toCall)
        // 不足额全下不算加注次数，其后的加注是在 15 之上再加一份注额
        assertEquals(25, t.v(1).minRaiseTo)
    }

    @Test fun shortAllInDoesNotReopenRaising() {
        val t = table(S3)
        t.ok(0, "r40")
        t.ok(1, "c")
        t.adjustBalance(2, -940)                  // 大盲剩 50，总额 60，增量 20 < 30
        assertContains(t.v(2).actions, HoldemMove.AllIn)
        assertEquals(0, t.v(2).minRaiseTo)        // 不够加注
        t.ok(2, "a")
        assertEquals(60, t.v().seats[2].streetBet)
        val v0 = t.v(0)
        assertEquals(20, v0.toCall)
        assertEquals(listOf(HoldemMove.Fold, HoldemMove.Call), v0.actions)
        assertEquals(0, v0.minRaiseTo)
        t.noChange(0, "r200")
        t.noChange(0, "a")
        t.ok(0, "c")
        assertEquals(listOf(HoldemMove.Fold, HoldemMove.Call), t.v(1).actions)
        t.noChange(1, "r300")
        t.ok(1, "c")
        assertEquals(HoldemStreet.FLOP, t.v().street)
    }

    @Test fun shortAllInStillAllowsPlayersWhoHaveNotActed() {
        val t = table(S4, seats = 4)
        t.adjustBalance(3, -985)                  // 枪口位只剩 15
        t.ok(3, "a")                              // 全下到 15，增量 5 < 10
        assertEquals(25, t.v(0).minRaiseTo)       // 0 号位还没行动过，可以加注：15 + 10
        t.ok(0, "r25")
        assertEquals(35, t.v(1).minRaiseTo)       // 现在是完整加注
        t.ok(1, "r35")
        assertEquals(45, t.v(2).minRaiseTo)
    }

    // ------------------------------------------------------------ side pots and showdown

    @Test fun multiLayerSidePots() {
        val t = table("AS AH KS KH JS JH QS QH 2C 5D 8D 9C 3H", seats = 4)
        t.adjustBalance(0, -900)   // 总额 100
        t.adjustBalance(1, -750)   // 小盲已付 5，总额 250
        t.adjustBalance(2, -600)   // 大盲已付 10，总额 400
        t.ok(3, "a")               // 总额 1000
        t.ok(0, "a"); t.ok(1, "a")
        t.ok(2, "a")
        val v = t.v()
        assertEquals(HoldemStreet.SETTLED, v.street)
        assertEquals(5, v.board.size)
        assertEquals(listOf(400, 450, 300, 600), v.pots.map { it.amount })
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(1, 2, 3), listOf(2, 3), listOf(3)), v.pots.map { it.eligible })
        assertEquals(listOf(300, 200, -400, -100), v.lastResults)
        assertEquals(listOf("主池 400：1 号位 一对 赢", "边池 1 450：2 号位 一对 赢", "边池 2 300：4 号位 一对 赢"),
            v.results.take(3))
        assertEquals(4, v.results.size)
        assertEquals(listOf(400, 450, 0, 900), (0 until 4).map { t.balance(it) })
        assertEquals(1750, (0 until 4).sumOf { t.balance(it) })
        assertTrue(v.seats.all { it.cards != null && it.handName == "一对" })
        assertTrue(v.seats[2].broke)
        assertTrue(t.waiting().containsAll(setOf(0, 1, 3)) && 2 !in t.waiting())
    }

    @Test fun sidePotsShownWhileHandIsLive() {
        val t = table("AS AH KS KH JS JH QS QH 2C 5D 8D 9C 3H", seats = 4)
        t.adjustBalance(0, -900)     // 0 号位总额 100
        t.ok(3, "r300")
        t.ok(0, "a")                 // 全下 100，不足 300
        val v = t.v()
        // 总投入 100 + 5 + 10 + 300 = 415；0 号位只能争夺 100 以内的部分
        assertEquals(listOf(215, 200), v.pots.map { it.amount })
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(1, 2, 3)), v.pots.map { it.eligible })
        assertEquals(415, t.chipsInPlay() - (0 until 4).sumOf { t.balance(it) })
    }

    @Test fun splitPotRemainderGoesToFirstWinnerAfterButton() {
        val t = table("2C 3D 4C 4D 2H 3S AC KD QH JS TD")
        t.ok(0, "c"); t.ok(1, "f"); t.ok(2, "k")
        t.checkDown()
        val v = t.v()
        // 底池 25 平分：12 余 1，按钮在 0 号位，后面最先的赢家是 3 号位
        assertEquals(listOf(2, -5, 3), v.lastResults)
        assertEquals(listOf("主池 25：1 号位、3 号位 顺子 平分"), v.results)
        assertEquals(listOf(1002, 995, 1003), (0 until 3).map { t.balance(it) })
        val s = requireNotNull(t.takeSettlement())
        assertEquals("第 1 手：3 号位 顺子 赢得 3；1 号位 顺子 赢得 2", s.summary)
    }

    @Test fun foldWinShowsEveryHandOnceSettled() {
        val t = table(S3)
        t.ok(0, "r30"); t.ok(1, "f"); t.ok(2, "f")
        val v = t.v()
        assertEquals(HoldemStreet.SETTLED, v.street)
        // 一手结束：包括弃牌者和未摊牌的赢家，所有人的牌都亮出
        assertEquals(listOf(cards("2C 3D"), cards("4C 4D"), cards("5C 6D")), v.seats.map { it.cards })
        for (viewer in listOf(0, 1, 2, DealSession.PUBLIC))
            assertEquals(v.seats.map { it.cards }, t.v(viewer).seats.map { it.cards }, "viewer $viewer")
        assertEquals(listOf("主池 45：1 号位 赢"), v.results)
        assertEquals(listOf(15, -5, -10), v.lastResults)
        assertEquals(0, v.board.size)
        assertEquals("第 1 手：1 号位 赢得 15", requireNotNull(t.takeSettlement()).summary)
    }

    @Test fun showdownShowsAllHandsIncludingFolded() {
        val t = table(S3)
        t.ok(0, "c"); t.ok(1, "f"); t.ok(2, "k")
        t.checkDown()
        val v = t.v()
        assertNotNull(v.seats[0].cards)
        assertNotNull(v.seats[2].cards)
        assertEquals(cards("4C 4D"), v.seats[1].cards)   // 弃牌者结束后也亮
        assertNotNull(v.seats[0].handName)
        assertNotNull(v.seats[1].handName)
    }

    @Test fun foldedSeatKeepsOwnCardsMidHandWithoutLeakingOthers() {
        val t = table(S3)
        t.ok(0, "c"); t.ok(1, "f")
        assertEquals(HoldemStreet.PREFLOP, t.v().street)
        assertEquals(cards("4C 4D"), t.v(1).seats[1].cards)
        assertNull(t.v(1).seats[0].cards)
        assertNull(t.v(1).seats[2].cards)
        assertNull(t.v().seats[1].cards)
        assertNull(t.v(0).seats[1].cards)
        // 下一局开始后，旧牌不再亮
        t.ok(2, "k"); t.checkDown()
        t.allNext()
        assertNull(t.v().seats.firstNotNullOfOrNull { it.cards })
        assertNull(t.v(0).seats[1].cards)
    }

    @Test fun allInRunsOutBoard() {
        val t = table(S2, seats = 2)
        t.ok(0, "a")
        t.ok(1, "c")
        val v = t.v()
        assertEquals(HoldemStreet.SETTLED, v.street)
        assertEquals(cards(BOARD), v.board)
        assertEquals(cards("2C 3D"), v.seats[0].cards)
        assertEquals(cards("4C 4D"), v.seats[1].cards)
        assertEquals(listOf(-1000, 1000), v.lastResults)
        assertEquals(listOf("主池 2000：2 号位 一对 赢"), v.results)
        assertTrue(v.seats[0].broke)
        assertTrue(t.waiting().isEmpty())      // 只剩一人有筹码：等待补码
        assertTrue(t.betweenHands)
        assertTrue(t.adjustBalance(0, 100))
        assertEquals(setOf(0, 1), t.waiting())
        t.allNext()
        assertEquals(2, t.v().hand)
    }

    @Test fun allInRunoutAcrossStreetsWithOneStackBehind() {
        // 三人：两人全下，第三人有筹码并跟注 → 只剩他不再行动，自动发完公共牌
        val t = table("AS AH KS KH 2C 3D 7S 8S 9H TD 4D", seats = 3)
        t.adjustBalance(0, -900)
        t.adjustBalance(1, -900)
        t.ok(0, "a")
        t.ok(1, "a")
        t.ok(2, "c")
        val v = t.v()
        assertEquals(HoldemStreet.SETTLED, v.street)
        assertEquals(5, v.board.size)
        assertEquals(0, v.lastResults.sum())
        assertEquals(listOf(200, -100, -100), v.lastResults)
        assertEquals(listOf(300, 0, 900), (0 until 3).map { t.balance(it) })
    }

    // ------------------------------------------------------------ blind levels, broke seats

    @Test fun blindLevelsDouble() {
        val rules = base.copy(blindLevelHands = 5, ante = 2)
        val t = HoldemTable(rules, 3, Random(1))
        for (h in 1..11) {
            val v = t.v()
            assertEquals(h, v.hand)
            val level = (h - 1) / 5
            assertEquals(5 shl level, v.smallBlind)
            assertEquals(10 shl level, v.bigBlind)
            assertEquals(3 * (2 shl level) + (15 shl level), v.pots.sumOf { it.amount })
            assertEquals(3000, t.chipsInPlay())
            t.foldOut()
            assertEquals(5 shl level, t.v().smallBlind)   // 结算时仍显示本手的盲注
            t.allNext()
        }
    }

    @Test fun brokeSeatSitsOutAndRejoinsAfterTopUp() {
        val t = HoldemTable(base, 3, Random(5))
        t.foldOut()
        t.adjustBalance(2, -(t.balance(2) - 5))
        assertTrue(t.v().seats[2].broke)
        assertEquals(setOf(0, 1), t.waiting())
        assertTrue(t.v(2).actions.isEmpty())
        t.allNext()
        var v = t.v()
        assertEquals(2, v.hand)
        assertFalse(v.seats[2].inHand)
        assertTrue(v.seats[2].broke)
        assertEquals(1, v.dealer)               // 两人对局：按钮位是小盲
        assertEquals(1, v.smallBlindSeat)
        assertEquals(0, v.bigBlindSeat)
        assertEquals(1, v.active)
        assertTrue(t.adjustBalance(2, 500))
        assertFalse(t.v().seats[2].broke)
        t.foldOut()
        assertEquals(setOf(0, 1, 2), t.waiting())
        t.allNext()
        v = t.v()
        assertEquals(3, v.hand)
        assertTrue(v.seats.all { it.inHand })
        assertEquals(2, v.dealer)
    }

    @Test fun stopsInSettledWithTooFewPlayersAndResumesAfterTopUp() {
        val t = HoldemTable(base, 3, Random(9))
        t.foldOut()
        t.adjustBalance(1, -(t.balance(1) - 5))
        t.adjustBalance(2, -(t.balance(2) - 5))
        assertTrue(t.waiting().isEmpty())
        assertTrue(t.betweenHands)
        assertTrue(t.v(0).actions.isEmpty())
        assertNull(t.timeoutMove(0))
        t.noChange(0, "n")
        assertTrue(t.adjustBalance(1, 100))
        assertEquals(setOf(0, 1), t.waiting())
        t.allNext()
        assertEquals(HoldemStreet.PREFLOP, t.v().street)
        assertEquals(2, t.v().hand)
    }

    @Test fun adjustBalanceRules() {
        val t = table(S3)
        val r = t.revision
        assertFalse(t.adjustBalance(0, -2000))
        assertFalse(t.adjustBalance(9, 10))
        assertEquals(r, t.revision)
        val before = t.v().pots.sumOf { it.amount }
        assertTrue(t.adjustBalance(0, 50))
        assertEquals(r + 1, t.revision)
        assertEquals(1050, t.balance(0))
        assertEquals(before, t.v().pots.sumOf { it.amount })   // 不影响已投入底池的筹码
        assertTrue(t.adjustBalance(0, -1050))                    // 可以降到 0
        assertEquals(0, t.balance(0))
    }

    // ------------------------------------------------------------ settlement, timeout, illegal moves

    @Test fun settlementIsZeroSumAndTakenOnce() {
        val t = table(S3)
        assertNull(t.takeSettlement())
        t.ok(0, "r100"); t.ok(1, "c"); t.ok(2, "f")
        t.checkDown()
        val s = requireNotNull(t.takeSettlement())
        assertEquals(1, s.hand)
        assertEquals(3, s.deltas.size)
        assertEquals(0, s.deltas.sum())
        assertTrue(s.summary.startsWith("第 1 手："), s.summary)
        assertContains(s.summary, "号位")
        assertNull(t.takeSettlement())
        assertEquals(s.deltas, t.v().lastResults)
        assertEquals(3000, (0 until 3).sumOf { t.balance(it) })
    }

    @Test fun timeoutMoves() {
        val t = table(S3)
        assertEquals("f", t.timeoutMove(0))
        assertNull(t.timeoutMove(1))
        assertNull(t.timeoutMove(DealSession.PUBLIC))
        t.ok(0, "c"); t.ok(1, "c")
        assertEquals("k", t.timeoutMove(2))
        t.foldOut()
        assertEquals("n", t.timeoutMove(0))
    }

    @Test fun illegalMovesChangeNothing() {
        val t = table(S3)
        t.noChange(0, "k")          // 要跟注不能过牌
        t.noChange(0, "n")
        t.noChange(2, "k")
        t.noChange(-1, "c")
        t.noChange(0, "")
        t.noChange(0, "r")
        t.noChange(0, "r020")
        t.ok(0, "c"); t.ok(1, "c"); t.ok(2, "k")
        t.noChange(1, "c")          // 翻牌圈没有要跟的注
        t.foldOut()
        t.noChange(0, "k")          // 结算阶段只能 Next
        t.ok(0, "n")
        t.noChange(0, "n")
    }

    @Test fun handNameOnlyAfterFlop() {
        val t = table(S2, seats = 2)
        assertNull(t.v(0).seats[0].handName)
        t.ok(0, "c"); t.ok(1, "k")
        assertEquals("高牌", t.v(0).seats[0].handName)
        assertEquals("一对", t.v(1).seats[1].handName)   // 4 4
        assertNull(t.v(0).seats[1].handName)
        assertNull(t.v().seats[0].handName)
    }

    // ------------------------------------------------------------ views

    @Test fun viewsNeverLeakHoleCards() {
        val t = table(S3)
        val secret = Card.encodeAll(cards("4C 4D"))
        assertFalse(secret in t.view(DealSession.PUBLIC))
        assertFalse(secret in t.view(0))
        assertFalse(secret in t.view(2))
        assertTrue(secret in t.view(1))
        assertTrue(t.v().seats.all { it.cards == null })
        assertTrue(t.v(0).seats.filter { it.seat != 0 }.all { it.cards == null })
        t.ok(0, "c"); t.ok(1, "c"); t.ok(2, "k")
        assertFalse(secret in t.view(DealSession.PUBLIC))
        assertFalse(secret in t.view(0))
        // 公共视图没有动作和跟注额
        val p = t.v()
        assertTrue(p.actions.isEmpty())
        assertEquals(0, p.toCall)
        assertEquals(0, p.minRaiseTo)
        assertEquals(0, p.maxRaiseTo)
        // 他人视图里的 toCall / 加注范围为 0
        assertEquals(0, t.v(0).toCall)
        assertEquals(0, t.v(2).minRaiseTo)
        assertTrue(t.v(2).actions.isEmpty())
    }

    @Test fun logKeepsRecentTwelveChineseLines() {
        val t = HoldemTable(base, 4, Random(3))
        repeat(8) { t.foldOut(); t.allNext() }
        val log = t.v().log
        assertTrue(log.size in 1..12)
        assertTrue(log.any { it.contains("号位") })
        val raw = t.encode()
        assertNotNull(HoldemTable.decode(raw, Random(1)))
    }

    @Test fun viewCodecRoundTripAndStrictness() {
        val t = HoldemTable(base.copy(ante = 5, limit = BettingLimit.POT_LIMIT), 4, Random(11))
        val rnd = Random(12)
        val levels = IntArray(4) { it % 3 }
        var steps = 0
        while (t.v().hand < 6 && steps++ < 3000) {
            for (viewer in -1 until 4) {
                val text = t.view(viewer)
                val d = requireNotNull(HoldemViewCodec.decode(text)) { text }
                assertEquals(text, d.encode())
                assertEquals(d, HoldemViewCodec.decode(d.encode()))
                assertEquals(viewer, d.viewer)
            }
            drive(t, rnd, levels, IntArray(1))
        }
        val text = t.view(1)
        assertNotNull(HoldemViewCodec.decode(text))
        assertNull(HoldemViewCodec.decode(""))
        assertNull(HoldemViewCodec.decode("HEV1"))
        assertNull(HoldemViewCodec.decode(text.replaceFirst("HEV1", "HEV2")))
        assertNull(HoldemViewCodec.decode(text.substringBeforeLast('|')))
        assertNull(HoldemViewCodec.decode("$text|0"))
        val f = text.split('|').toMutableList()
        f[2] = "9"                       // 视图座位超出座位数
        assertNull(HoldemViewCodec.decode(f.joinToString("|")))
        val g = text.split('|').toMutableList()
        g[5] = "7"                       // 街号越界
        assertNull(HoldemViewCodec.decode(g.joinToString("|")))
        val h = text.split('|').toMutableList()
        h[h.lastIndex - 6] = "ZZ"        // 座位手牌字段损坏
        assertNull(HoldemViewCodec.decode(h.joinToString("|")))
    }

    // ------------------------------------------------------------ save / restore

    @Test fun saveRestoreContinuesIdentically() {
        for (seed in 1..24) {
            val seats = 2 + seed % 8
            val limit = BettingLimit.entries[seed % 3]
            val rules = base.copy(limit = limit, ante = if (seed % 2 == 0) 2 else 0, blindLevelHands = if (seed % 5 == 0) 5 else 0)
            val t = HoldemTable(rules, seats, Random(seed))
            val rnd = Random(seed * 13)
            val levels = IntArray(seats) { (it + seed) % 3 }
            repeat(seed * 5) { drive(t, rnd, levels, IntArray(1)) }
            val enc = t.encode()
            val c = requireNotNull(HoldemTable.decode(enc, Random(999))) { "seed $seed" }
            assertEquals(enc, c.encode())
            assertEquals(t.revision, c.revision)
            val ra = Random(seed + 100)
            val rb = Random(seed + 100)
            // 恢复后继续打完当前一手（或停在结算时打完下一手）：行为逐步一致。
            // 每手结算时才用注入的随机数洗下一手的牌，所以结算之后的存档本来就允许不同。
            var done = false
            var steps = 0
            while (!done && steps++ < 400) {
                val w = t.waiting().firstOrNull()
                if (w == null) {
                    for (s in 0 until seats) if (t.balance(s) < 400) {
                        assertTrue(t.adjustBalance(s, 1000)); assertTrue(c.adjustBalance(s, 1000))
                    }
                } else {
                    assertEquals(t.waiting(), c.waiting())
                    val ma = requireNotNull(t.computerMove(w, levels[w], ra))
                    val mb = requireNotNull(c.computerMove(w, levels[w], rb))
                    assertEquals(ma, mb)
                    t.ok(w, ma); c.ok(w, mb)
                }
                for (viewer in -1 until seats) assertEquals(t.view(viewer), c.view(viewer))
                val sa = t.takeSettlement()
                assertEquals(sa, c.takeSettlement())
                if (sa != null) {
                    done = true
                    for (s in 0 until seats) assertEquals(t.balance(s), c.balance(s))
                } else assertEquals(t.encode(), c.encode())
            }
            assertTrue(done, "seed $seed never finished a hand")
        }
    }

    @Test fun decodeRejectsCorruptSaves() {
        val t = HoldemTable(base, 3, Random(4))
        val enc = t.encode()
        assertNotNull(HoldemTable.decode(enc, Random(1)))
        assertNull(HoldemTable.decode("", Random(1)))
        assertNull(HoldemTable.decode("HET1", Random(1)))
        assertNull(HoldemTable.decode(enc.replaceFirst("HET1", "HET2"), Random(1)))
        assertNull(HoldemTable.decode(enc.substringBeforeLast('|'), Random(1)))
        assertNull(HoldemTable.decode("$enc|0", Random(1)))
        val f = enc.split('|').toMutableList()
        f[17] = "ZZ" + f[17]                 // 牌堆里有非法牌
        assertNull(HoldemTable.decode(f.joinToString("|"), Random(1)))
        val g = enc.split('|').toMutableList()
        g[5] = "9"                           // 街号越界
        assertNull(HoldemTable.decode(g.joinToString("|"), Random(1)))
        val h = enc.split('|').toMutableList()
        h[2] = "10"                          // 座位数越界
        assertNull(HoldemTable.decode(h.joinToString("|"), Random(1)))
        val k = enc.split('|').toMutableList()
        k[9] = "-1"                          // 牌局进行中却没有行动座位
        assertNull(HoldemTable.decode(k.joinToString("|"), Random(1)))
    }

    // ------------------------------------------------------------ computer players

    @Test fun computerOnlyUsesItsViewAndNeverFoldsForFree() {
        val rnd = Random(77)
        for (level in 0..2) {
            repeat(40) {
                val t = HoldemTable(base, 4, Random(level * 100 + it))
                val a = t.av()
                val mv = requireNotNull(HoldemComputer.decide(a, level, rnd))
                assertTrue(mv in a.actions || mv is HoldemMove.Raise)
                assertNull(HoldemComputer.decide(t.v(), level, rnd))   // 公共视图没有可做的动作
                // 大盲有免费的过牌选择权时绝不弃牌
                val h = table(S2, seats = 2)
                h.ok(0, "c")
                val bb = h.av()
                assertContains(bb.actions, HoldemMove.Check)
                assertTrue(HoldemComputer.decide(bb, level, rnd) != HoldemMove.Fold)
            }
        }
    }

    @Test fun randomPlayAllLevelsNeverStuckAndConservesChips() {
        var seed = 0
        for (seats in listOf(2, 3, 4, 6, 9)) for (limit in BettingLimit.entries) {
            seed++
            simulate(seats, limit, seed, hands = 300)
        }
    }

    @Test fun randomPlayEveryLevelAlone() {
        for (level in 0..2) {
            for (seats in listOf(2, 5, 9)) {
                simulate(seats, BettingLimit.entries[(level + seats) % 3], 500 + level * 10 + seats, hands = 120, fixedLevel = level)
            }
        }
    }

    // ------------------------------------------------------------ fold reveal

    @Test fun foldRevealModes() {
        for (mode in FoldReveal.entries) {
            val t = table(S3, base.copy(foldReveal = mode))
            val folder = t.v().active
            val hole = requireNotNull(t.v(folder).seats[folder].cards)
            t.ok(folder, "f")
            val midHand = t.v().seats[folder].cards
            if (mode == FoldReveal.ON_FOLD) assertEquals(hole, midHand) else assertNull(midHand, "$mode mid-hand")
            t.foldOut()
            assertEquals(HoldemStreet.SETTLED, t.v().street)
            // 结束后无论规则如何，所有人（含弃牌者与未摊牌的赢家）都亮牌
            assertEquals(hole, t.v().seats[folder].cards, "$mode settled")
            assertTrue(t.v().seats.all { it.cards != null }, "$mode everyone shown")
        }
    }

    @Test fun foldRevealRulesStayReadableByOlderTables() {
        assertEquals("HE1|1000|5|10|0|0|0|0", HoldemRules().encode())
        for (mode in FoldReveal.entries) {
            val rules = HoldemRules(foldReveal = mode)
            assertEquals(rules, HoldemRules.decode(rules.encode()))
        }
        assertNull(HoldemRules.decode("HE1|1000|5|10|0|0|0|0|0"))
    }
}

/** 让等待中的第一个座位按电脑决策走一步（桌面卡住时给破产座位补码）。 */
private fun drive(t: HoldemTable, rnd: Random, levels: IntArray, topUps: IntArray) {
    val w = t.waiting()
    if (w.isEmpty()) {
        val v = t.v()
        assertEquals(HoldemStreet.SETTLED, v.street, "only SETTLED may have nobody to wait for")
        for (s in 0 until t.seats) if (t.balance(s) < 4 * v.bigBlind) {
            val add = maxOf(t.rules.initialBalance, 20 * v.bigBlind)
            assertTrue(t.adjustBalance(s, add))
            topUps[0] += add
        }
        return
    }
    val seat = w.first()
    val view = t.v(seat)
    val text = requireNotNull(t.computerMove(seat, levels[seat], rnd)) { "no move for seat $seat" }
    val move = requireNotNull(HoldemMove.decode(text))
    if (move is HoldemMove.Raise) {
        assertTrue(view.actions.any { it is HoldemMove.Raise }, "raise not offered")
        assertTrue(move.to in view.minRaiseTo..view.maxRaiseTo, "raise ${move.to} outside ${view.minRaiseTo}..${view.maxRaiseTo}")
        if (t.rules.limit == BettingLimit.FIXED_LIMIT) assertEquals(view.minRaiseTo, view.maxRaiseTo)
    } else {
        assertContains(view.actions, move)
    }
    t.ok(seat, text)
}

private fun simulate(seats: Int, limit: BettingLimit, seed: Int, hands: Int, fixedLevel: Int = -1) {
    val rules = HoldemRules(
        limit = limit,
        ante = if (seed % 2 == 0) 2 else 0,
        blindLevelHands = if (seed % 3 == 0) 50 else 0,
    )
    val t = HoldemTable(rules, seats, Random(seed))
    val rnd = Random(seed * 7 + 1)
    val levels = IntArray(seats) { if (fixedLevel >= 0) fixedLevel else rnd.nextInt(3) }
    val topUps = IntArray(1)
    val expectedBase = seats * rules.initialBalance
    var settled = 0
    var lastHand = 0
    var steps = 0
    while (settled < hands || t.v().street != HoldemStreet.SETTLED) {
        assertTrue(steps++ < 400_000, "stuck: seats=$seats limit=$limit seed=$seed")
        val before = t.v()
        // 偶尔在手间给某个座位补码，覆盖破产旁观/恢复
        if (before.street == HoldemStreet.SETTLED && rnd.nextInt(25) == 0) {
            val s = rnd.nextInt(seats)
            val add = rnd.nextInt(1, 2000)
            assertTrue(t.adjustBalance(s, add))
            topUps[0] += add
        }
        drive(t, rnd, levels, topUps)
        val v = t.v()
        assertEquals(expectedBase + topUps[0], t.chipsInPlay(), "chips not conserved: seats=$seats limit=$limit seed=$seed")
        for (viewer in listOf(DealSession.PUBLIC, rnd.nextInt(seats))) {
            val vv = if (viewer == DealSession.PUBLIC) v else t.v(viewer)
            if (v.street != HoldemStreet.SETTLED) {
                for (s in vv.seats) if (s.seat != viewer) assertNull(s.cards, "leak at seat ${s.seat}")
            } else {
                for (s in vv.seats) assertEquals(s.inHand, s.cards != null, "settled hand of seat ${s.seat} must be shown")
            }
        }
        t.takeSettlement()?.let {
            settled++
            assertEquals(0, it.deltas.sum())
            assertEquals(lastHand + 1, it.hand)
            lastHand = it.hand
        }
    }
    assertTrue(settled >= hands)
}
