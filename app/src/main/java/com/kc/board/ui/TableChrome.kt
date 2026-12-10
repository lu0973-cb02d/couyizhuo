package com.kc.board.ui

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Table-play preferences. Each game keeps its own interaction choice. */
internal object TablePrefs {
    /** Flying chess: one tap moves at once instead of preview + confirm. */
    const val LUDO_TAP_TO_MOVE = "play.ludo.tapToMove"
    /** Gomoku: the first tap previews a stone, the second confirms it. */
    const val GOMOKU_CONFIRM = "play.gomoku.confirm"
    /** Xiangqi: a chosen target is previewed and confirmed before the move. */
    const val XIANGQI_CONFIRM = "play.xiangqi.confirm"
    /** Gomoku: print move numbers on the stones. */
    const val GOMOKU_NUMBERS = "play.gomoku.numbers"
}

/** A boolean preference that follows changes made elsewhere (settings page, table menu). */
@Composable
internal fun rememberTablePref(key: String, default: Boolean = false): MutableState<Boolean> {
    val context = LocalContext.current
    val prefs = remember(context) { studioPrefs(context) }
    val state = remember(key) { mutableStateOf(prefs.getBoolean(key, default)) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, changed ->
            if (changed == key) state.value = p.getBoolean(key, default)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return remember(state) {
        object : MutableState<Boolean> by state {
            override var value: Boolean
                get() = state.value
                set(v) {
                    state.value = v
                    prefs.edit().putBoolean(key, v).apply()
                }
        }
    }
}

internal enum class TableIcon { UNDO, MORE, FLAG, PLUS, GRID, LOG, RULES, CHECK, BACK }

@Composable
internal fun TableIconImage(icon: TableIcon, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(ax: Float, ay: Float, bx: Float, by: Float) =
            drawLine(tint, p(ax, ay), p(bx, by), u * 1.7f, StrokeCap.Round)
        when (icon) {
            TableIcon.UNDO -> {
                drawArc(tint, 200f, 250f, false, p(5f, 6f), Size(14 * u, 13 * u), style = Stroke(1.7f * u, cap = StrokeCap.Round))
                line(4.5f, 7f, 5.5f, 11.6f)
                line(5.5f, 11.6f, 10f, 10f)
            }
            TableIcon.MORE -> for (x in listOf(6f, 12f, 18f)) drawCircle(tint, 1.7f * u, p(x, 12f))
            TableIcon.FLAG -> {
                line(6f, 3.5f, 6f, 21f)
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(6.8f * u, 4.5f * u); lineTo(18.5f * u, 7.8f * u); lineTo(6.8f * u, 12.5f * u); close()
                }
                drawPath(path, tint)
            }
            TableIcon.PLUS -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
            TableIcon.GRID -> {
                drawCircle(tint, 7f * u, p(12f, 12f), style = Stroke(1.6f * u))
                line(12f, 2.5f, 12f, 7f); line(12f, 17f, 12f, 21.5f); line(2.5f, 12f, 7f, 12f); line(17f, 12f, 21.5f, 12f)
                drawCircle(tint, 1.6f * u, p(12f, 12f))
            }
            TableIcon.LOG -> for (y in listOf(7f, 12f, 17f)) { drawCircle(tint, 1.3f * u, p(5f, y)); line(9f, y, 19.5f, y) }
            TableIcon.RULES -> {
                drawCircle(tint, 9f * u, p(12f, 12f), style = Stroke(u * 1.5f))
                drawCircle(tint, u, p(12f, 8f))
                line(12f, 11.5f, 12f, 16.5f)
            }
            TableIcon.CHECK -> { line(5f, 12.5f, 10f, 17.5f); line(10f, 17.5f, 19f, 7f) }
            TableIcon.BACK -> { line(15f, 5f, 8f, 12f); line(8f, 12f, 15f, 19f) }
        }
    }
}

@Composable
private fun CircleIconButton(label: String, icon: TableIcon, onClick: () -> Unit) {
    val p = KBoardColors
    Box(
        Modifier.size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(38.dp).background(p.surface, CircleShape).border(1.dp, p.divider, CircleShape),
            contentAlignment = Alignment.Center,
        ) { TableIconImage(icon, p.ink, Modifier.size(20.dp)) }
    }
}

