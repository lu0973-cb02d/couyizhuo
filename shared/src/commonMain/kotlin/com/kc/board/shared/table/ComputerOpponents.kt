package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.ludo.*
import kotlin.random.Random

/**
 * The built-in Xiangqi opponent. The search itself (iterative deepening PVS, quiescence,
 * transposition table, move ordering, check extension, pruning) lives in [XqSearcher]; this class
 * adds the rule verdicts (perpetual check/chase loss, repetition draw, warning) from the real game
 * path and the three difficulty levels. Effort is a deterministic node budget (never the clock),
 * because the web client searches synchronously on the browser's main thread.
 */
internal class XiangqiComputer(private val level: Int) {
    private val rules = ChineseChessEngine()
    private val cfg = when {
        // Beginner: always 2 plies plus captures, and may pick any move within 0.8 of a pawn of the best.
        level <= 0 -> XqConfig(maxDepth = 2, budget = Int.MAX_VALUE, margin = 80, ttBits = 10, pruning = false)
        level == 1 -> XqConfig(maxDepth = 6, budget = LEVEL1_NODES, margin = 10, ttBits = 15, pruning = true)
        else -> XqConfig(maxDepth = 24, budget = LEVEL2_NODES, margin = 0, ttBits = 18, pruning = true)
    }
    /** Nodes searched by the last [choose], for tests and tuning. */
    var lastNodes = 0
        private set
    var lastDepth = 0
        private set

    private enum class Verdict { NORMAL, WIN, LOSS, DRAW, WARNED }

    /**
     * [path] must be a private copy of the real game: candidates are played and undone on it to
     * learn the rule verdict (repetition draw, perpetual-check or chase loss, warning).
     */
    fun choose(state: ChessState, path: ChineseChessGame? = null): TableAction.Move? {
        val all = rules.legalMoves(state)
        if (all.isEmpty()) return null
        val me = state.sideToMove
        val verdicts = HashMap<ChessMove, Verdict>()
        if (path != null) for (move in all) verdicts[move] = verdictOf(path, move, me)
        verdicts.entries.firstOrNull { it.value == Verdict.WIN }?.let { return it.key.toAction() }
        val survivors = all.filter { verdicts[it] != Verdict.LOSS }
        val legal = survivors.ifEmpty { all }
        if (legal.size == 1) return legal.first().toAction()

        val searcher = XqSearcher(state, cfg)
        val roots = IntArray(legal.size) { searcher.encodeRoot(legal[it].from.index(), legal[it].to.index()) }
        val kinds = IntArray(legal.size) {
            when (verdicts[legal[it]]) { Verdict.DRAW -> 2; Verdict.WARNED -> 3; else -> 0 }
        }
        val random = Random(searcher.rootKey)
        val chosen = searcher.searchRoot(roots, kinds) { moves, scores, best ->
            if (cfg.margin <= 0 || moves.isEmpty()) best else {
                val top = scores[0]
                val pool = moves.indices.filter { scores[it] >= top - cfg.margin }
                // Never trade a certain result for variety.
                if (top > 20000 || top < -20000) best else moves[pool[random.nextInt(pool.size)]]
            }
        }
        lastNodes = searcher.nodes
        lastDepth = searcher.reachedDepth
        val from = chosen and 127
        val to = (chosen shr 7) and 127
        return TableAction.Move(from % 9, from / 9, to % 9, to / 9)
    }

    private fun ChessMove.toAction() = TableAction.Move(from.x, from.y, to.x, to.y)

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

    companion object {
        /** Node budgets. Tuned so the JVM needs about 0.12-0.2 s and the browser about 1-1.5 s at level 2. */
        const val LEVEL1_NODES = 40000
        const val LEVEL2_NODES = 350000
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
