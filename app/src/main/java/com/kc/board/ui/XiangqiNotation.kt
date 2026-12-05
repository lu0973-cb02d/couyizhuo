package com.kc.board.ui

import com.kc.board.shared.games.chess.*
import kotlin.math.abs

private fun pieceValue(type: ChessPieceType): Int =
    when (type) {
        ChessPieceType.KING -> 1000
        ChessPieceType.CHARIOT -> 90
        ChessPieceType.CANNON -> 45
        ChessPieceType.HORSE -> 40
        ChessPieceType.ADVISOR -> 20
        ChessPieceType.ELEPHANT -> 20
        ChessPieceType.SOLDIER -> 10
    }

/**
 * Pieces each side has captured: the opponent's starting army minus what is still on the board,
 * counted per piece kind and ordered by material value (descending).
 */
internal fun capturedBy(state: ChessState): Map<ChessSide, List<ChessPiece>> {
    fun count(board: List<ChessPiece?>) = board.filterNotNull().groupingBy { it }.eachCount()
    val start = count(ChessState.initial().board)
    val now = count(state.board)
    fun lost(side: ChessSide): List<ChessPiece> =
        start.entries
            .filter { it.key.side == side }
            .flatMap { (piece, n) -> List((n - (now[piece] ?: 0)).coerceAtLeast(0)) { piece } }
            .sortedWith(compareBy({ -pieceValue(it.type) }, { it.type.ordinal }))
    return mapOf(ChessSide.RED to lost(ChessSide.BLACK), ChessSide.BLACK to lost(ChessSide.RED))
}

private const val redDigits = "一二三四五六七八九"

/**
 * Replays an encoded session (`KB2|XIANGQI|2|0:m1,7,1,0|...`) from the initial position and
 * returns one traditional file-based notation entry per move, e.g. 炮二平五 or 馬8进7.
 * Red counts files in Chinese numerals from its own right; black counts 1..9 from its own right.
 * Replay stops at the first move that is not legal.
 */
internal fun xiangqiNotation(encodedSession: String): List<String> {
    val fields = encodedSession.split('|')
    if (fields.size < 3 || fields[0] != "KB2" || fields[1] != "XIANGQI") return emptyList()
    val engine = ChineseChessEngine()
    var state = ChessState.initial()
    val notes = ArrayList<String>()
    for (entry in fields.drop(3)) {
        val action = entry.substringAfter(':', "")
        if (!action.startsWith("m")) continue
        val n = action.substring(1).split(',').map { it.toIntOrNull() ?: return notes }
        if (n.size != 4 || n[0] !in 0..8 || n[2] !in 0..8 || n[1] !in 0..9 || n[3] !in 0..9) break
        val move = engine.findMove(state, ChessPosition(n[0], n[1]), ChessPosition(n[2], n[3])) ?: break
        notes += notate(state, move)
        state = state.apply(move)
    }
    return notes
}

private fun notate(state: ChessState, move: ChessMove): String {
    val piece = move.moved
    val red = piece.side == ChessSide.RED
    fun file(x: Int) = if (red) 9 - x else x + 1
    fun digit(v: Int) = if (red) redDigits[v - 1].toString() else v.toString()
    val forward = if (red) move.from.y - move.to.y else move.to.y - move.from.y
    val verb =
        when {
            forward > 0 -> "进"
            forward < 0 -> "退"
            else -> "平"
        }
    val straight =
        piece.type in
            setOf(ChessPieceType.KING, ChessPieceType.CHARIOT, ChessPieceType.CANNON, ChessPieceType.SOLDIER)
    val amount = if (forward == 0 || !straight) file(move.to.x) else abs(forward)
    val name = pieceLabel(piece)
    val column =
        (0..9).filter { state.pieceAt(move.from.x, it) == piece }.let { ys ->
            if (red) ys.sorted() else ys.sortedDescending()
        }
    val subject =
        if (column.size >= 2) {
            val labels =
                when (column.size) {
                    2 -> listOf("前", "后")
                    3 -> listOf("前", "中", "后")
                    else -> listOf("前") + (2 until column.size).map { digit(it) } + "后"
                }
            labels[column.indexOf(move.from.y)] + name
        } else name + digit(file(move.from.x))
    return subject + verb + digit(amount)
}
