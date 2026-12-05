package com.kc.board.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val pipLayout =
    mapOf(
        1 to listOf(.5f to .5f),
        2 to listOf(.27f to .27f, .73f to .73f),
        3 to listOf(.25f to .25f, .5f to .5f, .75f to .75f),
        4 to listOf(.28f to .28f, .72f to .28f, .28f to .72f, .72f to .72f),
        5 to listOf(.26f to .26f, .74f to .26f, .5f to .5f, .26f to .74f, .74f to .74f),
        6 to listOf(.28f to .24f, .72f to .24f, .28f to .5f, .72f to .5f, .28f to .76f, .72f to .76f),
    )

/**
 * A real die. [face] 0 shows a blank die. [tumble] 0..1 spins it while rolling. When
 * [onRoll] is set, the die invites a tap with a soft glow.
 */
@Composable
internal fun FlightDie(
    face: Int,
    accent: Color,
    tumble: Float,
    onRoll: (() -> Unit)?,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    description: String = if (face in 1..6) "骰子 $face 点" else "骰子",
) {
    val motion = LocalMotion.current
    val glow =
        if (onRoll != null && motion) {
            val t = rememberInfiniteTransition(label = "骰子提示")
            t.animateFloat(.35f, .9f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "骰子光晕").value
        } else if (onRoll != null) .7f else 0f
    val click = if (onRoll != null) Modifier.clickable(role = Role.Button, onClick = onRoll) else Modifier
    Canvas(
        modifier.size(size)
            .clip(RoundedCornerShape(size * .26f))
            .then(click)
            .semantics { contentDescription = if (onRoll != null) "掷骰子" else description }
    ) {
        val s = this.size.minDimension
        val inset = s * .1f
        val body = Size(s - inset * 2, s - inset * 2)
        val corner = CornerRadius(body.width * .22f)
        val angle = tumble * 540f
        val squash = 1f - .18f * kotlin.math.sin(Math.PI * tumble).toFloat()
        if (glow > 0f)
            drawRoundRect(accent.copy(alpha = .35f * glow), Offset(inset * .35f, inset * .35f), Size(s - inset * .7f, s - inset * .7f), CornerRadius(body.width * .3f))
        scale(squash, squash) {
            rotate(angle) {
                // Side shading below the face gives the die its depth.
                drawRoundRect(Color(0xFFC9BDA2), Offset(inset, inset + s * .05f), body, corner)
                drawRoundRect(
                    Brush.linearGradient(listOf(Color(0xFFFFFCF4), Color(0xFFF1E8D4)), Offset(inset, inset), Offset(s - inset, s - inset)),
                    Offset(inset, inset),
                    body,
                    corner,
                )
                drawRoundRect(accent.copy(alpha = if (onRoll != null) .95f else .7f), Offset(inset, inset), body, corner, style = Stroke(s * .035f))
                // An unrolled die shows a ghosted five so a blank square still reads as a die.
                if (face !in 1..6)
                    for ((px, py) in pipLayout.getValue(5)) {
                        val c = Offset(inset + body.width * px, inset + body.height * py)
                        drawCircle(accent.copy(alpha = if (onRoll != null) .5f else .3f), body.width * .085f, c)
                    }
                val pips = pipLayout[face].orEmpty()
                for ((px, py) in pips) {
                    val c = Offset(inset + body.width * px, inset + body.height * py)
                    val r = body.width * if (face == 1) .13f else .085f
                    drawCircle(Color(0x33000000), r, c + Offset(0f, r * .25f))
                    drawCircle(if (face == 1) Color(0xFFC4412B) else Color(0xFF2B2A26), r, c)
                }
            }
        }
    }
}
