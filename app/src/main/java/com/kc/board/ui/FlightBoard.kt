package com.kc.board.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.kc.board.shared.games.ludo.*

internal val flightInk =
    listOf(Color(0xFFC4523F), Color(0xFFC9951F), Color(0xFF3B8A60), Color(0xFF3F6FA6))
private val flightTint =
    listOf(Color(0xFFF1C0B2), Color(0xFFF3DDA2), Color(0xFFBCDCC6), Color(0xFFBFD1E7))
internal val flightNames = flightNamesAll
private val ivory = Color(0xFFFFFAF0)
private val idleHangar = Color(0xFFE6DECD)

/** A top-view airliner, nose up, about one square long. */
private fun planePath(u: Float): Path =
    Path().apply {
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        val pts = listOf(
            .08f to -.10f, .43f to .09f, .43f to .18f, .08f to .07f, .08f to .27f, .19f to .35f, .19f to .42f, 0f to .37f,
            -.19f to .42f, -.19f to .35f, -.08f to .27f, -.08f to .07f, -.43f to .18f, -.43f to .09f, -.08f to -.10f,
        )
        moveTo(0f, -.44f * u)
        cubicTo(.06f * u, -.44f * u, .08f * u, -.37f * u, .08f * u, -.29f * u)
        pts.forEach { (x, y) -> p(x, y).let { lineTo(it.x, it.y) } }
        lineTo(-.08f * u, -.29f * u)
        cubicTo(-.08f * u, -.37f * u, -.06f * u, -.44f * u, 0f, -.44f * u)
        close()
    }

private fun headingDegrees(v: Offset) = Math.toDegrees(kotlin.math.atan2(v.x.toDouble(), -v.y.toDouble())).toFloat()

private class BoardPaints {
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
}

private fun DrawScope.label(text: String, at: Offset, size: Float, color: Color, paints: BoardPaints, rotation: Float = 0f) {
    val paint = paints.text.apply { textSize = size; this.color = color.toArgb() }
    val canvas = drawContext.canvas.nativeCanvas
    canvas.save()
    canvas.rotate(rotation, at.x, at.y)
    canvas.drawText(text, at.x, at.y - (paint.ascent() + paint.descent()) / 2, paint)
    canvas.restore()
}

private data class Placed(val key: PlaneKey, val color: Int, val at: Offset, val heading: Float, val stack: Int, val hidden: Boolean)

/** Static layout of the planes in [s]: one drawn plane per colour and square, with a stack count. */
private fun layout(s: LudoGameState, retired: Set<Int>): List<Placed> {
    val groups = LinkedHashMap<Pair<Int, Offset>, MutableList<PlaneKey>>()
    s.players.forEachIndexed { seat, p ->
        if (seat in retired) return@forEachIndexed
        val color = p.player.color.ordinal
        p.pieces.forEachIndexed { index, piece ->
            val at = piecePoint(s.rules, color, piece)
            groups.getOrPut(color to at) { mutableListOf() } += PlaneKey(seat, index)
        }
    }
    // Different colours sharing a square are nudged apart so both stay visible.
    val perSquare = groups.keys.groupBy { it.second }
    return buildList {
        for ((key, planes) in groups) {
            val (color, at) = key
            val sharing = perSquare.getValue(at)
            val nudge = if (sharing.size > 1) {
                val i = sharing.indexOf(key)
                Offset((i - (sharing.size - 1) / 2f) * .34f, (i - (sharing.size - 1) / 2f) * .2f)
            } else Offset.Zero
            val first = planes.first()
            val piece = s.players[first.seat].pieces[first.piece]
            val finished = piece.progress >= s.rules.finishProgress
            val heading = if (finished) headingDegrees(Offset(CENTER, CENTER) - at) else headingDegrees(progressHeading(s.rules, color, piece.progress))
            val stacked = !finished && piece.progress >= 0
            if (stacked) {
                planes.forEachIndexed { i, k -> add(Placed(k, color, at + nudge, heading, if (i == 0) planes.size else 1, i > 0)) }
            } else {
                planes.forEach { k -> add(Placed(k, color, at + nudge, heading, 1, false)) }
            }
        }
    }
}

