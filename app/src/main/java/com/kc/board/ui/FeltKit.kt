package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.score.ScoreKind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isFinite
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset

/** Colours and small pieces shared by the card tables drawn on felt. */
internal object FeltInk {
    val Ink = Color(0xFFF3ECDA)
    val Muted = Color(0xFFCBDCD0)
    val Gold = Color(0xFFE9C47E)
    val Win = Color(0xFF9FE0B6)
    val Lose = Color(0xFFFFA897)
}

internal fun signedPoints(v: Int) = if (v > 0) "+$v" else v.toString()

/** Colour of a signed result on the felt: green for a win, red for a loss, plain ink for even. */
internal fun netColor(net: Int): Color = when { net > 0 -> FeltInk.Win; net < 0 -> FeltInk.Lose; else -> FeltInk.Ink }

/** "本手 +30" / "本手 -20" / "本手 ±0": the viewer's own result of the hand just settled. */
internal fun handResultText(net: Int) = if (net == 0) "本手 ±0" else "本手 ${signedPoints(net)}"

/** Note the host writes into the score book when it refills a computer seat that ran out of chips. */
internal const val TOP_UP_NOTE = "电脑补充筹码"

/**
 * Seats refilled by the host after the most recent hand: the score book holds a computer top-up adjustment
 * after its newest result line. The table shows them a neutral "已补码" tag so a big loss next to an
 * unchanged balance does not look like a miscalculation.
 */
internal fun ScoreBook.toppedUpSeats(): Set<Int> {
    val out = mutableSetOf<Int>()
    for (entry in entries.asReversed()) {
        if (entry.kind == ScoreKind.RESULT) return out
        if (entry.kind == ScoreKind.ADJUST && entry.note == TOP_UP_NOTE)
            entry.deltas.forEachIndexed { seat, d -> if (d > 0) out += seat }
    }
    return emptySet()
}

/** A small rounded label on the felt: totals, hand names, statuses. */
@Composable
internal fun FeltTag(
    text: String, modifier: Modifier = Modifier, gold: Boolean = false, bad: Boolean = false, small: Boolean = false,
    /** A hand that lost or was folded: quiet, so gold stays for roles and winners. */
    muted: Boolean = false,
    /** "It is your move": a gold outline with gold text, deliberately not the solid gold of a role or a winner. */
    turn: Boolean = false,
) {
    Text(
        text, fontSize = if (small) 10.sp else 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false,
        color = when { turn -> FeltInk.Gold; gold -> Color(0xFF2B2410); bad -> Color(0xFF3A1410); muted -> FeltInk.Muted; else -> FeltInk.Ink },
        modifier = modifier.clip(RoundedCornerShape(8.dp))
            .background(when { turn -> Color.Transparent; gold -> FeltInk.Gold; bad -> FeltInk.Lose; muted -> Color.Black.copy(alpha = .18f); else -> Color.Black.copy(alpha = .32f) })
            // A dark tag on a dark seat card needs an edge to read as a tag at all.
            .border(1.dp, when { turn -> FeltInk.Gold; gold || bad -> Color.Transparent; else -> Color.White.copy(alpha = .16f) }, RoundedCornerShape(8.dp))
            .padding(horizontal = if (small) 5.dp else 7.dp, vertical = if (small) 1.dp else 2.dp),
    )
}

/**
 * Rounded translucent panel for one seat on the felt. Two different golds on purpose: a thin gold outline while
 * that seat must act (see [FeltMySeat] for the "轮到你" tag that goes with it), and a 2dp frame on a warm gold
 * wash for the seats that won the hand just settled.
 */
@Composable
internal fun FeltSeatFrame(
    active: Boolean, modifier: Modifier = Modifier, corner: Dp = 12.dp, mine: Boolean = false, winner: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(corner))
            .background(if (winner) FeltInk.Gold.copy(alpha = .16f) else Color.Black.copy(alpha = if (mine) .24f else .2f))
            .border(
                if (winner) 2.dp else 1.dp,
                when { winner -> FeltInk.Gold; active -> FeltInk.Gold.copy(alpha = .85f); else -> Color.White.copy(alpha = .08f) },
                RoundedCornerShape(corner),
            )
            .padding(horizontal = if (mine) 10.dp else 7.dp, vertical = if (mine) 8.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        content = content,
    )
}

