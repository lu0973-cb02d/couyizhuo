package com.kc.board.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.Suit

// Cards keep a cream face and ink/red pips in every theme so they read the same on any felt.
private val cardInk = Color(0xFF22262B)
private val cardRed = Color(0xFFC23A2E)
private val faceLight = Color(0xFFFFFDF7)
private val faceShade = Color(0xFFF3EBD8)
private val cardEdge = Color(0x4D403526)
private val cardGold = Color(0xFFE9B04A)
private val jokerColors =
    listOf(Color(0xFFD33A35), Color(0xFFE29A1D), Color(0xFF2B79C2), Color(0xFF2E9A57), Color(0xFF8A44B0))
private val serifBold: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)

private const val CARD_RATIO = 5f / 7f
private val SELECT_LIFT = 12.dp

private fun suitName(suit: Suit) =
    when (suit) {
        Suit.SPADE -> "黑桃"
        Suit.HEART -> "红桃"
        Suit.CLUB -> "梅花"
        Suit.DIAMOND -> "方块"
    }

internal fun cardDescription(card: Card?, faceUp: Boolean): String =
    if (card == null || !faceUp) "牌背" else card.suit?.let { "${suitName(it)} ${card.label}" } ?: card.label

/**
 * A playing card with a fixed 5:7 ratio. A null [card] or [faceUp] false shows the back.
 * [selected] lifts the card by 12dp (the parent should leave that much room above it).
 * [strip] draws only a large rank and suit hugging the left edge, for hands whose cards overlap so much that
 * just a narrow left strip of each one shows.
 */
@Composable
internal fun PlayingCard(
    card: Card?,
    modifier: Modifier = Modifier,
    faceUp: Boolean = true,
    width: Dp = 56.dp,
    selected: Boolean = false,
    dimmed: Boolean = false,
    highlight: Color? = null,
    strip: Boolean = false,
) {
    val motion = LocalMotion.current
    val lift by animateDpAsState(
        if (selected) SELECT_LIFT else 0.dp,
        if (motion) tween(120) else snap(),
        label = "牌上移",
    )
    val shape = RoundedCornerShape(width * .11f)
    val paint = remember { boardTextPaint() }
    val jade = KBoardColors.jade
    val backBase = remember(jade) { lerp(Color(0xFF0F2A2D), jade, .2f) }
    val simple = width < 40.dp || strip
    val description = cardDescription(card, faceUp) + if (selected) "，已选中" else ""
    Canvas(
        modifier
            .width(width)
            .aspectRatio(CARD_RATIO)
            .offset { IntOffset(0, -lift.roundToPx()) }
            .alpha(if (dimmed) .5f else 1f)
            .shadow(
                if (selected) 6.dp else 2.dp,
                shape,
                clip = false,
                ambientColor = Color(0x59000000),
                spotColor = Color(0x59000000),
            )
            .semantics { contentDescription = description }
    ) {
        val r = size.width * .11f
        if (highlight != null) drawCardGlow(highlight, r)
        if (card != null && faceUp) drawCardFace(card, paint, simple, strip) else drawCardBack(backBase)
        val inset = .5.dp.toPx()
        drawRoundRect(
            cardEdge,
            Offset(inset, inset),
            Size(size.width - inset * 2, size.height - inset * 2),
            CornerRadius(r),
            style = Stroke(1.dp.toPx()),
        )
        if (selected) {
            val i = 1.dp.toPx()
            drawRoundRect(
                cardGold,
                Offset(i, i),
                Size(size.width - i * 2, size.height - i * 2),
                CornerRadius(r),
                style = Stroke(2.dp.toPx()),
            )
        }
    }
}

/** Flips around the Y axis in 280ms, swapping faces at the edge-on midpoint. Snaps when motion is off. */
@Composable
internal fun FlippableCard(
    card: Card?,
    faceUp: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 56.dp,
    selected: Boolean = false,
    dimmed: Boolean = false,
    highlight: Color? = null,
) {
    val motion = LocalMotion.current
    val flip = remember { Animatable(if (faceUp) 1f else 0f) }
    LaunchedEffect(faceUp, motion) {
        val target = if (faceUp) 1f else 0f
        if (motion) flip.animateTo(target, tween(280, easing = FastOutSlowInEasing)) else flip.snapTo(target)
    }
    val showFace by remember { derivedStateOf { flip.value >= .5f } }
    Box(
        modifier.graphicsLayer {
            val v = flip.value
            rotationY = if (v < .5f) v * 180f else (v - 1f) * 180f
            cameraDistance = 14f * density
        }
    ) {
        PlayingCard(card, faceUp = showFace, width = width, selected = selected, dimmed = dimmed, highlight = highlight)
    }
}

