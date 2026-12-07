package com.kc.board.shared.games.chess

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class XiangqiCallTest {
    private val engine = ChineseChessEngine()

    private fun play(state: ChessState, fx: Int, fy: Int, tx: Int, ty: Int): ChessState =
        state.apply(engine.findMove(state, ChessPosition(fx, fy), ChessPosition(tx, ty))!!)

    private fun p(side: ChessSide, type: ChessPieceType) = ChessPiece(side, type)

    @Test
    fun quietMovesAreNotCalled() {
        val start = ChessState.initial()
        assertNull(XiangqiCall.of(start, play(start, 1, 7, 4, 7)))
    }

    @Test
    fun takingAPieceIsCalled() {
        val start = ChessState.initial()
        // The red cannon jumps the black cannon on file B and takes the horse.
        assertEquals(XiangqiCall.CAPTURE, XiangqiCall.of(start, play(start, 1, 7, 1, 0)))
    }

    @Test
    fun checkIsCalled() {
        val before = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(3, 0) to p(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(5, 9) to p(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(0, 5) to p(ChessSide.RED, ChessPieceType.CHARIOT),
            ),
            ply = 20,
        )
        assertEquals(XiangqiCall.CHECK, XiangqiCall.of(before, play(before, 0, 5, 3, 5)))
    }

    @Test
    fun checkmateIsCalled() {
        val before = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(3, 0) to p(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(5, 9) to p(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(0, 1) to p(ChessSide.RED, ChessPieceType.CHARIOT),
                ChessPosition(8, 5) to p(ChessSide.RED, ChessPieceType.CHARIOT),
            ),
            ply = 30,
        )
        assertEquals(XiangqiCall.MATE, XiangqiCall.of(before, play(before, 8, 5, 8, 0)))
    }

    @Test
    fun stalemateIsCalled() {
        val before = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(3, 0) to p(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(4, 9) to p(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(0, 5) to p(ChessSide.RED, ChessPieceType.CHARIOT),
            ),
            ply = 40,
        )
        assertEquals(XiangqiCall.STALEMATE, XiangqiCall.of(before, play(before, 0, 5, 0, 1)))
    }

    @Test
    fun capturingWithCheckIsCalledCheck() {
        val before = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(3, 0) to p(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(3, 5) to p(ChessSide.BLACK, ChessPieceType.SOLDIER),
                ChessPosition(5, 9) to p(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(0, 5) to p(ChessSide.RED, ChessPieceType.CHARIOT),
            ),
            ply = 50,
        )
        assertEquals(XiangqiCall.CHECK, XiangqiCall.of(before, play(before, 0, 5, 3, 5)))
    }

    @Test
    fun onlyASinglePlyForwardIsCalled() {
        val start = ChessState.initial()
        val taken = play(start, 1, 7, 1, 0)
        assertNull(XiangqiCall.of(null, taken))
        assertNull(XiangqiCall.of(taken, taken))
        assertNull(XiangqiCall.of(start, play(taken, 0, 3, 0, 4).let { play(it, 0, 9, 0, 8) }))
    }
}
