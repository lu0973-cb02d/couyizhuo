package com.kc.board.shared.games.gomoku

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GomokuTest {
    @Test
    fun blackWinsHorizontalFive() {
        val game = GomokuGame()
        val moves = listOf(
            GomokuPoint(7, 0), GomokuPoint(0, 0),
            GomokuPoint(7, 1), GomokuPoint(0, 1),
            GomokuPoint(7, 2), GomokuPoint(0, 2),
            GomokuPoint(7, 3), GomokuPoint(0, 3),
            GomokuPoint(7, 4)
        )
        moves.forEach { point ->
            assertIs<GomokuMoveResult.Accepted>(game.place(point))
        }
        assertEquals(GomokuStatus.BLACK_WON, game.status)
        assertEquals(GomokuStone.BLACK, game.winner)
        assertEquals(5, game.winningLine.size)
    }

    @Test
    fun diagonalAndReverseDiagonalAreRecognized() {
        val game = GomokuGame()
        val moves = listOf(
            GomokuPoint(0, 4), GomokuPoint(0, 0),
            GomokuPoint(1, 3), GomokuPoint(0, 1),
            GomokuPoint(2, 2), GomokuPoint(0, 2),
            GomokuPoint(3, 1), GomokuPoint(0, 3),
            GomokuPoint(4, 0)
        )
        moves.forEach { assertIs<GomokuMoveResult.Accepted>(game.place(it)) }
        assertEquals(GomokuStatus.BLACK_WON, game.status)
        assertEquals(5, game.winningLine.size)
    }

    @Test
    fun rejectsOccupiedWrongTurnAndOutOfBoundsMoves() {
        val game = GomokuGame()
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.OUT_OF_BOUNDS),
            game.place(GomokuPoint(15, 0))
        )
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.OUT_OF_BOUNDS),
            game.place(GomokuPoint(-1, 0))
        )
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 7)))
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.OCCUPIED),
            game.place(GomokuPoint(7, 7), GomokuStone.WHITE)
        )
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.WRONG_TURN),
            game.place(GomokuPoint(6, 6), GomokuStone.BLACK)
        )
    }

    @Test
    fun expectedSequencePreventsReplay() {
        val game = GomokuGame()
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 7), expectedSequence = 1))
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.INVALID_SEQUENCE),
            game.place(GomokuPoint(7, 8), expectedSequence = 1)
        )
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 8), expectedSequence = 2))
    }

    @Test
    fun drawIsReportedOnLastCell() {
        val game = GomokuGame(size = 6)
        // A full 6x6 colouring with no monochromatic run of five. Moves are
        // submitted in player order, so black and white each receive 18 cells.
        val pattern = listOf(
            "WBWBWB",
            "WWWBBW",
            "BWBBWB",
            "BBWWWB",
            "WBBWBW",
            "WBBWBW"
        )
        val byStone = listOf(GomokuStone.BLACK, GomokuStone.WHITE)
        val cellsByStone = byStone.associateWith { stone ->
            pattern.flatMapIndexed { row, line ->
                line.mapIndexedNotNull { column, value ->
                    if ((stone == GomokuStone.BLACK && value == 'B') ||
                        (stone == GomokuStone.WHITE && value == 'W')
                    ) GomokuPoint(row, column) else null
                }
            }
        }
        val indexes = mutableMapOf(GomokuStone.BLACK to 0, GomokuStone.WHITE to 0)
        while (!game.isFinished) {
            val stone = game.turn
            val index = indexes.getValue(stone)
            val point = cellsByStone.getValue(stone)[index]
            assertIs<GomokuMoveResult.Accepted>(game.place(point, stone))
            indexes[stone] = index + 1
        }
        assertEquals(GomokuStatus.DRAW, game.status)
        assertNull(game.winner)
    }

    @Test
    fun undoRestoresTurnAndSequence() {
        val game = GomokuGame()
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 7)))
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 8)))
        assertTrue(game.undo())
        assertEquals(1, game.moveCount)
        assertEquals(GomokuStone.WHITE, game.turn)
        assertNull(game.stoneAt(7, 8))
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 8), expectedSequence = 2))
    }

    @Test
    fun resignDeclaresOpponentAndStopsMoves() {
        val game = GomokuGame()
        val result = game.resign()
        assertIs<GomokuResignResult.Accepted>(result)
        assertEquals(GomokuStone.WHITE, result.winner)
        assertEquals(GomokuStatus.RESIGNED, game.status)
        assertEquals(
            GomokuMoveResult.Rejected(GomokuRejectReason.GAME_FINISHED),
            game.place(GomokuPoint(7, 7))
        )
    }

    @Test
    fun aiOpensCenterAndBlocksImmediateThreat() {
        val game = GomokuGame()
        val ai = GomokuAi(GomokuStone.BLACK)
        assertEquals(GomokuPoint(7, 7), ai.chooseMove(game))
        val threat = GomokuGame()
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(0, 0)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(6, 0)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(0, 1)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(6, 1)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(0, 2)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(6, 2)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(1, 0)))
        assertIs<GomokuMoveResult.Accepted>(threat.place(GomokuPoint(6, 3)))
        // It is black's turn and white has an open four on row six.
        assertEquals(GomokuPoint(6, 4), GomokuAi(GomokuStone.BLACK).chooseMove(threat))
    }

    @Test
    fun copyKeepsIndependentState() {
        val game = GomokuGame()
        assertIs<GomokuMoveResult.Accepted>(game.place(GomokuPoint(7, 7)))
        val copy = game.copy()
        assertNotNull(copy.stoneAt(7, 7))
        assertIs<GomokuMoveResult.Accepted>(copy.place(GomokuPoint(7, 8)))
        assertFalse(game.stoneAt(7, 8) != null)
    }
}

