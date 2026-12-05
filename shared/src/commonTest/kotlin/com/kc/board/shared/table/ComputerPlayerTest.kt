package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import kotlin.random.Random
import kotlin.test.*

class ComputerPlayerTest {
    @Test fun allThreeXiangqiLevelsReturnLegalMovesWithoutChangingPosition() {
        for (level in 0..2) {
            val game = TableSession(TableGame.XIANGQI)
            val before = game.encode()
            val choice = game.planComputerTurn(level)()
            assertEquals(before, game.encode())
            assertIs<TableAction.Move>(choice)
            assertTrue(game.apply(choice))
            assertTrue(game.apply(assertNotNull(game.aiAction(level))))
            assertEquals(game.encode(), TableSession.decode(game.encode())?.encode())
        }
    }

    @Test fun computerCapturesAnUndefendedChariot() {
        val s = ChessState.fromPieces(ChessSide.RED, listOf(
            ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
            ChessPosition(3, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
            ChessPosition(8, 7) to ChessPiece(ChessSide.RED, ChessPieceType.CHARIOT),
            ChessPosition(8, 1) to ChessPiece(ChessSide.BLACK, ChessPieceType.CHARIOT)
        ).toMap())
        assertEquals(TableAction.Move(8, 7, 8, 1), XiangqiComputer(2).choose(s))
    }

    @Test fun flightComputerUsesExactlyTheInjectedDieAtEveryLevel() {
        for (level in 0..2) {
            val game = TableSession(TableGame.LUDO, 2)
            val reference = Random(53)
            val actual = Random(53)
            repeat(50) {
                assertEquals(TableAction.Roll(reference.nextInt(1, 7)), game.planComputerTurn(level, actual)())
            }
        }
    }

    @Test fun flightComputersFinishTwoThreeAndFourPlayerGames() {
        for (count in 2..4) {
            val game = TableSession(TableGame.LUDO, count)
            val random = Random(100 + count)
            while (!game.finished && game.revision < 4000) {
                val action = assertNotNull(game.planComputerTurn(game.turnSeat % 3, random)())
                assertTrue(game.apply(action))
            }
            assertTrue(game.finished)
            assertNotNull(game.winnerSeat)
            assertEquals(game.encode(), TableSession.decode(game.encode())?.encode())
            assertNull(game.aiAction())
        }
    }

    @Test fun undoOneHumanDecisionAlsoRemovesComputerReplies() {
        val game = TableSession(TableGame.XIANGQI)
        val before = game.encode()
        assertFalse(game.canUndoToSeat(0))
        assertTrue(game.apply(TableAction.Move(0, 6, 0, 5)))
        assertTrue(game.apply(assertNotNull(game.aiAction(0))))
        assertTrue(game.canUndoToSeat(0))
        assertTrue(game.undoToSeat(0))
        assertEquals(before, game.encode())
        assertFalse(game.undoToSeat(0))
    }
}