@Composable
internal fun FlightBoard(
    state: LudoGameState,
    revision: Int,
    retired: Set<Int>,
    legal: List<Int>,
    chosen: Int?,
    enabled: Boolean,
    motion: FlightMotion,
    onTapPlane: (Int) -> Unit,
    onTapDestination: () -> Unit,
    /** The colour of whoever looks at the board: it is drawn turned so that colour's hangar is bottom left. */
    viewColor: Int = 0,
) {
    val turns = FlightGeometry.viewTurns(viewColor)
    val spin = turns * 90f
    val animate = LocalMotion.current
    var committedRevision by remember(motion) { mutableIntStateOf(-1) }
    var committed by remember(motion) { mutableStateOf<LudoGameState?>(null) }
    // Plays every new action once. A jump in revision (undo, restore, snapshot) snaps instead.
    LaunchedEffect(state, revision, animate) {
        val from = committed
        val step = revision == committedRevision + 1 && from != null && from.players.size == state.players.size
        committed = state
        committedRevision = revision
        if (!step) {
            motion.shown = state
            val roll = state.eventLog.lastOrNull { it is LudoEvent.Rolled } as? LudoEvent.Rolled
            motion.dieFace = roll?.value ?: 0
            motion.dieSeat = roll?.playerIndex ?: -1
            return@LaunchedEffect
        }
        motion.play(from!!, state, animate)
    }
    val shown = motion.shown ?: state
    val settled = !motion.busy && shown === state
    val placed = remember(shown, retired) { layout(shown, retired) }
    val preview = remember(state, chosen, settled, enabled) {
        if (chosen != null && settled && enabled) previewScript(state, chosen) else null
    }
    val pulse =
        if (animate) {
            val t = rememberInfiniteTransition(label = "可动飞机")
            t.animateFloat(0f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "光圈").value
        } else .6f
    val paints = remember { BoardPaints() }
    val tapPlane by rememberUpdatedState(onTapPlane)
    val tapDestination by rememberUpdatedState(onTapDestination)
    val activeColors = remember(state.players, retired) {
        state.players.mapIndexedNotNull { i, p -> p.player.color.ordinal.takeIf { i !in retired } }.toSet()
    }
    val turnColor = state.players.getOrNull(state.currentPlayerIndex)?.player?.color?.ordinal
    val ghostAt = preview?.second?.let { after ->
        chosen?.let { id ->
            val seat = state.currentPlayerIndex
            piecePoint(after.rules, state.players[seat].player.color.ordinal, after.players[seat].pieces[id])
        }
    }
    val description = buildString {
        append("飞行棋棋盘")
        state.players.forEachIndexed { i, p ->
            if (i in retired) return@forEachIndexed
            append("，${flightNames[p.player.color.ordinal]}到达 ${p.finishedCount}、在途 ${p.pieces.count { it.progress >= 0 && !it.isFinished }}")
        }
        if (enabled && legal.isNotEmpty()) append("；可点击发光的飞机，下方也可按编号选择")
    }
    BoardFrame(1f, description, game = TableGame.LUDO) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(placed, legal, enabled, settled, ghostAt, state.currentPlayerIndex, turns) {
                detectTapGestures { tap ->
                    if (!enabled || !settled) return@detectTapGestures
                    val u = FlightGeometry.unit(size.width.toFloat())
                    // Back from the viewer's side to board points.
                    val local = FlightGeometry.rotate(FlightGeometry.fromPx(tap, u), 4 - turns)
                    // Never smaller than a 40dp touch target, however small the board is drawn.
                    val reach = maxOf(.85f, 20.dp.toPx() / u)
                    if (ghostAt != null && (ghostAt - local).getDistance() < reach * .82f) { tapDestination(); return@detectTapGestures }
                    val best = placed
                        .filter { it.key.seat == state.currentPlayerIndex && it.key.piece in legal }
                        .minByOrNull { (it.at - local).getDistance() }
                    if (best != null && (best.at - local).getDistance() < reach) tapPlane(best.key.piece)
                }
            }
        ) {
            val u = FlightGeometry.unit(size.width)
            // Board points are turned to the viewer's side; text stays upright because only points are turned.
            fun pt(p: Offset) = FlightGeometry.toPx(FlightGeometry.rotate(p, turns), u)
            val plane = planePath(u)

            drawRect(Brush.radialGradient(listOf(Color(0xFFFBF3DF), Color(0xFFEBDDBD)), center = Offset(size.width * .5f, size.height * .45f), radius = size.width * .75f))
            // The field inside the loop is a shade lighter.
            drawRoundRect(Color(0xFFFCF7EC), FlightGeometry.toPx(Offset(2f, 2f), u), Size(13f * u, 13f * u), CornerRadius(.3f * u))
            fun shape(points: List<Offset>) = Path().apply {
                points.forEachIndexed { k, p -> pt(p).let { if (k == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
                close()
            }
            val gap = Stroke(.08f * u, join = androidx.compose.ui.graphics.StrokeJoin.Round)
            val ground = Color(0xFFF6EEDB)
            val spot = FlightGeometry.SPOT_RADIUS * u

            // Shortcuts: dashed lines from inner corner to inner corner, under the squares; arrowheads go on top later.
            val shortcutHeads = ArrayList<() -> Unit>()
            for (c in activeColors) {
                val a = pt(flightRoute[(13 * c + 18) % 52]); val b = pt(flightRoute[(13 * c + 30) % 52])
                drawLine(flightInk[c].copy(alpha = .75f), a, b, .1f * u, StrokeCap.Round, PathEffect.dashPathEffect(floatArrayOf(.26f * u, .16f * u)))
                val d = (b - a) / (b - a).getDistance()
                val tip = b - d * (1.05f * u)
                val side = Offset(-d.y, d.x)
                shortcutHeads += {
                    drawPath(Path().apply {
                        (tip + d * (.32f * u)).let { moveTo(it.x, it.y) }
                        (tip - d * (.14f * u) + side * (.24f * u)).let { lineTo(it.x, it.y) }
                        (tip - d * (.14f * u) - side * (.24f * u)).let { lineTo(it.x, it.y) }
                        close()
                    }, flightInk[c])
                }
            }

            // Hangars and take-off points
            for (c in 0..3) {
                // A hangar turned by [turns] is the hangar of the colour that many quarters on.
                val room = FlightGeometry.hangarRect((c + turns) % 4)
                val top = FlightGeometry.toPx(room.topLeft, u)
                val extent = Size(room.width * u, room.height * u)
                val active = c in activeColors
                val turn = c == turnColor && active
                drawRoundRect(if (active) flightTint[c] else idleHangar.copy(alpha = .75f), top, extent, CornerRadius(.5f * u))
                drawRoundRect(if (active) flightInk[c].copy(alpha = .45f) else Color(0xFFCFC5B1), top, extent, CornerRadius(.5f * u), style = Stroke(.06f * u))
                if (turn) {
                    drawRoundRect(flightInk[c], top, extent, CornerRadius(.5f * u), style = Stroke(.13f * u))
                    val g = .12f * u + .1f * u * pulse
                    drawRoundRect(flightInk[c].copy(alpha = .28f + .2f * pulse), top - Offset(g, g), Size(extent.width + 2 * g, extent.height + 2 * g), CornerRadius(.65f * u), style = Stroke(.05f * u))
                }
                for (id in 0..3) drawCircle(ivory.copy(alpha = if (active) .9f else .6f), FlightGeometry.SLOT_RADIUS * u, pt(hangarSlot(c, id)))
                val launch = FlightGeometry.takeOff(c)
                val ink = if (active) flightInk[c] else Color(0xFFB8AD97)
                drawPath(shape(launch), ivory)
                drawPath(shape(launch), ink, style = Stroke(.05f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(.1f * u, .08f * u))))
                val at = pt(FlightGeometry.shapeCentre(launch))
                translate(at.x, at.y) { rotate(spin + headingDegrees(flightRoute[13 * c + 1] - FlightGeometry.shapeCentre(launch)), Offset.Zero) { scale(.62f, .62f, Offset.Zero) { drawPath(plane, ink.copy(alpha = .8f)) } } }
            }

            // Track: the colours repeat every four squares; a faint shape keeps them apart without colour.
            for (i in 0 until 52) {
                val c = (i + 2) % 4
                val outline = shape(FlightGeometry.trackShape(i))
                drawPath(outline, flightInk[c])
                drawPath(outline, ground, style = gap)
                val center = pt(flightRoute[i])
                drawCircle(ivory, spot, center)
                when {
                    // A colour's first square carries its arrow; its shortcut square a small plane.
                    i % 13 == 0 -> rotate(spin + headingDegrees(flightRoute[(i + 1) % 52] - flightRoute[i]), center) {
                        drawPath(Path().apply {
                            moveTo(center.x, center.y - .24f * u); lineTo(center.x + .18f * u, center.y + .12f * u)
                            lineTo(center.x, center.y + .04f * u); lineTo(center.x - .18f * u, center.y + .12f * u); close()
                        }, flightInk[i / 13])
                    }
                    (i + 52 - 18) % 13 == 0 -> translate(center.x, center.y) { rotate(spin + headingDegrees(flightRoute[(i + 12) % 52] - flightRoute[i]), Offset.Zero) { scale(.5f, .5f, Offset.Zero) { drawPath(plane, flightInk[c]) } } }
                    else -> drawSymbol(c, center, u)
                }
            }
            // Home lanes, each ending in an arrowhead; the four arrowheads meet in the middle.
            val mid = pt(Offset(CENTER, CENTER))
            for (c in 0..3) {
                for (step in 0 until 5) {
                    val cell = shape(FlightGeometry.laneShape(c, step))
                    drawPath(cell, flightInk[c])
                    drawPath(cell, ground.copy(alpha = .55f), style = Stroke(.04f * u))
                    drawCircle(ivory, spot, pt(homeLane(c, step)))
                }
                drawPath(shape(FlightGeometry.arrowHead(c)), flightInk[c])
            }
            if (motion.burstColor >= 0) {
                val r = (.8f + 2.6f * motion.burst) * u
                drawCircle(flightInk[motion.burstColor].copy(alpha = .55f * (1 - motion.burst)), r, mid, style = Stroke(.22f * u))
                for (k in 0 until 8) {
                    val ang = Math.toRadians(k * 45.0)
                    val d = Offset(kotlin.math.cos(ang).toFloat(), kotlin.math.sin(ang).toFloat())
                    drawCircle(flightInk[motion.burstColor].copy(alpha = 1 - motion.burst), .12f * u, mid + d * r * .8f)
                }
            }
            drawCircle(ivory, .2f * u, mid)
            shortcutHeads.forEach { it() }

            // Preview of the chosen plane's move. Labels are drawn last so planes never cover them.
            val labels = ArrayList<() -> Unit>()
            preview?.first?.forEach { step ->
                when (step) {
                    is FlightStep.Hops -> step.points.forEachIndexed { n, p ->
                        val center = pt(p)
                        drawCircle(Color(0xFFFFF6D6), spot * 1.25f, center)
                        drawCircle(flightInk[step.color], spot * 1.25f, center, style = Stroke(.09f * u))
                        label(if (step.progresses.singleOrNull() == 0 && step.points.size == 1) "起" else "${n + 1}", center, .42f * u, flightInk[step.color], paints)
                    }
                    is FlightStep.Jump -> {
                        val a = pt(step.from); val b = pt(step.to)
                        val ctrl = towardCentre(a, b, mid, .45f)
                        drawPath(Path().apply { moveTo(a.x, a.y); quadraticTo(ctrl.x, ctrl.y, b.x, b.y) }, flightInk[step.color],
                            style = Stroke(.09f * u, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(.18f * u, .12f * u))))
                        labels += { pill("跳 +4", bezier(a, ctrl, b, .5f), u, flightInk[step.color], paints) }
                    }
                    is FlightStep.Flight -> {
                        val a = pt(step.from); val v = pt(step.via); val b = pt(step.to)
                        drawPath(Path().apply { moveTo(a.x, a.y); lineTo(v.x, v.y); lineTo(b.x, b.y) }, flightInk[step.color],
                            style = Stroke(.11f * u, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(.2f * u, .12f * u))))
                        labels += { pill("飞越", v, u, flightInk[step.color], paints) }
                    }
                    is FlightStep.Return -> step.from.forEach { p ->
                        val center = pt(p)
                        drawCircle(Color(0xFFB8392A), .56f * u, center, style = Stroke(.09f * u))
                        labels += { pill("撞", center + Offset(.55f * u, -.55f * u), u * .8f, Color(0xFFB8392A), paints) }
                    }
                    is FlightStep.Finish -> labels += { pill("到达", mid + Offset(0f, -1.4f * u), u, flightInk[step.color], paints) }
                    is FlightStep.Roll -> Unit
                }
            }

            // Impact flash during a capture.
            motion.impact?.let { p ->
                val center = pt(p)
                drawCircle(Color(0xFFFFE3A3).copy(alpha = .8f * motion.impactLevel), (.4f + .9f * (1 - motion.impactLevel)) * u, center)
                drawCircle(Color(0xFFB8392A).copy(alpha = motion.impactLevel), (.5f + .9f * (1 - motion.impactLevel)) * u, center, style = Stroke(.1f * u))
            }

            // Planes: idle ones first, moving ones on top.
            val movingKeys = motion.overrides.keys
            val ordered = placed.sortedBy { if (it.key in movingKeys || it.key.piece == chosen && it.key.seat == state.currentPlayerIndex) 1 else 0 }
            for (p in ordered) {
                val moving = motion.overrides[p.key]
                if (p.hidden && moving == null) continue
                val at = pt(moving ?: p.at)
                val heading = spin + (motion.headings[p.key] ?: p.heading)
                val finished = shown.players[p.key.seat].pieces[p.key.piece].progress >= shown.rules.finishProgress && moving == null
                val isTurn = p.key.seat == state.currentPlayerIndex && settled
                val movable = enabled && isTurn && p.key.piece in legal
                val selected = movable && p.key.piece == chosen
                val lift = (motion.lifts[p.key] ?: 1f) * (if (selected) 1.14f else 1f) * (if (finished) .58f else 1f)
                if (movable) {
                    drawCircle(Color(0xFFEFB747).copy(alpha = .25f + .35f * pulse), (.56f + .08f * pulse) * u, at)
                    drawCircle(if (selected) ivory else Color(0xFFE09A1E), (.52f + .06f * pulse) * u, at, style = Stroke(.07f * u))
                }
                val shadow = .05f * u + (lift - 1f).coerceAtLeast(0f) * .5f * u
                translate(at.x, at.y + shadow) { rotate(heading, Offset.Zero) { scale(lift * .98f, lift * .98f, Offset.Zero) { drawPath(plane, Color(0x55000000)) } } }
                translate(at.x, at.y) {
                    rotate(heading, Offset.Zero) {
                        scale(lift, lift, Offset.Zero) {
                            drawPath(plane, flightInk[p.color])
                            drawPath(plane, ivory, style = Stroke(.05f * u))
                        }
                    }
                }
                if (!finished) {
                    val badge = at + Offset(.3f * u, .3f * u) * lift
                    drawCircle(ivory, .17f * u, badge)
                    drawCircle(flightInk[p.color], .17f * u, badge, style = Stroke(.035f * u))
                    label("${p.key.piece + 1}", badge, .21f * u, flightInk[p.color], paints)
                }
                if (p.stack > 1 && moving == null) {
                    val tag = at + Offset(-.3f * u, -.42f * u)
                    drawRoundRect(Color(0xFF2B2A26), tag - Offset(.22f * u, .13f * u), Size(.44f * u, .26f * u), CornerRadius(.12f * u))
                    label("×${p.stack}", tag, .18f * u, Color.White, paints)
                }
            }
            // Ghost of the destination.
            if (ghostAt != null && turnColor != null) {
                val at = pt(ghostAt)
                drawCircle(flightInk[turnColor], .52f * u, at, style = Stroke(.06f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(.12f * u, .09f * u))))
                translate(at.x, at.y) { scale(.92f, .92f, Offset.Zero) { drawPath(plane, flightInk[turnColor].copy(alpha = .42f)) } }
            }
            labels.forEach { it() }
        }
    }
}

