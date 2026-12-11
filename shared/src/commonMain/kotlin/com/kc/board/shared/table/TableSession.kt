package com.kc.board.shared.table

import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.gomoku.*
import com.kc.board.shared.games.ludo.*

/**
 * Every game the app offers. Ordinals are part of saved data and the room protocol: append only.
 * Deal games (cards and tiles) hide information and run through [com.kc.board.shared.deal.DealSession]
 * instead of [TableSession].
 */
enum class TableGame(val isDeal: Boolean = false) {
    GOMOKU, XIANGQI, LUDO, BLACKJACK(isDeal = true), ZHAJINHUA(isDeal = true), DOUDIZHU(isDeal = true), HOLDEM(isDeal = true);

    /** Seats a room or local table may have. */
    val seatRange: IntRange get() = when (this) {
        GOMOKU, XIANGQI -> 2..2
        LUDO -> 2..4
        BLACKJACK -> 1..5
        ZHAJINHUA -> 2..6
        DOUDIZHU -> 3..3
        HOLDEM -> 2..9
    }
}

/** The room host supplies the actual die value. Every recorded action is deterministic. */
sealed interface TableAction {
    data class Place(val row: Int, val column: Int) : TableAction
    data class Move(val fromX: Int, val fromY: Int, val toX: Int, val toY: Int) : TableAction
    data class Roll(val value: Int) : TableAction
    data class Fly(val pieceId: Int) : TableAction
    data object Resign : TableAction

    fun encode(): String = when (this) {
        is Place -> "p$row,$column"
        is Move -> "m$fromX,$fromY,$toX,$toY"
        is Roll -> "d$value"
        is Fly -> "f$pieceId"
        Resign -> "r"
    }

    companion object {
        fun decode(encoded: String): TableAction? {
            if (encoded == "r") return Resign
            if (encoded.length !in 2..12) return null
            val fields = encoded.substring(1).split(',')
            if (fields.any { it.length !in 1..2 || it.any { ch -> ch !in '0'..'9' } }) return null
            val n = fields.map { it.toInt() }
            val result = when (encoded[0]) {
                'p' -> if (n.size == 2 && n.all { it in 0 until GomokuGame.DEFAULT_SIZE }) Place(n[0], n[1]) else null
                'm' -> if (n.size == 4 && n[0] in 0..8 && n[1] in 0..9 && n[2] in 0..8 && n[3] in 0..9) Move(n[0], n[1], n[2], n[3]) else null
                'd' -> if (n.size == 1 && n[0] in 1..6) Roll(n[0]) else null
                'f' -> if (n.size == 1 && n[0] in 0..3) Fly(n[0]) else null
                else -> null
            }
            return result?.takeIf { it.encode() == encoded }
        }
    }
}

/**
 * The canonical match state for local play, room hosts and spectators. The journal
 * contains seats as well as actions so an off-turn resignation replays unambiguously.
 * Callers serialize mutations (the Android entry points use the main dispatcher).
 */
