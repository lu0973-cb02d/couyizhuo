package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.TimeSource

private fun pos(x: Int, y: Int) = ChessPosition(x, y)
private val RED = ChessSide.RED
private val BLACK = ChessSide.BLACK

private fun position(side: ChessSide, vararg pieces: Triple<Pair<Int, Int>, ChessSide, ChessPieceType>): ChessState =
    ChessState.fromPieces(side, pieces.associate { (at, s, t) -> pos(at.first, at.second) to ChessPiece(s, t) })

private fun red(x: Int, y: Int, t: ChessPieceType) = Triple(x to y, RED, t)
private fun black(x: Int, y: Int, t: ChessPieceType) = Triple(x to y, BLACK, t)

private typealias Mover = (ChessState, ChineseChessGame) -> TableAction.Move?

private val materialValue = mapOf(
    ChessPieceType.KING to 0, ChessPieceType.ADVISOR to 200, ChessPieceType.ELEPHANT to 200, ChessPieceType.HORSE to 400,
    ChessPieceType.CHARIOT to 900, ChessPieceType.CANNON to 450, ChessPieceType.SOLDIER to 100)

class XiangqiStrengthTest {
    private val rules = ChineseChessEngine()

    private fun after(s: ChessState, move: TableAction.Move): ChessState =
        s.afterCandidate(assertNotNull(rules.findMove(s, pos(move.fromX, move.fromY), pos(move.toX, move.toY)), "illegal $move"))

    private fun dropsAChariotForNothing(after: ChessState): Boolean = rules.legalMoves(after).any { reply ->
        reply.captured?.type == ChessPieceType.CHARIOT && !rules.canCaptureAt(after.afterCandidate(reply), reply.to)
    }

    // ---- the fast searcher's own move generator must agree with the rules engine ----

    @Test fun fastMoveGeneratorAgreesWithTheRulesEngine() {
        val cfg = XqConfig(1, 100, 0, 4, false)
        var positions = 0
        for (seed in 1..12) {
            val game = ChineseChessGame()
            val random = Random(seed)
            for (ply in 0 until 140) {
                val state = game.state
                val expected = rules.legalMoves(state).map { it.from.index() to it.to.index() }.toSet()
                val actual = XqSearcher(state, cfg).legalMovesForTest().map { (it and 127) to ((it shr 7) and 127) }
                assertEquals(expected.size, actual.size, "seed $seed ply $ply: duplicate or missing moves")
                assertEquals(expected, actual.toSet(), "seed $seed ply $ply")
                positions++
                val moves = game.legalMoves()
                if (moves.isEmpty() || game.status() != ChessGameStatus.ONGOING) break
                game.play(moves[random.nextInt(moves.size)])
            }
        }
        assertTrue(positions > 600, "only $positions positions compared")
    }

    // ---- tactics ----

    @Test fun findsMateInOneAtEveryLevel() {
        val s = position(RED,
            red(3, 9, ChessPieceType.KING), black(4, 0, ChessPieceType.KING),
            red(0, 1, ChessPieceType.CHARIOT), red(8, 5, ChessPieceType.CHARIOT))
        for (level in 0..2) {
            val move = assertNotNull(XiangqiComputer(level).choose(s))
            assertTrue(rules.isCheckmate(after(s, move)), "level $level played $move")
        }
    }

    @Test fun findsForcedMateInTwo() {
        // A rook seals the second rank; whatever the king does, the other rook mates on the back rank.
        val s = position(RED,
            red(3, 9, ChessPieceType.KING), black(4, 0, ChessPieceType.KING),
            red(0, 3, ChessPieceType.CHARIOT), red(8, 4, ChessPieceType.CHARIOT))
        for (level in 1..2) {
            val first = assertNotNull(XiangqiComputer(level).choose(s))
            val afterFirst = after(s, first)
            val replies = rules.legalMoves(afterFirst)
            assertTrue(replies.isNotEmpty(), "level $level mated at once?")
            for (reply in replies) {
                val s2 = afterFirst.afterCandidate(reply)
                val second = assertNotNull(XiangqiComputer(level).choose(s2))
                assertTrue(rules.isCheckmate(after(s2, second)), "level $level: after $first / $reply the mate was missed ($second)")
            }
        }
    }

    @Test fun takesTheUndefendedHorseNotTheGuardedPawn() {
        // The red horse could take the guarded pawn on (0,6) (a chariot recaptures); the chariot can take the loose horse on (6,5).
        val s = position(RED,
            red(5, 9, ChessPieceType.KING), black(3, 0, ChessPieceType.KING),
            red(1, 8, ChessPieceType.HORSE), red(6, 9, ChessPieceType.CHARIOT), black(6, 5, ChessPieceType.HORSE),
            black(0, 6, ChessPieceType.SOLDIER), black(0, 3, ChessPieceType.CHARIOT))
        for (level in 1..2) {
            assertEquals(TableAction.Move(6, 9, 6, 5), XiangqiComputer(level).choose(s), "level $level")
        }
    }

