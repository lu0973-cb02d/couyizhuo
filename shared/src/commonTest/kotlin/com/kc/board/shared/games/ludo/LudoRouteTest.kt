package com.kc.board.shared.games.ludo

import kotlin.test.*

class LudoRouteTest {
    private val engine = LudoEngine()
    private val colors = LudoColor.entries
    private fun state(player: Int, roll: Int, vararg planes: Triple<Int,Int,Int>): LudoGameState {
        val initial = engine.newGame(colors.map { LudoPlayer(it.name,it) })
        return initial.copy(currentPlayerIndex = player, phase = LudoTurnPhase.NEED_MOVE, lastRoll = roll,
            players = initial.players.mapIndexed { seat, team ->
                team.copy(pieces = team.pieces.map { plane ->
                    plane.copy(progress = planes.firstOrNull { it.first == seat && it.second == plane.id }?.third ?: LudoPiece.YARD)
                })
            })
    }
    private fun move(s: LudoGameState, plane: Int = 0) =
        assertIs<LudoMoveResult.Accepted>(engine.move(s,plane)).state
    private fun plane(seat: Int, id: Int, progress: Int) = Triple(seat,id,progress)

    @Test fun fourColoursRotateTheirRoutesAndFlightChainingIsOrdered() {
        for (seat in 0..3) {
            fun jump(from: Int, roll: Int) = move(state(seat,roll,plane(seat,0,from)))
            assertEquals(6,jump(0,2).piece(seat,0)!!.progress)
            assertEquals(30,jump(13,1).piece(seat,0)!!.progress)
            assertEquals(34,jump(12,6).piece(seat,0)!!.progress)
            assertEquals(50,jump(49,1).piece(seat,0)!!.progress)
            assertEquals(listOf("jump","fly"),jump(13,1).eventLog.mapNotNull {
                when(it) { is LudoEvent.SameColourJump -> "jump"; is LudoEvent.ShortcutFlight -> "fly"; else -> null }
            })
            assertEquals(listOf("fly","jump"),jump(12,6).eventLog.mapNotNull {
                when(it) { is LudoEvent.SameColourJump -> "jump"; is LudoEvent.ShortcutFlight -> "fly"; else -> null }
            })
        }
        val rules = engine.rules
        val endpoints = colors.map { rules.trackIndex(it,18) }
        assertEquals(4,endpoints.distinct().size)
        for (absolute in 0 until rules.trackLength) {
            val coloursThatJumpHere = colors.count { color ->
                val relative = (absolute - rules.startIndices.getValue(color) + rules.trackLength) % rules.trackLength
                relative in rules.sameColourJumpSquares
            }
            assertTrue(coloursThatJumpHere <= 1)
        }
    }

    @Test fun twoDifferentTeamsDoNotMakeOneBlockade() {
        // Yellow 1 and green 40 share global 14, which red passes on the way to 15.
        val s = state(0,3,plane(0,0,12),plane(1,0,1),plane(2,0,40))
        assertTrue(0 in engine.legalMoves(s))
        assertEquals(15,move(s).piece(0,0)!!.progress)
        val oneColour = state(0,3,plane(0,0,12),plane(1,0,1),plane(1,1,1))
        assertFalse(0 in engine.legalMoves(oneColour))
    }

    @Test fun intermediateJumpCannotCrossAnEnemyStack() {
        // Global 4 is in the middle of red's bonus 2→6.
        val s = state(0,1,plane(0,0,1),plane(1,0,43),plane(1,1,43))
        val result = move(s)
        assertEquals(2,result.piece(0,0)!!.progress)
        assertTrue(result.eventLog.none { it is LudoEvent.SameColourJump })
    }

    @Test fun flyoverCapturesAnIsolatedPlaneButCannotPassTwo() {
        val crossing = engine.rules.laneStart + 2
        val single = move(state(0,1,plane(0,0,17),plane(2,0,crossing)))
        assertEquals(34,single.piece(0,0)!!.progress)
        assertEquals(LudoPiece.YARD,single.piece(2,0)!!.progress)
        assertTrue(single.eventLog.any { it is LudoEvent.FlyoverCapture })
        val pair = move(state(0,1,plane(0,0,17),plane(2,0,crossing),plane(2,1,crossing)))
        assertEquals(18,pair.piece(0,0)!!.progress)
        assertEquals(crossing,pair.piece(2,1)!!.progress)
        assertTrue(pair.eventLog.none { it is LudoEvent.ShortcutFlight })
    }

