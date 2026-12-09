package com.kc.board.ui

import android.graphics.Paint
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Chip values, largest first. */
internal val chipDenominations = listOf(5000, 1000, 500, 100, 25, 10, 5, 1)

private class ChipLook(val body: Color, val notch: Color, val text: Color)

private val lightText = Color(0xFFFFFBEF)
private val darkText = Color(0xFF2A2620)

private fun chipLook(denomination: Int): ChipLook =
    when (denomination) {
        1 -> ChipLook(Color(0xFFE6E2D6), Color(0xFF8C8F94), darkText)
        5 -> ChipLook(Color(0xFFC0392B), Color(0xFFFBF2E3), lightText)
        10 -> ChipLook(Color(0xFF2F6DB5), Color(0xFFFBF2E3), lightText)
        25 -> ChipLook(Color(0xFF2E8B57), Color(0xFFFBF2E3), lightText)
        100 -> ChipLook(Color(0xFF282B2F), Color(0xFFE5E1D4), lightText)
        500 -> ChipLook(Color(0xFF7B4BA8), Color(0xFFFBF2E3), lightText)
        1000 -> ChipLook(Color(0xFFD4A63A), Color(0xFF5A4318), darkText)
        5000 -> ChipLook(Color(0xFFE07B2A), Color(0xFFFBF2E3), lightText)
        else -> ChipLook(Color(0xFF7A7F85), Color(0xFFFBF2E3), lightText)
    }

private fun chipLabel(denomination: Int) =
    when (denomination) {
        1000 -> "1K"
        5000 -> "5K"
        else -> denomination.toString()
    }

/** Greedy split of [amount] into (denomination, count) pairs, largest first. */
internal fun chipBreakdown(amount: Int): List<Pair<Int, Int>> {
    var rest = amount
    val out = ArrayList<Pair<Int, Int>>()
    for (d in chipDenominations) {
        if (rest >= d) {
            out += d to rest / d
            rest %= d
        }
    }
    return out
}

private class Pile(val denomination: Int, val shown: Int, val total: Int)

/** At most ~10 chips are drawn in total; every denomination keeps at least one so the stack stays honest. */
private fun chipPiles(amount: Int, maxChips: Int = 10): List<Pile> {
    val counts = chipBreakdown(amount)
    val shown = IntArray(counts.size) { 1 }
    var budget = maxChips - counts.size
    while (budget > 0) {
        var moved = false
        for (i in counts.indices) {
            if (budget > 0 && shown[i] < counts[i].second) {
                shown[i]++
                budget--
                moved = true
            }
        }
        if (!moved) break
    }
    return counts.mapIndexed { i, (d, n) -> Pile(d, shown[i], n) }
}

/**
 * Draws one chip with its top face centered at [center]. [squash] 1 is a flat top view; below 1 the
 * chip is seen at an angle and shows a [thick] edge band with rim stripes.
 */
private fun DrawScope.drawChip(
    denomination: Int,
    center: Offset,
    d: Float,
    squash: Float,
    thick: Float,
    paint: Paint,
    shadow: Boolean,
    plain: Boolean = false,
) {
    val look = chipLook(denomination)
    val rx = d / 2
    val ry = d * squash / 2
    val side = lerp(look.body, Color.Black, .35f)
    if (shadow)
        drawOval(Color(0x47000000), Offset(center.x - rx, center.y - ry + thick + d * .045f), Size(d, ry * 2))
    if (thick > 0f) {
        drawOval(side, Offset(center.x - rx, center.y - ry + thick), Size(d, ry * 2))
        drawRect(side, Offset(center.x - rx, center.y), Size(d, thick))
        for (k in 0..8 step 2) {
            val th = PI * (k + .5) / 9
            val x = center.x - rx * cos(th).toFloat()
            val w = d * .09f * sin(th).toFloat()
            drawRect(look.notch.copy(alpha = .9f), Offset(x - w / 2, center.y + ry * sin(th).toFloat()), Size(w, thick))
        }
    }
    drawOval(look.body, Offset(center.x - rx, center.y - ry), Size(d, ry * 2))
    // rim notches: eight short arcs around the edge
    val rim = d * .1f
    val arcTopLeft = Offset(center.x - rx + rim / 2, center.y - ry + rim / 2 * squash)
    val arcSize = Size(d - rim, (d - rim) * squash)
    for (k in 0 until 8) {
        drawArc(look.notch, k * 45f - 11f, 22f, false, arcTopLeft, arcSize, style = Stroke(rim))
    }
    val inset = d * .2f
    val innerTopLeft = Offset(center.x - rx + inset, center.y - ry + inset * squash)
    val innerSize = Size(d - inset * 2, (d - inset * 2) * squash)
    drawOval(lerp(look.body, Color.White, .1f), innerTopLeft, innerSize)
    drawOval(look.notch.copy(alpha = .8f), innerTopLeft, innerSize, style = Stroke(maxOf(1f, d * .02f)))
    drawOval(
        Brush.radialGradient(
            listOf(Color(0x40FFFFFF), Color.Transparent),
            Offset(center.x - rx * .3f, center.y - ry * .45f),
            d * .6f,
        ),
        Offset(center.x - rx, center.y - ry),
        Size(d, ry * 2),
    )
    // A plain chip is an icon beside a figure: a printed "100" next to "本轮已下 40" would contradict it.
    if (plain) return
    val label = chipLabel(denomination)
    scale(1f, squash, center) {
        boardText(label, center, d * if (label.length > 2) .27f else .34f, look.text, paint)
    }
}

