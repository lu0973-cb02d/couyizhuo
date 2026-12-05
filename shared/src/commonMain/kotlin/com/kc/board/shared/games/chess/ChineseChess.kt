package com.kc.board.shared.games.chess

/**
 * A platform independent Xiangqi (Chinese chess) rules engine.
 *
 * Coordinates use x = 0..8 from the red player's left to right and
 * y = 0..9 from black's side to red's side. Red starts at the bottom and
 * moves towards decreasing y values. The engine contains no Android or JVM
 * dependencies, so the file can be copied directly into commonMain.
 */

enum class ChessSide {
    RED,
    BLACK;

    fun opposite(): ChessSide = if (this == RED) BLACK else RED
}

enum class ChessPieceType {
    KING,
    ADVISOR,
    ELEPHANT,
    HORSE,
    CHARIOT,
    CANNON,
    SOLDIER
}

data class ChessPiece(
    val side: ChessSide,
    val type: ChessPieceType
)

data class ChessPosition(val x: Int, val y: Int) {
    init {
        require(x in 0..8) { "x must be in 0..8" }
        require(y in 0..9) { "y must be in 0..9" }
    }

    fun index(): Int = y * BOARD_WIDTH + x

    companion object {
        fun fromIndex(index: Int): ChessPosition {
            require(index in 0 until BOARD_SIZE) { "index must be in 0..89" }
            return ChessPosition(index % BOARD_WIDTH, index / BOARD_WIDTH)
        }
    }
}

data class ChessMove(
    val from: ChessPosition,
    val to: ChessPosition,
    val moved: ChessPiece,
    val captured: ChessPiece?
)

enum class ChessGameStatus {
    ONGOING,
    RED_WON,
    BLACK_WON,
    DRAW
}

data class ChessState(
    val board: List<ChessPiece?>,
    val sideToMove: ChessSide,
    val ply: Int
) {
    init {
        require(board.size == BOARD_SIZE) { "A Xiangqi board has 90 squares" }
    }

    fun pieceAt(position: ChessPosition): ChessPiece? = board[position.index()]

    fun pieceAt(x: Int, y: Int): ChessPiece? {
        if (x !in 0..8 || y !in 0..9) return null
        return board[y * BOARD_WIDTH + x]
    }

    /** Validates coordinates, pieces, geometry and king safety at the public boundary. */
    fun apply(move: ChessMove): ChessState {
        require(ChineseChessEngine().findMove(this, move.from, move.to) == move) { "Illegal Xiangqi move" }
        return afterCandidate(move)
    }

    internal fun afterCandidate(move: ChessMove): ChessState {
        require(move.from.index() in board.indices && move.to.index() in board.indices)
        require(move.moved.side == sideToMove && pieceAt(move.from) == move.moved && pieceAt(move.to) == move.captured) { "Move does not match the board" }
        val nextBoard = board.toMutableList()
        nextBoard[move.from.index()] = null
        nextBoard[move.to.index()] = move.moved
        return ChessState(nextBoard, sideToMove.opposite(), ply + 1)
    }

    companion object {
        fun initial(): ChessState {
            val board = MutableList<ChessPiece?>(BOARD_SIZE) { null }
            val backRank = listOf(
                ChessPieceType.CHARIOT,
                ChessPieceType.HORSE,
                ChessPieceType.ELEPHANT,
                ChessPieceType.ADVISOR,
                ChessPieceType.KING,
                ChessPieceType.ADVISOR,
                ChessPieceType.ELEPHANT,
                ChessPieceType.HORSE,
                ChessPieceType.CHARIOT
            )

            for (x in 0..8) {
                board[ChessPosition(x, 0).index()] = ChessPiece(ChessSide.BLACK, backRank[x])
                board[ChessPosition(x, 9).index()] = ChessPiece(ChessSide.RED, backRank[x])
            }
            board[ChessPosition(1, 2).index()] = ChessPiece(ChessSide.BLACK, ChessPieceType.CANNON)
            board[ChessPosition(7, 2).index()] = ChessPiece(ChessSide.BLACK, ChessPieceType.CANNON)
            board[ChessPosition(1, 7).index()] = ChessPiece(ChessSide.RED, ChessPieceType.CANNON)
            board[ChessPosition(7, 7).index()] = ChessPiece(ChessSide.RED, ChessPieceType.CANNON)
            for (x in listOf(0, 2, 4, 6, 8)) {
                board[ChessPosition(x, 3).index()] = ChessPiece(ChessSide.BLACK, ChessPieceType.SOLDIER)
                board[ChessPosition(x, 6).index()] = ChessPiece(ChessSide.RED, ChessPieceType.SOLDIER)
            }
            return ChessState(board.toList(), ChessSide.RED, 0)
        }

        /** Creates a position for tests, puzzle mode and network snapshots. */
        fun fromPieces(
            sideToMove: ChessSide,
            pieces: Map<ChessPosition, ChessPiece>,
            ply: Int = 0
        ): ChessState {
            val board = MutableList<ChessPiece?>(BOARD_SIZE) { null }
            pieces.forEach { (position, piece) -> board[position.index()] = piece }
            return ChessState(board.toList(), sideToMove, ply)
        }
    }
}