    @Test fun allActualLandingsCanCaptureWithoutHittingSkippedSquares() {
        // Yellow's progress 5 maps to red's flight start 18; green 4 to exit 30;
        // blue 47 to final 34, blue 46 to skipped 33.
        val result = move(state(0,1,plane(0,0,17),plane(1,0,5),plane(2,0,4),plane(3,0,47),plane(3,1,46)))
        assertEquals(listOf(18,30,34),result.eventLog.filterIsInstance<LudoEvent.Captured>().map { it.trackIndex })
        assertEquals(46,result.piece(3,1)!!.progress)
        assertEquals(0,result.currentPlayerIndex)
    }

    @Test fun aNonSixBonusBreaksThePenaltyChainAndHomePiecesAreProtected() {
        var before = state(0,1,plane(0,0,0),plane(0,1,6),plane(1,0,40)).copy(
            consecutiveSixes = 0, turnSixPieces = setOf(PieceKey(0,1)))
        val captured = move(before)
        assertTrue(captured.turnSixPieces.isEmpty())
        assertEquals(0,captured.consecutiveSixes)
        before = state(0,6,plane(0,0,engine.rules.finishProgress - 6),plane(0,1,6)).copy(consecutiveSixes = 1)
        val finished = move(before)
        assertEquals(LudoPiece.FINISHED,finished.piece(0,0)!!.progress)
        val afterSecondSix = assertIs<LudoRollResult.Rolled>(engine.roll(finished,6)).state
        val moved = move(afterSecondSix,1)
        val penalty = assertIs<LudoRollResult.Rolled>(engine.roll(moved,6)).state
        assertEquals(LudoPiece.FINISHED,penalty.piece(0,0)!!.progress)
        assertEquals(LudoPiece.YARD,penalty.piece(0,1)!!.progress)
    }

    @Test fun homeApproachHasFivePlayableSquaresAndAnExactCentralFinish() {
        val rules = engine.rules
        assertEquals(56,rules.finishProgress)
        for (progress in 51..55) {
            assertNull(rules.trackIndex(LudoColor.RED,progress))
            val s = move(state(0,1,plane(0,0,progress-1)))
            assertEquals(progress,s.piece(0,0)!!.progress)
        }
        assertEquals(LudoPiece.FINISHED,move(state(0,1,plane(0,0,55))).piece(0,0)!!.progress)
        val bounce = LudoEngine(rules.copy(bounceAtHome = true))
        val bounced = assertIs<LudoMoveResult.Accepted>(bounce.move(state(0,3,plane(0,0,55)).copy(rules=bounce.rules),0)).state
        assertEquals(54,bounced.piece(0,0)!!.progress)
    }

    @Test fun aSixParksOnTheTakeOffPointAndTheNextRollEntersTheLoop() {
        for (seat in 0..3) {
            val color = colors[seat]
            val parked = move(state(seat,6))
            assertEquals(0,parked.piece(seat,0)!!.progress)
            assertNull(engine.rules.trackIndex(color,0))
            val entered = move(state(seat,1,plane(seat,0,0)))
            assertEquals(1,entered.piece(seat,0)!!.progress)
            assertEquals((engine.rules.startIndices.getValue(color) + 1) % 52,engine.rules.trackIndex(color,1))
        }
        // A plane waiting on its take-off point cannot be captured: nothing on the loop maps to it.
        val s = move(state(3,2,plane(3,0,11),plane(0,0,0)))
        assertEquals(0,engine.rules.trackIndex(LudoColor.BLUE,s.piece(3,0)!!.progress))
        assertEquals(0,s.piece(0,0)!!.progress)
    }

    @Test fun theArrowSquareTurnsStraightIntoTheHomeLane() {
        val rules = engine.rules
        for (color in colors) {
            // Progress 50 is the colour's own (jump-into) square lined up with its lane, one square before its start square.
            assertEquals((rules.startIndices.getValue(color) + 50) % 52,rules.trackIndex(color,50))
            assertNull(rules.trackIndex(color,rules.laneStart))
        }
        assertEquals(4,rules.sameColourJumpSquares[46])
        assertEquals(51,move(state(0,1,plane(0,0,50))).piece(0,0)!!.progress)
        // Squares 51 and 0 of red's loop (global 51 and 0) are never visited by red.
        assertTrue((1..50).none { rules.trackIndex(LudoColor.RED,it) == 51 || rules.trackIndex(LudoColor.RED,it) == 0 })
    }

    @Test fun theLegacyRouteStillReplaysOldGames() {
        val legacy = LudoEngine(LudoRules.legacy())
        assertEquals(57,legacy.rules.finishProgress)
        val start = legacy.newGame(colors.map { LudoPlayer(it.name,it) }).copy(phase = LudoTurnPhase.NEED_MOVE, lastRoll = 6)
        val entered = assertIs<LudoMoveResult.Accepted>(legacy.move(start,0)).state
        assertEquals(0,legacy.rules.trackIndex(LudoColor.RED,entered.piece(0,0)!!.progress))
    }
}
