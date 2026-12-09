package com.kc.board.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.gomoku.*
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.sin

internal val boardPaper = Color(0xFFF0DCB6)
internal val boardInk = Color(0xFF7B694C)
private val darkStone = Color(0xFF253932)
internal val boardTeal = Color(0xFF167060)
internal val boardRed = Color(0xFFA13E32)
private val hintRed = Color(0xFFC8402F)
private val lastMark = Color(0xFFD2452F)

@Composable
internal fun BoardFrame(
    ratio: Float,
    description: String,
    modifier: Modifier = Modifier,
    game: TableGame? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(shape)
            .background(
                Brush.linearGradient(listOf(Color(0xFFF8E9C9), boardPaper, Color(0xFFE2CDA8)))
            )
            .border(1.dp, Color(0x3379592B), shape)
            .semantics { contentDescription = description }
    ) {
        if (game == null) BoardBackdrop(Modifier.matchParentSize()) else GameBackdrop(game, Modifier.matchParentSize())
        content()
    }
}

internal fun boardTextPaint(): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

internal fun DrawScope.boardText(
    text: String,
    point: Offset,
    size: Float,
    color: Color,
    paint: Paint,
    face: Typeface = Typeface.DEFAULT_BOLD,
) {
    paint.color = color.toArgb()
    paint.textSize = size
    paint.typeface = face
    val baseline = point.y - (paint.ascent() + paint.descent()) * .5f
    drawIntoCanvas { it.nativeCanvas.drawText(text, point.x, baseline, paint) }
}

@Composable
private fun arrival(revision: Int, millis: Int = 180): State<Float> {
    val animate = LocalMotion.current
    val initial = remember { revision }
    val value =
        remember(revision, animate) { Animatable(if (animate && revision != initial) 0f else 1f) }
    LaunchedEffect(value) { if (value.value < 1f) value.animateTo(1f, tween(millis)) }
    return value.asState()
}

/** Deterministic pseudo noise in 0..1, so the wood grain never shimmers between frames. */
private fun grainNoise(i: Int, k: Int): Float =
    (((i + 1) * 73856093) xor ((k + 3) * 19349663) and 0xFFFF) / 65535f

/** A warm light bloom, a darker rim and fine flowing grain: the board is a real object. */
private fun DrawScope.drawBoardGrain() {
    val w = size.width
    val h = size.height
    drawRect(
        Brush.radialGradient(
            listOf(Color(0x33FFF6DC), Color(0x00FFF6DC)),
            Offset(w * .3f, h * .25f),
            w * .95f,
        )
    )
    drawRect(
        Brush.radialGradient(
            listOf(Color(0x00A07A3C), Color(0x30875F2C)),
            Offset(w / 2f, h / 2f),
            maxOf(w, h) * .78f,
        )
    )
    val rows = 38
    repeat(rows) { i ->
        val y = h * (i + grainNoise(i, 1)) / rows
        val bend = h * .014f * (grainNoise(i, 2) - .5f)
        val path =
            Path().apply {
                moveTo(0f, y)
                cubicTo(w * .3f, y + bend, w * .66f, y - bend, w, y + bend * .5f)
            }
        val tone = if (i % 5 == 0) Color(0xFF855F2E) else Color(0xFFB08A50)
        drawPath(
            path,
            tone.copy(alpha = .03f + .055f * grainNoise(i, 3)),
            style = Stroke((.5f + 1.7f * grainNoise(i, 4)) * density),
        )
    }
}

/**
 * Xiangqi board geometry in units of one grid step: the 8x9 grid sits [XIANGQI_EDGE] steps inside the frame, which
 * leaves a margin wider than a piece's reach (0.425) on every side, so the coordinate labels in the outer band can
 * never be covered by a piece standing on an edge line.
 */
internal const val XIANGQI_EDGE = .85f
internal const val XIANGQI_UNITS_W = 8f + 2 * XIANGQI_EDGE
internal const val XIANGQI_RATIO = XIANGQI_UNITS_W / (9f + 2 * XIANGQI_EDGE)

internal fun squareName(column: Int, row: Int): String = "${('A'.code + column).toChar()}${row + 1}"

