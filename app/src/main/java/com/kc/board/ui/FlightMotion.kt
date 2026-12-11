package com.kc.board.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import com.kc.board.shared.games.ludo.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- geometry (grid units 0..17, see FlightGeometry)

internal val flightNamesAll = listOf("红方", "黄方", "绿方", "蓝方")

/** Rotates a red-quarter coordinate into the given colour's quarter (0 red, 1 yellow, 2 green, 3 blue). */
internal fun quadrant(x: Float, y: Float, q: Int): Offset = FlightGeometry.rotate(Offset(x, y), q)

/** Centres of the absolute track squares 0..51; square 13·c is colour c's first square. */
internal val flightRoute: List<Offset> = List(52) { FlightGeometry.shapeCentre(FlightGeometry.trackShape(it)) }

internal fun hangarSlot(color: Int, id: Int) = FlightGeometry.hangarSlot(color, id)

internal fun homeLane(color: Int, step: Int) = FlightGeometry.shapeCentre(FlightGeometry.laneShape(color, step))

/** Where finished planes rest, on the colour's arrowhead in the middle. */
internal fun finishSlot(color: Int, id: Int) = FlightGeometry.finishSlot(color, id)

internal const val CENTER = FlightGeometry.CENTER

/** The point a colour's shortcut crosses: halfway along it, over the opposite colour's lane. */
internal fun shortcutVia(fromTrack: Int, toTrack: Int) = (flightRoute[fromTrack] + flightRoute[toTrack]) / 2f

internal fun piecePoint(rules: LudoRules, color: Int, piece: LudoPiece): Offset =
    progressPoint(rules, color, piece.progress, piece.id)

internal fun progressPoint(rules: LudoRules, color: Int, progress: Int, id: Int): Offset =
    when {
        progress < 0 -> hangarSlot(color, id)
        // The classic route's progress 0 is the take-off point beside the hangar, off the loop.
        progress == 0 && rules.classicRoute -> FlightGeometry.shapeCentre(FlightGeometry.takeOff(color))
        progress < rules.laneStart ->
            flightRoute[(rules.startIndices.getValue(LudoColor.entries[color]) + progress) % rules.trackLength]
        progress >= rules.finishProgress -> finishSlot(color, id)
        else -> homeLane(color, (progress - rules.laneStart).coerceIn(0, 4))
    }

/** Direction a plane faces at a progress value (unit vector), pointing along its route. */
internal fun progressHeading(rules: LudoRules, color: Int, progress: Int): Offset {
    // Parked planes face their take-off point.
    if (progress < 0) return (FlightGeometry.shapeCentre(FlightGeometry.takeOff(color)) - quadrant(2f, 2f, color)).let { it / it.getDistance() }
    val a = progressPoint(rules, color, progress, 0)
    val nextProgress = if (progress + 1 >= rules.finishProgress) progress else progress + 1
    val b = progressPoint(rules, color, nextProgress, 0)
    val d = b - a
    if (d.getDistance() < .01f) return (Offset(CENTER, CENTER) - a).let { it / maxOf(it.getDistance(), .01f) }
    return d / d.getDistance()
}

internal data class PlaneKey(val seat: Int, val piece: Int)

// ---------------------------------------------------------------- scripts

/** One visual step of a move; shared by the animation and the path preview. */
internal sealed interface FlightStep {
    data class Roll(val seat: Int, val value: Int) : FlightStep
    /** Square-by-square movement (also take-off from the hangar to the start square). */
    data class Hops(val planes: List<PlaneKey>, val color: Int, val points: List<Offset>, val progresses: List<Int>) : FlightStep
    data class Jump(val planes: List<PlaneKey>, val color: Int, val from: Offset, val to: Offset) : FlightStep
    data class Flight(val planes: List<PlaneKey>, val color: Int, val from: Offset, val via: Offset, val to: Offset) : FlightStep
    data class Return(val planes: List<PlaneKey>, val from: List<Offset>, val to: List<Offset>, val reason: String) : FlightStep
    data class Finish(val planes: List<PlaneKey>, val color: Int) : FlightStep
}

/** Events added between two logs (the log is capped, so compare by overlap). */
internal fun newEvents(before: List<LudoEvent>, after: List<LudoEvent>): List<LudoEvent> {
    if (before.isEmpty()) return after
    for (drop in 0..before.size) {
        val tail = before.subList(drop, before.size)
        if (tail.size <= after.size && after.subList(0, tail.size) == tail) return after.subList(tail.size, after.size)
    }
    return after
}