/**
 * Cards in a horizontal row. [overlap] is the fraction of each card covered by the next one; the
 * overlap grows automatically so the row never exceeds the parent's width. Null entries are drawn
 * face down (handy for a dealer's hole card). Cards added later slide in from above.
 */
@Composable
internal fun CardRow(
    cards: List<Card?>,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 56.dp,
    overlap: Float = .45f,
    faceUp: Boolean = true,
    selectedIndices: Set<Int> = emptySet(),
    onCardClick: ((Int) -> Unit)? = null,
    dealAnimation: Boolean = true,
    /** Narrow-strip faces (see [PlayingCard]); the hand also wraps to two rows when one row would show less than [wrapBelow] per card. */
    strip: Boolean = false,
    wrapBelow: Dp = 0.dp,
) {
    val motion = LocalMotion.current
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { settled = true }
    val cardHeight = cardWidth / CARD_RATIO
    BoxWithConstraints(modifier) {
        val n = cards.size
        if (n == 0) {
            Spacer(Modifier.height(cardHeight + SELECT_LIFT))
            return@BoxWithConstraints
        }
        val wanted = cardWidth * (1f - overlap.coerceIn(0f, .9f))
        val oneRowStep = if (n > 1) ((maxWidth - cardWidth) / (n - 1)).coerceAtLeast(2.dp) else 0.dp
        // A long hand on a narrow screen is stacked in two rows rather than squeezed until the ranks vanish.
        val wrap = n > 1 && wrapBelow > 0.dp && oneRowStep < wrapBelow
        val perRow = if (wrap) (n + 1) / 2 else n
        val step =
            if (perRow > 1) minOf(wanted, ((maxWidth - cardWidth) / (perRow - 1)).coerceAtLeast(2.dp)) else 0.dp
        val rowDrop = if (wrap) cardHeight * .56f else 0.dp
        Box(Modifier.width(cardWidth + step * (perRow - 1)).height(cardHeight + SELECT_LIFT + rowDrop)) {
            cards.forEachIndexed { i, card ->
                key(i) {
                    val row = if (wrap) i / perRow else 0
                    DealIn(
                        animate = dealAnimation && motion && settled,
                        tilt = if (i % 2 == 0) -9f else 9f,
                        modifier =
                            Modifier.offset(x = step * (i - row * perRow), y = SELECT_LIFT + rowDrop * row).cardTap(i, onCardClick),
                    ) {
                        PlayingCard(card, faceUp = faceUp, width = cardWidth, selected = i in selectedIndices, strip = strip)
                    }
                }
            }
        }
    }
}

/**
 * A hand fanned out along a shallow arc, sized for 17-20 cards. Tapping a card calls
 * [onCardClick]; [selectedIndices] lift cards so several can be picked at once.
 */
@Composable
internal fun CardFan(
    cards: List<Card>,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 56.dp,
    faceUp: Boolean = true,
    selectedIndices: Set<Int> = emptySet(),
    onCardClick: ((Int) -> Unit)? = null,
    spreadDegrees: Float = 44f,
) {
    val cardHeight = cardWidth / CARD_RATIO
    val depth = cardWidth * .22f
    BoxWithConstraints(modifier) {
        val n = cards.size
        val height = cardHeight + SELECT_LIFT + depth + cardWidth * .1f
        if (n == 0) {
            Spacer(Modifier.height(height))
            return@BoxWithConstraints
        }
        val bound = if (constraints.hasBoundedWidth) maxWidth else cardWidth * (n * .55f + 1f)
        val room = (bound - cardWidth * 1.24f) / (n - 1).coerceAtLeast(1)
        val step = if (n > 1) minOf(cardWidth * .55f, room.coerceAtLeast(2.dp)) else 0.dp
        val total = cardWidth + step * (n - 1)
        val spread = minOf(spreadDegrees, (n - 1) * 3.2f)
        val left = (bound - total) / 2
        Box(Modifier.width(bound).height(height)) {
            cards.forEachIndexed { i, card ->
                key(i) {
                    val t = if (n > 1) i / (n - 1f) else .5f
                    val edge = 2f * t - 1f
                    Box(
                        Modifier.offset(x = left + step * i, y = SELECT_LIFT + depth * (edge * edge))
                            .graphicsLayer {
                                rotationZ = (t - .5f) * spread
                                transformOrigin = TransformOrigin(.5f, 1f)
                            }
                            .cardTap(i, onCardClick)
                    ) {
                        PlayingCard(card, faceUp = faceUp, width = cardWidth, selected = i in selectedIndices)
                    }
                }
            }
        }
    }
}

