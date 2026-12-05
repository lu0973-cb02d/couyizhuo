package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import kotlin.random.Random
import kotlin.test.*

class XiangqiComputerRulesTest {
    private fun king(side: ChessSide) = ChessPiece(side, ChessPieceType.KING)
    private fun chariot(side: ChessSide) = ChessPiece(side, ChessPieceType.CHARIOT)
    private fun pos(x: Int, y: Int) = ChessPosition(x, y)

    private fun play(game: ChineseChessGame, fx: Int, fy: Int, tx: Int, ty: Int) =
        assertTrue(game.play(pos(fx, fy), pos(tx, ty)), "illegal $fx,$fy->$tx,$ty")

    /** Red chariot checks the black king forever: (0,0) check, K(4,1), (0,1) check, K(4,0). */
    private fun warnedPerpetualCheck(): ChineseChessGame {
        val start = ChessState.fromPieces(ChessSide.RED, mapOf(
            pos(3, 9) to king(ChessSide.RED), pos(4, 0) to king(ChessSide.BLACK), pos(0, 5) to chariot(ChessSide.RED)))
        val game = ChineseChessGame(start)
        play(game, 0, 5, 0, 0); play(game, 4, 0, 4, 1)
        var guard = 0
        while (game.repetition?.warnedSide != ChessSide.RED && guard++ < 20) {
            if (game.state.sideToMove == ChessSide.RED) {
                val y = if (game.state.pieceAt(0, 0) != null) 1 else 0
                val from = if (game.state.pieceAt(0, 0) != null) pos(0, 0) else pos(0, 1)
                play(game, from.x, from.y, 0, y)
            } else {
                val ky = if (game.state.pieceAt(4, 0) != null) 1 else 0
                play(game, 4, 1 - ky, 4, ky)
            }
        }
        assertEquals(ChessSide.RED, game.repetition?.warnedSide)
        if (game.state.sideToMove == ChessSide.BLACK) {
            val ky = if (game.state.pieceAt(4, 0) != null) 1 else 0
            play(game, 4, 1 - ky, 4, ky)
        }
        assertEquals(ChessSide.RED, game.state.sideToMove)
        return game
    }

    @Test fun warnedComputerVariesInsteadOfLosingByPerpetualCheck() {
        for (level in 0..2) {
            val game = warnedPerpetualCheck()
            val choice = assertNotNull(XiangqiComputer(level).choose(game.state, game.copy()))
            val before = game.state
            assertTrue(game.play(pos(choice.fromX, choice.fromY), pos(choice.toX, choice.toY)))
            assertNotEquals(ChessGameStatus.BLACK_WON, game.status(), "level $level repeated the foul")
            assertNotEquals(ChessSide.RED, game.repetition?.lossSide)
            assertEquals(before.sideToMove.opposite(), game.state.sideToMove)
        }
    }

    @Test fun repetitionAwarenessDoesNotMutateTheSuppliedGameOrSession() {
        val game = warnedPerpetualCheck()
        val copy = game.copy()
        val snapshot = game.state
        XiangqiComputer(1).choose(game.state, copy)
        assertEquals(snapshot, copy.state)
        assertEquals(game.repetition, copy.repetition)
        val session = TableSession(TableGame.XIANGQI)
        val plan = session.planComputerTurn(1)
        val before = session.encode()
        val action = assertNotNull(plan())
        assertEquals(before, session.encode())
        assertTrue(session.apply(action))
    }

    @Test fun computerFindsTheStalemateWin() {
        val s = ChessState.fromPieces(ChessSide.RED, mapOf(
            pos(5, 9) to king(ChessSide.RED), pos(3, 0) to king(ChessSide.BLACK), pos(4, 8) to chariot(ChessSide.RED)))
        for (level in 0..2) {
            val choice = assertNotNull(XiangqiComputer(level).choose(s))
            assertEquals(TableAction.Move(4, 8, 4, 1), choice, "level $level")
        }
        val game = ChineseChessGame(s)
        assertEquals(TableAction.Move(4, 8, 4, 1), XiangqiComputer(0).choose(s, game.copy()))
        play(game, 4, 8, 4, 1)
        assertEquals(ChessGameStatus.RED_WON, game.status())
    }

    @Test fun leafStalemateIsEvaluatedAsLoss() {
        // Depth 1 at level 0: the reply search is a leaf, so only the leaf check sees the stalemate.
        val s = ChessState.fromPieces(ChessSide.RED, mapOf(
            pos(5, 9) to king(ChessSide.RED), pos(3, 0) to king(ChessSide.BLACK), pos(4, 8) to chariot(ChessSide.RED)))
        val engine = ChineseChessEngine()
        val stalemated = s.afterCandidate(assertNotNull(engine.findMove(s, pos(4, 8), pos(4, 1))))
        assertFalse(engine.hasLegalMove(stalemated))
        assertFalse(engine.isInCheck(stalemated, ChessSide.BLACK))
        assertTrue(engine.hasLegalMove(s))
    }

    @Test fun copyIsIndependentAndKeepsRepetitionState() {
        val game = warnedPerpetualCheck()
        val copy = game.copy()
        assertEquals(game.repetition, copy.repetition)
        val move = copy.legalMoves().first()
        assertTrue(copy.play(move))
        assertNotEquals(game.state, copy.state)
        assertEquals(ChessSide.RED, game.state.sideToMove)
    }

    @Test fun hardLevelDecisionTimeStaysBounded() {
        var worst = 0L
        val times = mutableListOf<Long>()
        for (seed in 1..6) {
            val game = ChineseChessGame()
            val random = Random(seed)
            repeat(14 + seed * 2) {
                val moves = game.legalMoves()
                if (moves.isNotEmpty() && game.status() == ChessGameStatus.ONGOING) game.play(moves[random.nextInt(moves.size)])
            }
            if (game.status() != ChessGameStatus.ONGOING) continue
            val t0 = kotlin.time.TimeSource.Monotonic.markNow()
            val choice = XiangqiComputer(2).choose(game.state, game.copy())
            val ms = t0.elapsedNow().inWholeMilliseconds
            assertNotNull(choice)
            times += ms
            worst = maxOf(worst, ms)
        }
        println("XIANGQI_HARD_DECISION_MS=$times worst=$worst")
        assertTrue(worst < 15_000, "worst decision took $worst ms")
    }
}