/** Name on the left, a gold figure on the right. */
@Composable
internal fun FeltSeatHeader(
    name: String, figure: String, big: Boolean = false, out: Boolean = false, extra: (@Composable RowScope.() -> Unit)? = null,
) {
    // A seat out of the hand fades back so the players still in it stand out.
    val fade = if (out) OUT_FADE else 1f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), color = FeltInk.Ink.copy(alpha = fade), fontSize = if (big) 15.sp else 11.5.sp, fontWeight = if (big) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        extra?.invoke(this)
        Text(figure, color = FeltInk.Gold.copy(alpha = .92f * fade), fontSize = if (big) 17.sp else 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
    AiSaid(name)
}

/**
 * Secondary button used under the main actions of card tables (the solid gold [PrimaryAction] is the only
 * filled gold on a table). [selected] is an amber outline, [danger] a red one for the choice that gives a hand up.
 */
@Composable
internal fun TableChoice(
    label: String, hint: String?, enabled: Boolean, modifier: Modifier = Modifier, selected: Boolean = false,
    danger: Boolean = false, onClick: () -> Unit,
) {
    val p = KBoardColors
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.heightIn(min = TOUCH_MIN).clip(shape)
            .background(when { selected -> p.amber.copy(alpha = .16f); enabled -> p.panel; else -> p.surface })
            .then(when {
                selected -> Modifier.border(2.dp, p.amber, shape)
                danger && enabled -> Modifier.border(1.5.dp, FeltInk.Lose, shape)
                else -> Modifier
            })
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val ink = when { !enabled -> p.mutedInk.copy(alpha = .5f); danger -> FeltInk.Lose; else -> p.ink }
        Text(label, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
        if (!hint.isNullOrEmpty()) Text(hint, color = if (danger && enabled) FeltInk.Lose.copy(alpha = .85f) else p.mutedInk.copy(alpha = if (enabled) 1f else .5f), fontSize = 10.5.sp, maxLines = 1)
    }
}

/** Smallest height or width of anything pressable on a table. */
internal val TOUCH_MIN = 48.dp

/** Small control with a small look but a hit area of at least [TOUCH_MIN] square. */
internal fun Modifier.touchTarget(): Modifier = minimumInteractiveComponentSize()

/**
 * The viewer's own seat, the same on every table: name and role tags on the first line (with a "轮到你" tag while it
 * is their move), the balance or points on the second (with the hand's result at the right once settled), then the
 * hand in [content]. [turn] draws a thin gold outline; only a [winner] gets the heavy gold frame.
 */
