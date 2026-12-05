package com.kc.board.ui

import com.kc.board.shared.games.ludo.LudoTurnPhase
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightResultTest {
    // A signed Android 1.1.4 player rolled 97 times. On the 95th roll both unfinished
    // red planes were exactly one step from home, so the six granted another roll.
    private val recordedGame = requireNotNull(javaClass.getResource("/flight-97-rolls.kb2")).readText().trim()

    private fun afterSixNearHome(): TableSession {
        val lastTwoFinishes = "|0:d1|0:f2|0:d1|0:f3"
        check(recordedGame.endsWith(lastTwoFinishes))
        return requireNotNull(TableSession.decode(recordedGame.removeSuffix(lastTwoFinishes)))
    }

    @Test fun actualRollWithoutALegalMoveExplainsTheExtraTurn() {
        val game = afterSixNearHome()
        val position = requireNotNull(game.ludo)
        assertEquals(75, position.turnNumber)
        assertEquals(2, position.currentPlayer.finishedCount)
        assertEquals(LudoTurnPhase.NEED_ROLL, position.phase)
        assertEquals("红方掷出 6 点 · 没有飞机可行动，可再掷一次", flightResult(position))
        assertTrue(game.apply(TableAction.Roll(1)))
        assertEquals("红方掷出 1 点", flightResult(requireNotNull(game.ludo)))
        assertTrue(game.apply(TableAction.Fly(2)))
        assertTrue(game.apply(TableAction.Roll(1)))
        assertTrue(game.apply(TableAction.Fly(3)))
        assertEquals(recordedGame, game.encode())
        assertTrue(game.finished)
        assertEquals(0, game.winnerSeat)
    }

    @Test fun thirdSixEndsTheTurnWhenThereWasNothingToMove() {
        val game = afterSixNearHome()
        assertTrue(game.apply(TableAction.Roll(6)))
        assertEquals("红方掷出 6 点 · 没有飞机可行动，可再掷一次", flightResult(requireNotNull(game.ludo)))
        assertTrue(game.apply(TableAction.Roll(6)))
        assertEquals(1, game.turnSeat)
        assertEquals("红方掷出 6 点 · 连续三次六点，回合结束", flightResult(requireNotNull(game.ludo)))
    }

    @Test fun thirdSixStillExplainsTheReturnOfPlanesThatFlew() {
        val game = TableSession(TableGame.LUDO, 2)
        for (plane in 0..1) {
            assertTrue(game.apply(TableAction.Roll(6)))
            assertTrue(game.apply(TableAction.Fly(plane)))
        }
        assertTrue(game.apply(TableAction.Roll(6)))
        assertEquals(1, game.turnSeat)
        assertEquals("红方掷出 6 点 · 连续三次六点，本轮移动的飞机返航", flightResult(requireNotNull(game.ludo)))
    }

    @Test fun aMissedTakeoffPassesAndAnOrdinarySixOffersAChoice() {
        val game = TableSession(TableGame.LUDO, 2)
        assertTrue(game.apply(TableAction.Roll(2)))
        assertEquals(1, game.turnSeat)
        assertEquals("红方掷出 2 点 · 没有飞机可行动", flightResult(requireNotNull(game.ludo)))
        assertTrue(game.apply(TableAction.Roll(6)))
        assertEquals(LudoTurnPhase.NEED_MOVE, requireNotNull(game.ludo).phase)
        assertEquals("黄方掷出 6 点", flightResult(requireNotNull(game.ludo)))
    }
}
