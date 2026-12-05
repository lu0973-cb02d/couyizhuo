package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.Suit
import com.kc.board.shared.table.TableGame

private fun TableGame.shortTagline(): String = when (this) {
    TableGame.ZHAJINHUA -> "2–6 人 · 闷牌比牌"
    TableGame.DOUDIZHU -> "3 人 · 叫分抢地主"
    TableGame.HOLDEM -> "2–9 人 · 盲注边池"
    else -> tagline()
}

/** The cards shown fanned on a game's home card. */
internal fun TableGame.showcase(): List<Card> = when (this) {
    TableGame.BLACKJACK -> listOf(Card(14, Suit.SPADE), Card(13, Suit.HEART))
    TableGame.ZHAJINHUA -> listOf(Card(14, Suit.HEART), Card(14, Suit.SPADE))
    TableGame.DOUDIZHU -> listOf(Card(Card.BIG_JOKER, null), Card(Card.SMALL_JOKER, null))
    TableGame.HOLDEM -> listOf(Card(14, Suit.SPADE), Card(13, Suit.SPADE))
    else -> emptyList()
}

private fun TableGame.tagline(): String = when (this) {
    TableGame.BLACKJACK -> "对庄家 · 1–5 座 · 虚拟筹码"
    TableGame.ZHAJINHUA -> "2–6 人 · 闷牌、比牌 · 虚拟筹码"
    TableGame.DOUDIZHU -> "3 人 · 叫分抢地主 · 积分"
    TableGame.HOLDEM -> "2–9 人 · 盲注、边池 · 虚拟筹码"
    else -> ""
}

/** A game with a saved, unfinished sitting; finished boards ("查看棋局") are not "in progress". */
internal fun isInProgress(resume: String?): Boolean = resume == "继续牌局" || resume == "继续对局"

/** Corner ribbon on a home card that has an unfinished game, so it reads differently from "开一桌". */
@Composable
internal fun InProgressBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.background(Color(0xFFFFF1CF), RoundedCornerShape(bottomStart = 12.dp)).padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(Color(0xFFD2452F), CircleShape))
        Spacer(Modifier.width(5.dp))
        Text("进行中", color = Color(0xFF7A2A18), fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** The action pill on a felt card: gold for a new table, an outline when it resumes a game. */
@Composable
private fun CardPill(resume: String?, horizontal: androidx.compose.ui.unit.Dp, vertical: androidx.compose.ui.unit.Dp) {
    val cream = Color(0xFFF2EBD8)
    val shape = RoundedCornerShape(30.dp)
    if (resume == null)
        Text(
            "开一桌  ›", color = Color(0xFF14412F), fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(shape).background(Color(0xFFE9C47E)).padding(horizontal = horizontal, vertical = vertical),
        )
    else
        Text(
            "$resume  ›", color = cream, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.border(1.dp, cream.copy(alpha = .8f), shape).padding(horizontal = horizontal, vertical = vertical),
        )
}

/** Home entry for a card game: a strip of felt with a fanned hand and a chip, matching the board cards' weight. */
@Composable
internal fun DealGameCard(game: TableGame, resume: String?, modifier: Modifier, open: (TableGame) -> Unit) {
    val ink = Color(0xFFF2EBD8)
    Box(modifier.clip(RoundedCornerShape(19.dp)).background(Color(0xFF14412F))) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { open(game) }
                .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(game.title, color = ink, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                Text(game.tagline(), color = ink.copy(alpha = .72f), fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                CardPill(resume, 12.dp, 7.dp)
            }
            Box(Modifier.size(width = 128.dp, height = 86.dp)) {
                val hand = game.showcase()
                PlayingCard(null, Modifier.offset(x = 6.dp, y = 10.dp).rotate(-14f), faceUp = false, width = 46.dp)
                hand.forEachIndexed { i, card ->
                    PlayingCard(card, Modifier.offset(x = (34 + i * 30).dp, y = (4 + i * 2).dp).rotate(-4f + i * 10f), width = 50.dp)
                }
                Chip(100, 30.dp, Modifier.align(Alignment.BottomStart).offset(x = 22.dp, y = 2.dp))
            }
        }
        if (isInProgress(resume)) InProgressBadge(Modifier.align(Alignment.TopEnd))
    }
}

/** Half-width home entry for the other card tables: title, one line, a small fan and the resume pill. */
@Composable
internal fun CompactDealCard(game: TableGame, resume: String?, modifier: Modifier, open: (TableGame) -> Unit) {
    val ink = Color(0xFFF2EBD8)
    Box(modifier.clip(RoundedCornerShape(19.dp)).background(Color(0xFF14412F))) {
        Column(
            Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { open(game) }
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
        ) {
            Box(Modifier.fillMaxWidth().height(58.dp)) {
                Text(game.title, Modifier.align(Alignment.TopStart).padding(top = 2.dp), color = ink, fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold, fontSize = if (game.title.length > 3) 18.sp else 20.sp)
                Box(Modifier.align(Alignment.TopEnd).size(width = 66.dp, height = 58.dp)) {
                    game.showcase().forEachIndexed { i, card ->
                        PlayingCard(card, Modifier.offset(x = (6 + i * 20).dp, y = (2 + i * 2).dp).rotate(-8f + i * 14f), width = 34.dp)
                    }
                }
            }
            Text(game.shortTagline(), color = ink.copy(alpha = .72f), fontSize = 11.5.sp, maxLines = 1)
            Spacer(Modifier.height(8.dp))
            CardPill(resume, 11.dp, 6.dp)
        }
        if (isInProgress(resume)) InProgressBadge(Modifier.align(Alignment.TopEnd))
    }
}