@Composable
internal fun FeltMySeat(
    name: String, figureLabel: String, figure: String, modifier: Modifier = Modifier,
    turn: Boolean = false, turnLabel: String = "轮到你", winner: Boolean = false,
    chips: Boolean = true,
    tags: (@Composable RowScope.() -> Unit)? = null,
    /** The hand's signed result, shown at the right of the balance line once settled. */
    net: Int? = null, resultText: String? = null,
    /** A crowded table: the balance joins the name line so the seats above keep their room. */
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    FeltSeatFrame(turn, modifier.fillMaxWidth(), corner = 16.dp, mine = true, winner = winner) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // Compact: the spacer alone takes the slack so the balance sits at the right edge.
            Text(name, if (compact) Modifier.widthIn(max = 140.dp) else Modifier.weight(1f, fill = false), color = FeltInk.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            tags?.invoke(this)
            if (turn) FeltTag(turnLabel, turn = true)
            if (compact) {
                Spacer(Modifier.weight(1f))
                Text(figure, color = FeltInk.Gold, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                if (resultText != null)
                    Text(resultText, color = netColor(net ?: 0), fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
            }
        }
        if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
            if (chips) { Chip(100, 16.dp, decorative = true, plain = true); Spacer(Modifier.width(5.dp)) }
            Text(figureLabel, color = FeltInk.Muted, fontSize = 12.sp)
            Spacer(Modifier.width(4.dp))
            Text(figure, color = FeltInk.Gold, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (resultText != null)
                Text(resultText, color = netColor(net ?: 0), fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
        }
        content()
    }
}

/**
 * What every table shows under the felt once a hand is over: a one-line conclusion, the one solid gold
 * "下一手" button (its small line says the base stake or blinds), and the score sheet as a quiet second choice.
 * [seated] is false for spectators and seats without chips, which get the conclusion only. When this seat already
 * pressed "下一手" the button turns into a resting "已准备".
 */
@Composable
internal fun SettleBar(
    conclusion: String, detail: String, nextHint: String, seated: Boolean, canNext: Boolean,
    onNext: () -> Unit, onScores: (() -> Unit)?, modifier: Modifier = Modifier,
) {
    TurnLine(conclusion, detail, modifier.padding(top = 8.dp))
    if (seated)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryAction(if (canNext) "下一手" else "已准备", if (canNext) nextHint else "等待其他玩家", canNext, Modifier.weight(1f), onClick = onNext)
            if (onScores != null) TableChoice("计分", null, true, Modifier.width(72.dp).height(56.dp), onClick = onScores)
        }
}

/** Opacity of the name and chips of a seat that is out of the hand. */
internal const val OUT_FADE = .55f

/**
 * Cards of a hand that is out of play (folded or beaten) but turned up for the table: drained of colour and
 * a little darker, yet opaque enough that the ranks and suits stay easy to read.
 */
internal fun Modifier.outOfPlay(out: Boolean): Modifier = if (!out) this else drawWithContent {
    drawIntoCanvas { canvas ->
        val paint = Paint().apply {
            colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(.2f) })
            alpha = .82f
        }
        canvas.saveLayer(Rect(Offset.Zero, size), paint)
        drawContent()
        canvas.restore()
    }
}

/**
 * [columns] equal-width cells in a row, all as tall as the tallest one, so seat cards line up even when one of
 * them shows cards and another only a status. Cells past [count] stay empty.
 */