/**
 * Turns the engine's events into visual steps. [before] is the state the events start from, so
 * every plane's starting square is known. Positions are board units.
 */
internal fun flightScript(before: LudoGameState, events: List<LudoEvent>): List<FlightStep> {
    val rules = before.rules
    val steps = ArrayList<FlightStep>()
    // Track live progress per plane so later steps start where earlier ones ended.
    val progress = before.players.mapIndexed { seat, p -> p.pieces.map { it.progress }.toMutableList() }.toMutableList()
    fun colorOf(seat: Int) = before.players[seat].player.color.ordinal
    fun trackToProgress(seat: Int, track: Int): Int {
        val start = rules.startIndices.getValue(before.players[seat].player.color)
        return ((track - start) % rules.trackLength + rules.trackLength) % rules.trackLength
    }
    var lastMover: List<PlaneKey> = emptyList()
    for (event in events) {
        when (event) {
            is LudoEvent.Rolled -> steps += FlightStep.Roll(event.playerIndex, event.value)
            is LudoEvent.Moved -> {
                val seat = event.playerIndex
                val color = colorOf(seat)
                val planes = event.pieceIndices.map { PlaneKey(seat, it) }
                val ids = event.pieceIndices
                val path = if (event.from < 0) listOf(0) else ((event.from + 1)..event.to).toList()
                if (path.isNotEmpty())
                    steps += FlightStep.Hops(
                        planes, color,
                        path.map { progressPoint(rules, color, it, ids.first()) },
                        path,
                    )
                ids.forEach { progress[seat][it] = event.to }
                lastMover = planes
            }
            is LudoEvent.SameColourJump -> {
                val seat = event.playerIndex
                val color = colorOf(seat)
                steps += FlightStep.Jump(lastMover, color, flightRoute[event.fromTrack], flightRoute[event.toTrack])
                lastMover.forEach { progress[it.seat][it.piece] = trackToProgress(seat, event.toTrack) }
            }
            is LudoEvent.ShortcutFlight -> {
                val seat = event.playerIndex
                val color = colorOf(seat)
                steps += FlightStep.Flight(lastMover, color, flightRoute[event.fromTrack], shortcutVia(event.fromTrack, event.toTrack), flightRoute[event.toTrack])
                lastMover.forEach { progress[it.seat][it.piece] = trackToProgress(seat, event.toTrack) }
            }
            is LudoEvent.Captured -> {
                val planes = event.captured.map { PlaneKey(it.playerIndex, it.pieceIndex) }
                steps += FlightStep.Return(
                    planes,
                    planes.map { flightRoute[event.trackIndex] },
                    planes.map { hangarSlot(colorOf(it.seat), it.piece) },
                    "capture",
                )
                planes.forEach { progress[it.seat][it.piece] = LudoPiece.YARD }
            }
            is LudoEvent.FlyoverCapture -> {
                val planes = event.planeIds.map { PlaneKey(event.defenderIndex, it) }
                val color = colorOf(event.defenderIndex)
                steps += FlightStep.Return(planes, planes.map { homeLane(color, 2) }, planes.map { hangarSlot(color, it.piece) }, "flyover")
                planes.forEach { progress[it.seat][it.piece] = LudoPiece.YARD }
            }
            is LudoEvent.TripleSixPenalty -> {
                val seat = event.playerIndex
                val color = colorOf(seat)
                val planes = event.returnedPieces.map { PlaneKey(seat, it) }
                if (planes.isNotEmpty())
                    steps += FlightStep.Return(
                        planes,
                        planes.map { progressPoint(rules, color, progress[seat][it.piece], it.piece) },
                        planes.map { hangarSlot(color, it.piece) },
                        "penalty",
                    )
                planes.forEach { progress[it.seat][it.piece] = LudoPiece.YARD }
            }
            is LudoEvent.FinishedPiece -> steps += FlightStep.Finish(event.pieceIndices.map { PlaneKey(event.playerIndex, it) }, colorOf(event.playerIndex))
            else -> Unit
        }
    }
    return steps
}

/** What a single tap on [piece] would do now (for the preview), or null when it cannot move. */
internal fun previewScript(state: LudoGameState, piece: Int): Pair<List<FlightStep>, LudoGameState>? {
    val accepted = LudoEngine(state.rules).move(state, piece) as? LudoMoveResult.Accepted ?: return null
    return flightScript(state, newEvents(state.eventLog, accepted.state.eventLog)) to accepted.state
}