@Composable
internal fun GomokuBoard(
    game: GomokuGame,
    revision: Int,
    enabled: Boolean,
    preview: Pair<Int, Int>? = null,
    showNumbers: Boolean = false,
    onPlace: (Int, Int) -> Unit,
) {
    val stones = remember(game, revision) { game.moves }
    val line = remember(game, revision) { game.winningLine }
    val updatedPlace by rememberUpdatedState(onPlace)
    val paint = remember { boardTextPaint() }
    val progress by arrival(stones.size, 180)
    val motion = LocalMotion.current
    val restoredLine = remember(game) { line.isNotEmpty() }
    val lineProgress = remember(game, line, motion) {
        Animatable(if (motion && line.isNotEmpty() && !restoredLine) 0f else 1f)
    }
    LaunchedEffect(lineProgress) {
        if (lineProgress.value < 1f) lineProgress.animateTo(1f, tween(500))
    }
    val pulse: State<Float> =
        if (motion && line.size > 1)
            rememberInfiniteTransition(label = "win")
                .animateFloat(
                    0f,
                    1f,
                    infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "pulse",
                )
        else remember { mutableFloatStateOf(0f) }
    val turnBlack = game.turn == GomokuStone.BLACK
    BoardFrame(1f, "五子棋棋盘，${stones.size} 手；可点击交叉点或使用下方的坐标落子", game = TableGame.GOMOKU) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(game.size, enabled) {
                if (enabled)
                    detectTapGestures { tap ->
                        val side = size.width.toFloat()
                        val step = side / (game.size + .8f)
                        val edge = (side - (game.size - 1) * step) / 2f
                        val row = ((tap.y - edge) / step).roundToInt()
                        val col = ((tap.x - edge) / step).roundToInt()
                        if (row in 0 until game.size && col in 0 until game.size)
                            updatedPlace(row, col)
                    }
            }
        ) {
            val n = game.size
            val gap = size.width / (n + .8f)
            val first = (size.width - (n - 1) * gap) / 2f
            val last = size.width - first
            fun pos(c: Int, r: Int) = Offset(first + c * gap, first + r * gap)
            drawBoardGrain()
            val ink = boardInk.copy(alpha = .8f)
            val thin = maxOf(1f, gap * .028f)
            repeat(n) { i ->
                val p = first + gap * i
                if (i in 1 until n - 1) {
                    drawLine(ink, Offset(first, p), Offset(last, p), thin)
                    drawLine(ink, Offset(p, first), Offset(p, last), thin)
                }
                // Labels stay inside the margin band (stones reach 0.434 steps past an edge line, the band is 0.9).
                boardText(
                    ('A'.code + i).toChar().toString(),
                    Offset(p, first * .27f),
                    gap * .26f,
                    boardInk.copy(alpha = .85f),
                    paint,
                )
                boardText(
                    (i + 1).toString(),
                    Offset(first * .27f, p),
                    gap * .26f,
                    boardInk.copy(alpha = .85f),
                    paint,
                )
            }
            drawRect(
                boardInk.copy(alpha = .9f),
                Offset(first, first),
                Size(last - first, last - first),
                style = Stroke(maxOf(2f, gap * .062f)),
            )
            listOf(3 to 3, 11 to 3, 7 to 7, 3 to 11, 11 to 11).forEach { (c, r) ->
                if (c < n && r < n) drawCircle(boardInk.copy(alpha = .92f), gap * .105f, pos(c, r))
            }
            // the pending-stone guide: a faint crosshair through the intersection plus a ghost
            val ghost =
                preview?.takeIf { (r, c) ->
                    r in 0 until n && c in 0 until n && game.stoneAt(r, c) == null
                }
            if (ghost != null) {
                val (r, c) = ghost
                val guide = hintRed.copy(alpha = .55f)
                drawLine(guide, Offset(first, first + r * gap), Offset(last, first + r * gap), gap * .06f)
                drawLine(guide, Offset(first + c * gap, first), Offset(first + c * gap, last), gap * .06f)
            }
            val winning = line.toSet()
            val pulsing = pulse.value
            stones.forEachIndexed { index, move ->
                val p = pos(move.point.column, move.point.row)
                val newest = index == stones.lastIndex
                val onLine = move.point in winning
                var radius = gap * .434f
                var alpha = 1f
                if (newest) {
                    radius *= 1.18f - .18f * progress
                    alpha = progress.coerceIn(0f, 1f)
                }
                if (onLine) radius *= 1f + .045f * pulsing
                if (onLine) {
                    val at = line.indexOf(move.point) / (line.size - 1f).coerceAtLeast(1f)
                    if (lineProgress.value >= at)
                        drawCircle(Color(0x55F2C86B), radius * 1.28f, p)
                }
                drawStone(p, radius, move.stone == GomokuStone.BLACK, alpha)
            }
            if (showNumbers) {
                stones.forEachIndexed { index, move ->
                    val black = move.stone == GomokuStone.BLACK
                    val tone = if (black) Color(0xFFF5ECD6) else Color(0xFF2A2A22)
                    val glyph = gap * (if (index < 9) .42f else if (index < 99) .36f else .29f)
                    boardText(
                        (index + 1).toString(),
                        pos(move.point.column, move.point.row),
                        glyph,
                        tone,
                        paint,
                    )
                }
            }
            if (line.size > 1) {
                val a = pos(line.first().column, line.first().row)
                val b = pos(line.last().column, line.last().row)
                val end = a + (b - a) * lineProgress.value
                val breathe = .75f + .25f * pulsing
                drawLine(Color(0xFFF2C86B).copy(alpha = .10f * breathe), a, end, gap * .50f, cap = StrokeCap.Round)
                drawLine(Color(0xFFF2C86B).copy(alpha = .22f * breathe), a, end, gap * .32f, cap = StrokeCap.Round)
                drawLine(Color(0xFFF7DE9E).copy(alpha = .55f), a, end, gap * .17f, cap = StrokeCap.Round)
                drawLine(boardTeal, a, end, gap * .075f, cap = StrokeCap.Round)
            } else
                stones.lastOrNull()?.let {
                    val p = pos(it.point.column, it.point.row)
                    val mark = progress.coerceIn(0f, 1f)
                    if (showNumbers)
                        drawCircle(
                            lastMark.copy(alpha = mark),
                            gap * .434f * .86f,
                            p,
                            style = Stroke(gap * .05f),
                        )
                    else drawCircle(lastMark.copy(alpha = mark), gap * .095f, p)
                }
            if (ghost != null) {
                val (r, c) = ghost
                // A light stone on a light board needs an outline to read as "pending".
                drawStone(pos(c, r), gap * .434f, turnBlack, .72f)
                drawCircle(
                    hintRed, gap * .5f, pos(c, r),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        gap * .07f,
                        pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(gap * .14f, gap * .1f)),
                    ),
                )
            }
        }
    }
}