class ChineseChessEngine {

    fun legalMoves(state: ChessState): List<ChessMove> = buildList {
        state.board.forEachIndexed { index, piece ->
            if (piece?.side == state.sideToMove) addAll(legalMovesFrom(state, ChessPosition.fromIndex(index)))
        }
    }

    fun legalMovesFrom(state: ChessState, from: ChessPosition): List<ChessMove> {
        val piece = state.pieceAt(from) ?: return emptyList()
        if (piece.side != state.sideToMove) return emptyList()
        return pseudoMoves(state, from, piece).filter { !isInCheck(state.afterCandidate(it), piece.side) }
    }

    fun findMove(state: ChessState, from: ChessPosition, to: ChessPosition): ChessMove? {
        val piece = state.pieceAt(from) ?: return null
        if (piece.side != state.sideToMove || from == to) return null
        val candidate = pseudoMoves(state, from, piece).firstOrNull { it.to == to } ?: return null
        return candidate.takeUnless { isInCheck(state.afterCandidate(it), piece.side) }
    }

    /** Test target-specific legal captures without generating every move of both armies. */
    internal fun canCaptureAt(state: ChessState, square: ChessPosition): Boolean =
        state.board.indices.any { index ->
            state.board[index]?.side == state.sideToMove && findMove(state, ChessPosition.fromIndex(index), square) != null
        }

    fun isInCheck(state: ChessState, side: ChessSide): Boolean {
        val king = findKing(state, side) ?: return true
        return isSquareAttacked(state, king, side.opposite())
    }

    /** Stops at the first legal move, so it is much cheaper than generating all of them. */
    fun hasLegalMove(state: ChessState): Boolean {
        for (index in state.board.indices) {
            val piece = state.board[index] ?: continue
            if (piece.side != state.sideToMove) continue
            if (pseudoMoves(state, ChessPosition.fromIndex(index), piece).any { !isInCheck(state.afterCandidate(it), piece.side) }) return true
        }
        return false
    }

    fun isCheckmate(state: ChessState, side: ChessSide = state.sideToMove): Boolean =
        isInCheck(state, side) && legalMovesFor(state, side).isEmpty()

    fun status(state: ChessState): ChessGameStatus {
        val redKing = findKing(state, ChessSide.RED)
        val blackKing = findKing(state, ChessSide.BLACK)
        if (redKing == null) return ChessGameStatus.BLACK_WON
        if (blackKing == null) return ChessGameStatus.RED_WON

        if (state.board.indices.any { index ->
                state.board[index]?.side == state.sideToMove && legalMovesFrom(state, ChessPosition.fromIndex(index)).isNotEmpty()
            }) {
            val attackingPiece = state.board.any { piece ->
                piece != null && piece.type != ChessPieceType.KING && piece.type != ChessPieceType.ADVISOR && piece.type != ChessPieceType.ELEPHANT
            }
            return if (attackingPiece) ChessGameStatus.ONGOING else ChessGameStatus.DRAW
        }
        return if (state.sideToMove == ChessSide.RED) {
            ChessGameStatus.BLACK_WON
        } else {
            ChessGameStatus.RED_WON
        }
    }