@Composable
internal fun EqualHeightRow(
    columns: Int, count: Int, spacing: Dp, modifier: Modifier = Modifier,
    /** A short last row sits in the middle instead of against the left edge. */
    centered: Boolean = false,
    cell: @Composable (index: Int, modifier: Modifier) -> Unit,
) {
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val gap = spacing.roundToPx()
        val cellWidth = ((constraints.maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val loose = Constraints(minWidth = cellWidth, maxWidth = cellWidth)
        val height = (0 until count).maxOfOrNull { i ->
            subcompose("measure$i") { cell(i, Modifier) }.maxOfOrNull { it.measure(loose).height } ?: 0
        } ?: 0
        // A minimum rather than an exact height: a cell is stretched to match its neighbours but never cut if it
        // turns out taller than it measured (a status line wrapping, a tag appearing).
        val atLeast = Constraints(minWidth = cellWidth, maxWidth = cellWidth, minHeight = height)
        val placeables = (0 until count).map { i -> subcompose("place$i") { cell(i, Modifier) }.map { it.measure(atLeast) } }
        val rowHeight = placeables.maxOfOrNull { parts -> parts.maxOfOrNull { it.height } ?: 0 } ?: 0
        val shift = if (centered) (columns - count) * (cellWidth + gap) / 2 else 0
        layout(constraints.maxWidth, rowHeight) {
            placeables.forEachIndexed { i, parts -> parts.forEach { it.place(shift + i * (cellWidth + gap), 0) } }
        }
    }
}

/** The engine's wording of a betting action, shortened for a seat label: "跟注 20" -> "跟 20", "加注到 60" -> "加到 60", "全下 300" -> "全下". */
internal fun shortBetAction(raw: String): String = when {
    raw.startsWith("跟注 ") -> "跟 " + raw.removePrefix("跟注 ")
    raw.startsWith("加注到 ") -> "加到 " + raw.removePrefix("加注到 ")
    raw.startsWith("全下") -> "全下"
    else -> raw
}

/**
 * What a seat has put in and what it just did, as one eye-catching label: a chip with the amount on a coloured
 * pill, and the latest action as a tag beside it (wrapping under the pill on a narrow seat). A new action or amount
 * lights both up in gold for a moment so the table's last move is easy to spot. [amount] 0 leaves out the pill.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun FeltBetBadge(amount: Int, action: String?, modifier: Modifier = Modifier, large: Boolean = false, amountLabel: String = "本轮已下") {
    var hot by remember { mutableStateOf(false) }
    var seen by remember { mutableStateOf(false) }
    // The first draw is not a "new" move: only a change while the table is on screen flashes.
    LaunchedEffect(amount, action) {
        if (!seen) { seen = true; return@LaunchedEffect }
        hot = true
        delay(1800)
        hot = false
    }
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (amount > 0) {
            Row(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (hot) FeltInk.Gold else Color(0xFF14110A).copy(alpha = .72f))
                    .border(1.5.dp, FeltInk.Gold, RoundedCornerShape(10.dp))
                    .padding(start = 3.dp, end = if (large) 8.dp else 6.dp, top = 1.dp, bottom = 1.dp)
                    .clearAndSetSemantics { contentDescription = "$amountLabel $amount" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Chip(100, if (large) 20.dp else 16.dp, decorative = true, plain = true)
                Text("$amount", color = if (hot) Color(0xFF2B2410) else FeltInk.Gold, fontSize = if (large) 16.sp else 13.sp,
                    fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
            }
        }
        if (action != null) FeltTag(shortBetAction(action), gold = hot, small = !large)
    }
}

/**
 * The felt drawn at a "design" size that suits the table and scaled up to fill the space it is given, so a tablet
 * shows bigger cards, seats and type instead of empty cloth. Below the reference size nothing changes (phones keep
 * their layout); above it the felt grows until either side fills, up to 1.9×. [content] gets the modifier to put on
 * the felt. Drawing stays sharp: the scale is applied to the felt's drawing, not to a bitmap of it.
 */
@Composable
internal fun ScaledFelt(modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    BoxWithConstraints(modifier) {
        val landscape = maxWidth >= maxHeight * 1.15f
        val refW = if (landscape) 620.dp else 360.dp
        val refH = if (landscape) 430.dp else 540.dp
        val zoom = minOf(maxWidth / refW, maxHeight / refH).coerceIn(1f, 1.9f)
        if (zoom == 1f || !maxWidth.isFinite || !maxHeight.isFinite) { content(Modifier.fillMaxSize()); return@BoxWithConstraints }
        val designW = maxWidth / zoom
        val designH = maxHeight / zoom
        content(
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints.fixed(designW.roundToPx(), designH.roundToPx()))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.placeWithLayer(0, 0) {
                        scaleX = zoom; scaleY = zoom
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                    }
                }
            },
        )
    }
}

// ---------------------------------------------------------------- chips flying into the pot

/**
 * Chips in flight on one felt. A seat that puts more in ([chipSource]) sends a chip across the cloth to the pot
 * ([potTarget]); [ChipFlightLayer] draws them over the felt. Positions are taken in the layer's own coordinates, so a
 * felt scaled by [ScaledFelt] flies along the right path.
 */
internal class ChipFlights {
    class Flight(val id: Long, val from: Offset, val to: Offset, val delayMs: Long = 0)

    internal var root: LayoutCoordinates? = null
    internal var pot: LayoutCoordinates? = null
    internal val flights = mutableStateListOf<Flight>()
    /** What each seat had in last time it was seen; a rise is a new bet. */
    internal val stakes = HashMap<Int, Int>()
    /** Per seat, the hand last seen and whether it was settled then; see [chipPayout]. */
    internal val payouts = HashMap<Int, Pair<Int, Boolean>>()
    private var next = 0L