internal fun DrawScope.drawStone(center: Offset, radius: Float, black: Boolean, alpha: Float = 1f) {
    val shade = Color(0xFF2A1E0E)
    drawCircle(shade.copy(alpha = .10f * alpha), radius * 1.14f, center + Offset(radius * .06f, radius * .20f))
    drawCircle(shade.copy(alpha = .16f * alpha), radius * 1.03f, center + Offset(radius * .04f, radius * .14f))
    drawCircle(shade.copy(alpha = .24f * alpha), radius * .97f, center + Offset(radius * .02f, radius * .08f))
    val focus = center - Offset(radius * .32f, radius * .36f)
    val body =
        if (black)
            Brush.radialGradient(
                0f to Color(0xFF63776B),
                .42f to Color(0xFF30453B),
                1f to Color(0xFF121D18),
                center = focus,
                radius = radius * 1.6f,
            )
        else
            Brush.radialGradient(
                0f to Color(0xFFFFFFF6),
                .55f to Color(0xFFF5EBD0),
                1f to Color(0xFFD3C29A),
                center = focus,
                radius = radius * 1.65f,
            )
    drawCircle(body, radius, center, alpha = alpha)
    if (black) {
        val spot = center - Offset(radius * .36f, radius * .42f)
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0x66FFFFFF), Color(0x00FFFFFF)),
                spot,
                radius * .5f,
            ),
            radius * .55f,
            spot,
            alpha = alpha,
        )
    }
    drawCircle(
        if (black) Color(0xFF0F1713) else Color(0xFFC2AC82),
        radius * .985f,
        center,
        alpha = alpha * .9f,
        style = Stroke(radius * .045f),
    )
}

internal fun pieceLabel(piece: ChessPiece): String =
    when (piece.type) {
        ChessPieceType.KING -> if (piece.side == ChessSide.RED) "帥" else "將"
        ChessPieceType.ADVISOR -> if (piece.side == ChessSide.RED) "仕" else "士"
        ChessPieceType.ELEPHANT -> if (piece.side == ChessSide.RED) "相" else "象"
        ChessPieceType.HORSE -> "馬"
        ChessPieceType.CHARIOT -> "車"
        ChessPieceType.CANNON -> if (piece.side == ChessSide.RED) "炮" else "砲"
        ChessPieceType.SOLDIER -> if (piece.side == ChessSide.RED) "兵" else "卒"
    }

/** Remembers the position before the latest move so a captured piece can fade out. */
private class PlyTrail {
    var current: ChessState? = null
    var prior: ChessState? = null
}

private data class XiangqiDrag(
    val from: ChessPosition,
    val piece: ChessPiece,
    val at: Offset,
    val targets: Set<ChessPosition>,
)

