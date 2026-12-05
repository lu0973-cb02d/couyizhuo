package com.kc.board.shared.games.gomoku

/**
 * A value object for a board coordinate. Coordinates are zero based and use
 * row/column ordering throughout the shared game layer.
 */
data class GomokuPoint(val row: Int, val column: Int)

enum class GomokuStone {
    BLACK,
    WHITE;

    val opponent: GomokuStone
        get() = if (this == BLACK) WHITE else BLACK
}

enum class GomokuStatus {
    IN_PROGRESS,
    BLACK_WON,
    WHITE_WON,
    DRAW,
    RESIGNED
}

enum class GomokuRejectReason {
    GAME_FINISHED,
    OUT_OF_BOUNDS,
    OCCUPIED,
    WRONG_TURN,
    ACTOR_MISMATCH,
    INVALID_SEQUENCE,
    INVALID_STATE
}

data class GomokuMove(
    val sequence: Long,
    val point: GomokuPoint,
    val stone: GomokuStone,
    val actorId: String? = null
)

data class GomokuWin(
    val winner: GomokuStone,
    val line: List<GomokuPoint>
)

sealed interface GomokuMoveResult {
    data class Accepted(
        val move: GomokuMove,
        val status: GomokuStatus,
        val win: GomokuWin? = null
    ) : GomokuMoveResult

    data class Rejected(val reason: GomokuRejectReason) : GomokuMoveResult
}

sealed interface GomokuResignResult {
    data class Accepted(val status: GomokuStatus, val winner: GomokuStone) : GomokuResignResult
    data class Rejected(val reason: GomokuRejectReason) : GomokuResignResult
}

/**
 * A deterministic five-in-a-row game model. It deliberately has no Android or
 * Compose dependencies so the same rules can be used by Android, Windows and
 * future network hosts.
 */
