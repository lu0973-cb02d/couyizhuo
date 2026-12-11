package com.kc.board.shared.games.ludo

import kotlin.random.Random

/** The four standard colours on a Chinese aeroplane chess board. */
enum class LudoColor {
    RED,
    YELLOW,
    GREEN,
    BLUE
}

enum class LudoTurnPhase {
    NEED_ROLL,
    NEED_MOVE,
    GAME_OVER
}

enum class LudoStackMode {
    /** Every die result moves exactly one selected plane. */
    SINGLE_PIECE,

    /** A same-colour stack moves as one group. */
    GROUP
}

enum class LudoRejectReason {
    GAME_FINISHED,
    WRONG_PHASE,
    INVALID_DICE,
    INVALID_PLAYER,
    INVALID_PIECE,
    ILLEGAL_MOVE,
    DUPLICATE_PLAYER,
    DUPLICATE_COLOR
}

/**
 * Rules are explicit because regional flying-chess sets differ in their
 * treatment of safe squares, stacks, shortcuts and extra turns.
 *
 * Progress values in this engine are stable and serialisable. With the classic route ([classicRoute], the default):
 * - -1 is the airport (hangar)
 * - 0 is the take-off point beside the hangar, off the loop: a six puts a plane here
 * - 1..50 are outer-track squares, from the one after the take-off point to the colour's arrow square
 *   lined up with its home lane
 * - 51..55 are the five colour-specific approach squares
 * - [LudoPiece.FINISHED] is the centre finish sentinel
 *
 * The legacy route (games saved before 2.0.5) had no take-off point and went one square past the arrow square:
 * 0..51 on the loop, 52..56 in the lane. It is kept only so those games replay as they were played.
 */
data class LudoRules(
    val trackLength: Int = 52,
    val homeLaneLength: Int = 6,
    val piecesPerPlayer: Int = 4,
    val entryRoll: Int = 6,
    val startIndices: Map<LudoColor, Int> = mapOf(
        LudoColor.RED to 0,
        LudoColor.YELLOW to 13,
        LudoColor.GREEN to 26,
        LudoColor.BLUE to 39
    ),
    /** Loop squares where nobody is captured. The classic route has none: a new plane waits on its take-off point, off the loop. */
    val safeTrackIndices: Set<Int> = emptySet(),
    /** Both maps use distance from this colour's start; each colour rotates by a quarter turn. */
    val sameColourJumpSquares: Map<Int, Int> = (2 until trackLength - 5 step 4).associateWith { 4 },
    val shortcutLinks: Map<Int, Int> = if (trackLength > 34) mapOf(18 to 30) else emptyMap(),
    val shortcutExtraJump: Int = 4,
    val stackMode: LudoStackMode = LudoStackMode.SINGLE_PIECE,
    val captureAllOpponentsOnSquare: Boolean = true,
    /** An opposing two-piece stack blocks a move from passing through it. */
    val enemyStackBlocksPath: Boolean = true,
    val extraTurnOnSix: Boolean = true,
    val extraTurnOnCapture: Boolean = true,
    val extraTurnOnFinish: Boolean = true,
    val threeSixPenalty: Boolean = true,
    /** Traditional play requires an exact roll to enter the centre. */
    val bounceAtHome: Boolean = false,
    /** Take off to a point beside the hangar and turn into the home lane at the colour's arrow square; see above. */
    val classicRoute: Boolean = true,
) {
    /** The first home-lane progress. */
    val laneStart: Int
        get() = if (classicRoute) trackLength - 1 else trackLength

    val finishProgress: Int
        get() = laneStart + homeLaneLength - 1

    /** Whether [progress] is a square of the shared outer loop (not the airport, take-off point or home lane). */
    fun onLoop(progress: Int): Boolean = progress in (if (classicRoute) 1 else 0) until laneStart

    fun trackIndex(color: LudoColor, progress: Int): Int? =
        if (onLoop(progress)) (startIndices.getValue(color) + progress) % trackLength else null

    init {
        require(trackLength > 0) { "trackLength must be positive" }
        require(homeLaneLength > 0) { "homeLaneLength must be positive" }
        require(piecesPerPlayer > 0) { "piecesPerPlayer must be positive" }
        require(entryRoll in 1..6) { "entryRoll must be between 1 and 6" }
        require(startIndices.keys.containsAll(LudoColor.entries.toSet())) {
            "startIndices must define all four colours"
        }
        require(startIndices.values.all { it in 0 until trackLength }) {
            "start indices must be on the outer track"
        }
        require(safeTrackIndices.all { it in 0 until trackLength }) {
            "safe squares must be on the outer track"
        }
        require(sameColourJumpSquares.all { (from, distance) -> from in 0 until trackLength && distance in 1 until trackLength - from })
        require(shortcutLinks.keys.all { it in 0 until trackLength })
        require(shortcutLinks.all { (from, to) -> to in from + 1 until trackLength })
        require(shortcutExtraJump >= 0)
    }

    companion object {
        fun standard(): LudoRules = LudoRules()

        /** The route games saved before 2.0.5 were played on. */
        fun legacy(): LudoRules = LudoRules(safeTrackIndices = setOf(0, 13, 26, 39), classicRoute = false)
    }
}