    /** A chip from [from] to the pot, or from the pot to [from] when [toSeat]. */
    fun launch(from: LayoutCoordinates, toSeat: Boolean = false, delayMs: Long = 0) {
        val r = root ?: return
        val p = pot ?: return
        if (!r.isAttached || !p.isAttached || !from.isAttached) return
        val a = r.localPositionOf(from, Offset(from.size.width / 2f, from.size.height / 2f))
        val b = r.localPositionOf(p, Offset(p.size.width / 2f, p.size.height / 2f))
        if (flights.size < 16) flights += if (toSeat) Flight(next++, b, a, delayMs) else Flight(next++, a, b, delayMs)
    }
}

internal val LocalChipFlights = staticCompositionLocalOf<ChipFlights?> { null }

/** The felt's content with flying chips drawn over it. */
@Composable
internal fun ChipFlightLayer(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val flights = remember { ChipFlights() }
    CompositionLocalProvider(LocalChipFlights provides flights) {
        Box(modifier.onGloballyPositioned { flights.root = it }) {
            content()
            flights.flights.forEach { f -> key(f.id) { FlyingChip(f) { flights.flights.remove(f) } } }
        }
    }
}

@Composable
private fun FlyingChip(flight: ChipFlights.Flight, done: () -> Unit) {
    val t = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(flight.delayMs == 0L) }
    LaunchedEffect(Unit) {
        if (flight.delayMs > 0) { delay(flight.delayMs); shown = true }
        t.animateTo(1f, tween(560, easing = FastOutSlowInEasing))
        done()
    }
    if (!shown) return
    val size = 18.dp
    Chip(100, size, Modifier
        .offset {
            val half = size.toPx() / 2
            val x = flight.from.x + (flight.to.x - flight.from.x) * t.value - half
            val y = flight.from.y + (flight.to.y - flight.from.y) * t.value - half
            IntOffset(x.toInt(), y.toInt())
        }
        .graphicsLayer { alpha = 1f - .7f * t.value; scaleX = 1f - .2f * t.value; scaleY = scaleX },
        decorative = true, plain = true)
}

/** Where chips land. */
@Composable
internal fun Modifier.potTarget(): Modifier {
    val flights = LocalChipFlights.current ?: return this
    return onGloballyPositioned { flights.pot = it }
}

/**
 * A seat whose chips in this hand are [amount]: when that rises, a chip flies from here to the pot. The first value a
 * seat shows, and any fall (a new hand), only sets the baseline. Copies composed just to be measured are never placed,
 * so they never fly or move the baseline.
 */
@Composable
internal fun Modifier.chipSource(seat: Int, amount: Int): Modifier {
    val flights = LocalChipFlights.current ?: return this
    val motion = LocalMotion.current
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    LaunchedEffect(seat, amount) {
        withFrameNanos { }   // after the layout that placed this copy
        val c = coords[0]?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val before = flights.stakes.put(seat, amount)
        if (motion && before != null && amount > before) flights.launch(c)
    }
    return onGloballyPositioned { coords[0] = it }
}

/**
 * A seat whose hand [hand] settles with [net] (null until settled): when it settles on screen, a losing seat's chips
 * fly to the pot (the dealer at 21点) and a winning seat is paid from it, a few chips one after another. A table that
 * opens already settled shows nothing.
 */
@Composable
internal fun Modifier.chipPayout(seat: Int, hand: Int, net: Int?): Modifier {
    val flights = LocalChipFlights.current ?: return this
    val motion = LocalMotion.current
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val settled = net != null
    LaunchedEffect(seat, hand, settled) {
        withFrameNanos { }
        val c = coords[0]?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val before = flights.payouts.put(seat, hand to settled)
        if (!motion || net == null || net == 0 || before != (hand to false)) return@LaunchedEffect
        repeat(3) { i -> flights.launch(c, toSeat = net > 0, delayMs = i * 90L) }
    }
    return onGloballyPositioned { coords[0] = it }
}