@Composable
internal fun XiangqiBoard(
    state: ChessState,
    selected: ChessPosition?,
    targets: Set<ChessPosition>,
    last: ChessPosition?,
    origin: ChessPosition?,
    enabled: Boolean,
    onTap: (ChessPosition) -> Unit,
    preview: ChessPosition? = null,
    onDragMove: ((ChessPosition, ChessPosition) -> Unit)? = null,
    /** Black's player sees the board turned round, their own pieces at the bottom; coordinates keep their names. */
    flipped: Boolean = false,
) {
    // Screen grid step (column, row) <-> board square: a half turn when [flipped].
    fun square(x: Int, y: Int) = if (flipped) ChessPosition(8 - x, 9 - y) else ChessPosition(x, y)
    val tapBoard by rememberUpdatedState(onTap)
    val dragMove by rememberUpdatedState(onDragMove)
    val dragEnabled = onDragMove != null
    val paint = remember { boardTextPaint() }
    val serif = remember { Typeface.create("serif", Typeface.BOLD) }
    val motion = LocalMotion.current
    val progress by arrival(state.ply, 220)
    val engine = remember { ChineseChessEngine() }
    val trail = remember { PlyTrail() }
    run {
        val seen = trail.current
        if (seen == null) trail.current = state
        else if (seen.ply != state.ply) {
            trail.prior = seen
            trail.current = state
        } else trail.current = state
    }
    val fallen: ChessPiece? =
        trail.prior
            ?.takeIf { it.ply + 1 == state.ply && last != null && origin != null }
            ?.pieceAt(last!!)
            ?.takeIf { it != state.pieceAt(last) }
    val checked =
        remember(state) {
            val side = state.sideToMove
            val index = state.board.indexOfFirst { it?.type == ChessPieceType.KING && it.side == side }
            if (index >= 0 && engine.isInCheck(state, side)) ChessPosition.fromIndex(index) else null
        }
    val checkPulse: State<Float> =
        if (checked != null && motion)
            rememberInfiniteTransition(label = "check")
                .animateFloat(
                    .3f,
                    1f,
                    infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "glow",
                )
        else remember { mutableFloatStateOf(.75f) }
    // What the move just made did: a capture bursts the taken piece, a check or mate gets a banner.
    val mover = trail.prior?.takeIf { it.ply + 1 == state.ply }?.sideToMove
    val call = remember(state) { XiangqiCall.of(trail.prior, state, engine) }
    val callMs = when (call) {
        XiangqiCall.MATE, XiangqiCall.STALEMATE -> 2000
        XiangqiCall.CHECK -> 1500
        XiangqiCall.CAPTURE -> 950
        null -> 0
    }
    val callFx = remember(state.ply) { Animatable(if (call != null) 0f else 1f) }
    LaunchedEffect(callFx) { if (callFx.value < 1f) callFx.animateTo(1f, tween(callMs, easing = LinearEasing)) }
    val lift = remember { Animatable(0f) }
    LaunchedEffect(selected, motion) {
        if (selected == null) lift.snapTo(0f)
        else if (!motion) lift.snapTo(1f)
        else {
            lift.snapTo(0f)
            lift.animateTo(1f, tween(130))
        }
    }
    var drag by remember { mutableStateOf<XiangqiDrag?>(null) }
    LaunchedEffect(state, enabled) { drag = null }
    BoardFrame(XIANGQI_RATIO, "象棋棋盘，${if (flipped) "黑方" else "红方"}在下，${state.ply} 手；可点击棋子或按坐标行棋", game = TableGame.XIANGQI) {
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(state, selected, enabled, flipped) {
                    if (enabled)
                        detectTapGestures { tap ->
                            val gap = size.width / XIANGQI_UNITS_W
                            val edge = gap * XIANGQI_EDGE
                            val x = ((tap.x - edge) / gap).roundToInt()
                            val y = ((tap.y - edge) / gap).roundToInt()
                            if (x in 0..8 && y in 0..9) tapBoard(square(x, y))
                        }
                }
                .pointerInput(state, enabled, dragEnabled, flipped) {
                    if (enabled && dragEnabled)
                        detectDragGestures(
                            onDragStart = { at ->
                                val gap = size.width / XIANGQI_UNITS_W
                                val edge = gap * XIANGQI_EDGE
                                val x = ((at.x - edge) / gap).roundToInt()
                                val y = ((at.y - edge) / gap).roundToInt()
                                if (x in 0..8 && y in 0..9) {
                                    val from = square(x, y)
                                    val piece = state.pieceAt(from)
                                    if (piece != null && piece.side == state.sideToMove) {
                                        val reach =
                                            engine.legalMovesFrom(state, from).map { it.to }.toSet()
                                        if (reach.isNotEmpty()) drag = XiangqiDrag(from, piece, at, reach)
                                    }
                                }
                            },
                            onDragEnd = {
                                val held = drag
                                drag = null
                                if (held != null) {
                                    val gap = size.width / XIANGQI_UNITS_W
                                    val edge = gap * XIANGQI_EDGE
                                    val x = ((held.at.x - edge) / gap).roundToInt()
                                    val y = ((held.at.y - edge) / gap).roundToInt()
                                    if (x in 0..8 && y in 0..9) {
                                        val to = square(x, y)
                                        if (to in held.targets) dragMove?.invoke(held.from, to)
                                    }
                                }
                            },
                            onDragCancel = { drag = null },
                            onDrag = { change, amount ->
                                change.consume()
                                drag = drag?.let { it.copy(at = it.at + amount) }
                            },
                        )
                }
        ) {
            val gap = size.width / XIANGQI_UNITS_W
            val edge = gap * XIANGQI_EDGE
            val radius = gap * .425f
            fun point(x: Int, y: Int) = Offset(edge + gap * x, edge + gap * y)
            // A board square on screen (the grid itself is the same both ways up).
            fun point(p: ChessPosition) = if (flipped) point(8 - p.x, 9 - p.y) else point(p.x, p.y)
            val ink = boardInk.copy(alpha = .85f)
            val hair = maxOf(1f, gap * .03f)
            fun line(x: Int, y: Int, xx: Int, yy: Int) = drawLine(ink, point(x, y), point(xx, yy), hair)
            drawBoardGrain()
            // river band, then the grid
            drawRect(
                boardInk.copy(alpha = .07f),
                point(0, 4),
                Size(gap * 8f, gap),
            )
            for (r in 0..9) {
                if (r != 0 && r != 9) line(0, r, 8, r)
                boardText(
                    ((if (flipped) 9 - r else r) + 1).toString(),
                    Offset(gap * .2f, edge + r * gap),
                    gap * .27f,
                    boardInk.copy(alpha = .85f),
                    paint,
                )
            }
            for (c in 0..8) boardText(
                ('A'.code + (if (flipped) 8 - c else c)).toChar().toString(),
                Offset(edge + c * gap, gap * .2f),
                gap * .27f,
                boardInk.copy(alpha = .85f),
                paint,
            )
            for (c in 1..7) {
                line(c, 0, c, 4)
                line(c, 5, c, 9)
            }
            for (r in listOf(0, 7)) {
                line(3, r, 5, r + 2)
                line(5, r, 3, r + 2)
            }
            // double frame: a heavy inner border and a finer outer rule
            drawRect(
                boardInk.copy(alpha = .95f),
                point(0, 0),
                Size(gap * 8f, gap * 9f),
                style = Stroke(maxOf(2f, gap * .052f)),
            )
            val pad = gap * .17f
            drawRect(
                boardInk.copy(alpha = .7f),
                point(0, 0) - Offset(pad, pad),
                Size(gap * 8f + pad * 2, gap * 9f + pad * 2),
                style = Stroke(hair),
            )
            // cannon / soldier "racks"
            val tick = gap * .12f
            for ((c, r) in
                listOf(
                    1 to 2, 7 to 2, 1 to 7, 7 to 7,
                    0 to 3, 2 to 3, 4 to 3, 6 to 3, 8 to 3,
                    0 to 6, 2 to 6, 4 to 6, 6 to 6, 8 to 6,
                )) {
                for (dx in listOf(-1, 1)) for (dy in listOf(-1, 1)) {
                    if (c == 0 && dx == -1 || c == 8 && dx == 1) continue
                    val at = point(c, r) + Offset(dx * tick * .64f, dy * tick * .64f)
                    drawLine(ink, at, at + Offset(dx * tick, 0f), hair * .95f)
                    drawLine(ink, at, at + Offset(0f, dy * tick), hair * .95f)
                }
            }
            // river characters, slightly slanted for a brushed look, with a pressed highlight
            val riverY = edge + gap * 4.5f
            paint.textSkewX = -.16f
            for ((text, cx) in listOf("楚  河" to edge + 2 * gap, "漢  界" to edge + 6 * gap)) {
                boardText(text, Offset(cx + gap * .015f, riverY + gap * .03f), gap * .5f, Color(0x66FFF8E4), paint, serif)
                boardText(text, Offset(cx, riverY), gap * .5f, boardInk.copy(alpha = .88f), paint, serif)
            }
            paint.textSkewX = 0f

            val held = drag
            val shownTargets = held?.targets ?: targets
            val fingerAt =
                held?.let {
                    val x = ((it.at.x - edge) / gap).roundToInt()
                    val y = ((it.at.y - edge) / gap).roundToInt()
                    if (x in 0..8 && y in 0..9) square(x, y) else null
                }
            // last move: a quiet frame where the piece left
            if (origin != null && last != null) {
                val half = gap * .38f
                val mark = progress.coerceIn(0f, 1f)
                drawRoundRect(
                    boardTeal.copy(alpha = .45f * mark),
                    point(origin) - Offset(half, half),
                    Size(half * 2, half * 2),
                    CornerRadius(gap * .07f),
                    style = Stroke(gap * .032f),
                )
            }
            // a general in check glows red
            if (checked != null) {
                val c = point(checked)
                val glow = checkPulse.value
                drawCircle(
                    Brush.radialGradient(
                        listOf(hintRed.copy(alpha = .62f * glow), hintRed.copy(alpha = 0f)),
                        c,
                        gap * .92f,
                    ),
                    gap * .92f,
                    c,
                )
                drawCircle(hintRed.copy(alpha = .8f * glow), gap * .5f, c, style = Stroke(gap * .05f))
            }
            val selectedPiece = selected?.let { state.pieceAt(it) }
            for (r in 0..9) for (c in 0..8) {
                val tile = ChessPosition(c, r)
                val pos = point(tile)
                val piece = state.pieceAt(tile)
                if (tile == last && fallen != null && progress < 1f) {
                    val gone = 1f - progress
                    drawChessMan(
                        pos,
                        radius * (.55f + .45f * gone),
                        pieceLabel(fallen),
                        fallen.side == ChessSide.RED,
                        paint,
                        serif,
                        alpha = gone,
                    )
                }
                if (piece != null) {
                    val arriving = tile == last && origin != null && progress < 1f
                    val paintedAt =
                        if (arriving) {
                            val start = point(origin!!)
                            start + (pos - start) * progress
                        } else pos
                    val raised =
                        when {
                            arriving -> sin(PI.toFloat() * progress)
                            tile == selected -> lift.value
                            else -> 0f
                        }
                    val dim = if (held != null && held.from == tile) .3f else 1f
                    drawChessMan(
                        paintedAt,
                        radius,
                        pieceLabel(piece),
                        piece.side == ChessSide.RED,
                        paint,
                        serif,
                        lift = raised,
                        alpha = dim,
                    )
                }
                if (tile == selected) {
                    drawCircle(boardTeal, gap * .475f * (1f + .08f * lift.value), pos, style = Stroke(gap * .07f))
                } else if (tile in shownTargets) {
                    if (piece == null) {
                        drawCircle(boardTeal.copy(alpha = .16f), gap * .21f, pos)
                        drawCircle(boardTeal, gap * .115f, pos)
                    } else {
                        drawCircle(hintRed.copy(alpha = .12f), gap * .46f, pos)
                        drawCircle(hintRed, gap * .47f, pos, style = Stroke(gap * .065f))
                    }
                }
                if (held != null && tile == fingerAt && tile in held.targets)
                    drawCircle(hintRed.copy(alpha = .9f), gap * .5f, pos, style = Stroke(gap * .05f))
            }
            // last move: corner brackets on the arrival square
            if (last != null && origin != null) {
                val c = point(last)
                val half = gap * .47f
                val length = gap * .2f
                val color = boardTeal.copy(alpha = progress.coerceIn(0f, 1f))
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    val corner = c + Offset(sx * half, sy * half)
                    drawLine(color, corner, corner + Offset(-sx * length, 0f), gap * .05f, StrokeCap.Round)
                    drawLine(color, corner, corner + Offset(0f, -sy * length), gap * .05f, StrokeCap.Round)
                }
            }
            // confirmation preview: a translucent copy of the piece at its destination
            if (preview != null && selectedPiece != null) {
                val c = point(preview)
                drawChessMan(
                    c,
                    radius,
                    pieceLabel(selectedPiece),
                    selectedPiece.side == ChessSide.RED,
                    paint,
                    serif,
                    alpha = .55f,
                )
                drawCircle(boardTeal.copy(alpha = .8f), gap * .475f, c, style = Stroke(gap * .04f))
            }
            if (held != null)
                drawChessMan(
                    held.at,
                    radius * 1.1f,
                    pieceLabel(held.piece),
                    held.piece.side == ChessSide.RED,
                    paint,
                    serif,
                    lift = 1f,
                )
            if (call != null && mover != null && callFx.value < 1f) {
                val elapsed = callFx.value * callMs
                if (fallen != null && last != null)
                    drawCaptureBurst(point(last), gap, radius, fallen, mover, elapsed, call == XiangqiCall.CAPTURE, motion, paint, serif)
                if (call != XiangqiCall.CAPTURE)
                    drawCallBanner(call, mover, edge + gap * 4.5f, gap, elapsed, callMs, motion, paint, serif)
            }
        }
    }
}