data class LudoPlayer(
    val id: String,
    val color: LudoColor,
    val displayName: String = id
)

data class LudoPiece(
    val id: Int,
    val progress: Int = YARD
) {
    val isInAirport: Boolean
        get() = progress == YARD

    val isFinished: Boolean
        get() = progress == FINISHED

    companion object {
        const val YARD = -1
        const val FINISHED = Int.MAX_VALUE
    }
}

data class LudoPlayerState(
    val player: LudoPlayer,
    val pieces: List<LudoPiece>
) {
    init {
        require(pieces.isNotEmpty()) { "a player must have at least one piece" }
        require(pieces.map { it.id }.distinct().size == pieces.size) {
            "piece ids must be unique per player"
        }
    }

    val finishedCount: Int
        get() = pieces.count { it.isFinished }

    val allFinished: Boolean
        get() = finishedCount == pieces.size
}

/** The complete immutable state consumed by Compose and the network layer. */
data class LudoGameState(
    val rules: LudoRules,
    val players: List<LudoPlayerState>,
    val currentPlayerIndex: Int,
    val phase: LudoTurnPhase = LudoTurnPhase.NEED_ROLL,
    val lastRoll: Int? = null,
    val winnerIndex: Int? = null,
    val turnNumber: Int = 1,
    val consecutiveSixes: Int = 0,
    /** Pieces moved by sixes in this turn, used by the optional triple-six rule. */
    val turnSixPieces: Set<PieceKey> = emptySet(),
    val eventLog: List<LudoEvent> = emptyList()
) {
    init {
        require(players.size in 2..4) { "Ludo supports two to four players" }
        require(currentPlayerIndex in players.indices)
        require(turnNumber > 0)
    }

    val currentPlayer: LudoPlayerState
        get() = players[currentPlayerIndex]

    fun piece(playerIndex: Int, pieceIndex: Int): LudoPiece? =
        players.getOrNull(playerIndex)?.pieces?.getOrNull(pieceIndex)
}

data class PieceKey(val playerIndex: Int, val pieceIndex: Int)

sealed interface LudoEvent {
    data class Rolled(val playerIndex: Int, val value: Int) : LudoEvent
    data class Moved(
        val playerIndex: Int,
        val pieceIndices: List<Int>,
        val from: Int,
        val to: Int
    ) : LudoEvent
    data class Captured(
        val attackerPlayerIndex: Int,
        val trackIndex: Int,
        val captured: List<PieceKey>
    ) : LudoEvent
    data class SameColourJump(val playerIndex: Int, val fromTrack: Int, val toTrack: Int) : LudoEvent
    data class FlyoverCapture(val attackerIndex: Int, val defenderIndex: Int, val planeIds: List<Int>) : LudoEvent
    data class ShortcutFlight(val playerIndex: Int, val fromTrack: Int, val toTrack: Int) : LudoEvent
    data class ExtraTurn(val playerIndex: Int, val reason: String) : LudoEvent
    data class TurnPassed(val playerIndex: Int, val reason: String) : LudoEvent
    data class TripleSixPenalty(val playerIndex: Int, val returnedPieces: List<Int>) : LudoEvent
    data class FinishedPiece(val playerIndex: Int, val pieceIndices: List<Int>) : LudoEvent
    data class Won(val playerIndex: Int) : LudoEvent
}