class GomokuGame(
    val size: Int = DEFAULT_SIZE,
    firstStone: GomokuStone = GomokuStone.BLACK
) {
    init {
        require(size in 5..30) { "size must be between 5 and 30" }
    }

    private val cells = arrayOfNulls<GomokuStone>(size * size)
    private val moveHistory = ArrayList<GomokuMove>(size * size)
    private var openingStone = firstStone
    private var currentStone = firstStone
    private var gameStatus = GomokuStatus.IN_PROGRESS
    private var lastWin: GomokuWin? = null
    private var nextSequence = 1L

    val turn: GomokuStone
        get() = currentStone

    val status: GomokuStatus
        get() = gameStatus

    val winner: GomokuStone?
        get() = when (gameStatus) {
            GomokuStatus.BLACK_WON -> GomokuStone.BLACK
            GomokuStatus.WHITE_WON -> GomokuStone.WHITE
            GomokuStatus.RESIGNED -> lastWin?.winner
            else -> null
        }

    val winningLine: List<GomokuPoint>
        get() = lastWin?.line.orEmpty()

    val moveCount: Int
        get() = moveHistory.size

    val isFinished: Boolean
        get() = gameStatus != GomokuStatus.IN_PROGRESS

    val moves: List<GomokuMove>
        get() = moveHistory.toList()

    fun stoneAt(point: GomokuPoint): GomokuStone? {
        return if (isInside(point)) cells[indexOf(point)] else null
    }

    fun stoneAt(row: Int, column: Int): GomokuStone? {
        return stoneAt(GomokuPoint(row, column))
    }

    fun isInside(point: GomokuPoint): Boolean {
        return point.row in 0 until size && point.column in 0 until size
    }

    /**
     * Applies one move. The optional actor and sequence checks are used by a
     * network host to prevent a client from moving for the other player or
     * replaying an old packet.
     */
    fun place(
        point: GomokuPoint,
        actor: GomokuStone = currentStone,
        actorId: String? = null,
        expectedSequence: Long? = null
    ): GomokuMoveResult {
        if (isFinished) return GomokuMoveResult.Rejected(GomokuRejectReason.GAME_FINISHED)
        if (!isInside(point)) return GomokuMoveResult.Rejected(GomokuRejectReason.OUT_OF_BOUNDS)
        if (actor != currentStone) return GomokuMoveResult.Rejected(GomokuRejectReason.WRONG_TURN)
        if (expectedSequence != null && expectedSequence != nextSequence) {
            return GomokuMoveResult.Rejected(GomokuRejectReason.INVALID_SEQUENCE)
        }
        if (cells[indexOf(point)] != null) return GomokuMoveResult.Rejected(GomokuRejectReason.OCCUPIED)
        if (actorId != null && actorId.isBlank()) {
            return GomokuMoveResult.Rejected(GomokuRejectReason.ACTOR_MISMATCH)
        }

        val move = GomokuMove(nextSequence, point, actor, actorId)
        cells[indexOf(point)] = actor
        moveHistory += move
        nextSequence += 1

        val line = winningLineFrom(point, actor)
        val win = if (line.size >= WIN_LENGTH) GomokuWin(actor, line) else null
        if (win != null) {
            lastWin = win
            gameStatus = if (actor == GomokuStone.BLACK) GomokuStatus.BLACK_WON else GomokuStatus.WHITE_WON
        } else if (moveHistory.size == cells.size) {
            gameStatus = GomokuStatus.DRAW
        } else {
            currentStone = actor.opponent
        }
        return GomokuMoveResult.Accepted(move, gameStatus, win)
    }

    fun resign(stone: GomokuStone = currentStone, allowOffTurn: Boolean = false): GomokuResignResult {
        if (isFinished) return GomokuResignResult.Rejected(GomokuRejectReason.GAME_FINISHED)
        if (stone != currentStone && !allowOffTurn) return GomokuResignResult.Rejected(GomokuRejectReason.WRONG_TURN)
        val winner = stone.opponent
        gameStatus = GomokuStatus.RESIGNED
        lastWin = GomokuWin(winner, emptyList())
        return GomokuResignResult.Accepted(gameStatus, winner)
    }

    /** Reverts the most recent move and resumes the turn before it. */
    fun undo(): Boolean {
        if (moveHistory.isEmpty()) return false
        val last = moveHistory.removeAt(moveHistory.lastIndex)
        cells[indexOf(last.point)] = null
        currentStone = last.stone
        nextSequence = last.sequence
        gameStatus = GomokuStatus.IN_PROGRESS
        lastWin = null
        return true
    }

    fun reset(firstStone: GomokuStone = openingStone) {
        cells.fill(null)
        moveHistory.clear()
        openingStone = firstStone
        currentStone = firstStone
        gameStatus = GomokuStatus.IN_PROGRESS
        lastWin = null
        nextSequence = 1L
    }

    /** Returns a defensive flat snapshot. 0 is empty, 1 black, 2 white. */
    fun boardSnapshot(): List<Int> {
        return cells.map { stone ->
            when (stone) {
                GomokuStone.BLACK -> 1
                GomokuStone.WHITE -> 2
                null -> 0
            }
        }
    }

    fun copy(): GomokuGame {
        val copy = GomokuGame(size, openingStone)
        for (move in moveHistory) {
            val result = copy.place(move.point, move.stone, move.actorId, move.sequence)
            check(result is GomokuMoveResult.Accepted) { "internal game copy failed" }
        }
        if (gameStatus == GomokuStatus.RESIGNED) copy.resign(checkNotNull(winner).opponent, allowOffTurn = true)
        return copy
    }

    private fun indexOf(point: GomokuPoint): Int = point.row * size + point.column

    private fun winningLineFrom(point: GomokuPoint, stone: GomokuStone): List<GomokuPoint> {
        val directions = arrayOf(
            intArrayOf(1, 0),
            intArrayOf(0, 1),
            intArrayOf(1, 1),
            intArrayOf(1, -1)
        )
        var best = listOf(point)
        for (direction in directions) {
            val forward = collect(point, direction[0], direction[1], stone)
            val backward = collect(point, -direction[0], -direction[1], stone)
            val line = buildList(forward.size + backward.size + 1) {
                addAll(backward.asReversed())
                add(point)
                addAll(forward)
            }
            if (line.size > best.size) best = line
        }
        return best
    }

    private fun collect(point: GomokuPoint, rowDelta: Int, columnDelta: Int, stone: GomokuStone): List<GomokuPoint> {
        val result = ArrayList<GomokuPoint>(WIN_LENGTH)
        var row = point.row + rowDelta
        var column = point.column + columnDelta
        while (row in 0 until size && column in 0 until size && cells[row * size + column] == stone) {
            result += GomokuPoint(row, column)
            row += rowDelta
            column += columnDelta
        }
        return result
    }

    companion object {
        const val DEFAULT_SIZE = 15
        const val WIN_LENGTH = 5
    }
}