/** A single chip seen from above. */
@Composable
internal fun Chip(denomination: Int, size: Dp, modifier: Modifier = Modifier, decorative: Boolean = false, plain: Boolean = false) {
    val paint = remember { boardTextPaint() }
    // A decorative chip sits next to the real figure; reading its face value aloud would contradict it.
    Canvas(modifier.size(size).then(if (decorative) Modifier else Modifier.semantics { contentDescription = "筹码 $denomination" })) {
        val d = this.size.minDimension * .92f
        drawChip(denomination, Offset(this.size.width / 2, this.size.height / 2 - d * .02f), d, 1f, 0f, paint, true, plain)
    }
}

/**
 * [amount] split into denomination piles, largest on the left. About ten chips are drawn in total;
 * a pile that hides chips carries its real count above it.
 */
@Composable
internal fun ChipStack(amount: Int, modifier: Modifier = Modifier, chipSize: Dp = 28.dp) {
    val paint = remember { boardTextPaint() }
    val piles = remember(amount) { chipPiles(amount) }
    val description = "筹码 $amount"
    if (piles.isEmpty()) {
        Spacer(modifier.size(chipSize).semantics { contentDescription = description })
        return
    }
    val squash = .5f
    val spacing = .74f
    val tallest = piles.maxOf { it.shown }
    val labelRoom = if (piles.any { it.total > it.shown }) chipSize * .42f else 0.dp
    val width = chipSize + chipSize * spacing * (piles.size - 1)
    val height = chipSize * squash + chipSize * .13f * tallest + chipSize * .08f + labelRoom
    Canvas(modifier.size(width, height).semantics { contentDescription = description }) {
        val d = chipSize.toPx()
        val ry = d * squash / 2
        val t = d * .13f
        val baseY = this.size.height - d * .08f - t - ry
        piles.forEachIndexed { k, pile ->
            val cx = d / 2 + k * d * spacing
            for (i in 0 until pile.shown) {
                drawChip(pile.denomination, Offset(cx, baseY - i * t), d, squash, t, paint, i == 0)
            }
            if (pile.total > pile.shown) {
                val at = Offset(cx, baseY - (pile.shown - 1) * t - ry - d * .17f)
                boardText("×${pile.total}", at + Offset(0f, 1.dp.toPx()), d * .3f, Color(0xB3000000), paint)
                boardText("×${pile.total}", at, d * .3f, Color(0xFFF6EDD2), paint)
            }
        }
    }
}

/**
 * A betting circle on the table: dashed ring, the chips staked and a caption. While [active] the ring
 * glows and breathes (a static glow when motion is off).
 */