private fun ease(t: Float): Float = 1f - (1f - t.coerceIn(0f, 1f)).let { it * it * it }
private fun span(elapsed: Float, from: Float, length: Float): Float = ((elapsed - from) / length).coerceIn(0f, 1f)
private val sideInk = mapOf(ChessSide.RED to Color(0xFFA13E32), ChessSide.BLACK to Color(0xFF1F2522))

/**
 * A taken piece: once the capturing piece lands (about 220 ms), the taken one shatters outward with a
 * shock ring; on a plain capture a round 「吃」 seal in the capturing side's colour stamps the square.
 * Without motion only the seal fades in and out.
 */
private fun DrawScope.drawCaptureBurst(
    at: Offset, gap: Float, radius: Float, taken: ChessPiece, mover: ChessSide, elapsed: Float,
    seal: Boolean, motion: Boolean, paint: Paint, face: Typeface,
) {
    val rim = if (taken.side == ChessSide.RED) boardRed else darkStone
    if (motion) {
        val t = span(elapsed, 200f, 620f)
        if (t > 0f && t < 1f) {
            if (t < .3f) drawCircle(Color(0xFFFFF3D6).copy(alpha = .75f * (1f - t / .3f)), radius * (1.05f + .6f * t), at)
            drawCircle(rim.copy(alpha = .55f * (1f - t)), gap * (.45f + 1.15f * ease(t)), at, style = Stroke(gap * (.02f + .07f * (1f - t))))
            for (i in 0 until 8) {
                val angle = (i * 45f + 22.5f + (i * 37 % 17) - 8f) * PI.toFloat() / 180f
                val reach = gap * (.18f + (1.05f + (i % 3) * .18f) * ease(t))
                val c = at + Offset(cos(angle) * reach, sin(angle) * reach + gap * .9f * t * t)
                val turn = (if (i % 2 == 0) 1f else -1f) * t * 4.2f + angle
                val s = radius * (.42f + (i % 2) * .1f) * (1f - .35f * t)
                val shard = Path().apply {
                    moveTo(c.x + cos(turn) * s, c.y + sin(turn) * s)
                    lineTo(c.x + cos(turn + 2.3f) * s * .8f, c.y + sin(turn + 2.3f) * s * .8f)
                    lineTo(c.x + cos(turn + 3.9f) * s * .7f, c.y + sin(turn + 3.9f) * s * .7f)
                    close()
                }
                drawPath(shard, Color(0xFFF2DCAD).copy(alpha = 1f - t))
                drawPath(shard, rim.copy(alpha = .9f * (1f - t)), style = Stroke(gap * .025f))
            }
        }
    }
    if (!seal) return
    val s = span(elapsed, if (motion) 240f else 0f, 700f)
    if (s <= 0f || s >= 1f) return
    val alpha = (s / .12f).coerceAtMost(1f) * (1f - span(s, .7f, .3f))
    val grow = if (motion) 1f + .5f * (1f - ease(s / .25f)) else 1f
    val ink = sideInk.getValue(mover)
    val r = gap * .5f * grow
    val spot = at + Offset(gap * .42f, -gap * .42f)
    drawCircle(Color(0xFFFFF6E2).copy(alpha = .94f * alpha), r, spot)
    drawCircle(ink.copy(alpha = alpha), r, spot, style = Stroke(gap * .06f))
    boardText("吃", spot, r * 1.15f, ink.copy(alpha = alpha), paint, face)
}

