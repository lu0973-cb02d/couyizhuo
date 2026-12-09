package com.kc.board.shared.ai

import com.kc.board.shared.games.chess.*
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.XiangqiComputer
import kotlin.math.abs

/**
 * The xiangqi question: the board as a letter grid and as piece lists, the last moves, and every legal move
 * numbered in traditional notation with its coordinates. With [AiAssist.TACTICS] each move also says what it
 * captures, whether it checks or mates, and what the opponent can take back on the landing square; the position
 * gets a list of loose and threatened pieces. With [AiAssist.ENGINE] the built-in computer's move is marked.
 *
 * Built from an encoded [com.kc.board.shared.table.TableSession] (`KB2|XIANGQI|…`) so the whole game is replayed:
 * moves that would lose by the repetition rules (perpetual check or chase) are left out, as the computer does.
 */
object XiangqiQuestion {
    fun build(encodedSession: String, assist: AiAssist): AiQuestion? {
        val played = replay(encodedSession) ?: return null
        return build(played.game, played.moves, assist)
    }

    /** A question for a game set up directly (no move history to show). */
    fun buildFor(game: ChineseChessGame, assist: AiAssist): AiQuestion? = build(game, emptyList(), assist)

    private fun build(game: ChineseChessGame, history: List<Pair<ChessState, ChessMove>>, assist: AiAssist): AiQuestion? {
        val state = game.state
        val engine = ChineseChessEngine()
        val me = state.sideToMove
        val all = engine.legalMoves(state)
        if (all.isEmpty()) return null
        val safe = all.filter { !losesByRepetition(game.copy(), it, me) }.ifEmpty { all }
        val engineMove = if (assist == AiAssist.ENGINE) runCatching {
            XiangqiComputer(2).choose(state, game.copy())
        }.getOrNull() else null
        val ordered = safe.sortedWith(compareBy({ it.moved.type.ordinal }, { it.from.x }, { it.from.y }, { it.to.y }, { it.to.x }))
        val options = ordered.map { move ->
            val parts = mutableListOf(notate(state, move) + "（" + square(move.from) + "→" + square(move.to) + "）")
            if (assist != AiAssist.NONE) parts += tactics(engine, state, move)
            if (engineMove != null && engineMove.fromX == move.from.x && engineMove.fromY == move.from.y &&
                engineMove.toX == move.to.x && engineMove.toY == move.to.y) parts += "【内置电脑推荐】"
            AiOption(TableAction.Move(move.from.x, move.from.y, move.to.x, move.to.y).encode(), parts.filter(String::isNotEmpty).joinToString("；"))
        }
        val side = sideName(me)
        val system = "你是中国象棋棋手，在「弈叙」里和真人对弈，你执$side。规则是标准中国象棋（长将、长捉判负）。" +
            "认真比较各个着法：优先将死对方、吃掉没有保护的子，避免让自己的子白白被吃。" + answerFormat(options.size)
        val user = buildString {
            appendLine("轮到你（$side）走第 ${state.ply / 2 + 1} 回合。")
            appendLine()
            appendLine(grid(state))
            appendLine()
            appendLine("红方：" + pieces(state, ChessSide.RED))
            appendLine("黑方：" + pieces(state, ChessSide.BLACK))
            if (engine.isInCheck(state, me)) appendLine("注意：你正被将军，必须应将。")
            val recent = history.takeLast(6).map { (s, m) -> sideName(m.moved.side).take(1) + "：" + notate(s, m) }
            if (recent.isNotEmpty()) appendLine("最近的着法：" + recent.joinToString("  "))
            if (assist != AiAssist.NONE) threats(engine, state).forEach { appendLine(it) }
            appendLine()
            appendLine("可选着法（共 ${options.size} 个）：")
            append(numbered(options))
        }
        return AiQuestion(system, user, options)
    }

    class Replayed(val game: ChineseChessGame, val moves: List<Pair<ChessState, ChessMove>>)

    /** Replays the moves of an encoded session; null when it is not a xiangqi session or a move does not fit. */
    fun replay(encodedSession: String): Replayed? {
        val fields = encodedSession.split('|')
        if (fields.size < 3 || fields[0] != "KB2" || fields[1] != "XIANGQI") return null
        val game = ChineseChessGame()
        val engine = ChineseChessEngine()
        val moves = ArrayList<Pair<ChessState, ChessMove>>()
        for (entry in fields.drop(3)) {
            val action = TableAction.decode(entry.substringAfter(':', "")) as? TableAction.Move ?: continue
            val before = game.state
            val move = engine.findMove(before, ChessPosition(action.fromX, action.fromY), ChessPosition(action.toX, action.toY)) ?: return null
            if (!game.play(move)) return null
            moves += before to move
        }
        return Replayed(game, moves)
    }