@Composable
internal fun BetSpot(amount: Int, label: String, modifier: Modifier = Modifier, active: Boolean = false, size: Dp = 76.dp) {
    val motion = LocalMotion.current
    val glow =
        if (active && motion)
            rememberInfiniteTransition(label = "下注圈")
                .animateFloat(
                    .45f,
                    1f,
                    infiniteRepeatable(tween(1000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "呼吸",
                )
                .value
        else if (active) 1f else 0f
    val cream = Color(0xFFF3EBD0)
    val gold = Color(0xFFF1C768)
    val caption = if (amount > 0) "$label · $amount" else label
    Column(
        modifier.semantics(mergeDescendants = true) {
            contentDescription = if (amount > 0) "$label，下注 $amount" else "$label，未下注"
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                val stroke = 1.6.dp.toPx()
                val radius = this.size.minDimension / 2 - stroke * 1.5f
                if (glow > 0f) {
                    drawCircle(gold.copy(alpha = .14f * glow), radius + stroke)
                    drawCircle(gold.copy(alpha = .35f * glow), radius + stroke * .5f, style = Stroke(stroke * 2.2f))
                }
                drawCircle(
                    if (glow > 0f) gold.copy(alpha = .55f + .45f * glow) else cream.copy(alpha = .5f),
                    radius,
                    style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                )
            }
            if (amount > 0) ChipStack(amount, chipSize = minOf(28.dp, size * .37f))
        }
        Spacer(Modifier.height(3.dp))
        Text(
            caption,
            color = cream.copy(alpha = .85f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Deterministic pseudo noise in 0..1, so the felt grain never shimmers between frames. */
private fun feltNoise(i: Int, k: Int): Float =
    (((i + 1) * 73856093) xor ((k + 3) * 19349663) and 0xFFFF) / 65535f

/**
 * Table cloth with a wooden rim. The felt is always a deep green (tinted by the theme's jade) so
 * cards and chips read well; the rim blends the theme's panel color into walnut so it sits
 * comfortably next to the surrounding UI in every theme.
 */
@Composable
internal fun FeltSurface(modifier: Modifier = Modifier, game: TableGame? = null, content: @Composable BoxScope.() -> Unit) {
    val palette = KBoardColors
    val felt = remember(palette.jade) { lerp(Color(0xFF0D3B2C), palette.jade, .1f) }
    val rim = remember(palette.panel) { lerp(Color(0xFF4A3020), palette.panel, .2f) }
    val rimWidth = 10.dp
    val corner = 22.dp
    Box(modifier.clip(RoundedCornerShape(corner))) {
        Canvas(Modifier.matchParentSize()) { drawFelt(felt, rim, rimWidth.toPx(), corner.toPx()) }
        if (game != null) {
            // The picture sits on the cloth, inside the rim; the cloth's own ratio is remembered so
            // the cropper can offer the right shape.
            val context = LocalContext.current
            val slot = slotForGame(game)
            var inner by remember { mutableStateOf(IntSize.Zero) }
            val portrait = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                android.content.res.Configuration.ORIENTATION_PORTRAIT
            LaunchedEffect(slot, inner, portrait) {
                if (portrait && inner.width > 0 && inner.height > 0) {
                    kotlinx.coroutines.delay(600)
                    saveFeltAspect(context, slot, inner.width.toFloat() / inner.height)
                }
            }
            Box(Modifier.matchParentSize().padding(rimWidth)
                .onSizeChanged { inner = it }
                .clip(RoundedCornerShape(maxOf(corner - rimWidth, 6.dp) * .8f))) {
                GameBackdrop(game, Modifier.matchParentSize())
            }
        }
        Box(Modifier.matchParentSize().padding(rimWidth), content = content)
    }
}

private fun DrawScope.drawFelt(felt: Color, rim: Color, rimWidth: Float, corner: Float) {
    val w = size.width
    val h = size.height
    val dp1 = 1.dp.toPx()
    // wooden rim: gradient plus long horizontal grain
    drawRect(Brush.linearGradient(listOf(lerp(rim, Color.White, .14f), rim, lerp(rim, Color.Black, .3f)), Offset.Zero, Offset(w, h)))
    repeat(30) { i ->
        val y = h * (i + feltNoise(i, 1)) / 30f
        drawLine(
            lerp(rim, Color.Black, .5f).copy(alpha = .08f + .1f * feltNoise(i, 2)),
            Offset(0f, y),
            Offset(w, y + h * .01f * (feltNoise(i, 3) - .5f)),
            (.6f + 1.6f * feltNoise(i, 4)) * dp1,
        )
    }
    drawRoundRect(Color.White.copy(alpha = .2f), Offset(dp1 / 2, dp1 / 2), Size(w - dp1, h - dp1), CornerRadius(corner), style = Stroke(dp1))
    // the cloth itself, brighter in the middle and darkened toward the rim
    val innerTopLeft = Offset(rimWidth, rimWidth)
    val innerSize = Size(w - rimWidth * 2, h - rimWidth * 2)
    val innerCorner = CornerRadius(maxOf(corner - rimWidth, 6.dp.toPx()) * .8f)
    drawRoundRect(
        Brush.radialGradient(
            listOf(lerp(felt, Color.White, .1f), felt, lerp(felt, Color.Black, .5f)),
            Offset(w / 2, h * .45f),
            maxOf(w, h) * .7f,
        ),
        innerTopLeft,
        innerSize,
        innerCorner,
    )
    // inner shadow where the cloth tucks under the rim, and a faint stitched line
    drawRoundRect(Color.Black.copy(alpha = .32f), innerTopLeft, innerSize, innerCorner, style = Stroke(3 * dp1))
    drawRoundRect(Color.Black.copy(alpha = .14f), innerTopLeft, innerSize, innerCorner, style = Stroke(7 * dp1))
    val stitch = rimWidth + 10 * dp1
    drawRoundRect(
        Color(0xFFF3EBD0).copy(alpha = .12f),
        Offset(stitch, stitch),
        Size(w - stitch * 2, h - stitch * 2),
        CornerRadius(maxOf(innerCorner.x - 8 * dp1, 4 * dp1)),
        style = Stroke(dp1, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5 * dp1, 4 * dp1))),
    )
}
