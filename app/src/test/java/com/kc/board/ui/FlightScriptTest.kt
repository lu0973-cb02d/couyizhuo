package com.kc.board.ui

import com.kc.board.shared.games.ludo.*
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import com.kc.board.shared.table.TableSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlightScriptTest {
    private fun session(vararg actions: Pair<Int, TableAction>, players: Int = 2) =
        TableSession(TableGame.LUDO, players).also { s -> actions.forEach { (seat, a) -> check(s.apply(a, seat)) { "rejected $a" } } }

    @Test fun takeOffIsOneHopToTheTakeOffPoint() {
        val s = session(0 to TableAction.Roll(6))
        val before = s.ludo!!
        val (steps, after) = previewScript(before, 0)!!
        val hop = steps.single() as FlightStep.Hops
        assertEquals(listOf(0), hop.progresses)
        assertEquals(FlightGeometry.shapeCentre(FlightGeometry.takeOff(0)), hop.points.single())
        assertEquals(0, after.players[0].pieces[0].progress)
    }

    @Test fun ordinaryMoveHopsEverySquareThenJumpsOnItsOwnColour() {
        // Red takes off, then rolls 2: progress 0 -> 2 lands on a red square and jumps to 6.
        val s = session(0 to TableAction.Roll(6), 0 to TableAction.Fly(0), 0 to TableAction.Roll(2))
        val (steps, after) = previewScript(s.ludo!!, 0)!!
        val hops = steps[0] as FlightStep.Hops
        assertEquals(listOf(1, 2), hops.progresses)
        val jump = steps[1] as FlightStep.Jump
        assertEquals(flightRoute[2], jump.from)
        assertEquals(flightRoute[6], jump.to)
        assertEquals(6, after.players[0].pieces[0].progress)
    }

    @Test fun animationScriptMatchesTheLogOfAnAppliedMove() {
        val s = session(0 to TableAction.Roll(6), 0 to TableAction.Fly(0), 0 to TableAction.Roll(2))
        val before = s.ludo!!
        check(s.apply(TableAction.Fly(0), 0))
        val events = newEvents(before.eventLog, s.ludo!!.eventLog)
        assertTrue(events.first() is LudoEvent.Moved)
        val script = flightScript(before, events)
        assertEquals(listOf(FlightStep.Hops::class, FlightStep.Jump::class), script.map { it::class })
    }

    @Test fun newEventsHandlesACappedLog() {
        val a = LudoEvent.Rolled(0, 1); val b = LudoEvent.Rolled(1, 2); val c = LudoEvent.Rolled(0, 3); val d = LudoEvent.Rolled(1, 4)
        assertEquals(listOf(d), newEvents(listOf(a, b, c), listOf(b, c, d)))
        assertEquals(listOf(c, d), newEvents(listOf(a, b), listOf(a, b, c, d)))
        assertEquals(emptyList<LudoEvent>(), newEvents(listOf(a, b), listOf(a, b)))
    }

    @Test fun logLinesDescribeEachRollNewestFirst() {
        val s = session(0 to TableAction.Roll(6), 0 to TableAction.Fly(0), 0 to TableAction.Roll(3), 0 to TableAction.Fly(0))
        val lines = describeFlightLog(s.ludo!!)
        assertEquals("红方掷出 3 · 1 号机 前进 3 格", lines[0])
        assertTrue(lines[1], lines[1].startsWith("红方掷出 6 · 1 号机 起飞"))
    }

    @Test fun captureBecomesAReturnToTheHangar() {
        // Build a capture with the engine directly: yellow sits where red lands.
        val engine = LudoEngine()
        var state = engine.newGame(listOf(LudoPlayer("RED", LudoColor.RED), LudoPlayer("YELLOW", LudoColor.YELLOW)))
        val redTrack = state.rules.startIndices.getValue(LudoColor.RED)
        val yellowStart = state.rules.startIndices.getValue(LudoColor.YELLOW)
        // Yellow plane 0 on red's progress 3 (not a jump square, not safe).
        val yellowProgress = ((redTrack + 3 - yellowStart) % 52 + 52) % 52
        state = state.copy(
            players = listOf(
                state.players[0].copy(pieces = state.players[0].pieces.mapIndexed { i, p -> if (i == 0) p.copy(progress = 0) else p }),
                state.players[1].copy(pieces = state.players[1].pieces.mapIndexed { i, p -> if (i == 0) p.copy(progress = yellowProgress) else p }),
            ),
            phase = LudoTurnPhase.NEED_MOVE, lastRoll = 3,
        )
        val (steps, after) = previewScript(state, 0)!!
        val back = steps.filterIsInstance<FlightStep.Return>().single()
        assertEquals(listOf(PlaneKey(1, 0)), back.planes)
        assertEquals(hangarSlot(1, 0), back.to.single())
        assertEquals(LudoPiece.YARD, after.players[1].pieces[0].progress)
    }
}
