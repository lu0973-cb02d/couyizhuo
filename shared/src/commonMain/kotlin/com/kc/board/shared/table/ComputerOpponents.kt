package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.ludo.*
import kotlin.math.abs
import kotlin.random.Random

/** Bounded iterative deepening. Only the result of the last complete search is used. */
internal class XiangqiComputer(private val level: Int) {
    private val rules = ChineseChessEngine()
    private var remaining = when (level) { 0 -> 200; 1 -> 2200; else -> 6500 }
    private val values = intArrayOf(18000, 210, 220, 425, 950, 470, 100)
    private val limit = 30000
    private val WARNING_PENALTY = 150
    private class BudgetReached : Exception()

    private enum class Verdict { NORMAL, WIN, LOSS, DRAW, WARNED }

    /**
     * [path] must be a private copy of the real game: candidates are played and undone on it to
     * learn the rule verdict (repetition draw, perpetual-check or chase loss, warning).
     */
    fun choose(state: ChessState, path: ChineseChessGame? = null): TableAction.Move? {
        val all = ordered(rules.legalMoves(state))
        if (all.isEmpty()) return null
        val me = state.sideToMove
        val verdicts = HashMap<ChessMove, Verdict>()
        if (path != null) for (move in all) verdicts[move] = verdictOf(path, move, me)
        val survivors = all.filter { verdicts[it] != Verdict.LOSS }
        val legal = survivors.ifEmpty { all }
        var best = legal.first()
        val maxDepth = level + 1
        for (depth in 1..maxDepth) {
            var alpha = -limit
            var candidate = best
            try {
                for (move in listOf(best) + legal.filterNot { it == best }) {
                    val verdict = verdicts[move] ?: Verdict.NORMAL
                    val score = when (verdict) {
                        Verdict.WIN -> limit - 1
                        Verdict.DRAW -> drawScore(-search(state.afterCandidate(move), depth - 1, -limit, limit, 1))
                        Verdict.WARNED -> -search(state.afterCandidate(move), depth - 1, -limit, -(alpha + WARNING_PENALTY), 1) - WARNING_PENALTY
                        else -> -search(state.afterCandidate(move), depth - 1, -limit, -alpha, 1)
                    }
                    if (score > alpha) { alpha = score; candidate = move }
                }
            } catch (_: BudgetReached) { break }
            best = candidate
            if (alpha > limit - 100) break
        }
        return TableAction.Move(best.from.x, best.from.y, best.to.x, best.to.y)
    }

    private fun verdictOf(path: ChineseChessGame, move: ChessMove, me: ChessSide): Verdict {
        if (!path.play(move)) return Verdict.NORMAL
        val status = path.status()
        val repetition = path.repetition
        path.undo()
        val won = if (me == ChessSide.RED) ChessGameStatus.RED_WON else ChessGameStatus.BLACK_WON
        return when {
            status == won -> Verdict.WIN
            status == ChessGameStatus.DRAW -> Verdict.DRAW
            status != ChessGameStatus.ONGOING || repetition?.lossSide == me -> Verdict.LOSS
            repetition?.warnedSide == me -> Verdict.WARNED
            else -> Verdict.NORMAL
        }
    }

    /** A draw is worth little when clearly ahead, and welcome when clearly behind. */
    private fun drawScore(searched: Int): Int = when {
        searched > 120 -> -100
        searched < -120 -> 0
        else -> -20
    }

    private fun search(state: ChessState, depth: Int, lower: Int, upper: Int, ply: Int): Int {
        if (--remaining < 0) throw BudgetReached()
        if (state.board.none { it?.type == ChessPieceType.KING && it.side == state.sideToMove }) return -limit + ply
        if (depth == 0) {
            // Checkmate and stalemate both lose; stop at the first legal move found.
            if (!rules.hasLegalMove(state)) return -limit + ply
            return evaluate(state)
        }
        var best = -limit
        var alpha = lower
        val moves = ordered(rules.legalMoves(state))
        if (moves.isEmpty()) return -limit + ply
        for (move in moves) {
            val score = -search(state.afterCandidate(move), depth - 1, -upper, -alpha, ply + 1)
            if (score > best) best = score
            if (score >= upper) break
            if (score > alpha) alpha = score
        }
        return best
    }

    private fun ordered(moves: List<ChessMove>): List<ChessMove> = moves.sortedByDescending { move ->
        (move.captured?.let { 20 * values[it.type.ordinal] - values[move.moved.type.ordinal] } ?: 0) +
            positionBonus(move.moved, move.to.x, move.to.y) - positionBonus(move.moved, move.from.x, move.from.y)
    }

    private fun evaluate(state: ChessState): Int {
        var total = 0
        for ((i, p) in state.board.withIndex()) {
            if (p == null) continue
            val score = values[p.type.ordinal] + positionBonus(p, i % 9, i / 9)
            total += if (p.side == state.sideToMove) score else -score
        }
        return total
    }

    private fun positionBonus(p: ChessPiece, x: Int, y: Int): Int {
        val advance = if (p.side == ChessSide.RED) 9 - y else y
        val central = 4 - abs(x - 4)
        return when (p.type) {
            ChessPieceType.SOLDIER -> advance * 7 + if (advance >= 5) 58 + central * 9 else 0
            ChessPieceType.HORSE -> central * 7 + (4 - abs(4 - advance)) * 6
            ChessPieceType.CANNON -> central * 3 + if (advance in 1..5) 12 else 0
            ChessPieceType.CHARIOT -> central * 2 + minOf(advance, 5) * 2
            ChessPieceType.KING -> if (x == 4) 6 - advance * 4 else -advance * 4
            else -> central
        }
    }
}

internal fun flightComputer(state: LudoGameState, level: Int, random: Random): TableAction? {
    if (state.phase == LudoTurnPhase.NEED_ROLL) return TableAction.Roll(random.nextInt(1, 7))
    if (state.phase != LudoTurnPhase.NEED_MOVE) return null
    val rules = state.rules
    val engine = LudoEngine(rules)
    val legal = engine.legalMoves(state)
    if (legal.isEmpty()) return null
    if (level == 0) return TableAction.Fly(legal.random(random))
    val seat = state.currentPlayerIndex
    fun progress(piece: LudoPiece): Int = when {
        piece.isFinished -> rules.finishProgress + 35
        piece.isInAirport -> -12
        else -> piece.progress
    }
    val chosen = legal.maxByOrNull { id ->
        val next = (engine.move(state, id) as LudoMoveResult.Accepted).state
        var score = 0
        for ((i, player) in next.players.withIndex()) {
            val previous = state.players[i]
            for ((n, plane) in player.pieces.withIndex()) {
                val delta = progress(plane) - progress(previous.pieces[n])
                score += if (i == seat) delta * 3 else -delta * 2
            }
        }
        if (next.currentPlayerIndex == seat) score += 8
        if (next.winnerIndex == seat) score += 1000
        if (level >= 2) {
            val me = next.players[seat]
            val target = rules.trackIndex(me.player.color, me.pieces[id].progress)
            if (target != null && target !in rules.safeTrackIndices) {
                for ((i, opponent) in next.players.withIndex()) if (i != seat) {
                    for (enemy in opponent.pieces) {
                        val origin = rules.trackIndex(opponent.player.color, enemy.progress) ?: continue
                        val distance = (target - origin + rules.trackLength) % rules.trackLength
                        if (distance in 1..6) score -= 8 + me.pieces[id].progress / 5
                    }
                }
            }
        }
        score
    } ?: return null
    return TableAction.Fly(chosen)
}
