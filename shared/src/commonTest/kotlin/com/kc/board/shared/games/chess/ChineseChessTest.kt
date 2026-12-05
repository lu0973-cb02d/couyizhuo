package com.kc.board.shared.games.chess

import kotlin.test.Test

class ChineseChessTest {
    @Test
    fun initialLayoutIsComplete() {
        val state = ChessState.initial()
        check(state.board.count { it != null } == 32)
        check(state.pieceAt(4, 9) == ChessPiece(ChessSide.RED, ChessPieceType.KING))
        check(state.pieceAt(4, 0) == ChessPiece(ChessSide.BLACK, ChessPieceType.KING))
        check(state.pieceAt(1, 7) == ChessPiece(ChessSide.RED, ChessPieceType.CANNON))
        check(state.pieceAt(4, 6) == ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER))
    }

    @Test
    fun horseLegIsBlocked() {
        val horse = ChessPiece(ChessSide.RED, ChessPieceType.HORSE)
        val king = ChessPiece(ChessSide.RED, ChessPieceType.KING)
        val enemyKing = ChessPiece(ChessSide.BLACK, ChessPieceType.KING)
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to king,
                ChessPosition(4, 0) to enemyKing,
                ChessPosition(4, 8) to horse,
                ChessPosition(4, 7) to ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER)
            )
        )
        val moves = ChineseChessEngine().legalMovesFrom(state, ChessPosition(4, 8))
        check(moves.none { it.to == ChessPosition(3, 6) || it.to == ChessPosition(5, 6) })
    }

    @Test
    fun elephantCannotCrossRiver() {
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(2, 5) to ChessPiece(ChessSide.RED, ChessPieceType.ELEPHANT)
            )
        )
        val moves = ChineseChessEngine().legalMovesFrom(state, ChessPosition(2, 5))
        check(moves.none { it.to.y < 5 })
    }

    @Test
    fun cannonNeedsExactlyOneScreen() {
        val cannon = ChessPiece(ChessSide.RED, ChessPieceType.CANNON)
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(4, 5) to ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER),
                ChessPosition(0, 5) to cannon,
                ChessPosition(0, 3) to ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER),
                ChessPosition(0, 1) to ChessPiece(ChessSide.BLACK, ChessPieceType.SOLDIER)
            )
        )
        val moves = ChineseChessEngine().legalMovesFrom(state, ChessPosition(0, 5))
        check(moves.any { it.to == ChessPosition(0, 1) && it.captured?.side == ChessSide.BLACK })
        check(moves.none { it.to == ChessPosition(0, 0) })
    }

    @Test
    fun soldierGetsSidewaysMoveAfterRiver() {
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(4, 5) to ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER),
                ChessPosition(4, 4) to ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER)
            )
        )
        val moves = ChineseChessEngine().legalMovesFrom(state, ChessPosition(4, 4))
        check(moves.any { it.to == ChessPosition(3, 4) })
        check(moves.any { it.to == ChessPosition(5, 4) })
        check(moves.any { it.to == ChessPosition(4, 3) })
    }

    @Test
    fun soldierAttackRequiresSameFile() {
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(8, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(0, 8) to ChessPiece(ChessSide.BLACK, ChessPieceType.SOLDIER)
            )
        )
        check(!ChineseChessEngine().isInCheck(state, ChessSide.RED))
    }

    @Test
    fun flyingGeneralIsCheck() {
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING)
            )
        )
        val engine = ChineseChessEngine()
        check(engine.isInCheck(state, ChessSide.RED))
        check(engine.isInCheck(state, ChessSide.BLACK))
    }

    @Test
    fun movesLeavingKingInCheckAreFiltered() {
        val state = ChessState.fromPieces(
            ChessSide.RED,
            mapOf(
                ChessPosition(4, 9) to ChessPiece(ChessSide.RED, ChessPieceType.KING),
                ChessPosition(4, 0) to ChessPiece(ChessSide.BLACK, ChessPieceType.KING),
                ChessPosition(4, 5) to ChessPiece(ChessSide.BLACK, ChessPieceType.CHARIOT),
                ChessPosition(4, 8) to ChessPiece(ChessSide.RED, ChessPieceType.ADVISOR)
            )
        )
        val moves = ChineseChessEngine().legalMovesFrom(state, ChessPosition(4, 8))
        check(moves.isEmpty())
    }

    @Test
    fun undoAndRedoRoundTrip() {
        val game = ChineseChessGame()
        val initial = game.state
        check(game.play(ChessPosition(0, 6), ChessPosition(0, 5)))
        check(game.state != initial)
        check(game.undo())
        check(game.state == initial)
        check(game.redo())
        check(game.state != initial)
    }
}