// ---------------------------------------------------------------- words

private fun planeName(state: LudoGameState, key: PlaneKey) =
    flightNamesAll[state.players[key.seat].player.color.ordinal] + " ${key.piece + 1} 号机"

/** Groups the log by roll and describes each roll in one line, newest first. */
internal fun describeFlightLog(state: LudoGameState, limit: Int = 2): List<String> {
    val lines = ArrayList<String>()
    var current: StringBuilder? = null
    fun close() { current?.let { lines += it.toString() }; current = null }
    for (event in state.eventLog) {
        when (event) {
            is LudoEvent.Rolled -> {
                close()
                current = StringBuilder("${flightNamesAll[state.players[event.playerIndex].player.color.ordinal]}掷出 ${event.value}")
            }
            is LudoEvent.Moved -> {
                val who = event.pieceIndices.joinToString("、") { "${it + 1}" } + " 号机"
                current?.append(
                    when {
                        event.from < 0 -> " · $who 起飞"
                        event.to >= state.rules.finishProgress -> " · $who 进入终点"
                        else -> " · $who 前进 ${event.to - event.from} 格"
                    }
                )
            }
            is LudoEvent.SameColourJump -> current?.append(" → 跳 4 格")
            is LudoEvent.ShortcutFlight -> current?.append(" → 飞越")
            is LudoEvent.Captured -> current?.append(" → 撞回" + event.captured.joinToString("、") { planeName(state, PlaneKey(it.playerIndex, it.pieceIndex)) })
            is LudoEvent.FlyoverCapture -> current?.append(" → 飞越撞回" + event.planeIds.joinToString("、") { planeName(state, PlaneKey(event.defenderIndex, it)) })
            is LudoEvent.TripleSixPenalty -> current?.append(if (event.returnedPieces.isEmpty()) " · 连续三个六，回合结束" else " · 连续三个六，飞机返航")
            is LudoEvent.TurnPassed -> current?.append(" · 无机可动")
            is LudoEvent.ExtraTurn -> current?.append(
                when (event.reason) {
                    "six", "six-without-move" -> " · 再掷一次"
                    "capture" -> " · 撞机奖励再掷"
                    "finish" -> " · 到达奖励再掷"
                    else -> " · 再掷一次"
                }
            )
            is LudoEvent.FinishedPiece -> Unit
            else -> Unit
        }
    }
    close()
    return lines.asReversed().take(limit)
}

// ---------------------------------------------------------------- motion

/**
 * Plays scripts and owns everything transient on the board and die. [shown] is the state whose
 * static layout is drawn; [overrides] move individual planes while a script runs.
 */
@Stable
internal class FlightMotion {
    var shown: LudoGameState? by mutableStateOf(null)
    val overrides = mutableStateMapOf<PlaneKey, Offset>()
    val headings = mutableStateMapOf<PlaneKey, Float>()
    val lifts = mutableStateMapOf<PlaneKey, Float>()
    var busy by mutableStateOf(false)
    var dieFace by mutableIntStateOf(0)
    var dieTumble by mutableFloatStateOf(0f)
    var dieRolling by mutableStateOf(false)
    var dieSeat by mutableIntStateOf(-1)
    var burstColor by mutableIntStateOf(-1)
    var burst by mutableFloatStateOf(0f)
    var impact: Offset? by mutableStateOf(null)
    var impactLevel by mutableFloatStateOf(0f)
    private var generation = 0

    private fun angleOf(v: Offset) = Math.toDegrees(kotlin.math.atan2(v.x.toDouble(), -v.y.toDouble())).toFloat()

    suspend fun play(from: LudoGameState, to: LudoGameState, animate: Boolean) {
        val script = flightScript(from, newEvents(from.eventLog, to.eventLog))
        if (!animate || script.isEmpty()) {
            generation++
            overrides.clear(); headings.clear(); lifts.clear(); busy = false
            script.lastOrNull { it is FlightStep.Roll }?.let { dieFace = (it as FlightStep.Roll).value; dieSeat = it.seat }
            shown = to
            return
        }
        val mine = ++generation
        busy = true
        try {
            for (step in script) run(step)
        } finally {
            // A newer script may already be running after a cancellation; leave its state alone.
            if (mine == generation) {
                shown = to
                overrides.clear(); headings.clear(); lifts.clear()
                dieRolling = false; dieTumble = 0f; burst = 0f; burstColor = -1; impact = null
                busy = false
            }
        }
    }