/**
 * 将军 / 绝杀 / 困毙: a ribbon in the moving side's colour opens across the river, the words pop in,
 * and the board edge flashes red for a check or a mate. Without motion it simply fades in and out.
 */
private fun DrawScope.drawCallBanner(
    call: XiangqiCall, mover: ChessSide, centerY: Float, gap: Float, elapsed: Float, total: Int,
    motion: Boolean, paint: Paint, face: Typeface,
) {
    val t = span(elapsed, 120f, total - 120f)
    if (t <= 0f || t >= 1f) return
    val fade = 1f - span(t, .8f, .2f)
    val strong = call != XiangqiCall.CHECK
    if (motion && call != XiangqiCall.STALEMATE) {
        val flash = (1f - t / .45f).coerceIn(0f, 1f)
        if (flash > 0f) drawRect(
            Brush.radialGradient(
                0f to Color.Transparent, .62f to Color.Transparent, 1f to hintRed.copy(alpha = (if (strong) .5f else .36f) * flash),
                center = center, radius = size.maxDimension * .72f,
            ),
        )
    }
    val open = if (motion) ease(t / .14f) else 1f
    val half = gap * (if (strong) .82f else .7f)
    val width = size.width * open
    val band = sideInk.getValue(mover).copy(alpha = .92f * fade * (if (motion) 1f else (t / .1f).coerceAtMost(1f)))
    drawRect(band, Offset((size.width - width) / 2f, centerY - half), Size(width, half * 2f))
    val gold = Color(0xFFE8C77A).copy(alpha = fade * open)
    drawLine(gold, Offset((size.width - width) / 2f, centerY - half + gap * .08f), Offset((size.width + width) / 2f, centerY - half + gap * .08f), gap * .03f)
    drawLine(gold, Offset((size.width - width) / 2f, centerY + half - gap * .08f), Offset((size.width + width) / 2f, centerY + half - gap * .08f), gap * .03f)
    val pop = if (motion) 1f + .5f * (1f - ease(span(t, .06f, .16f))) else 1f
    val textAlpha = (if (motion) span(t, .06f, .08f) else (t / .1f).coerceAtMost(1f)) * fade
    val words = call.words.toList().joinToString("  ")
    val color = if (strong) Color(0xFFFFD98A) else Color(0xFFFFF4DE)
    boardText(words, Offset(size.width / 2f + gap * .03f, centerY + gap * .04f), gap * 1.02f * pop, Color.Black.copy(alpha = .35f * textAlpha), paint, face)
    boardText(words, Offset(size.width / 2f, centerY), gap * 1.02f * pop, color.copy(alpha = textAlpha), paint, face)
}

