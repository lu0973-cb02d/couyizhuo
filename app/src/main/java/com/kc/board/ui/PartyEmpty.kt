package com.kc.board.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.party.LedgerMode

/**
 * No ledgers yet: a card that says what the page is for, with the two modes as ways in (each opens the new-ledger
 * sheet with that mode chosen), instead of a line of grey text above half a screen of nothing.
 */
@Composable
internal fun PartyEmptyHero(onMode: (LedgerMode) -> Unit) {
    val p = KBoardColors
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(shape)
            .background(Brush.verticalGradient(0f to p.amber.copy(alpha = .07f), .55f to Color.Transparent))
            .background(p.surface).border(1.dp, p.divider, shape)
            .padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LedgerArt(Modifier.size(72.dp))
        Spacer(Modifier.height(8.dp))
        Text("一台手机，记全桌", color = p.ink, fontFamily = headingFont, fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = 1.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "一台手机替全桌记账，散场直接看结算。", color = p.mutedInk, fontSize = 13.5.sp, lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(IntrinsicSize.Max)) {
            ModeCard(LedgerMode.CHIPS, "筹码模式", "记下注、收池和补码", Modifier.weight(1f).fillMaxHeight(), onMode)
            ModeCard(LedgerMode.POINTS, "积分模式", "每局记输赢，自动累计", Modifier.weight(1f).fillMaxHeight(), onMode)
        }
    }
}

@Composable
private fun ModeCard(mode: LedgerMode, title: String, caption: String, modifier: Modifier, onMode: (LedgerMode) -> Unit) {
    val p = KBoardColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.heightIn(min = 92.dp).clip(shape).background(p.panel).border(1.dp, p.divider, shape)
            .clickable(role = Role.Button) { onMode(mode) }
            .semantics { contentDescription = "新建$title 账本，$caption" }
            .padding(12.dp),
    ) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = .18f)), contentAlignment = Alignment.Center) {
            if (mode == LedgerMode.CHIPS) ChipsIcon(p.amber, Modifier.size(22.dp)) else TableIconImage(TableIcon.LOG, p.amber, Modifier.size(22.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(title, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(caption, color = p.mutedInk, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

/** A ledger with a chip resting on it, in the page's amber, grey and jade. */
@Composable
private fun LedgerArt(modifier: Modifier) {
    val p = KBoardColors
    Canvas(modifier) {
        val u = size.minDimension / 72f
        val w = 2.2f * u
        fun o(x: Float, y: Float) = Offset(x * u, y * u)
        drawRoundRect(p.amber, o(14f, 8f), Size(38 * u, 52 * u), CornerRadius(6 * u), style = Stroke(w))
        drawLine(p.amber.copy(alpha = .45f), o(21f, 8f), o(21f, 60f), w)
        for ((y, end) in listOf(21f to 45f, 29f to 45f, 37f to 39f)) drawLine(p.mutedInk, o(28f, y), o(end, y), w, StrokeCap.Round)
        drawCircle(p.surface, 11 * u, o(52f, 52f))
        drawCircle(p.jade, 11 * u, o(52f, 52f), style = Stroke(w))
        drawCircle(p.jade, 6 * u, o(52f, 52f), style = Stroke(1.6f * u, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.6f * u, 2.6f * u))))
    }
}

/** Two chips in a stack, in the dock icons' 24-unit line style. */
@Composable
private fun ChipsIcon(tint: Color, modifier: Modifier) = Canvas(modifier) {
    val u = size.minDimension / 24f
    val stroke = Stroke(1.7f * u, cap = StrokeCap.Round)
    for (top in listOf(12f, 8f)) {
        // Each chip: an edge (two sides and the lower half of the rim) under an oval face.
        drawLine(tint, Offset(4.5f * u, top * u), Offset(4.5f * u, (top + 4) * u), 1.7f * u)
        drawLine(tint, Offset(19.5f * u, top * u), Offset(19.5f * u, (top + 4) * u), 1.7f * u)
        drawArc(tint, 0f, 180f, false, Offset(4.5f * u, (top + 4 - 3.2f) * u), Size(15 * u, 6.4f * u), style = stroke)
    }
    drawOval(tint, Offset(4.5f * u, 4.8f * u), Size(15 * u, 6.4f * u), style = stroke)
}

/** Two people side by side, for the online ledger card. */
@Composable
internal fun PeopleIcon(tint: Color, modifier: Modifier) = Canvas(modifier) {
    val u = size.minDimension / 24f
    val stroke = Stroke(1.7f * u, cap = StrokeCap.Round)
    drawCircle(tint, 3.2f * u, Offset(8.5f * u, 8.5f * u), style = stroke)
    drawArc(tint, 180f, 180f, false, Offset(2.8f * u, 14.3f * u), Size(11.4f * u, 10.4f * u), style = stroke)
    drawCircle(tint, 2.6f * u, Offset(16.5f * u, 9.5f * u), style = stroke)
    drawArc(tint, 215f, 125f, false, Offset(13.6f * u, 14.6f * u), Size(9.4f * u, 9f * u), style = stroke)
}