    private fun legalMovesFor(state: ChessState, side: ChessSide): List<ChessMove> {
        if (state.sideToMove == side) return legalMoves(state)
        return legalMoves(state.copy(sideToMove = side))
    }

    private fun pseudoMoves(state: ChessState, from: ChessPosition, piece: ChessPiece): List<ChessMove> {
        val result = mutableListOf<ChessMove>()
        fun addTarget(x: Int, y: Int) {
            if (!inside(x, y)) return
            val target = state.pieceAt(x, y)
            if (target?.side == piece.side) return
            // Capturing a general is represented by checkmate in Xiangqi. It is
            // never exposed as a move because the game ends before capture.
            if (target?.type == ChessPieceType.KING) return
            result += ChessMove(from, ChessPosition(x, y), piece, target)
        }

        when (piece.type) {
            ChessPieceType.KING -> {
                val steps = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
                steps.forEach { (dx, dy) ->
                    val x = from.x + dx
                    val y = from.y + dy
                    if (inPalace(piece.side, x, y)) addTarget(x, y)
                }
            }

            ChessPieceType.ADVISOR -> {
                val steps = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)
                steps.forEach { (dx, dy) ->
                    val x = from.x + dx
                    val y = from.y + dy
                    if (inPalace(piece.side, x, y)) addTarget(x, y)
                }
            }

            ChessPieceType.ELEPHANT -> {
                val steps = listOf(2 to 2, 2 to -2, -2 to 2, -2 to -2)
                steps.forEach { (dx, dy) ->
                    val eyeX = from.x + dx / 2
                    val eyeY = from.y + dy / 2
                    val x = from.x + dx
                    val y = from.y + dy
                    if (inside(x, y) && state.pieceAt(eyeX, eyeY) == null && ownRiver(piece.side, y)) {
                        addTarget(x, y)
                    }
                }
            }

            ChessPieceType.HORSE -> {
                val steps = listOf(
                    1 to 2, 1 to -2, -1 to 2, -1 to -2,
                    2 to 1, 2 to -1, -2 to 1, -2 to -1
                )
                steps.forEach { (dx, dy) ->
                    val legX = from.x + if (kotlin.math.abs(dx) == 2) dx / 2 else 0
                    val legY = from.y + if (kotlin.math.abs(dy) == 2) dy / 2 else 0
                    if (state.pieceAt(legX, legY) == null) addTarget(from.x + dx, from.y + dy)
                }
            }

            ChessPieceType.CHARIOT -> addSlidingMoves(state, from, piece, result, cannon = false)
            ChessPieceType.CANNON -> addSlidingMoves(state, from, piece, result, cannon = true)

            ChessPieceType.SOLDIER -> {
                val direction = if (piece.side == ChessSide.RED) -1 else 1
                addTarget(from.x, from.y + direction)
                if (hasCrossedRiver(piece.side, from.y)) {
                    addTarget(from.x - 1, from.y)
                    addTarget(from.x + 1, from.y)
                }
            }
        }
        return result
    }

    private fun addSlidingMoves(
        state: ChessState,
        from: ChessPosition,
        piece: ChessPiece,
        result: MutableList<ChessMove>,
        cannon: Boolean
    ) {
        val directions = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        directions.forEach { (dx, dy) ->
            var x = from.x + dx
            var y = from.y + dy
            var screenFound = false
            while (inside(x, y)) {
                val target = state.pieceAt(x, y)
                if (!cannon) {
                    if (target == null) {
                        result += ChessMove(from, ChessPosition(x, y), piece, null)
                    } else {
                        if (target.side != piece.side && target.type != ChessPieceType.KING) {
                            result += ChessMove(from, ChessPosition(x, y), piece, target)
                        }
                        break
                    }
                } else if (!screenFound) {
                    if (target == null) {
                        result += ChessMove(from, ChessPosition(x, y), piece, null)
                    } else {
                        screenFound = true
                    }
                } else if (target != null) {
                    if (target.side != piece.side && target.type != ChessPieceType.KING) {
                        result += ChessMove(from, ChessPosition(x, y), piece, target)
                    }
                    break
                }
                x += dx
                y += dy
            }
        }
    }

    private fun isSquareAttacked(state: ChessState, target: ChessPosition, bySide: ChessSide): Boolean {
        val targetPiece = state.pieceAt(target)
        for (index in 0 until BOARD_SIZE) {
            val piece = state.board[index] ?: continue
            if (piece.side != bySide) continue
            val from = ChessPosition.fromIndex(index)
            if (pieceAttacksSquare(state, from, piece, target, targetPiece)) return true
        }
        return false
    }

    private fun pieceAttacksSquare(
        state: ChessState,
        from: ChessPosition,
        piece: ChessPiece,
        target: ChessPosition,
        targetPiece: ChessPiece?
    ): Boolean {
        val dx = target.x - from.x
        val dy = target.y - from.y
        return when (piece.type) {
            ChessPieceType.KING -> {
                (kotlin.math.abs(dx) + kotlin.math.abs(dy) == 1) ||
                    (targetPiece?.type == ChessPieceType.KING && dx == 0 && clearBetween(state, from, target))
            }

            ChessPieceType.ADVISOR -> kotlin.math.abs(dx) == 1 && kotlin.math.abs(dy) == 1 && inPalace(piece.side, target.x, target.y)

            ChessPieceType.ELEPHANT -> {
                kotlin.math.abs(dx) == 2 && kotlin.math.abs(dy) == 2 &&
                    ownRiver(piece.side, target.y) &&
                    state.pieceAt(from.x + dx / 2, from.y + dy / 2) == null
            }

            ChessPieceType.HORSE -> {
                val lShape = (kotlin.math.abs(dx) == 1 && kotlin.math.abs(dy) == 2) ||
                    (kotlin.math.abs(dx) == 2 && kotlin.math.abs(dy) == 1)
                val legX = from.x + if (kotlin.math.abs(dx) == 2) dx / 2 else 0
                val legY = from.y + if (kotlin.math.abs(dy) == 2) dy / 2 else 0
                lShape && state.pieceAt(legX, legY) == null
            }

            ChessPieceType.CHARIOT -> (dx == 0 || dy == 0) && clearBetween(state, from, target)

            ChessPieceType.CANNON -> {
                targetPiece != null && (dx == 0 || dy == 0) &&
                    countBetween(state, from, target) == 1
            }

            ChessPieceType.SOLDIER -> {
                val direction = if (piece.side == ChessSide.RED) -1 else 1
                (dx == 0 && dy == direction) ||
                    (hasCrossedRiver(piece.side, from.y) && dy == 0 && kotlin.math.abs(dx) == 1)
            }
        }
    }

    private fun findKing(state: ChessState, side: ChessSide): ChessPosition? {
        for (index in 0 until BOARD_SIZE) {
            val piece = state.board[index] ?: continue
            if (piece.side == side && piece.type == ChessPieceType.KING) return ChessPosition.fromIndex(index)
        }
        return null
    }

    private fun clearBetween(state: ChessState, from: ChessPosition, to: ChessPosition): Boolean {
        if (from.x != to.x && from.y != to.y) return false
        val dx = (to.x - from.x).compareTo(0)
        val dy = (to.y - from.y).compareTo(0)
        var x = from.x + dx
        var y = from.y + dy
        while (x != to.x || y != to.y) {
            if (state.pieceAt(x, y) != null) return false
            x += dx
            y += dy
        }
        return true
    }

    private fun countBetween(state: ChessState, from: ChessPosition, to: ChessPosition): Int {
        if (from.x != to.x && from.y != to.y) return Int.MAX_VALUE
        val dx = (to.x - from.x).compareTo(0)
        val dy = (to.y - from.y).compareTo(0)
        var x = from.x + dx
        var y = from.y + dy
        var count = 0
        while (x != to.x || y != to.y) {
            if (state.pieceAt(x, y) != null) count += 1
            x += dx
            y += dy
        }
        return count
    }

    private fun inPalace(side: ChessSide, x: Int, y: Int): Boolean =
        x in 3..5 && if (side == ChessSide.RED) y in 7..9 else y in 0..2

    private fun ownRiver(side: ChessSide, y: Int): Boolean =
        if (side == ChessSide.RED) y >= 5 else y <= 4

    private fun hasCrossedRiver(side: ChessSide, y: Int): Boolean =
        if (side == ChessSide.RED) y <= 4 else y >= 5

    private fun inside(x: Int, y: Int): Boolean = x in 0..8 && y in 0..9
}

