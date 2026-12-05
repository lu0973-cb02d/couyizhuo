package com.kc.board.shared.games.chess

import kotlin.test.*

class ChessAdjudicationTest {
    private fun p(x: Int, y: Int) = ChessPosition(x, y)
    private val red = ChessSide.RED
    private val black = ChessSide.BLACK
    private fun diagram(vararg pieces: Pair<ChessPosition, ChessPiece>, turn: ChessSide = red) =
        ChessState.fromPieces(turn, pieces.toMap())
    private fun king(side: ChessSide) = ChessPiece(side, ChessPieceType.KING)
    private fun rook(side: ChessSide) = ChessPiece(side, ChessPieceType.CHARIOT)

    @Test fun initialPerftThroughThreePlies() {
        val engine = ChineseChessEngine()
        fun count(state: ChessState, depth: Int): Int {
            val moves = engine.legalMoves(state)
            return if (depth == 1) moves.size else moves.sumOf { count(state.apply(it), depth - 1) }
        }
        assertEquals(listOf(44, 1920, 79666), (1..3).map { count(ChessState.initial(), it) })
    }

    @Test fun checkmateAndStalemateAreBothLosses() {
        val e = ChineseChessEngine()
        val quiet = diagram(p(3,9) to king(red), p(4,0) to king(black),
            p(3,2) to rook(red), p(5,2) to rook(red), p(8,1) to rook(red), turn = black)
        assertFalse(e.isInCheck(quiet, black))
        assertEquals(ChessGameStatus.RED_WON, e.status(quiet))
        val mate = diagram(p(3,9) to king(red), p(4,0) to king(black),
            p(0,0) to rook(red), p(8,1) to rook(red), turn = black)
        assertTrue(e.isCheckmate(mate))
        assertEquals(ChessGameStatus.RED_WON, e.status(mate))
    }

    @Test fun forgedMoveCannotChangeHistory() {
        val game = ChineseChessGame()
        val start = game.state
        val move = game.legalMoves().first()
        assertFalse(game.play(move.copy(captured = king(black))))
        assertFalse(game.play(move.copy(moved = rook(black))))
        assertEquals(start, game.state)
        assertFalse(game.canUndo())
    }

    @Test fun publicStateRejectsPieceTeleportation() {
        val s = ChessState.initial()
        val from = p(0,9)
        val to = p(0,0)
        assertFailsWith<IllegalArgumentException> { s.apply(ChessMove(from,to,s.pieceAt(from)!!,s.pieceAt(to))) }
        assertEquals(32,s.board.count { it != null })
    }

    @Test fun onlyDefendersAndGeneralsAreAnImmediateDraw() {
        val s = diagram(p(3,9) to king(red), p(4,0) to king(black),
            p(3,0) to ChessPiece(black,ChessPieceType.ADVISOR), p(2,9) to ChessPiece(red,ChessPieceType.ELEPHANT))
        assertEquals(ChessGameStatus.DRAW,ChineseChessGame(s).status())
    }

    @Test fun aHundredEffectiveHalfMovesWithoutCaptureDraw() {
        val game = ChineseChessGame()
        val engine = ChineseChessEngine()
        val rng = kotlin.random.Random(8631)
        val visited = mutableSetOf(game.state.board to game.state.sideToMove)
        repeat(100) {
            val move = game.legalMoves().filter { candidate ->
                candidate.captured == null && game.state.afterCandidate(candidate).let { next ->
                    !engine.isInCheck(next,next.sideToMove) && (next.board to next.sideToMove) !in visited
                }
            }.random(rng)
            assertTrue(game.play(move))
            visited += game.state.board to game.state.sideToMove
            if (it < 99) assertEquals(ChessGameStatus.ONGOING,game.status())
        }
        assertEquals(ChessGameStatus.DRAW,game.status())
        assertTrue(game.undo())
        assertEquals(ChessGameStatus.ONGOING,game.status())
    }

    @Test fun quietRepeatedHorseMovesDrawAndCanBeUndone() {
        val game = ChineseChessGame()
        fun cycle() {
            assertTrue(game.play(p(1,9),p(2,7)))
            assertTrue(game.play(p(1,0),p(2,2)))
            assertTrue(game.play(p(2,7),p(1,9)))
            assertTrue(game.play(p(2,2),p(1,0)))
        }
        repeat(2) { cycle() }
        assertEquals(ChessGameStatus.DRAW, game.status())
        assertTrue(game.legalMoves().isEmpty())
        assertTrue(game.undo())
        assertEquals(ChessGameStatus.ONGOING, game.status())
        assertTrue(game.redo())
        assertEquals(ChessGameStatus.DRAW, game.status())
    }

    @Test fun onlyThePerpetualCheckerIsWarnedThenLoses() {
        val game = ChineseChessGame(diagram(p(3,9) to king(red), p(4,0) to king(black), p(5,1) to rook(red)))
        fun cycle() {
            assertTrue(game.play(p(5,1),p(4,1)))
            assertTrue(game.play(p(4,0),p(5,0)))
            assertTrue(game.play(p(4,1),p(5,1)))
            assertTrue(game.play(p(5,0),p(4,0)))
        }
        repeat(2) { cycle() }
        assertEquals(red, game.repetition?.warnedSide)
        assertEquals(ChessGameStatus.ONGOING, game.status())
        cycle()
        assertEquals(red, game.repetition?.lossSide)
        assertEquals(ChessGameStatus.BLACK_WON, game.status())
        assertTrue(game.undo())
        assertEquals(ChessGameStatus.ONGOING, game.status())
        assertFalse(game.play(p(5,0),p(3,0))) // the general may move only one step
        assertTrue(game.redo())
    }

    @Test fun perpetualChaseDistinguishesProtectionAndTracksTheSameHorse() {
        fun run(protected: Boolean): ChineseChessGame {
            val pieces = mutableListOf(p(4,9) to king(red), p(3,0) to king(black),
                p(1,7) to rook(red), p(2,2) to ChessPiece(black, ChessPieceType.HORSE))
            if (protected) pieces += p(0,2) to rook(black)
            val game = ChineseChessGame(diagram(*pieces.toTypedArray()))
            fun cycle() {
                assertTrue(game.play(p(1,7),p(2,7)))
                assertTrue(game.play(p(2,2),p(1,4)))
                assertTrue(game.play(p(2,7),p(1,7)))
                assertTrue(game.play(p(1,4),p(2,2)))
            }
            repeat(2) { cycle() }
            if (!protected) {
                assertEquals(red, game.repetition?.warnedSide)
                cycle()
            }
            return game
        }
        assertEquals(ChessGameStatus.BLACK_WON, run(false).status())
        assertEquals(ChessGameStatus.DRAW, run(true).status())
    }
}