    // ------------------------------------------------------------------ text

    private const val FILES = "ABCDEFGHI"
    private const val RED_DIGITS = "一二三四五六七八九"

    /** The coordinates the app shows: columns A–I from red's left, rows 1–10 from black's back rank. */
    fun square(p: ChessPosition) = "${FILES[p.x]}${p.y + 1}"

    private fun sideName(side: ChessSide) = if (side == ChessSide.RED) "红方" else "黑方"

    fun pieceName(p: ChessPiece): String = when (p.type) {
        ChessPieceType.KING -> if (p.side == ChessSide.RED) "帅" else "将"
        ChessPieceType.ADVISOR -> if (p.side == ChessSide.RED) "仕" else "士"
        ChessPieceType.ELEPHANT -> if (p.side == ChessSide.RED) "相" else "象"
        ChessPieceType.HORSE -> "马"
        ChessPieceType.CHARIOT -> "车"
        ChessPieceType.CANNON -> "炮"
        ChessPieceType.SOLDIER -> if (p.side == ChessSide.RED) "兵" else "卒"
    }

    private fun letter(p: ChessPiece): Char {
        val c = when (p.type) {
            ChessPieceType.KING -> 'K'; ChessPieceType.ADVISOR -> 'A'; ChessPieceType.ELEPHANT -> 'B'
            ChessPieceType.HORSE -> 'N'; ChessPieceType.CHARIOT -> 'R'; ChessPieceType.CANNON -> 'C'
            ChessPieceType.SOLDIER -> 'P'
        }
        return if (p.side == ChessSide.RED) c else c.lowercaseChar()
    }

    private fun grid(state: ChessState): String = buildString {
        appendLine("棋盘（大写=红方，小写=黑方；K帅将 A仕士 B相象 N马 R车 C炮 P兵卒；. 为空；黑方在上，红方在下）：")
        appendLine("    " + FILES.toList().joinToString(" "))
        for (y in 0..9) {
            append((y + 1).toString().padStart(2)).append("  ")
            append((0..8).joinToString(" ") { x -> state.pieceAt(x, y)?.let { letter(it).toString() } ?: "." })
            if (y == 4) append("   ← 河界（第 5、6 行之间）")
            if (y < 9) appendLine()
        }
    }

    private fun pieces(state: ChessState, side: ChessSide): String =
        state.board.withIndex().filter { it.value?.side == side }
            .sortedBy { it.value!!.type.ordinal }
            .joinToString(" ") { pieceName(it.value!!) + square(ChessPosition.fromIndex(it.index)) }

    /** Traditional notation, e.g. 炮二平五 or 马8进7 (simplified characters). */
    fun notate(state: ChessState, move: ChessMove): String {
        val piece = move.moved
        val red = piece.side == ChessSide.RED
        fun file(x: Int) = if (red) 9 - x else x + 1
        fun digit(v: Int) = if (red) RED_DIGITS[v - 1].toString() else v.toString()
        val forward = if (red) move.from.y - move.to.y else move.to.y - move.from.y
        val verb = when { forward > 0 -> "进"; forward < 0 -> "退"; else -> "平" }
        val straight = piece.type in setOf(ChessPieceType.KING, ChessPieceType.CHARIOT, ChessPieceType.CANNON, ChessPieceType.SOLDIER)
        val amount = if (forward == 0 || !straight) file(move.to.x) else abs(forward)
        val name = pieceName(piece)
        val column = (0..9).filter { state.pieceAt(move.from.x, it) == piece }.let { ys -> if (red) ys.sorted() else ys.sortedDescending() }
        val subject = if (column.size >= 2) {
            val labels = when (column.size) {
                2 -> listOf("前", "后"); 3 -> listOf("前", "中", "后")
                else -> listOf("前") + (2 until column.size).map { digit(it) } + "后"
            }
            labels[column.indexOf(move.from.y)] + name
        } else name + digit(file(move.from.x))
        return subject + verb + digit(amount)
    }

    // ------------------------------------------------------------------ tactics

    /** Rough piece values ×10: a soldier is 1, a crossed soldier 2, a chariot 9. */
    private fun value(p: ChessPiece, at: ChessPosition): Int = when (p.type) {
        ChessPieceType.KING -> 1000
        ChessPieceType.CHARIOT -> 90
        ChessPieceType.CANNON -> 45
        ChessPieceType.HORSE -> 40
        ChessPieceType.ADVISOR, ChessPieceType.ELEPHANT -> 20
        ChessPieceType.SOLDIER -> if ((p.side == ChessSide.RED && at.y <= 4) || (p.side == ChessSide.BLACK && at.y >= 5)) 20 else 10
    }