/** The on-screen warning gives a unilateral checker or chaser one cycle to vary. */
data class ChessRepetition(
    val draw: Boolean = false,
    val warnedSide: ChessSide? = null,
    val lossSide: ChessSide? = null
)

private data class ChessPositionKey(val pieces: List<ChessPiece?>, val side: ChessSide)
private data class ChessFrame(
    val state: ChessState,
    val incoming: ChessMove?,
    val quietPlies: Int = 0,
    val redChecks: Int = 0,
    val blackChecks: Int = 0
) {
    val key = ChessPositionKey(state.board, state.sideToMove)
    // Either side may claim the count, and at most ten of the claimant's checks count.
    val naturalCount = quietPlies - minOf((redChecks - 10).coerceAtLeast(0), (blackChecks - 10).coerceAtLeast(0))
}

/** The path matters for repetition. Undo, redo and branching preserve that path. */
class ChineseChessGame(initial: ChessState = ChessState.initial()) {
    private val engine = ChineseChessEngine()
    private val history = mutableListOf(ChessFrame(initial, null))
    private val future = mutableListOf<ChessFrame>()
    private val occurrences = mutableMapOf(history.first().key to mutableListOf(0))

    val state: ChessState get() = history.last().state
    var repetition: ChessRepetition? = null
        private set
    private var boardStatus = engine.status(initial)
    private val ended: Boolean get() = status() != ChessGameStatus.ONGOING

