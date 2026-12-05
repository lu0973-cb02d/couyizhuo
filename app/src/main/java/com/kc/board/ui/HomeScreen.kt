package com.kc.board.ui

import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.table.TableGame
import java.util.Calendar

/** "早上好" … "晚上好" for the hour of day. */
internal fun greetingFor(hour: Int): String = when (hour) {
    in 5..10 -> "早上好"
    in 11..12 -> "中午好"
    in 13..17 -> "下午好"
    else -> "晚上好"
}

/** The game the continue card offers: the last one opened, and only while it still has an unfinished sitting. */
internal fun continueGame(last: TableGame?, returns: Map<TableGame, String>): TableGame? =
    last?.takeIf { isInProgress(returns[it]) }

private fun TableGame.homeCaption(): String = when (this) {
    TableGame.GOMOKU -> "15 路"
    TableGame.XIANGQI -> "红黑对弈"
    TableGame.LUDO -> "2–4 人"
    TableGame.BLACKJACK -> "1–5 座"
    TableGame.ZHAJINHUA -> "2–6 人"
    TableGame.DOUDIZHU -> "3 人 · 叫分"
    TableGame.HOLDEM -> "2–9 人"
}

/**
 * Home: greeting and the "我的" entry, a continue card for an unfinished game, the board games, the card
 * tables, and the two ways to play with friends (联机对局, 聚会记分).
 */
