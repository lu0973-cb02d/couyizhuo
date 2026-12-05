package com.kc.board.shared.games.ludo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LudoTest {
    private val players = listOf(
        LudoPlayer("red", LudoColor.RED),
        LudoPlayer("yellow", LudoColor.YELLOW)
    )

    @Test
    fun sixLaunchesPieceAndGrantsExtraTurn() {
        val engine = LudoEngine()
        val game = engine.newGame(players)
        val rolled = assertIs<LudoRollResult.Rolled>(engine.roll(game, 6))
        assertEquals(listOf(0, 1, 2, 3), rolled.legalMoves)
        val moved = assertIs<LudoMoveResult.Accepted>(engine.move(rolled.state, 0))
        assertEquals(0, moved.state.currentPlayerIndex)
        assertEquals(LudoTurnPhase.NEED_ROLL, moved.state.phase)
        assertEquals(0, moved.state.players[0].pieces[0].progress)
    }

    @Test
    fun illegalNonSixLaunchIsRejected() {
        val engine = LudoEngine()
        val game = engine.newGame(players)
        val rolled = assertIs<LudoRollResult.Rolled>(engine.roll(game, 5))
        assertTrue(rolled.legalMoves.isEmpty())
        assertEquals(1, rolled.state.currentPlayerIndex)
    }

    @Test
    fun opponentOnNonSafeSquareIsCaptured() {
        val rules = LudoRules(shortcutLinks = emptyMap(), sameColourJumpSquares = emptyMap())
        val engine = LudoEngine(rules)
        val initial = engine.newGame(players)
        val preparedPlayers = initial.players.toMutableList().also { states ->
            states[0] = states[0].copy(
                pieces = states[0].pieces.mapIndexed { index, piece ->
                    if (index == 0) piece.copy(progress = 0) else piece
                }
            )
            // Yellow's relative progress 40 maps to global track index 1.
            states[1] = states[1].copy(
                pieces = states[1].pieces.mapIndexed { index, piece ->
                    if (index == 0) piece.copy(progress = 40) else piece
                }
            )
        }
        val prepared = initial.copy(
            players = preparedPlayers,
            phase = LudoTurnPhase.NEED_MOVE,
            lastRoll = 1
        )
        val moved = assertIs<LudoMoveResult.Accepted>(engine.move(prepared, 0))
        assertEquals(LudoPiece.YARD, moved.state.players[1].pieces[0].progress)
    }

    @Test
    fun opposingStackBlocksThePathButCanStillBeLandedOn() {
        val rules = LudoRules(shortcutLinks = emptyMap(), sameColourJumpSquares = emptyMap())
        val engine = LudoEngine(rules)
        val initial = engine.newGame(players)
        val preparedPlayers = initial.players.toMutableList().also { states ->
            states[0] = states[0].copy(
                pieces = states[0].pieces.mapIndexed { index, piece ->
                    if (index == 0) piece.copy(progress = 0) else piece
                }
            )
            states[1] = states[1].copy(
                pieces = states[1].pieces.mapIndexed { index, piece ->
                    if (index == 0 || index == 1) piece.copy(progress = 40) else piece
                }
            )
        }
        val blocked = initial.copy(
            players = preparedPlayers,
            phase = LudoTurnPhase.NEED_MOVE,
            lastRoll = 3
        )
        assertTrue(engine.legalMoves(blocked).isEmpty())
        val landing = blocked.copy(lastRoll = 1)
        assertEquals(listOf(0), engine.legalMoves(landing))
        val moved = assertIs<LudoMoveResult.Accepted>(engine.move(landing, 0))
        assertEquals(LudoPiece.YARD, moved.state.players[1].pieces[0].progress)
        assertEquals(LudoPiece.YARD, moved.state.players[1].pieces[1].progress)
    }

    @Test
    fun exactFinishIsRequiredByDefault() {
        val rules = LudoRules(shortcutLinks = emptyMap(), sameColourJumpSquares = emptyMap())
        val engine = LudoEngine(rules)
        var game = engine.newGame(players)
        // Directly construct a state near the end to make the boundary clear.
        val nearFinish = game.players[0].pieces.mapIndexed { index, piece ->
            if (index == 0) piece.copy(progress = rules.finishProgress - 1) else piece
        }
        game = game.copy(
            players = game.players.toMutableList().also {
                it[0] = it[0].copy(pieces = nearFinish)
            },
            phase = LudoTurnPhase.NEED_MOVE,
            lastRoll = 2
        )
        assertTrue(engine.legalMoves(game).isEmpty())
    }

    @Test
    fun exactFinishMarksPieceAndCanDeclareWinner() {
        val rules = LudoRules(shortcutLinks = emptyMap(), sameColourJumpSquares = emptyMap())
        val engine = LudoEngine(rules)
        val initial = engine.newGame(players)
        val nearFinish = initial.players[0].pieces.mapIndexed { index, piece ->
            if (index == 0) piece.copy(progress = rules.finishProgress - 1) else piece.copy(progress = LudoPiece.FINISHED)
        }
        val prepared = initial.copy(
            players = initial.players.toMutableList().also {
                it[0] = it[0].copy(pieces = nearFinish)
            },
            phase = LudoTurnPhase.NEED_MOVE,
            lastRoll = 1
        )
        val moved = assertIs<LudoMoveResult.Accepted>(engine.move(prepared, 0))
        assertTrue(moved.state.players[0].pieces.all { it.isFinished })
        assertEquals(0, moved.state.winnerIndex)
        assertEquals(LudoTurnPhase.GAME_OVER, moved.state.phase)
    }

    @Test
    fun tripleSixReturnsPiecesMovedByEarlierSixes() {
        val engine = LudoEngine()
        var game = engine.newGame(players)
        game = assertIs<LudoRollResult.Rolled>(engine.roll(game, 6)).state
        game = assertIs<LudoMoveResult.Accepted>(engine.move(game, 0)).state
        game = assertIs<LudoRollResult.Rolled>(engine.roll(game, 6)).state
        game = assertIs<LudoMoveResult.Accepted>(engine.move(game, 0)).state
        val penalty = assertIs<LudoRollResult.Rolled>(engine.roll(game, 6))
        assertEquals(1, penalty.state.currentPlayerIndex)
        assertEquals(LudoPiece.YARD, penalty.state.players[0].pieces[0].progress)
    }
}
