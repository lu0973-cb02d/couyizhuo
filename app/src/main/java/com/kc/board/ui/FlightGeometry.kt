package com.kc.board.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * Pure board geometry for the flight board, laid out like the classic printed aeroplane-chess board.
 *
 * Coordinates are grid units on a [GRID] x [GRID] square (0..17 on each axis); one unit is [unit] pixels.
 * The track is a band two units thick: straight squares are 1x2 strips across the band, the turns are
 * half-squares cut on the diagonal. Hangars sit in the corners, each colour's take-off point is the free
 * half of the corner square beside its hangar, and the home lanes run from the middle of each side to
 * the centre. Colour 0 (red) owns the top-left corner; the others follow clockwise by quarter turns.
 *
 * The engine's numbering lands on this board exactly: 13 squares per quarter, the same colour every
 * four squares, and each colour's shortcut (progress 18 to 30) joins two inner-corner squares of its
 * own colour in a straight line across the opposite colour's home lane.
 */
internal object FlightGeometry {
    const val GRID = 17

    /** Blank border around the board, in grid units. */
    const val MARGIN = .12f

    /** Pixels per grid unit for a board [width] pixels wide. */
    fun unit(width: Float): Float = width / (GRID + 2 * MARGIN)

    fun toPx(p: Offset, unit: Float) = Offset((p.x + MARGIN) * unit, (p.y + MARGIN) * unit)

    fun fromPx(p: Offset, unit: Float) = Offset(p.x / unit - MARGIN, p.y / unit - MARGIN)

    const val CENTER = GRID / 2f

    /** Rotates a point of red's quarter (top-left) clockwise into [color]'s quarter. */
    fun rotate(p: Offset, color: Int): Offset {
        var x = p.x
        var y = p.y
        repeat(((color % 4) + 4) % 4) { val nx = GRID - y; y = x; x = nx }
        return Offset(x, y)
    }

    private fun box(x0: Float, y0: Float, x1: Float, y1: Float) = listOf(Offset(x0, y0), Offset(x1, y0), Offset(x1, y1), Offset(x0, y1))
    private fun tri(vararg p: Float) = listOf(Offset(p[0], p[1]), Offset(p[2], p[3]), Offset(p[4], p[5]))

    /** Red's quarter of the loop, progress 0..12 (square 11 is yellow's lane entry). */
    private val quarter: List<List<Offset>> = listOf(
        box(0f, 6f, 2f, 7f),            // 0: left side, just past the take-off corner
        tri(0f, 6f, 2f, 4f, 2f, 6f),    // 1: outer corner, track half
        box(2f, 4f, 3f, 6f), box(3f, 4f, 4f, 6f),
        tri(4f, 4f, 4f, 6f, 6f, 6f),    // 4: inner corner, entered from the left
        tri(4f, 4f, 6f, 4f, 6f, 6f),    // 5: inner corner, leaving upward
        box(4f, 3f, 6f, 4f), box(4f, 2f, 6f, 3f),
        tri(4f, 2f, 6f, 0f, 6f, 2f),    // 8: outer corner at the top
        box(6f, 0f, 7f, 2f), box(7f, 0f, 8f, 2f), box(8f, 0f, 9f, 2f), box(9f, 0f, 10f, 2f),
    )

    /** Outline of absolute track square [i] (0..51; square 13·c is colour c's first square). */
    fun trackShape(i: Int): List<Offset> = quarter[i % 13].map { rotate(it, i / 13) }

    /** Where a plane or the square's circle sits: the middle of a strip, the centroid of a half-square. */
    fun shapeCentre(shape: List<Offset>): Offset = shape.reduce { a, b -> a + b } / shape.size.toFloat()

    /** Lane square [step] (0..4) of [color], from the edge toward the centre. */
    fun laneShape(color: Int, step: Int): List<Offset> = box(2f + step, 8f, 3f + step, 9f).map { rotate(it, color) }

    /** The arrowhead at the end of a lane; the four meet in the middle of the board. */
    fun arrowHead(color: Int): List<Offset> = tri(7f, 7.05f, CENTER, CENTER, 7f, 9.95f).map { rotate(it, color) }

    /** The free half of the corner square beside a hangar, where planes take off. */
    fun takeOff(color: Int): List<Offset> = tri(0f, 4f, 2f, 4f, 0f, 6f).map { rotate(it, color) }

    /** Hangar: a compact square in the corner, [HANGAR] units wide. */
    const val HANGAR = 3.5f
    private const val HANGAR_NEAR = (4f - HANGAR) / 2

    /**
     * Clockwise quarter turns that bring [color]'s corner to the bottom left, so each player sees the board from
     * their own side: their hangar bottom left, their home lane running up from the bottom edge.
     */
    fun viewTurns(color: Int): Int = ((3 - color) % 4 + 4) % 4

    fun hangarRect(color: Int): Rect {
        val a = rotate(Offset(HANGAR_NEAR, HANGAR_NEAR), color)
        val b = rotate(Offset(HANGAR_NEAR + HANGAR, HANGAR_NEAR + HANGAR), color)
        return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
    }

    /** Centres of the four parking spots: a 2x2 block centred in the hangar, [SLOT_PITCH] apart. */
    const val SLOT_PITCH = 1.7f
    private const val SLOT_FIRST = 2f - SLOT_PITCH / 2

    fun hangarSlot(color: Int, id: Int) = rotate(Offset(SLOT_FIRST + (id % 2) * SLOT_PITCH, SLOT_FIRST + (id / 2) * SLOT_PITCH), color)

    /** Radius of a parking spot. */
    const val SLOT_RADIUS = .72f

    /** Radius of the ivory circle on each square. */
    const val SPOT_RADIUS = .36f

    /** Finished planes rest in a column on their lane's arrowhead. */
    fun finishSlot(color: Int, id: Int) = rotate(Offset(7.32f, 7.95f + id * .37f), color)

    fun contains(shape: List<Offset>, p: Offset): Boolean {
        var inside = false
        var j = shape.lastIndex
        for (i in shape.indices) {
            val a = shape[i]; val b = shape[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }
}