@Composable
internal fun HomeScreen(
    returns: Map<TableGame, String>,
    last: TableGame?,
    open: (TableGame) -> Unit,
    rooms: () -> Unit,
    party: () -> Unit,
    settings: () -> Unit,
) {
    val p = KBoardColors
    val context = LocalContext.current
    val name = remember { readPlayerName(context) }
    val hello = remember { greetingFor(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "凑一桌", color = p.ink, fontFamily = headingFont, fontWeight = FontWeight.Bold,
                    fontSize = 30.sp, letterSpacing = 2.sp, lineHeight = 38.sp,
                )
                Text("$hello，$name", color = p.mutedInk, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(10.dp))
            // Avatar and label share one target; its spoken label names both things it opens.
            val pill = RoundedCornerShape(26.dp)
            Row(
                Modifier.heightIn(min = 48.dp)
                    .clip(pill)
                    .background(p.surface)
                    .border(1.dp, p.divider, pill)
                    .clickable(role = Role.Button, onClick = settings)
                    .semantics { contentDescription = "设置，个人资料" }
                    .padding(start = 5.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileAvatar(38.dp)
                Spacer(Modifier.width(8.dp))
                Text("我的", color = p.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        Spacer(Modifier.height(18.dp))
        continueGame(last, returns)?.let {
            ContinueCard(it, open)
            Spacer(Modifier.height(20.dp))
        }
        SectionTitle("棋", "同桌 · 人机 · 联机")
        Spacer(Modifier.height(10.dp))
        BoxWithConstraints {
            val boards = TableGame.entries.filter { !it.isDeal }
            if (maxWidth < 330.dp) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                boards.forEach { GameRow(it, returns[it], Modifier.fillMaxWidth(), open) }
            } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                boards.forEach { BoardTile(it, returns[it], Modifier.weight(1f).fillMaxHeight(), open) }
            }
        }
        Spacer(Modifier.height(22.dp))
        SectionTitle("牌", "空座电脑补位 · 虚拟筹码")
        Spacer(Modifier.height(10.dp))
        BoxWithConstraints {
            val deals = TableGame.entries.filter { it.isDeal }
            if (maxWidth < 300.dp) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                deals.forEach { GameRow(it, returns[it], Modifier.fillMaxWidth(), open) }
            } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                deals.chunked(2).forEach { row ->
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { GameRow(it, returns[it], Modifier.weight(1f).fillMaxHeight(), open) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(22.dp))
        BoxWithConstraints {
            val narrow = maxWidth < 300.dp
            @Composable
            fun Pair(modifier: Modifier) {
                ActionTile("联机对局", "Wi-Fi / 热点 · 蓝牙 · 互联网", Glyph.RADIO, true, modifier, rooms)
                ActionTile("聚会记分", "筹码 · 积分 · 联机账本", Glyph.LEDGER, false, modifier, party)
            }
            if (narrow) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Pair(Modifier.fillMaxWidth()) }
            else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pair(Modifier.weight(1f).fillMaxHeight())
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun SectionTitle(title: String, caption: String) {
    val p = KBoardColors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(title, color = p.ink, fontFamily = headingFont, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.weight(1f))
        Text(caption, color = p.mutedInk, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ContinueCard(game: TableGame, open: (TableGame) -> Unit) {
    val p = KBoardColors
    Row(
        Modifier.fillMaxWidth()
            .studioCard()
            .clickable(role = Role.Button) { open(game) }
            .padding(start = 16.dp, end = 14.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GameGlyph(game, 44.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("继续：" + game.title, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(if (game.isDeal) "上次的牌局还没打完" else "上次的棋局还没下完", color = p.mutedInk, fontSize = 12.sp)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(p.amber).padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center,
        ) { Text("继续", color = p.onAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
    }
}

/** A board game tile: glyph on top, name and one line under it. */
@Composable
private fun BoardTile(game: TableGame, resume: String?, modifier: Modifier, open: (TableGame) -> Unit) {
    val p = KBoardColors
    Box(modifier.studioCard()) {
        Column(
            Modifier.fillMaxSize()
                .heightIn(min = 124.dp)
                .clickable(role = Role.Button) { open(game) }
                .padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            GameGlyph(game, 44.dp)
            Spacer(Modifier.height(10.dp))
            Text(game.title, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(resume ?: game.homeCaption(), color = p.mutedInk, fontSize = 11.sp)
        }
        if (isInProgress(resume)) InProgressBadge(Modifier.align(Alignment.TopEnd))
    }
}

/** A game as one row: glyph beside name and one line. Card tables use it, and board games on narrow screens. */
@Composable
private fun GameRow(game: TableGame, resume: String?, modifier: Modifier, open: (TableGame) -> Unit) {
    val p = KBoardColors
    Box(modifier.studioCard()) {
        Row(
            Modifier.fillMaxSize()
                .heightIn(min = 72.dp)
                .clickable(role = Role.Button) { open(game) }
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GameGlyph(game, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(game.title, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(resume ?: game.homeCaption(), color = p.mutedInk, fontSize = 11.sp)
            }
        }
        if (isInProgress(resume)) InProgressBadge(Modifier.align(Alignment.TopEnd))
    }
}

@Composable
private fun ActionTile(title: String, caption: String, glyph: Glyph, accent: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = KBoardColors
    val ink = if (accent) p.onAccent else p.ink
    Column(
        modifier.studioCard(accent = accent)
            .heightIn(min = 92.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
    ) {
        GlyphImage(glyph, if (accent) p.onAccent else p.jade, Modifier.size(24.dp))
        Spacer(Modifier.height(6.dp))
        Text(title, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(caption, color = if (accent) ink.copy(alpha = .85f) else p.mutedInk, fontSize = 11.sp)
    }
}

/** A small picture of a game on a tinted square: stones, two chessmen, a plane, or a fan of cards. */
@Composable
internal fun GameGlyph(game: TableGame, size: Dp) {
    val p = KBoardColors
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * .23f)).background(p.panel),
        contentAlignment = Alignment.Center,
    ) {
        if (game.isDeal) {
            val hand = game.showcase()
            hand.forEachIndexed { i, card ->
                val shift = (i - (hand.size - 1) / 2f) * .22f
                PlayingCard(
                    card,
                    Modifier.offset(x = size * shift).rotate(-10f + i * 20f),
                    width = size * .42f,
                )
            }
        } else {
            val paint = remember { boardTextPaint() }
            val face = remember { Typeface.create("serif", Typeface.BOLD) }
            val line = p.mutedInk.copy(alpha = .55f)
            Canvas(Modifier.fillMaxSize()) {
                val w = size.toPx()
                when (game) {
                    TableGame.GOMOKU -> {
                        for (f in listOf(.25f, .5f, .75f)) {
                            drawLine(line, Offset(f * w, .14f * w), Offset(f * w, .86f * w), 1.dp.toPx())
                            drawLine(line, Offset(.14f * w, f * w), Offset(.86f * w, f * w), 1.dp.toPx())
                        }
                        drawStone(Offset(.5f * w, .5f * w), .13f * w, true)
                        drawStone(Offset(.75f * w, .25f * w), .13f * w, false)
                        drawStone(Offset(.25f * w, .75f * w), .13f * w, true)
                    }
                    TableGame.XIANGQI -> {
                        drawChessMan(Offset(.38f * w, .58f * w), .24f * w, "將", false, paint, face)
                        drawChessMan(Offset(.62f * w, .42f * w), .24f * w, "帥", true, paint, face)
                    }
                    else -> {
                        val c = Offset(.5f * w, .5f * w)
                        val u = .9f * w
                        val points = listOf(.44f to -.36f, .30f to .31f, .11f to .12f, -.16f to .33f, -.10f to .11f, -.38f to -.04f)
                        val plane = Path().apply {
                            points.forEachIndexed { i, (x, y) ->
                                if (i == 0) moveTo(c.x + x * u, c.y + y * u) else lineTo(c.x + x * u, c.y + y * u)
                            }
                            close()
                        }
                        drawPath(plane, Color(0xFFE9C46A))
                    }
                }
            }
        }
    }
}