    fun status(): ChessGameStatus = when (repetition?.lossSide) {
        ChessSide.RED -> ChessGameStatus.BLACK_WON
        ChessSide.BLACK -> ChessGameStatus.RED_WON
        null -> if (repetition?.draw == true) ChessGameStatus.DRAW else boardStatus
    }

    fun legalMoves(): List<ChessMove> = if (ended) emptyList() else engine.legalMoves(state)
    fun legalMovesFrom(from: ChessPosition): List<ChessMove> = if (ended) emptyList() else engine.legalMovesFrom(state, from)
    fun isInCheck(side: ChessSide): Boolean = engine.isInCheck(state, side)

    fun play(from: ChessPosition, to: ChessPosition): Boolean {
        if (ended) return false
        val move = engine.findMove(state, from, to) ?: return false
        return commit(move)
    }

    fun play(move: ChessMove): Boolean {
        if (ended || engine.findMove(state, move.from, move.to) != move) return false
        return commit(move)
    }

    private fun commit(move: ChessMove): Boolean {
        val next = state.afterCandidate(move)
        val previous = history.last()
        val frame = if (move.captured != null) ChessFrame(next, move) else {
            val check = engine.isInCheck(next, next.sideToMove)
            ChessFrame(next, move, previous.quietPlies + 1,
                previous.redChecks + if (check && move.moved.side == ChessSide.RED) 1 else 0,
                previous.blackChecks + if (check && move.moved.side == ChessSide.BLACK) 1 else 0)
        }
        append(frame)
        future.clear()
        return true
    }

    private fun append(frame: ChessFrame) {
        history += frame
        occurrences.getOrPut(frame.key) { mutableListOf() }.add(history.lastIndex)
        evaluate()
    }

    private fun evaluate() {
        boardStatus = engine.status(state)
        repetition = null
        if (boardStatus != ChessGameStatus.ONGOING) return
        if (history.last().naturalCount >= 100) boardStatus = ChessGameStatus.DRAW
        val visits = occurrences.getValue(history.last().key)
        if (visits.size < 3) return
        // Compare consecutive, identical cycles. The same diagram reached by different
        // move orders counts for a neutral draw, but cannot alone prove a foul.
        val end = visits.last()
        val middle = visits[visits.lastIndex - 1]
        val start = visits[visits.lastIndex - 2]
        val period = end - middle
        val sameCycle = middle - start == period && (1..period).all { history[start + it].key == history[middle + it].key }
        if (!sameCycle) {
            repetition = ChessRepetition(draw = true)
            return
        }
        val checkers = ChessSide.entries.filter { side ->
            (middle + 1..end).filter { history[it].incoming!!.moved.side == side }
                .all { engine.isInCheck(history[it].state, side.opposite()) }
        }
        val offender = when (checkers.size) {
            1 -> checkers.single()
            2 -> null
            else -> perpetualChasers(middle, end).singleOrNull()
        }
        if (offender == null) {
            repetition = ChessRepetition(draw = true)
            return
        }
        val previous = visits.getOrNull(visits.lastIndex - 3)
        val continued = previous != null && start - previous == period &&
            (1..period).all { history[previous + it].key == history[start + it].key }
        repetition = if (continued) ChessRepetition(lossSide = offender) else ChessRepetition(warnedSide = offender)
    }