    private fun points(v: Int): String = (v / 10.0).let { if (it == it.toInt().toDouble()) it.toInt().toString() else it.toString() }

    /** A position with the other side to move: used to ask what that side attacks. */
    private fun turned(state: ChessState) = ChessState(state.board, state.sideToMove.opposite(), state.ply)

    private fun tactics(engine: ChineseChessEngine, state: ChessState, move: ChessMove): String {
        val notes = ArrayList<String>()
        val gain = move.captured?.let { value(it, move.to) } ?: 0
        move.captured?.let { notes += "吃${pieceName(it)}(+${points(gain)})" }
        val after = state.afterCandidate(move)
        val opponent = move.moved.side.opposite()
        val checks = engine.isInCheck(after, opponent)
        if (!engine.hasLegalMove(after)) {
            notes += if (checks) "将死对方，直接获胜" else "困毙对方，直接获胜"
            return notes.joinToString("，")
        }
        if (checks) notes += "将军"
        // What the opponent can take back on the landing square, and whether we can take again.
        val takers = engine.legalMoves(after).filter { it.to == move.to && it.captured != null }
        if (takers.isNotEmpty()) {
            val cheapest = takers.minBy { value(it.moved, it.from) }
            val lost = value(move.moved, move.to)
            val again = engine.legalMoves(after.afterCandidate(cheapest)).any { it.to == move.to && it.captured != null }
            val net = gain - lost + if (again) value(cheapest.moved, move.to) else 0
            notes += "落点会被对方${pieceName(cheapest.moved)}吃" + if (again) "（我方可再吃回）" else "（无保护）"
            notes += "交换后约" + (if (net >= 0) "+" else "") + points(net)
        }
        // A piece of ours left hanging by this move: the opponent's best free capture afterwards.
        val hanging = engine.legalMoves(after).filter { it.captured != null && it.to != move.to }
            .filter { cap -> engine.legalMoves(after.afterCandidate(cap)).none { it.to == cap.to && it.captured != null } }
            .maxByOrNull { value(it.captured!!, it.to) }
        if (hanging != null && value(hanging.captured!!, hanging.to) >= 20)
            notes += "走后${pieceName(hanging.captured)}${square(hanging.to)}会被白吃(-${points(value(hanging.captured, hanging.to))})"
        return notes.joinToString("，")
    }

    /** Pieces of the side to move that the opponent attacks (and whether defended); opponent pieces we can take free. */
    private fun threats(engine: ChineseChessEngine, state: ChessState): List<String> {
        val opp = turned(state)
        val theirs = engine.legalMoves(opp).filter { it.captured != null && it.captured.type != ChessPieceType.KING }
        // Defended: after the opponent's cheapest capture there, we can take back on the same square.
        fun defended(at: ChessPosition): Boolean {
            val take = theirs.filter { it.to == at }.minByOrNull { value(it.moved, it.from) } ?: return false
            return engine.legalMoves(opp.afterCandidate(take)).any { it.to == at && it.captured != null }
        }
        val lines = ArrayList<String>()
        val attacked = theirs.map { it.to }.distinct().mapNotNull { at -> state.pieceAt(at)?.let { at to it } }
            .sortedByDescending { value(it.second, it.first) }
        if (attacked.isNotEmpty()) lines += "你被攻击的子：" + attacked.joinToString("、") { (at, p) ->
            pieceName(p) + square(at) + if (defended(at)) "(有保护)" else "(无保护)"
        }
        val free = engine.legalMoves(state).filter { it.captured != null }
            .filter { cap -> engine.legalMoves(state.afterCandidate(cap)).none { it.to == cap.to && it.captured != null } }
            .map { it.to }.distinct().mapNotNull { at -> state.pieceAt(at)?.let { at to it } }
        if (free.isNotEmpty()) lines += "可以白吃的对方子：" + free.joinToString("、") { (at, p) -> pieceName(p) + square(at) }
        return lines
    }

    private fun losesByRepetition(path: ChineseChessGame, move: ChessMove, me: ChessSide): Boolean {
        if (!path.play(move)) return false
        val loss = path.repetition?.lossSide == me ||
            path.status() == (if (me == ChessSide.RED) ChessGameStatus.BLACK_WON else ChessGameStatus.RED_WON) && path.repetition != null
        path.undo()
        return loss
    }
}
