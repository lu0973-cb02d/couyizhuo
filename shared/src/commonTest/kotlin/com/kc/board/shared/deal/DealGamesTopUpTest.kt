package com.kc.board.shared.deal

import com.kc.board.shared.table.TableGame
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DealGamesTopUpTest {
    private fun settledTable(game: TableGame, seats: Int): Pair<String, DealSession> {
        val rules = DealGames.defaultRules(game)
        val table = checkNotNull(DealGames.create(game, rules, seats, Random(7)))
        val random = Random(8)
        var guard = 0
        while (!table.betweenHands && guard++ < 2000) {
            val seat = table.waiting().min()
            check(table.act(seat, checkNotNull(table.computerMove(seat, 1, random))))
        }
        assertTrue(table.betweenHands)
        return rules to table
    }

    @Test fun brokeComputersAreToppedUpBetweenHands() {
        for (game in listOf(TableGame.ZHAJINHUA, TableGame.HOLDEM, TableGame.BLACKJACK)) {
            val (rules, table) = settledTable(game, 3)
            assertTrue(table.adjustBalance(1, -table.balance(1)), "$game drain")
            assertTrue(DealGames.broke(game, table, 1), "$game seat 1 should be broke")
            val topUps = DealGames.topUpComputers(game, rules, table, listOf(1, 2))
            assertEquals(listOf(1 to DealGames.initialBalance(game, rules)), topUps.filter { it.first == 1 }, "$game")
            assertEquals(DealGames.initialBalance(game, rules), table.balance(1), "$game")
            assertTrue(DealGames.topUpComputers(game, rules, table, listOf(1)).isEmpty(), "$game second call")
        }
    }

    @Test fun pointGamesNeverTopUp() {
        val (rules, table) = settledTable(TableGame.DOUDIZHU, 3)
        assertTrue(DealGames.topUpComputers(TableGame.DOUDIZHU, rules, table, listOf(1, 2)).isEmpty())
    }
}
