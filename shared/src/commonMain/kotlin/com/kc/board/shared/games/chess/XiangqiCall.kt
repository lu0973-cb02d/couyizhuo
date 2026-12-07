package com.kc.board.shared.games.chess

/** What the table calls out after a xiangqi move, strongest first. */
enum class XiangqiCall(val words: String) {
    /** The side to move is in check and has no legal move. */
    MATE("绝杀"),

    /** The side to move has no legal move without being in check (困毙, also a loss). */
    STALEMATE("困毙"),

    /** The move gives check. */
    CHECK("将军"),

    /** The move takes a piece. */
    CAPTURE("吃");

    companion object {
        /**
         * The call for the move that turned [before] into [after], or null for a quiet move.
         * Only a single ply forward is announced: restored games and jumps between snapshots stay silent.
         */
        fun of(before: ChessState?, after: ChessState, engine: ChineseChessEngine = ChineseChessEngine()): XiangqiCall? {
            if (before == null || before.ply + 1 != after.ply) return null
            val side = after.sideToMove
            val check = engine.isInCheck(after, side)
            if (!engine.hasLegalMove(after)) return if (check) MATE else STALEMATE
            if (check) return CHECK
            // A piece of the side to move vanished: it was taken.
            val mine = { s: ChessState -> s.board.count { it?.side == side } }
            return if (mine(after) < mine(before)) CAPTURE else null
        }
    }
}
