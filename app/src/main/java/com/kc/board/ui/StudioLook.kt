package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Headings use the serif face in the 墨玉 and 宣纸 themes and the plain face in 晴空 and 游园. */
internal val headingFont: FontFamily
    @Composable get() = if (KBoardShapes.serifHeadings) FontFamily.Serif else FontFamily.Default

/** The corner shape every card and tile of the current theme uses. */
internal val cardShape: RoundedCornerShape
    @Composable get() = RoundedCornerShape(KBoardShapes.radius)

/**
 * A card in the current theme's manner: a hairline edge (墨玉, 宣纸), a soft shadow (晴空) or a solid drop
 * under it (游园). [accent] cards are filled with the theme's accent and drop a darker shade of it.
 */
@Composable
internal fun Modifier.studioCard(fill: Color = KBoardColors.surface, accent: Boolean = false): Modifier {
    val look = KBoardShapes
    val p = KBoardColors
    val shape = RoundedCornerShape(look.radius)
    var m = this
    if (look.raised) {
        val drop = if (accent) Color(0xFFC7901A) else Color.Black.copy(alpha = .30f)
        m = m.drawBehind {
            drawRoundRect(drop, topLeft = Offset(0f, 4.dp.toPx()), size = size, cornerRadius = CornerRadius(look.radius.toPx()))
        }
    } else if (look.softShadow) {
        val tint = if (accent) p.amber.copy(alpha = .35f) else Color(0x2915201C)
        m = m.shadow(6.dp, shape, clip = false, ambientColor = tint, spotColor = tint)
    }
    m = m.clip(shape).background(if (accent) p.amber else fill)
    if (look.cardBorder && !accent) m = m.border(1.dp, p.divider, shape)
    return m
}