private fun Modifier.cardTap(index: Int, onClick: ((Int) -> Unit)?): Modifier =
    if (onClick == null) this
    else clickable(interactionSource = null, indication = null, role = Role.Button) { onClick(index) }

/** Slides a card in from above with a slight tilt the first time it is composed. */
@Composable
private fun DealIn(animate: Boolean, tilt: Float, modifier: Modifier, content: @Composable () -> Unit) {
    val progress = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) progress.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
    }
    Box(
        modifier.graphicsLayer {
            val p = progress.value
            translationY = -(1f - p) * 90.dp.toPx()
            rotationZ = (1f - p) * tilt
            alpha = .2f + .8f * p
        }
    ) {
        content()
    }
}

// ---------------------------------------------------------------- drawing

/** Soft outer halo plus a solid ring, drawn outside the card bounds. */
private fun DrawScope.drawCardGlow(color: Color, radius: Float) {
    val step = 2.dp.toPx()
    for (i in 3 downTo 1) {
        val grow = step * i
        drawRoundRect(
            color.copy(alpha = .16f + .08f * (4 - i)),
            Offset(-grow, -grow),
            Size(size.width + grow * 2, size.height + grow * 2),
            CornerRadius(radius + grow),
            style = Stroke(step),
        )
    }
    val ring = 1.5.dp.toPx()
    drawRoundRect(
        color,
        Offset(-ring, -ring),
        Size(size.width + ring * 2, size.height + ring * 2),
        CornerRadius(radius + ring),
        style = Stroke(2.dp.toPx()),
    )
}

private fun DrawScope.drawCardBack(base: Color) {
    val w = size.width
    val h = size.height
    val r = w * .11f
    drawRoundRect(Brush.linearGradient(listOf(faceLight, faceShade), Offset.Zero, Offset(w, h)), cornerRadius = CornerRadius(r))
    val m = w * .07f
    val inner = Rect(m, m, w - m, h - m)
    val innerR = CornerRadius(r * .6f)
    drawRoundRect(base, inner.topLeft, inner.size, innerR)
    clipPath(Path().apply { addRoundRect(RoundRect(inner, innerR)) }) {
        // diamond lattice
        val gap = w * .17f
        val line = maxOf(1f, w * .014f)
        val lattice = faceLight.copy(alpha = .2f)
        var x = -h
        while (x < w) {
            drawLine(lattice, Offset(x, 0f), Offset(x + h, h), line)
            drawLine(lattice, Offset(x + h, 0f), Offset(x, h), line)
            x += gap
        }
        drawRect(Brush.linearGradient(listOf(Color(0x14FFFFFF), Color(0x26000000)), Offset.Zero, Offset(w, h)))
        // center medallion
        val c = Offset(w / 2, h / 2)
        val medal = Path().apply {
            moveTo(c.x, c.y - w * .3f)
            lineTo(c.x + w * .22f, c.y)
            lineTo(c.x, c.y + w * .3f)
            lineTo(c.x - w * .22f, c.y)
            close()
        }
        drawPath(medal, base)
        drawPath(medal, faceLight.copy(alpha = .75f), style = Stroke(line * 1.4f))
        drawCircle(faceLight.copy(alpha = .8f), w * .07f, c)
    }
    drawRoundRect(
        faceLight.copy(alpha = .6f),
        Offset(m + w * .04f, m + w * .04f),
        Size(w - (m + w * .04f) * 2, h - (m + w * .04f) * 2),
        CornerRadius(r * .4f),
        style = Stroke(maxOf(1f, w * .012f)),
    )
}

private fun DrawScope.drawCardFace(card: Card, paint: Paint, simple: Boolean, strip: Boolean) {
    val w = size.width
    val h = size.height
    val r = w * .11f
    drawRoundRect(Brush.linearGradient(listOf(faceLight, faceShade), Offset.Zero, Offset(w, h)), cornerRadius = CornerRadius(r))
    drawRoundRect(
        Color.White.copy(alpha = .55f),
        Offset(w * .025f, w * .025f),
        Size(w * .95f, h - w * .05f),
        CornerRadius(r * .85f),
        style = Stroke(1f),
    )
    val suit = card.suit
    if (suit == null) drawJoker(card.rank == Card.BIG_JOKER, paint, simple, strip)
    else drawSuited(card, suit, paint, simple, strip)
}