    private suspend fun run(step: FlightStep) {
        when (step) {
            is FlightStep.Roll -> {
                dieSeat = step.seat
                dieRolling = true
                val tumble = Animatable(0f)
                coroutineScope {
                    launch {
                        // Show changing faces while the die tumbles, slowing down near the end.
                        var t = 0
                        val faces = listOf(3, 5, 2, 6, 1, 4, 2, 5)
                        while (tumble.value < .92f) { dieFace = faces[t++ % faces.size]; delay(55L + t * 6L) }
                    }
                    tumble.animateTo(1f, tween(620, easing = FastOutSlowInEasing)) { dieTumble = value }
                }
                dieFace = step.value
                dieRolling = false
                dieTumble = 0f
                delay(260)
            }
            is FlightStep.Hops -> {
                var previous = overrides[step.planes.first()]
                for ((index, point) in step.points.withIndex()) {
                    val start = previous ?: point
                    val heading = angleOf(point - start).takeIf { (point - start).getDistance() > .01f }
                    val hop = Animatable(0f)
                    hop.animateTo(1f, tween(if (step.points.size > 4) 105 else 135, easing = LinearEasing)) {
                        val at = start + (point - start) * value
                        step.planes.forEachIndexed { i, k ->
                            overrides[k] = at + Offset(i * .14f, -i * .14f)
                            heading?.let { headings[k] = it }
                            lifts[k] = 1f + .22f * kotlin.math.sin(Math.PI * value).toFloat()
                        }
                    }
                    previous = point
                    if (index == step.points.lastIndex) step.planes.forEach { lifts[it] = 1f }
                }
                delay(90)
            }
            is FlightStep.Jump -> arc(step.planes, step.from, step.to, null, 300, .9f)
            is FlightStep.Flight -> arc(step.planes, step.from, step.to, step.via, 520, 0f)
            is FlightStep.Return -> {
                impact = step.from.first()
                val flash = Animatable(0f)
                flash.animateTo(1f, tween(180)) { impactLevel = value }
                val move = Animatable(0f)
                move.animateTo(1f, tween(420, easing = FastOutSlowInEasing)) {
                    step.planes.forEachIndexed { i, k ->
                        val a = step.from[i]; val b = step.to[i]
                        val mid = (a + b) / 2f + Offset(0f, -2.2f)
                        overrides[k] = bezier(a, mid, b, value)
                        headings[k] = (headings[k] ?: 0f) + 18f * value
                        lifts[k] = 1f + .35f * kotlin.math.sin(Math.PI * value).toFloat()
                    }
                    impactLevel = 1f - value
                }
                step.planes.forEach { lifts[it] = 1f; headings.remove(it) }
                impact = null
                delay(80)
            }
            is FlightStep.Finish -> {
                burstColor = step.color
                val b = Animatable(0f)
                b.animateTo(1f, tween(560)) { burst = value }
                burst = 0f
                burstColor = -1
            }
        }
    }

    private suspend fun arc(planes: List<PlaneKey>, a: Offset, b: Offset, via: Offset?, ms: Int, height: Float) {
        val mid = via ?: towardCentre(a, b, Offset(CENTER, CENTER), height / maxOf((b - a).getDistance(), .01f))
        val heading = angleOf(b - a)
        val t = Animatable(0f)
        t.animateTo(1f, tween(ms, easing = FastOutSlowInEasing)) {
            val at = if (via != null) {
                if (value < .5f) a + (via - a) * (value * 2) else via + (b - via) * ((value - .5f) * 2)
            } else bezier(a, mid, b, value)
            planes.forEachIndexed { i, k ->
                overrides[k] = at + Offset(i * .14f, -i * .14f)
                headings[k] = if (via != null) angleOf(if (value < .5f) via - a else b - via) else heading
                lifts[k] = 1f + .45f * kotlin.math.sin(Math.PI * value).toFloat()
            }
        }
        planes.forEach { lifts[it] = 1f }
        delay(70)
    }
}

private fun perpendicular(v: Offset): Offset {
    val d = v.getDistance().coerceAtLeast(.01f)
    return Offset(v.y / d, -v.x / d)
}

internal fun bezier(a: Offset, c: Offset, b: Offset, t: Float): Offset {
    val u = 1 - t
    return a * (u * u) + c * (2 * u * t) + b * (t * t)
}