    /**
     * A chase requires a fresh material threat against the same physical piece on
     * every move. Legal recaptures distinguish real protection from a pinned guard.
     * Ordinary exchanges, uncrossed pawns, and general or pawn attacks are exempt.
     */
    private fun perpetualChasers(start: Int, end: Int): List<ChessSide> {
        val ids = IntArray(BOARD_SIZE) { it }
        val targets = mutableMapOf<ChessSide, Set<Int>>()
        for (i in start + 1..end) {
            val previous = history[i - 1].state
            val current = history[i].state
            val move = history[i].incoming!!
            val side = move.moved.side
            if (targets[side]?.isEmpty() == true) {
                ids[move.to.index()] = ids[move.from.index()]
                continue
            }
            val before = chaseThreats(previous, side, ids)
            ids[move.to.index()] = ids[move.from.index()]
            val fresh = if (engine.isInCheck(current, side.opposite())) emptySet() else (chaseThreats(current, side, ids) - before).mapTo(mutableSetOf()) { it.target }
            targets[side] = targets[side]?.intersect(fresh) ?: fresh
        }
        return targets.filterValues { it.isNotEmpty() }.keys.toList()
    }

    private data class Threat(val attacker: Int, val target: Int)

    private fun chaseThreats(state: ChessState, side: ChessSide, ids: IntArray): Set<Threat> {
        val attacking = if (state.sideToMove == side) state else state.copy(sideToMove = side)
        val defending = if (state.sideToMove != side) state else state.copy(sideToMove = side.opposite())
        return buildSet {
            for (move in engine.legalMoves(attacking)) {
                val target = move.captured ?: continue
                if (move.moved.type == ChessPieceType.KING || move.moved.type == ChessPieceType.SOLDIER) continue
                if (target.type == ChessPieceType.SOLDIER &&
                    (if (target.side == ChessSide.RED) move.to.y >= 5 else move.to.y <= 4)) continue
                if (move.moved.type == target.type && engine.findMove(defending, move.to, move.from) != null) continue
                val heavyChase = target.type == ChessPieceType.CHARIOT &&
                    (move.moved.type == ChessPieceType.CANNON || move.moved.type == ChessPieceType.HORSE)
                if (heavyChase || !engine.canCaptureAt(attacking.afterCandidate(move), move.to)) add(Threat(ids[move.from.index()], ids[move.to.index()]))
            }
        }
    }

    fun undo(): Boolean {
        if (!canUndo()) return false
        val frame = history.removeAt(history.lastIndex)
        future += frame
        val visits = occurrences.getValue(frame.key)
        visits.removeAt(visits.lastIndex)
        if (visits.isEmpty()) occurrences.remove(frame.key)
        evaluate()
        return true
    }

    fun redo(): Boolean {
        val frame = future.removeLastOrNull() ?: return false
        append(frame)
        return true
    }

    /** An independent copy of the move path and repetition bookkeeping. The redo stack is not copied. */
    fun copy(): ChineseChessGame {
        val clone = ChineseChessGame(history.first().state)
        clone.history.clear()
        clone.history.addAll(history)
        clone.occurrences.clear()
        for ((key, visits) in occurrences) clone.occurrences[key] = visits.toMutableList()
        clone.repetition = repetition
        clone.boardStatus = boardStatus
        return clone
    }

    fun canUndo(): Boolean = history.size > 1
    fun canRedo(): Boolean = future.isNotEmpty()
}

private const val BOARD_WIDTH = 9
private const val BOARD_SIZE = 90