private fun DrawScope.drawJoker(big: Boolean, paint: Paint, simple: Boolean, strip: Boolean) {
    val w = size.width
    val h = size.height
    if (simple) {
        // Spelled out top to bottom so it still reads in a narrow strip: 小王 in black, 大王 in red.
        val color = if (big) cardRed else cardInk
        val x = if (strip) w * .26f else w * .5f
        // In a strip only the top ~45% shows, so both characters must fit there without touching.
        val glyph = if (strip) w * .32f else w * .5f
        val top = if (strip) .14f else .23f
        val bottom = if (strip) .37f else .77f
        boardText(if (big) "大" else "小", Offset(x, h * top), glyph, color, paint, serifBold)
        boardText("王", Offset(x, h * bottom), glyph, color, paint, serifBold)
        return
    }
    "JOKER".forEachIndexed { i, ch ->
        val color = if (big) jokerColors[i % jokerColors.size] else cardInk
        boardText(ch.toString(), Offset(w / 2, h * (.21f + i * .115f)), w * .2f, color, paint, serifBold)
    }
    val accent = if (big) jokerColors[1] else cardInk
    drawStar(Offset(w / 2, h * .82f), w * .3f, accent)
    drawStar(Offset(w * .17f, h * .1f), w * .16f, accent)
    rotate(180f, Offset(w / 2, h / 2)) { drawStar(Offset(w * .17f, h * .1f), w * .16f, accent) }
}