/** All levels finish or stop an immediate five. Search only mutates its private board. */
class GomokuAi(
    private val stone: GomokuStone,
    private val radius: Int = 2,
    private val difficulty: Int = 1,
    private val random: kotlin.random.Random = kotlin.random.Random.Default
) {
    init { require(radius in 1..4 && difficulty in 0..2) }

    fun chooseMove(game: GomokuGame): GomokuPoint? {
        if (game.isFinished || game.turn != stone) return null
        val center = game.size / 2
        if (game.moveCount == 0) return GomokuPoint(center, center)
        val search = Search(game, radius)
        val own = if (stone == GomokuStone.BLACK) 1 else 2
        val opponent = 3 - own
        val moves = search.ranked(own)
        if (moves.isEmpty()) return null
        val chosen = moves.firstOrNull { it.attack >= WIN } ?: moves.firstOrNull { it.defence >= WIN } ?: when {
            difficulty == 0 && random.nextDouble() < 0.38 -> moves[random.nextInt(minOf(3, moves.size))]
            difficulty == 2 -> moves.take(8).maxBy { candidate ->
                search.board[candidate.at] = own
                val replies = search.ranked(opponent).take(4)
                val worst = replies.minOfOrNull { reply ->
                    search.board[reply.at] = opponent
                    val continuation = search.bestAttack(own)
                    search.board[reply.at] = 0
                    candidate.score - reply.attack * 85 / 100 + continuation * 55 / 100
                } ?: candidate.score
                search.board[candidate.at] = 0
                worst
            } 
            else -> moves.first()
        }
        return search.point(chosen.at)
    }

    private data class Candidate(val at: Int, val attack: Int, val defence: Int, val distance: Int) {
        val score = attack + defence * 85 / 100
    }

    /** A one-cell border stops all four rays without extra objects in the search loop. */
    private class Search(game: GomokuGame, radius: Int) {
        private val size = game.size
        private val stride = size + 2
        val board = IntArray(stride * stride) { -1 }
        private val directions = intArrayOf(1, stride, stride + 1, stride - 1)
        private val candidates: IntArray

        init {
            val near = BooleanArray(board.size)
            for (r in 0 until size) for (c in 0 until size) board[(r + 1) * stride + c + 1] = 0
            for (move in game.moves) {
                val p = move.point
                board[(p.row + 1) * stride + p.column + 1] = if (move.stone == GomokuStone.BLACK) 1 else 2
                for (r in maxOf(0, p.row - radius)..minOf(size - 1, p.row + radius)) {
                    for (c in maxOf(0, p.column - radius)..minOf(size - 1, p.column + radius)) {
                        near[(r + 1) * stride + c + 1] = true
                    }
                }
            }
            candidates = board.indices.filter { near[it] && board[it] == 0 }.toIntArray()
        }

        fun point(at: Int) = GomokuPoint(at / stride - 1, at % stride - 1)
        fun ranked(side: Int): List<Candidate> {
            val centre = size / 2 + 1
            return candidates.asSequence().filter { board[it] == 0 }.map { at ->
                Candidate(at, score(at, side), score(at, 3 - side),
                    kotlin.math.abs(at / stride - centre) + kotlin.math.abs(at % stride - centre))
            }.sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.distance }.thenBy { it.at }).toList()
        }

        fun bestAttack(side: Int): Int {
            var best = 0
            for (at in candidates) if (board[at] == 0) {
                best = maxOf(best, score(at, side))
                if (best >= WIN) return WIN
            }
            return best
        }

        private fun score(at: Int, side: Int): Int {
            var value = 0
            for (d in directions) {
                var positive = at + d
                var negative = at - d
                var length = 1
                while (board[positive] == side) { length++; positive += d }
                while (board[negative] == side) { length++; negative -= d }
                if (length >= GomokuGame.WIN_LENGTH) return WIN
                val open = (if (board[positive] == 0) 1 else 0) + (if (board[negative] == 0) 1 else 0)
                if (open != 0) value += when (length) {
                    4 -> if (open == 2) 100_000 else 12_000
                    3 -> if (open == 2) 8_000 else 800
                    2 -> if (open == 2) 800 else 80
                    else -> if (open == 2) 40 else 8
                }
            }
            return value
        }
    }

    private companion object { const val WIN = 1_000_000 }
}