/** Control point of a gentle arc from [a] to [b] that bows toward the board centre. */
internal fun towardCentre(a: Offset, b: Offset, centre: Offset, bend: Float): Offset {
    val mid = (a + b) / 2f
    val n = Offset((b - a).y, -(b - a).x)
    val c1 = mid + n * bend; val c2 = mid - n * bend
    return if ((c1 - centre).getDistance() < (c2 - centre).getDistance()) c1 else c2
}

private fun DrawScope.drawSymbol(color: Int, center: Offset, u: Float) {
    val tint = flightInk[color].copy(alpha = .45f)
    val r = .13f * u
    when (color) {
        0 -> drawPath(Path().apply { moveTo(center.x, center.y - r); lineTo(center.x + r, center.y); lineTo(center.x, center.y + r); lineTo(center.x - r, center.y); close() }, tint)
        1 -> drawPath(Path().apply { moveTo(center.x, center.y - r); lineTo(center.x + r, center.y + r * .75f); lineTo(center.x - r, center.y + r * .75f); close() }, tint)
        2 -> drawRect(tint, center - Offset(r * .85f, r * .85f), Size(r * 1.7f, r * 1.7f))
        else -> drawCircle(tint, r * .85f, center)
    }
}

private fun DrawScope.pill(text: String, at: Offset, u: Float, color: Color, paints: BoardPaints) {
    val w = (.32f + .3f * text.length) * u
    drawRoundRect(color, at - Offset(w / 2, .26f * u), Size(w, .52f * u), CornerRadius(.26f * u))
    label(text, at, .32f * u, Color.White, paints)
}