/**
 * A lacquered wooden disc: radial body, bevelled rim, engraved ring and a pressed character.
 * [lift] (0..1) raises the piece: slightly larger and a deeper, longer shadow.
 */
internal fun DrawScope.drawChessMan(
    pos: Offset,
    radius: Float,
    text: String,
    red: Boolean,
    paint: Paint,
    face: Typeface,
    lift: Float = 0f,
    alpha: Float = 1f,
) {
    val r = radius * (1f + .08f * lift)
    val ink = if (red) boardRed else darkStone
    val drop = r * (.10f + .20f * lift)
    val shade = Color(0xFF3B2A14)
    drawCircle(shade.copy(alpha = (.12f + .08f * lift) * alpha), r * 1.07f, pos + Offset(0f, drop * 1.2f))
    drawCircle(shade.copy(alpha = (.26f + .14f * lift) * alpha), r, pos + Offset(0f, drop))
    drawCircle(
        Brush.radialGradient(
            0f to Color(0xFFFFF5DB),
            .6f to Color(0xFFF2DCAD),
            1f to Color(0xFFD8B67A),
            center = pos - Offset(r * .30f, r * .36f),
            radius = r * 1.65f,
        ),
        r,
        pos,
        alpha = alpha,
    )
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFFFFFCEE), Color(0xFFB8935C), Color(0xFF8E6B3A)),
            pos - Offset(r, r),
            pos + Offset(r, r),
        ),
        r * .965f,
        pos,
        alpha = alpha,
        style = Stroke(r * .075f),
    )
    drawCircle(ink.copy(alpha = .9f * alpha), r * .80f, pos, style = Stroke(r * .06f))
    drawCircle(Color.White.copy(alpha = .55f * alpha), r * .745f, pos, style = Stroke(r * .025f))
    drawCircle(ink.copy(alpha = .35f * alpha), r * .87f, pos, style = Stroke(r * .02f))
    val size = r * 1.08f
    boardText(text, pos + Offset(r * .02f, r * .05f), size, Color.White.copy(alpha = .7f * alpha), paint, face)
    boardText(text, pos, size, ink.copy(alpha = alpha), paint, face)
}

/** A compact row of captured pieces (about 18dp each) that overlaps when it runs out of width. */
@Composable
internal fun CapturedPieces(pieces: List<ChessPiece>, modifier: Modifier = Modifier) {
    val paint = remember { boardTextPaint() }
    val face = remember { Typeface.create("serif", Typeface.BOLD) }
    val label =
        if (pieces.isEmpty()) "尚未吃子" else "已吃 " + pieces.joinToString("、") { pieceLabel(it) }
    Canvas(modifier.fillMaxWidth().height(18.dp).semantics { contentDescription = label }) {
        val n = pieces.size
        if (n == 0) return@Canvas
        val d = size.height
        val r = d / 2f * .9f
        val fit = if (n > 1) (size.width - d) / (n - 1) else 0f
        val step = minOf(d * 1.08f, fit).coerceAtLeast(d * .25f)
        pieces.forEachIndexed { i, piece ->
            drawChessMan(
                Offset(d / 2f + i * step, d / 2f - r * .05f),
                r,
                pieceLabel(piece),
                piece.side == ChessSide.RED,
                paint,
                face,
            )
        }
    }
}