class TableSession(
    val game: TableGame,
    val playerCount: Int = if (game == TableGame.LUDO) 4 else 2,
    /** A 飞行棋 game saved before 2.0.5 ("KB2"): it replays on the old route, see [LudoRules.classicRoute]. */
    val legacyLudo: Boolean = false,
) {
    init {
        require(!game.isDeal)
        require(if (game == TableGame.LUDO) playerCount in 2..4 else playerCount == 2)
    }

    var gomoku: GomokuGame? = if (game == TableGame.GOMOKU) GomokuGame() else null
        private set
    private var chessGame = if (game == TableGame.XIANGQI) ChineseChessGame() else null
    val chess: ChessState? get() = chessGame?.state
    val chessRepetition: ChessRepetition? get() = chessGame?.repetition

    private val ludoEngine = if (game == TableGame.LUDO) LudoEngine(if (legacyLudo) LudoRules.legacy() else LudoRules.standard()) else null
    var ludo: LudoGameState? = ludoEngine?.newGame(
        LudoColor.entries.take(playerCount).map { color -> LudoPlayer(color.name, color) }
    )
        private set

    var resignedSeats: Set<Int> = emptySet()
        private set
    var finished: Boolean = false
        private set
    var winnerSeat: Int? = null
        private set
    val turnSeat: Int get() = when (game) {
        TableGame.GOMOKU -> if (gomoku!!.turn == GomokuStone.BLACK) 0 else 1
        TableGame.XIANGQI -> if (chess!!.sideToMove == ChessSide.RED) 0 else 1
        TableGame.LUDO -> ludo!!.currentPlayerIndex
        else -> error("not a board game")
    }

    private data class Entry(val seat: Int, val action: TableAction)
    private val journal = mutableListOf<Entry>()
    val revision: Int get() = journal.size
    val lastAction: TableAction? get() = journal.lastOrNull()?.action
    val lastActorSeat: Int? get() = journal.lastOrNull()?.seat

    fun apply(action: TableAction, actorSeat: Int = turnSeat): Boolean {
        if (finished || actorSeat !in 0 until playerCount || actorSeat in resignedSeats) return false
        if (action != TableAction.Resign && actorSeat != turnSeat) return false
        when (action) {
            is TableAction.Place -> {
                val board = gomoku ?: return false
                if (board.place(GomokuPoint(action.row, action.column)) !is GomokuMoveResult.Accepted) return false
                if (board.isFinished) end(board.winner?.ordinal)
            }
            is TableAction.Move -> {
                val board = chessGame ?: return false
                if (action.fromX !in 0..8 || action.toX !in 0..8 || action.fromY !in 0..9 || action.toY !in 0..9) return false
                if (!board.play(ChessPosition(action.fromX, action.fromY), ChessPosition(action.toX, action.toY))) return false
                when (board.status()) {
                    ChessGameStatus.RED_WON -> end(0)
                    ChessGameStatus.BLACK_WON -> end(1)
                    ChessGameStatus.DRAW -> end(null)
                    ChessGameStatus.ONGOING -> Unit
                }
            }
            is TableAction.Roll -> {
                val result = ludoEngine?.roll(ludo ?: return false, action.value) as? LudoRollResult.Rolled ?: return false
                updateLudo(result.state)
            }
            is TableAction.Fly -> {
                val result = ludoEngine?.move(ludo ?: return false, action.pieceId) as? LudoMoveResult.Accepted ?: return false
                updateLudo(result.state)
            }
            TableAction.Resign -> {
                gomoku?.resign(if (actorSeat == 0) GomokuStone.BLACK else GomokuStone.WHITE, allowOffTurn = true)
                resignedSeats = resignedSeats + actorSeat
                if (game == TableGame.LUDO) {
                    val old = ludo!!
                    val withoutPieces = old.players.mapIndexed { index, player ->
                        if (index == actorSeat) player.copy(pieces = player.pieces.map { it.copy(progress = LudoPiece.YARD) }) else player
                    }
                    updateLudo(old.copy(players = withoutPieces))
                }
                if (resignedSeats.size == playerCount - 1) {
                    val winner = (0 until playerCount).first { it !in resignedSeats }
                    end(winner)
                    ludo = ludo?.copy(phase = LudoTurnPhase.GAME_OVER, winnerIndex = winner, lastRoll = null)
                }
            }
        }
        journal += Entry(actorSeat, action)
        return true
    }

    private fun updateLudo(next: LudoGameState) {
        ludo = if (next.currentPlayerIndex in resignedSeats) {
            val seat = (1..playerCount).asSequence().map { (next.currentPlayerIndex + it) % playerCount }
                .first { it !in resignedSeats }
            next.copy(currentPlayerIndex = seat, phase = LudoTurnPhase.NEED_ROLL, lastRoll = null,
                consecutiveSixes = 0, turnSixPieces = emptySet(), turnNumber = next.turnNumber + 1)
        } else next
        next.winnerIndex?.let { end(it) }
    }

    private fun end(winner: Int?) {
        finished = true
        winnerSeat = winner
    }

    fun aiAction(difficulty: Int = 1): TableAction? = planComputerTurn(difficulty)()

    /** Captures the board before an asynchronous search. Randomness is injected for repeatable tests. */
    fun planComputerTurn(difficulty: Int = 1, random: kotlin.random.Random = kotlin.random.Random.Default): () -> TableAction? {
        if (finished) return { null }
        val level = difficulty.coerceIn(0, 2)
        when (game) {
            TableGame.GOMOKU -> {
                val snapshot = requireNotNull(gomoku).copy()
                return { GomokuAi(snapshot.turn, difficulty = level, random = random).chooseMove(snapshot)?.let { TableAction.Place(it.row, it.column) } }
            }
            TableGame.XIANGQI -> {
                val snapshot = requireNotNull(chess)
                // An independent copy: the background search plays and undoes candidates on it.
                val path = requireNotNull(chessGame).copy()
                return { XiangqiComputer(level).choose(snapshot, path) }
            }
            TableGame.LUDO -> {
                val snapshot = requireNotNull(ludo)
                return { flightComputer(snapshot, level, random) }
            }
            else -> error("not a board game")
        }
    }

    fun undo(): Boolean = rewindTo(journal.lastIndex)

    /** Includes the computer replies that followed the last decision by this human. */
    fun canUndoToSeat(seat: Int): Boolean = journal.any { it.seat == seat }
    fun undoToSeat(seat: Int): Boolean = rewindTo(journal.indexOfLast { it.seat == seat })

    private fun rewindTo(size: Int): Boolean {
        if (size < 0) return false
        val restored = TableSession(game, playerCount, legacyLudo)
        for (i in 0 until size) {
            val entry = journal[i]
            check(restored.apply(entry.action, entry.seat))
        }
        journal.subList(size, journal.size).clear()
        gomoku = restored.gomoku
        chessGame = restored.chessGame
        ludo = restored.ludo
        resignedSeats = restored.resignedSeats
        finished = restored.finished
        winnerSeat = restored.winnerSeat
        return true
    }

    fun encode(): String = buildString {
        // 飞行棋 on the classic route is "KB3" so an older app or server never replays it on the old route.
        append(if (game == TableGame.LUDO && !legacyLudo) "KB3|" else "KB2|").append(game.name).append('|').append(playerCount)
        for (entry in journal) append('|').append(entry.seat).append(':').append(entry.action.encode())
    }

    companion object {
        /** Rejected snapshots never modify an existing match. A completed record must replay in full. */
        fun decode(encoded: String): TableSession? {
            if (encoded.length < 10) return null
            val fields = encoded.splitToSequence('|').iterator()
            val format = fields.next()
            if (format != "KB2" && format != "KB3" || !fields.hasNext()) return null
            val name = fields.next()
            val game = TableGame.entries.firstOrNull { it.name == name && !it.isDeal } ?: return null
            if (format == "KB3" && game != TableGame.LUDO) return null
            if (!fields.hasNext()) return null
            val symbol = fields.next().singleOrNull()?.takeIf { it in '2'..'4' } ?: return null
            val count = symbol - '0'
            if (if (game == TableGame.LUDO) count !in 2..4 else count != 2) return null
            val result = TableSession(game, count, legacyLudo = game == TableGame.LUDO && format == "KB2")
            for (entry in fields) {
                if (entry.length !in 3..14 || entry[1] != ':' || entry[0] !in '0'..'3') return null
                val action = TableAction.decode(entry.substring(2)) ?: return null
                if (!result.apply(action, entry[0] - '0')) return null
            }
            return result
        }
    }
}