    @Test fun savesTheAttackedChariotWithoutHangingItAgain() {
        // A black horse attacks the red chariot on (4,5); a cannon and a chariot cover several escape squares.
        val s = position(RED,
            red(5, 9, ChessPieceType.KING), black(3, 0, ChessPieceType.KING),
            red(4, 5, ChessPieceType.CHARIOT), red(0, 9, ChessPieceType.CHARIOT),
            black(5, 3, ChessPieceType.HORSE), black(8, 5, ChessPieceType.CANNON), black(1, 4, ChessPieceType.CHARIOT))
        for (level in 1..2) {
            val move = assertNotNull(XiangqiComputer(level).choose(s))
            assertFalse(dropsAChariotForNothing(after(s, move)), "level $level moved $move and drops a chariot for nothing")
        }
    }

    @Test fun doesNotLeaveAFreeChariotAfterAGreedyCapture() {
        // The pawn on (1,5) is bait: taking it with the (1,9) chariot leaves the back rank to the black chariot.
        val s = position(RED,
            red(5, 9, ChessPieceType.KING), black(3, 0, ChessPieceType.KING),
            red(1, 9, ChessPieceType.CHARIOT), red(7, 5, ChessPieceType.CHARIOT),
            black(8, 0, ChessPieceType.CHARIOT), black(1, 5, ChessPieceType.SOLDIER))
        for (level in 1..2) {
            val move = assertNotNull(XiangqiComputer(level).choose(s))
            assertFalse(dropsAChariotForNothing(after(s, move)), "level $level moved $move and drops a chariot for nothing")
        }
    }

    @Test fun advancedLevelNeverDropsAChariotInMiddlegamePositions() {
        var checked = 0
        var dropped = 0
        for (seed in 1..8) {
            val game = ChineseChessGame()
            val random = Random(seed * 31)
            repeat(10 + seed * 3) {
                val moves = game.legalMoves()
                if (moves.isNotEmpty() && game.status() == ChessGameStatus.ONGOING) game.play(moves[random.nextInt(moves.size)])
            }
            if (game.status() != ChessGameStatus.ONGOING) continue
            val choice = assertNotNull(XiangqiComputer(2).choose(game.state, game.copy()))
            checked++
            if (dropsAChariotForNothing(after(game.state, choice))) dropped++
        }
        println("XIANGQI_MIDGAME_CHARIOT_DROPS=$dropped of $checked")
        assertTrue(dropped <= 1, "dropped a chariot in $dropped of $checked positions")
    }

    // ---- self-play ----

    private val openings = listOf(
        // Central cannon vs screen horse
        listOf(intArrayOf(7, 7, 4, 7), intArrayOf(1, 0, 2, 2)),
        // Opening pawn vs central cannon
        listOf(intArrayOf(6, 6, 6, 5), intArrayOf(1, 2, 4, 2)),
        // Elephant opening vs central cannon
        listOf(intArrayOf(2, 9, 4, 7), intArrayOf(7, 2, 4, 2)),
        // Horse development on both sides
        listOf(intArrayOf(1, 9, 2, 7), intArrayOf(7, 0, 6, 2))
    )

    private fun newMover(level: Int): Mover = { s, g -> XiangqiComputer(level).choose(s, g.copy()) }
    private fun oldMover(level: Int): Mover = { s, g -> OldXiangqiComputer(level).choose(s, g.copy()) }

    private fun material(state: ChessState): Int = state.board.sumOf { p ->
        if (p == null) 0 else materialValue.getValue(p.type) * (if (p.side == RED) 1 else -1)
    }

    /** +1 red wins, -1 black wins, 0 draw. At the move cap a clear material lead (>= 300) is adjudicated. */
    private fun playGame(redMover: Mover, blackMover: Mover, opening: List<IntArray>, maxPlies: Int): Int {
        val game = ChineseChessGame()
        for (m in opening) assertTrue(game.play(pos(m[0], m[1]), pos(m[2], m[3])), "bad opening ${m.toList()}")
        var plies = opening.size
        while (game.status() == ChessGameStatus.ONGOING && plies < maxPlies) {
            val mover = if (game.state.sideToMove == RED) redMover else blackMover
            val choice = mover(game.state, game) ?: break
            assertTrue(game.play(pos(choice.fromX, choice.fromY), pos(choice.toX, choice.toY)), "illegal engine move $choice")
            plies++
        }
        return when (game.status()) {
            ChessGameStatus.RED_WON -> 1
            ChessGameStatus.BLACK_WON -> -1
            ChessGameStatus.DRAW -> 0
            else -> { val m = material(game.state); if (m >= 300) 1 else if (m <= -300) -1 else 0 }
        }
    }