sealed interface LudoRollResult {
    data class Rolled(
        val state: LudoGameState,
        val legalMoves: List<Int>
    ) : LudoRollResult

    data class Rejected(val reason: LudoRejectReason) : LudoRollResult
}

sealed interface LudoMoveResult {
    data class Accepted(
        val state: LudoGameState,
        val movedPieceIndices: List<Int>,
        val legalMovesAfterRoll: List<Int> = emptyList()
    ) : LudoMoveResult

    data class Rejected(val reason: LudoRejectReason) : LudoMoveResult
}

/**
 * Pure, deterministic flying-chess rules. Randomness is only used by
 * [rollRandom], which delegates the actual transition to [roll].
 */
class LudoEngine(
    val rules: LudoRules = LudoRules.standard(),
    private val random: Random = Random.Default
) {
    fun newGame(players: List<LudoPlayer>): LudoGameState {
        require(players.size in 2..4) { "Ludo supports two to four players" }
        require(players.map { it.id }.distinct().size == players.size) {
            "player ids must be unique"
        }
        require(players.map { it.color }.distinct().size == players.size) {
            "player colours must be unique"
        }
        val states = players.map { player ->
            LudoPlayerState(
                player = player,
                pieces = List(rules.piecesPerPlayer) { index -> LudoPiece(index) }
            )
        }
        return LudoGameState(
            rules = rules,
            players = states,
            currentPlayerIndex = 0
        )
    }

    fun rollRandom(state: LudoGameState): LudoRollResult = roll(state, random.nextInt(1, 7))

    fun roll(state: LudoGameState, value: Int): LudoRollResult {
        if (state.phase == LudoTurnPhase.GAME_OVER) {
            return LudoRollResult.Rejected(LudoRejectReason.GAME_FINISHED)
        }
        if (state.phase != LudoTurnPhase.NEED_ROLL) {
            return LudoRollResult.Rejected(LudoRejectReason.WRONG_PHASE)
        }
        if (value !in 1..6) return LudoRollResult.Rejected(LudoRejectReason.INVALID_DICE)

        val rolledEvent = LudoEvent.Rolled(state.currentPlayerIndex, value)
        val newSixCount = if (value == 6) state.consecutiveSixes + 1 else 0
        if (rules.threeSixPenalty && value == 6 && newSixCount >= 3) {
            val keys = state.turnSixPieces
                .filter { it.playerIndex == state.currentPlayerIndex && state.piece(it.playerIndex, it.pieceIndex)?.isFinished == false }
            val returnedIndices = keys.map { it.pieceIndex }.distinct().sorted()
            val penalizedPlayers = if (returnedIndices.isEmpty()) {
                state.players
            } else {
                state.players.toMutableList().also { mutable ->
                    val current = mutable[state.currentPlayerIndex]
                    val updated = current.pieces.map { piece ->
                        if (piece.id in returnedIndices) piece.copy(progress = LudoPiece.YARD) else piece
                    }
                    mutable[state.currentPlayerIndex] = current.copy(pieces = updated)
                }
            }
            val penaltyEvent = LudoEvent.TripleSixPenalty(
                state.currentPlayerIndex,
                returnedIndices
            )
            val passed = advanceTurn(
                state.copy(
                    players = penalizedPlayers,
                    lastRoll = value,
                    consecutiveSixes = 0,
                    turnSixPieces = emptySet()
                ),
                listOf(rolledEvent, penaltyEvent)
            )
            return LudoRollResult.Rolled(passed, emptyList())
        }

        val rolled = state.copy(
            phase = LudoTurnPhase.NEED_MOVE,
            lastRoll = value,
            consecutiveSixes = newSixCount,
            turnSixPieces = if (value == 6) state.turnSixPieces else emptySet(),
            eventLog = appendEvents(state.eventLog, rolledEvent)
        )
        val moves = legalMoves(rolled)
        if (moves.isNotEmpty()) return LudoRollResult.Rolled(rolled, moves)

        val canExtraRoll = value == 6 && rules.extraTurnOnSix
        return if (canExtraRoll) {
            val next = rolled.copy(
                phase = LudoTurnPhase.NEED_ROLL,
                lastRoll = null,
                eventLog = appendEvents(
                    rolled.eventLog,
                    LudoEvent.ExtraTurn(rolled.currentPlayerIndex, "six-without-move")
                )
            )
            LudoRollResult.Rolled(next, emptyList())
        } else {
            val next = advanceTurn(
                rolled.copy(phase = LudoTurnPhase.NEED_ROLL, lastRoll = null),
                listOf(LudoEvent.TurnPassed(rolled.currentPlayerIndex, "no-legal-move"))
            )
            LudoRollResult.Rolled(next, emptyList())
        }
    }

    fun legalMoves(state: LudoGameState): List<Int> {
        if (state.phase != LudoTurnPhase.NEED_MOVE) return emptyList()
        val value = state.lastRoll ?: return emptyList()
        return state.currentPlayer.pieces.indices.filter { canMove(state, it, value) }
    }

    fun move(state: LudoGameState, pieceIndex: Int): LudoMoveResult {
        if (state.phase == LudoTurnPhase.GAME_OVER) {
            return LudoMoveResult.Rejected(LudoRejectReason.GAME_FINISHED)
        }
        if (state.phase != LudoTurnPhase.NEED_MOVE) {
            return LudoMoveResult.Rejected(LudoRejectReason.WRONG_PHASE)
        }
        val roll = state.lastRoll ?: return LudoMoveResult.Rejected(LudoRejectReason.WRONG_PHASE)
        if (pieceIndex !in state.currentPlayer.pieces.indices) {
            return LudoMoveResult.Rejected(LudoRejectReason.INVALID_PIECE)
        }
        if (!canMove(state, pieceIndex, roll)) {
            return LudoMoveResult.Rejected(LudoRejectReason.ILLEGAL_MOVE)
        }

        val current = state.currentPlayer
        val selected = current.pieces[pieceIndex]
        val movingIndices = if (
            rules.stackMode == LudoStackMode.GROUP &&
            selected.progress >= 0 &&
            selected.progress < rules.finishProgress
        ) {
            current.pieces.indices.filter {
                current.pieces[it].progress == selected.progress
            }
        } else {
            listOf(pieceIndex)
        }
        val firstDestination = destinationProgress(selected.progress, roll)
            ?: return LudoMoveResult.Rejected(LudoRejectReason.ILLEGAL_MOVE)
        val events = ArrayList<LudoEvent>()
        val updatedPlayers = state.players.toMutableList()
        val color = current.player.color
        var finalProgress = firstDestination
        var capturedAny = false

        fun land(progress: Int) {
            finalProgress = progress
            val track = rules.trackIndex(color, progress) ?: return
            if (track in rules.safeTrackIndices) return
            val captured = captureOpponents(updatedPlayers, state.currentPlayerIndex, track)
            if (captured.isNotEmpty()) {
                capturedAny = true
                events += LudoEvent.Captured(state.currentPlayerIndex, track, captured)
            }
        }

        fun jump(distance: Int): Boolean {
            val from = finalProgress
            val to = from + distance
            if (!rules.onLoop(to) || pathBlockedByEnemyStack(state, from, distance)) return false
            events += LudoEvent.SameColourJump(state.currentPlayerIndex, rules.trackIndex(color, from)!!, rules.trackIndex(color, to)!!)
            land(to)
            return true
        }

        fun fly(to: Int): Boolean {
            // The dashed route crosses the opposite colour's third home-lane square.
            // A pair protects the crossing; a single plane is sent back on fly-over.
            val opposite = LudoColor.entries[(color.ordinal + 2) % 4]
            val other = updatedPlayers.indexOfFirst { it.player.color == opposite }
            if (other >= 0 && rules.homeLaneLength > 3) {
                val player = updatedPlayers[other]
                val crossing = rules.laneStart + 2
                val planes = player.pieces.filter { it.progress == crossing }
                if (planes.size >= 2 && rules.enemyStackBlocksPath) return false
                if (planes.isNotEmpty()) {
                    updatedPlayers[other] = player.copy(pieces = player.pieces.map {
                        if (it.progress == crossing) it.copy(progress = LudoPiece.YARD) else it
                    })
                    capturedAny = true
                    events += LudoEvent.FlyoverCapture(state.currentPlayerIndex, other, planes.map { it.id })
                }
            }
            events += LudoEvent.ShortcutFlight(state.currentPlayerIndex, rules.trackIndex(color, finalProgress)!!, rules.trackIndex(color, to)!!)
            land(to)
            return true
        }

        events += LudoEvent.Moved(state.currentPlayerIndex, movingIndices, selected.progress, firstDestination)
        land(firstDestination)
        if (selected.progress != LudoPiece.YARD && rules.onLoop(firstDestination)) {
            val directFlight = rules.shortcutLinks[firstDestination]
            val jumpLength = rules.sameColourJumpSquares[firstDestination]
            if (directFlight != null) {
                if (fly(directFlight) && rules.shortcutExtraJump > 0) jump(rules.shortcutExtraJump)
            } else if (jumpLength != null && jump(jumpLength)) {
                rules.shortcutLinks[finalProgress]?.let { fly(it) }
            }
        }
        updatedPlayers[state.currentPlayerIndex] = current.copy(pieces = current.pieces.mapIndexed { i, piece ->
            if (i in movingIndices) piece.copy(progress = finalProgress) else piece
        })

        val newlyFinished = movingIndices.filter {
            updatedPlayers[state.currentPlayerIndex].pieces[it].isFinished
        }
        if (newlyFinished.isNotEmpty()) {
            events += LudoEvent.FinishedPiece(state.currentPlayerIndex, newlyFinished)
        }

        val currentAfter = updatedPlayers[state.currentPlayerIndex]
        val won = currentAfter.allFinished
        if (won) {
            events += LudoEvent.Won(state.currentPlayerIndex)
            val wonState = state.copy(
                players = updatedPlayers,
                phase = LudoTurnPhase.GAME_OVER,
                lastRoll = null,
                winnerIndex = state.currentPlayerIndex,
                consecutiveSixes = 0,
                turnSixPieces = emptySet(),
                eventLog = appendEvents(state.eventLog, events)
            )
            return LudoMoveResult.Accepted(wonState, movingIndices)
        }

        val extraReason = when {
            roll == 6 && rules.extraTurnOnSix -> "six"
            capturedAny && rules.extraTurnOnCapture -> "capture"
            newlyFinished.isNotEmpty() && rules.extraTurnOnFinish -> "finish"
            else -> null
        }
        val nextState = if (extraReason != null) {
            val sixPieces = if (roll == 6) {
                state.turnSixPieces + movingIndices.map { PieceKey(state.currentPlayerIndex, it) }
            } else {
                emptySet()
            }
            events += LudoEvent.ExtraTurn(state.currentPlayerIndex, extraReason)
            state.copy(
                players = updatedPlayers,
                phase = LudoTurnPhase.NEED_ROLL,
                lastRoll = null,
                consecutiveSixes = if (roll == 6) state.consecutiveSixes else 0,
                turnSixPieces = sixPieces,
                eventLog = appendEvents(state.eventLog, events)
            )
        } else {
            advanceTurn(
                state.copy(
                    players = updatedPlayers,
                    phase = LudoTurnPhase.NEED_ROLL,
                    lastRoll = null,
                    consecutiveSixes = 0,
                    turnSixPieces = emptySet()
                ),
                events
            )
        }
        return LudoMoveResult.Accepted(nextState, movingIndices)
    }

    private fun canMove(state: LudoGameState, pieceIndex: Int, roll: Int): Boolean {
        val piece = state.currentPlayer.pieces.getOrNull(pieceIndex) ?: return false
        if (piece.isFinished || destinationProgress(piece.progress, roll) == null) return false
        return !pathBlockedByEnemyStack(state, piece.progress, roll)
    }

    private fun pathBlockedByEnemyStack(
        state: LudoGameState,
        progress: Int,
        roll: Int
    ): Boolean {
        if (!rules.enemyStackBlocksPath || progress !in 0 until rules.laneStart) return false
        for (step in 1 until roll) {
            val steppedProgress = progress + step
            if (!rules.onLoop(steppedProgress)) break
            val track = rules.trackIndex(state.currentPlayer.player.color, steppedProgress) ?: continue
            val blocked = state.players.withIndex().any { (index, player) ->
                index != state.currentPlayerIndex && player.pieces.count { rules.trackIndex(player.player.color, it.progress) == track } >= 2
            }
            if (blocked) return true
        }
        return false
    }

    private fun destinationProgress(progress: Int, roll: Int): Int? {
        if (progress == LudoPiece.FINISHED) return null
        if (progress == LudoPiece.YARD) {
            return if (roll == rules.entryRoll) 0 else null
        }
        val raw = progress + roll
        if (raw < rules.finishProgress) return raw
        if (raw == rules.finishProgress) return LudoPiece.FINISHED
        if (!rules.bounceAtHome) return null
        val bounced = rules.finishProgress - (raw - rules.finishProgress)
        return bounced.takeIf { it >= 0 }
    }

    private fun captureOpponents(
        players: MutableList<LudoPlayerState>,
        attackerIndex: Int,
        track: Int
    ): List<PieceKey> {
        val captured = ArrayList<PieceKey>()
        for (playerIndex in players.indices) {
            if (playerIndex == attackerIndex) continue
            val player = players[playerIndex]
            val updatedPieces = player.pieces.map { piece ->
                val pieceTrack = rules.trackIndex(player.player.color, piece.progress)
                if (pieceTrack == track && (rules.captureAllOpponentsOnSquare || captured.isEmpty())) {
                    captured += PieceKey(playerIndex, piece.id)
                    piece.copy(progress = LudoPiece.YARD)
                } else {
                    piece
                }
            }
            if (captured.any { it.playerIndex == playerIndex }) {
                players[playerIndex] = player.copy(pieces = updatedPieces)
                if (!rules.captureAllOpponentsOnSquare) break
            }
        }
        return captured
    }

    private fun advanceTurn(state: LudoGameState, events: List<LudoEvent>): LudoGameState {
        val next = (state.currentPlayerIndex + 1) % state.players.size
        return state.copy(
            currentPlayerIndex = next,
            phase = LudoTurnPhase.NEED_ROLL,
            lastRoll = null,
            turnNumber = state.turnNumber + 1,
            consecutiveSixes = 0,
            turnSixPieces = emptySet(),
            eventLog = appendEvents(state.eventLog, events)
        )
    }

    private fun appendEvents(existing: List<LudoEvent>, vararg events: LudoEvent): List<LudoEvent> =
        appendEvents(existing, events.asList())

    private fun appendEvents(existing: List<LudoEvent>, events: List<LudoEvent>): List<LudoEvent> {
        if (events.isEmpty()) return existing
        val combined = ArrayList<LudoEvent>(existing.size + events.size)
        combined += existing
        combined += events
        return if (combined.size > MAX_EVENT_LOG) {
            combined.takeLast(MAX_EVENT_LOG)
        } else {
            combined
        }
    }

    companion object {
        private const val MAX_EVENT_LOG = 200
    }
}