/** Compact header: back, title, a status chip and the rules shortcut. */
@Composable
internal fun TableTopBar(title: String, chip: String, onBack: () -> Unit, onRules: () -> Unit) {
    val p = KBoardColors
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
        CircleIconButton("返回", TableIcon.BACK, onBack)
        Text(
            title,
            Modifier.padding(start = 6.dp, end = 8.dp).semantics { heading() },
            color = p.ink,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        // The chip takes what is left and the rules button stays pinned to the right edge, mirroring back.
        Box(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(
                chip,
                Modifier.background(p.surface, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                color = p.mutedInk,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CircleIconButton("对局规则", TableIcon.RULES, onRules)
    }
}

/** One seat in the player strip. */
internal data class SeatCard(
    val name: String,
    val role: String,
    val accent: Color,
    val active: Boolean,
    val tag: String? = null,
    val emblem: @Composable (Modifier) -> Unit,
    val detail: (@Composable () -> Unit)? = null,
)

@Composable
internal fun PlayerStrip(cards: List<SeatCard>, modifier: Modifier = Modifier) {
    val p = KBoardColors
    Row(modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (card in cards) {
            Column(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (card.active) p.panel else p.surface)
                    .border(
                        if (card.active) 1.5.dp else 0.dp,
                        if (card.active) card.accent.copy(alpha = .9f) else Color.Transparent,
                        RoundedCornerShape(11.dp),
                    )
                    .padding(horizontal = 7.dp, vertical = 5.dp)
                    .semantics(mergeDescendants = true) {},
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    card.emblem(Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(card.name, Modifier.weight(1f), color = p.ink, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Clip)
                    if (card.tag != null && cards.size <= 2)
                        Text(
                            card.tag,
                            Modifier.background(card.accent, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp),
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                }
                // Narrow four-seat strips show the action in place of the role.
                val inline = card.tag != null && cards.size > 2
                Text(
                    if (inline) card.tag!! else card.role,
                    color = if (inline) card.accent else p.mutedInk,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontWeight = if (inline) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                card.detail?.let { Spacer(Modifier.height(2.dp)); it() }
                AiSaid(card.role, onFelt = false)
            }
        }
    }
}

/** Turn heading and one supporting line, announced politely to screen readers. */
@Composable
internal fun TurnLine(heading: String, detail: String, modifier: Modifier = Modifier, warning: Boolean = false) {
    val p = KBoardColors
    Column(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(heading, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        if (detail.isNotEmpty())
            Text(detail, color = if (warning) p.amber else p.mutedInk, fontSize = 12.5.sp, lineHeight = 17.sp)
    }
}

/** The last few table events in plain words. */
@Composable
internal fun EventTicker(all: List<String>, modifier: Modifier = Modifier, maxLines: Int = 2) {
    val lines = all.take(maxLines)
    if (lines.isEmpty()) return
    val p = KBoardColors
    Column(
        modifier.fillMaxWidth()
            .background(p.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        lines.forEachIndexed { i, line ->
            Text(
                (if (i == 0) "刚才 · " else "再前 · ") + line,
                color = if (i == 0) p.ink else p.mutedInk,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = if (lines.size == 1) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal data class DockAction(
    val label: String,
    val icon: TableIcon,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

internal data class MenuEntry(val label: String, val checked: Boolean? = null, val onClick: () -> Unit)

/** Secondary actions under the primary control. "更多" opens [menu]. */
@Composable
internal fun DockIcons(actions: List<DockAction>, menu: List<MenuEntry>) {
    val p = KBoardColors
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        @Composable
        fun Item(label: String, icon: TableIcon, danger: Boolean, enabled: Boolean, onClick: () -> Unit) {
            Column(
                Modifier.widthIn(min = 54.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                    .padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(32.dp).background(p.surface, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    TableIconImage(
                        icon,
                        when { !enabled -> p.mutedInk.copy(alpha = .45f); danger -> p.error; else -> p.ink },
                        Modifier.size(18.dp),
                    )
                }
                Text(label, color = if (enabled) p.mutedInk else p.mutedInk.copy(alpha = .45f), fontSize = 10.sp, lineHeight = 13.sp)
            }
        }
        actions.forEach { Item(it.label, it.icon, it.danger, it.enabled, it.onClick) }
        if (menu.isNotEmpty())
            Box {
                Item("更多", TableIcon.MORE, false, true) { open = true }
                DropdownMenu(open, onDismissRequest = { open = false }) {
                    menu.forEach { entry ->
                        DropdownMenuItem(
                            text = { Text(entry.label) },
                            onClick = { open = false; entry.onClick() },
                            trailingIcon = entry.checked?.let { on ->
                                { if (on) TableIconImage(TableIcon.CHECK, p.amber, Modifier.size(18.dp)) else Spacer(Modifier.size(18.dp)) }
                            },
                        )
                    }
                }
            }
    }
}

/** The large accent button of the dock. */
@Composable
internal fun PrimaryAction(
    title: String,
    subtitle: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 56.dp,
    onClick: () -> Unit,
) {
    val p = KBoardColors
    Column(
        modifier.height(height)
            .clip(RoundedCornerShape(16.dp))
            .background(if (enabled) p.amber else p.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = if (enabled) p.onAccent else p.mutedInk, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        if (!subtitle.isNullOrEmpty())
            Text(subtitle, color = (if (enabled) p.onAccent else p.mutedInk).copy(alpha = .75f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Small round coloured pips used for plane progress. */
@Composable
internal fun ProgressPips(states: List<Int>, color: Color) {
    // 2 = arrived, 1 = flying, 0 = waiting in the hangar.
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        for (s in states)
            Canvas(Modifier.size(9.dp)) {
                val r = size.minDimension / 2
                when (s) {
                    2 -> drawCircle(color, r)
                    1 -> drawCircle(color, r - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                    else -> drawCircle(color.copy(alpha = .3f), r - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                }
            }
    }
}

@Composable
internal fun StoneEmblem(black: Boolean, modifier: Modifier) {
    Canvas(modifier) { drawStone(center, size.minDimension * .46f, black) }
}

/**
 * The 帥 / 將 badge. The glyph is drawn on a canvas and centred from the font metrics (a Text sinks inside
 * a tiny circle), and both sides get a cream ring and cream ink so the black side stays legible on dark themes.
 */
@Composable
internal fun SideEmblem(color: Color, label: String, modifier: Modifier) {
    val paint = remember { boardTextPaint() }
    val face = remember { android.graphics.Typeface.create("serif", android.graphics.Typeface.BOLD) }
    val cream = Color(0xFFF5ECD6)
    Canvas(modifier) {
        val r = size.minDimension / 2f
        drawCircle(color, r)
        drawCircle(cream, r - r * .09f, style = Stroke(r * .14f))
        boardText(label, center, r * 1.15f, cream, paint, face)
    }
}