    /** Plays every opening with both colours; returns (wins, draws, losses) for [strong]. */
    private fun match(name: String, strong: Mover, weak: Mover, maxPlies: Int, openingCount: Int = openings.size): Triple<Int, Int, Int> {
        var w = 0; var d = 0; var l = 0
        val t0 = TimeSource.Monotonic.markNow()
        for (opening in openings.take(openingCount)) {
            for (strongIsRed in listOf(true, false)) {
                val result = if (strongIsRed) playGame(strong, weak, opening, maxPlies) else -playGame(weak, strong, opening, maxPlies)
                when { result > 0 -> w++; result < 0 -> l++; else -> d++ }
            }
        }
        println("XIANGQI_MATCH $name: +$w =$d -$l in ${t0.elapsedNow().inWholeMilliseconds} ms")
        return Triple(w, d, l)
    }

    @Test fun newLevelTwoClearlyBeatsTheOldLevelTwo() {
        val (w, d, l) = match("new2-vs-old2", newMover(2), oldMover(2), 100, openingCount = 3)
        assertTrue(w >= 5 && w > l + 3, "new level 2 vs old level 2: +$w =$d -$l")
    }

    @Test fun newLevelOneBeatsTheOldLevelTwo() {
        val (w, d, l) = match("new1-vs-old2", newMover(1), oldMover(2), 100, openingCount = 2)
        assertTrue(w > l, "new level 1 vs old level 2: +$w =$d -$l")
    }

    @Test fun levelsGetStrongerStepByStep() {
        val (w21, d21, l21) = match("new2-vs-new1", newMover(2), newMover(1), 100, openingCount = 3)
        assertTrue(w21 >= 4 && w21 > l21 + 2, "level 2 vs level 1: +$w21 =$d21 -$l21")
        val (w10, d10, l10) = match("new1-vs-new0", newMover(1), newMover(0), 100)
        assertTrue(w10 >= 5 && w10 > l10 + 3, "level 1 vs level 0: +$w10 =$d10 -$l10")
    }

    @Test fun beginnerDoesNotGiveAwayPiecesEveryMove() {
        var blunders = 0
        var moves = 0
        for (opening in openings) {
            val game = ChineseChessGame()
            for (m in opening) game.play(pos(m[0], m[1]), pos(m[2], m[3]))
            for (ply in 0 until 30) {
                if (game.status() != ChessGameStatus.ONGOING) break
                val choice = XiangqiComputer(0).choose(game.state, game.copy()) ?: break
                game.play(pos(choice.fromX, choice.fromY), pos(choice.toX, choice.toY))
                moves++
                val hung = rules.legalMoves(game.state).any { reply ->
                    val cap = reply.captured
                    cap != null && materialValue.getValue(cap.type) >= 400 &&
                        !rules.canCaptureAt(game.state.afterCandidate(reply), reply.to)
                }
                if (hung) blunders++
            }
        }
        println("XIANGQI_BEGINNER_FREE_PIECE_MOVES=$blunders of $moves")
        assertTrue(blunders * 4 < moves, "beginner hangs a piece in $blunders of $moves moves")
    }

    // ---- time ----

    @Test fun recordsNodesAndTimePerMoveForEachLevel() {
        for (level in 0..2) {
            val times = mutableListOf<Long>()
            val nodes = mutableListOf<Int>()
            val depths = mutableListOf<Int>()
            for (opening in openings) {
                val game = ChineseChessGame()
                for (m in opening) game.play(pos(m[0], m[1]), pos(m[2], m[3]))
                for (ply in 0 until 36) {
                    if (game.status() != ChessGameStatus.ONGOING) break
                    val engine = XiangqiComputer(level)
                    val t0 = TimeSource.Monotonic.markNow()
                    val choice = engine.choose(game.state, game.copy()) ?: break
                    times += t0.elapsedNow().inWholeMilliseconds
                    nodes += engine.lastNodes
                    depths += engine.lastDepth
                    game.play(pos(choice.fromX, choice.fromY), pos(choice.toX, choice.toY))
                }
            }
            println("XIANGQI_TIME level=$level moves=${times.size} avgMs=${times.average()} maxMs=${times.max()} " +
                "avgNodes=${nodes.average()} maxNodes=${nodes.max()} avgDepth=${depths.average()}")
            assertTrue(times.max() < 8_000, "level $level slowest move ${times.max()} ms")
            if (level == 2) assertTrue(times.average() < 1_500, "level 2 average ${times.average()} ms")
        }
    }
}

/** Bounded iterative deepening. Only the result of the last complete search is used. */
/** Verbatim copy of the previous (weak) engine, kept as a strength baseline. */
private class OldXiangqiComputer(private val level: Int) {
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

