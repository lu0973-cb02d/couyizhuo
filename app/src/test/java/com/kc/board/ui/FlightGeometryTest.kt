package com.kc.board.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kc.board.shared.games.ludo.LudoRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FlightGeometryTest {
    private val g = FlightGeometry
    private val board = Rect(0f, 0f, g.GRID.toFloat(), g.GRID.toFloat())
    private val rules = LudoRules.standard()
    private fun colourOf(track: Int) = (track + 2) % 4
    private fun bounds(shape: List<Offset>) = Rect(shape.minOf { it.x }, shape.minOf { it.y }, shape.maxOf { it.x }, shape.maxOf { it.y })
    private fun area(shape: List<Offset>) =
        abs(shape.indices.sumOf { i -> val a = shape[i]; val b = shape[(i + 1) % shape.size]; (a.x * b.y - b.x * a.y).toDouble() }) / 2

    @Test fun theLoopIsFiftyTwoSquaresEachHoldingOnlyItsOwnCentre() {
        val shapes = (0 until 52).map { g.trackShape(it) }
        shapes.forEachIndexed { i, s ->
            assertTrue("square $i off board", bounds(s).let { it.left >= 0 && it.top >= 0 && it.right <= g.GRID && it.bottom <= g.GRID })
            assertTrue("square $i is not its own", g.contains(s, flightRoute[i]))
            shapes.forEachIndexed { j, other -> if (j != i) assertFalse("square $j holds the centre of $i", g.contains(other, flightRoute[i])) }
        }
        // Strips are 1x2, corners half of a 2x2: two units of board each, so the loop is one band with no holes.
        shapes.forEach { assertEquals(2.0, area(it), 1e-4) }
    }

    @Test fun consecutiveSquaresAreNeighbours() {
        for (i in 0 until 52) {
            val d = (flightRoute[(i + 1) % 52] - flightRoute[i]).getDistance()
            assertTrue("squares $i and ${i + 1} are $d apart", d in .9f..2.2f)
        }
    }

    @Test fun eachColourEntersItsLaneFromTheMiddleOfItsSide() {
        for (c in 0..3) {
            val entry = (13 * c + 50) % 52
            assertEquals("entry square of $c", c, colourOf(entry))
            val lane = homeLane(c, 0)
            assertTrue((lane - flightRoute[entry]).getDistance() < 1.6f)
            for (step in 0 until 5) {
                val r = g.laneShape(c, step)
                (0 until 52).forEach { assertFalse(g.contains(r, flightRoute[it])) }
            }
            assertTrue((g.shapeCentre(g.arrowHead(c)) - Offset(CENTER, CENTER)).getDistance() < 1.2f)
        }
    }

    @Test fun planesWaitOnTheTakeOffPointAndTurnStraightFromTheArrowSquareIntoTheLane() {
        for (c in 0..3) {
            val takeOff = progressPoint(rules, c, 0, 0)
            assertTrue("take-off of $c", g.contains(g.takeOff(c), takeOff))
            assertTrue("first step of $c", (progressPoint(rules, c, 1, 0) - takeOff).getDistance() < 1.2f)
            val arrow = progressPoint(rules, c, rules.laneStart - 1, 0)
            val lane = progressPoint(rules, c, rules.laneStart, 0)
            assertEquals(c, colourOf((13 * c + rules.laneStart - 1) % 52))
            // Same row or column, one square apart: no overshoot past the arrow and no cutting back.
            assertTrue("lane turn of $c", abs(arrow.x - lane.x) < 1e-3f || abs(arrow.y - lane.y) < 1e-3f)
            assertEquals(1.5f, (lane - arrow).getDistance(), 1e-3f)
        }
        // Old saved games still draw their entry on the loop.
        val legacy = LudoRules.legacy()
        assertEquals(flightRoute[0], progressPoint(legacy, 0, 0, 0))
    }

    @Test fun eachViewerSeesTheirOwnHangarBottomLeftAndTheirLaneRisingFromTheBottomEdge() {
        val bottomLeft = g.hangarRect(3)
        for (c in 0..3) {
            val turns = g.viewTurns(c)
            assertEquals("hangar of $c", bottomLeft, g.hangarRect((c + turns) % 4))
            val near = g.rotate(homeLane(c, 0), turns); val far = g.rotate(homeLane(c, 4), turns)
            assertEquals(CENTER, near.x, 1e-3f); assertEquals(CENTER, far.x, 1e-3f)
            assertTrue("lane of $c runs up", near.y > far.y && near.y > CENTER)
            // Turning back undoes the view, so taps land on the right square.
            val p = Offset(3.3f, 12.1f)
            val back = g.rotate(g.rotate(p, turns), 4 - turns)
            assertEquals(p.x, back.x, 1e-4f); assertEquals(p.y, back.y, 1e-4f)
        }
    }

    @Test fun shortcutsRunStraightFromOwnColourCornerToOwnColourCornerOverTheOppositeThirdLaneSquare() {
        for ((from, to) in rules.shortcutLinks) for (c in 0..3) {
            val a = (13 * c + from) % 52; val b = (13 * c + to) % 52
            assertEquals(c, colourOf(a)); assertEquals(c, colourOf(b))
            val p = flightRoute[a]; val q = flightRoute[b]
            assertTrue("shortcut of $c is not straight", abs(p.x - q.x) < 1e-3f || abs(p.y - q.y) < 1e-3f)
            assertTrue(g.contains(g.laneShape((c + 2) % 4, 2), shortcutVia(a, b)))
        }
        // Same-colour jumps land on the colour too.
        for (c in 0..3) for ((from, by) in rules.sameColourJumpSquares) {
            assertEquals(c, colourOf((13 * c + from) % 52)); assertEquals(c, colourOf((13 * c + from + by) % 52))
        }
    }

    @Test fun hangarsAreSmallCornersClearOfTheTrackAndHoldTheirSlots() {
        val rooms = (0..3).map { g.hangarRect(it) }
        val squares = (0 until 52).map { bounds(g.trackShape(it)) } + (0..3).map { bounds(g.takeOff(it)) }
        rooms.forEachIndexed { c, room ->
            assertTrue(room.left >= board.left && room.right <= board.right && room.top >= board.top && room.bottom <= board.bottom)
            squares.forEach { assertFalse("hangar $c touches the track", room.overlaps(it)) }
            assertTrue("hangar $c is too big", room.width * room.height / (g.GRID * g.GRID) < .045f)
            for (id in 0..3) {
                val at = g.hangarSlot(c, id)
                assertTrue(at.x - g.SLOT_RADIUS >= room.left && at.x + g.SLOT_RADIUS <= room.right)
                assertTrue(at.y - g.SLOT_RADIUS >= room.top && at.y + g.SLOT_RADIUS <= room.bottom)
            }
        }
    }

    @Test fun parkingSpotsStayTappableOnANarrowPhone() {
        // 360dp wide screen minus 16dp padding on each side; taps pick the nearest plane, so 32dp apart is enough.
        val unitDp = g.unit(328f)
        assertTrue(g.SLOT_PITCH * unitDp >= 32f)
    }

    @Test fun pixelMappingRoundTripsAndFitsTheWidth() {
        val p = Offset(3.5f, 9f)
        val back = g.fromPx(g.toPx(p, 24f), 24f)
        assertEquals(p.x, back.x, 1e-4f); assertEquals(p.y, back.y, 1e-4f)
        assertEquals(300f, g.toPx(Offset(g.GRID + g.MARGIN, 0f), g.unit(300f)).x, 1e-3f)
    }
}