/** Four-pointed star used by the jokers. */
private fun DrawScope.drawStar(c: Offset, s: Float, color: Color) {
    val outer = s * .5f
    val inner = s * .17f
    val path = Path()
    for (i in 0 until 8) {
        val radius = if (i % 2 == 0) outer else inner
        val a = Math.PI / 4 * i - Math.PI / 2
        val x = c.x + (radius * kotlin.math.cos(a)).toFloat()
        val y = c.y + (radius * kotlin.math.sin(a)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path, color)
}

private fun DrawScope.drawSuited(card: Card, suit: Suit, paint: Paint, simple: Boolean, strip: Boolean) {
    val w = size.width
    val h = size.height
    val color = if (suit.red) cardRed else cardInk
    val label = card.label
    if (strip) {
        // Big rank over a big suit, kept inside the left 46% so the next card never hides any of it.
        val two = label.length > 1
        boardText(label, Offset(w * if (two) .26f else .24f, h * .16f), w * if (two) .4f else .5f, color, paint, serifBold)
        drawSuit(suit, Offset(w * .25f, h * .4f), w * .38f, color)
        return
    }
    if (simple) {
        // Small cards: one corner index and one center suit.
        boardText(label, Offset(w * .3f, h * .2f), w * if (label.length > 1) .42f else .52f, color, paint, serifBold)
        drawSuit(suit, Offset(w * .5f, h * .66f), w * .5f, color)
        return
    }
    drawCorner(label, suit, color, paint)
    rotate(180f, Offset(w / 2, h / 2)) { drawCorner(label, suit, color, paint) }
    when (card.rank) {
        14 -> drawSuit(suit, Offset(w / 2, h / 2), w * .58f, color)
        in 11..13 -> drawCourt(label, suit, color, paint)
        else -> drawPips(card.rank, suit, color)
    }
}

private fun DrawScope.drawCorner(label: String, suit: Suit, color: Color, paint: Paint) {
    val w = size.width
    val h = size.height
    val y = h * .105f
    // One size up from the original so the index reads at a glance in a hand.
    boardText(label, Offset(w * .19f, y), w * if (label.length > 1) .26f else .33f, color, paint, serifBold)
    drawSuit(suit, Offset(w * .19f, y + w * .25f), w * .18f, color)
}

/** J/Q/K: a double frame with a big letter and a suit, mirrored top and bottom. No portraits. */
private fun DrawScope.drawCourt(label: String, suit: Suit, color: Color, paint: Paint) {
    val w = size.width
    val h = size.height
    val left = w * .24f
    val top = h * .13f
    val frame = Size(w * .52f, h * .74f)
    drawRoundRect(color.copy(alpha = .06f), Offset(left, top), frame, CornerRadius(w * .05f))
    drawRoundRect(color.copy(alpha = .55f), Offset(left, top), frame, CornerRadius(w * .05f), style = Stroke(w * .016f))
    val gap = w * .03f
    drawRoundRect(
        color.copy(alpha = .28f),
        Offset(left + gap, top + gap),
        Size(frame.width - gap * 2, frame.height - gap * 2),
        CornerRadius(w * .035f),
        style = Stroke(w * .008f),
    )
    drawLine(color.copy(alpha = .25f), Offset(left + w * .05f, h / 2), Offset(left + frame.width - w * .05f, h / 2), w * .008f)
    for (half in 0..1) {
        rotate(if (half == 0) 0f else 180f, Offset(w / 2, h / 2)) {
            boardText(label, Offset(w / 2, h * .285f), w * .32f, color, paint, serifBold)
            drawSuit(suit, Offset(w / 2, h * .43f), w * .2f, color)
        }
    }
}

private fun sides(vararg rows: Float): List<Pair<Int, Float>> = rows.flatMap { listOf(-1 to it, 1 to it) }

/** (column -1/0/1, row 0..1) positions of the traditional pip layouts. */
private val pipLayouts: Map<Int, List<Pair<Int, Float>>> =
    mapOf(
        2 to listOf(0 to 0f, 0 to 1f),
        3 to listOf(0 to 0f, 0 to .5f, 0 to 1f),
        4 to sides(0f, 1f),
        5 to sides(0f, 1f) + (0 to .5f),
        6 to sides(0f, .5f, 1f),
        7 to sides(0f, .5f, 1f) + (0 to .25f),
        8 to sides(0f, .5f, 1f) + listOf(0 to .25f, 0 to .75f),
        9 to sides(0f, 1f / 3, 2f / 3, 1f) + (0 to .5f),
        10 to sides(0f, 1f / 3, 2f / 3, 1f) + listOf(0 to 1f / 6, 0 to 5f / 6),
    )

private fun DrawScope.drawPips(rank: Int, suit: Suit, color: Color) {
    val w = size.width
    val h = size.height
    for ((col, row) in pipLayouts[rank].orEmpty()) {
        val c = Offset(w * (.5f + col * .2f), h * (.24f + .52f * row))
        // lower half of the card is printed upside down
        if (row > .5f) rotate(180f, c) { drawSuit(suit, c, w * .2f, color) } else drawSuit(suit, c, w * .2f, color)
    }
}

/** Draws a suit symbol centered at [c] inside a square of side [s]; no font glyphs, so no emoji surprises. */
internal fun DrawScope.drawSuit(suit: Suit, c: Offset, s: Float, color: Color) {
    val path = Path()
    fun mv(x: Float, y: Float) = path.moveTo(c.x + x * s, c.y + y * s)
    fun ln(x: Float, y: Float) = path.lineTo(c.x + x * s, c.y + y * s)
    fun cb(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        path.cubicTo(c.x + x1 * s, c.y + y1 * s, c.x + x2 * s, c.y + y2 * s, c.x + x3 * s, c.y + y3 * s)
    when (suit) {
        Suit.DIAMOND -> {
            mv(0f, -.55f); ln(.38f, 0f); ln(0f, .55f); ln(-.38f, 0f); path.close()
        }
        Suit.HEART -> {
            mv(0f, .52f)
            cb(-.2f, .3f, -.58f, 0f, -.58f, -.2f)
            cb(-.58f, -.5f, -.12f, -.55f, 0f, -.2f)
            cb(.12f, -.55f, .58f, -.5f, .58f, -.2f)
            cb(.58f, 0f, .2f, .3f, 0f, .52f)
            path.close()
        }
        Suit.SPADE -> {
            mv(0f, -.52f)
            cb(-.2f, -.3f, -.58f, 0f, -.58f, .2f)
            cb(-.58f, .5f, -.12f, .55f, 0f, .2f)
            cb(.12f, .55f, .58f, .5f, .58f, .2f)
            cb(.58f, 0f, .2f, -.3f, 0f, -.52f)
            path.close()
            mv(0f, .1f); ln(-.2f, .52f); ln(.2f, .52f); path.close()
        }
        Suit.CLUB -> {
            drawCircle(color, .25f * s, Offset(c.x, c.y - .26f * s))
            drawCircle(color, .25f * s, Offset(c.x - .27f * s, c.y + .1f * s))
            drawCircle(color, .25f * s, Offset(c.x + .27f * s, c.y + .1f * s))
            drawCircle(color, .2f * s, c)
            mv(0f, .05f); ln(-.19f, .53f); ln(.19f, .53f); path.close()
        }
    }
    drawPath(path, color)
}
