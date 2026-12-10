package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.doudizhu.*

/**
 * The 斗地主 table. The viewer's own hand is selectable; the other two seats show only card counts,
 * their latest play in the current trick and, at the end of a hand, the cards they kept.
 */
@Composable
internal fun DoudizhuTableView(
    view: DoudizhuView,
    names: List<String>,
    computers: Set<Int>,
    mode: String,
    canAct: Boolean,
    message: String,
    onMove: (DoudizhuMove) -> Unit,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onScores: (() -> Unit)?,
    actions: List<DockAction> = emptyList(),
    menu: List<MenuEntry> = emptyList(),
    /** Nearby rooms only: show who has pressed "下一手". Against computers they ready up at once, so it is just noise. */
    showReady: Boolean = false,
) {
    val me = view.viewer.takeIf { it in 0..2 }
    fun nameOf(seat: Int) = names.getOrElse(seat) { "${seat + 1} 号位" }
    // Once settled the score sheet sits beside "下一手" in the settle bar instead of in the dock.
    val dock = actions + listOfNotNull(onScores?.takeUnless { view.phase == DoudizhuPhase.SETTLED }?.let { DockAction("计分", TableIcon.LOG, onClick = it) })
    val fullMenu = menu + MenuEntry("对局规则", onClick = onRules)
    // Selection lives here so the hand and the play button agree; it resets whenever the hand changes.
    var selected by remember(view.hand, view.myCards) { mutableStateOf(emptySet<Int>()) }
    var hintIndex by remember(view.hand, view.myCards, view.lead) { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TableTopBar("斗地主", mode, onBack, onRules)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Wide screens put the controls beside the felt: under it, the big touch buttons would leave a strip of felt.
            val wide = maxWidth > maxHeight * 1.25f && maxWidth >= 560.dp
            val tablet = maxWidth >= 600.dp
            val controls: @Composable () -> Unit = {
                DdzControls(view, ::nameOf, me, canAct, message, selected, onMove, onScores, showReady,
                    onHint = {
                        val hints = DoudizhuPatterns.hints(view.myCards, view.lead)
                        if (hints.isNotEmpty()) {
                            val pick = hints[hintIndex % hints.size]; hintIndex++
                            selected = indicesOf(view.myCards, pick)
                        }
                    },
                    onClear = { selected = emptySet() })
                DockIcons(dock, fullMenu)
            }
            if (wide)
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScaledFelt(Modifier.weight(1.6f).fillMaxHeight()) { DdzFelt(view, ::nameOf, computers, me, selected, { selected = it }, showReady, sides = true, it) }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { controls() }
                }
            else
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ScaledFelt(Modifier.weight(1f).fillMaxWidth().padding(top = 2.dp)) { DdzFelt(view, ::nameOf, computers, me, selected, { selected = it }, showReady, sides = tablet, it) }
                    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        controls()
                    }
                    Spacer(Modifier.height(6.dp))
                }
        }
    }
}

/** Picks the positions in [hand] of the cards in [pick], each card used once. */
private fun indicesOf(hand: List<Card>, pick: List<Card>): Set<Int> {
    val used = mutableSetOf<Int>()
    for (card in pick) hand.indices.firstOrNull { it !in used && hand[it] == card }?.let(used::add)
    return used
}

private fun rankLabel(rank: Int) = when (rank) { 17 -> "大"; 16 -> "小"; 15 -> "2"; 14 -> "A"; 13 -> "K"; 12 -> "Q"; 11 -> "J"; else -> rank.toString() }

internal fun DoudizhuPlay.describe(): String = when (type) {
    DoudizhuPlayType.STRAIGHT, DoudizhuPlayType.PAIR_STRAIGHT ->
        "${type.title} ${rankLabel(rank - length + 1)}–${rankLabel(rank)}"
    DoudizhuPlayType.PLANE, DoudizhuPlayType.PLANE_SINGLES, DoudizhuPlayType.PLANE_PAIRS -> "${type.title}（$length 连）"
    DoudizhuPlayType.ROCKET -> type.title
    else -> "${type.title} ${rankLabel(rank)}"
}

@Composable
private fun DdzFelt(
    view: DoudizhuView,
    nameOf: (Int) -> String,
    computers: Set<Int>,
    me: Int?,
    selected: Set<Int>,
    onSelect: (Set<Int>) -> Unit,
    showReady: Boolean,
    sides: Boolean,
    modifier: Modifier,
) {
    val anchor = me ?: 0
    val right = (anchor + 1) % 3   // 下家
    val left = (anchor + 2) % 3    // 上家
    FeltSurface(modifier, TableGame.DOUDIZHU) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tight = maxHeight < 380.dp
            val sidesFit = sides && maxWidth >= 360.dp && maxHeight >= 340.dp
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = if (tight) 6.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (sidesFit)
                    // A wide felt seats 上家 on the left and 下家 on the right, the plays between them.
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        DdzSeat(view, view.seats[left], nameOf(left), left in computers, "上家", showReady, Modifier.weight(.27f))
                        Column(Modifier.weight(.46f).verticalScroll(rememberScrollState())) { DdzCenter(view, nameOf) }
                        DdzSeat(view, view.seats[right], nameOf(right), right in computers, "下家", showReady, Modifier.weight(.27f))
                    }
                else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EqualHeightRow(2, 2, 8.dp) { i, cell ->
                        val seat = if (i == 0) left else right
                        DdzSeat(view, view.seats[seat], nameOf(seat), seat in computers, if (i == 0) "上家" else "下家", showReady, cell)
                    }
                    DdzCenter(view, nameOf)
                }
                // Pinned so the counter never scrolls out of sight behind the hand.
                if (view.rules.cardCounter && view.unseen.size == 15 && view.phase == DoudizhuPhase.PLAYING) CardCounter(view.unseen)
                if (me != null) DdzMySeat(view, view.seats[me], nameOf(me), selected, onSelect, if (tight) 42.dp else 48.dp)
                else DdzSeat(view, view.seats[anchor], nameOf(anchor), anchor in computers, "", showReady, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun RoleTag(view: DoudizhuView, seat: Int, small: Boolean = true) {
    if (view.landlord < 0) return
    if (view.landlord == seat) FeltTag("地主", gold = true, small = small) else FeltTag("农民", small = small)
}

/** In 抢地主 mode: someone has already called, so the next "1" is a grab. */
private val DoudizhuView.called: Boolean get() = seats.any { (it.bid ?: 0) > 0 }

private fun DoudizhuView.bidText(bid: Int?): String? = when {
    bid == null -> null
    rules.bidMode == BidMode.SCORE -> if (bid == 0) "不叫" else "叫 $bid 分"
    else -> if (bid == 0) "不叫" else "叫/抢"
}

@Composable
private fun DdzSeat(view: DoudizhuView, seat: DoudizhuSeatView, name: String, computer: Boolean, place: String, showReady: Boolean, modifier: Modifier) {
    val active = view.active == seat.seat
    val won = view.phase == DoudizhuPhase.SETTLED && (view.lastResults.getOrNull(seat.seat) ?: 0) > 0
    FeltSeatFrame(active, modifier, winner = won) {
        FeltSeatHeader(name + if (computer && !name.startsWith("电脑") && !name.startsWith("AI")) " · 电脑" else "", "积分 " + signedPoints(seat.score))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (place.isNotEmpty()) Text(place, color = FeltInk.Muted, fontSize = 10.sp)
            RoleTag(view, seat.seat)
            if (view.phase == DoudizhuPhase.BIDDING) view.bidText(seat.bid)?.let { FeltTag(it, small = true) }
            Spacer(Modifier.weight(1f))
            if (seat.cardCount >= 0 && view.phase != DoudizhuPhase.SETTLED) {
                PlayingCard(null, faceUp = false, width = 14.dp)
                Text("${seat.cardCount}", color = if (seat.cardCount in 1..2) FeltInk.Lose else FeltInk.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (seat.cardCount in 1..2 && view.phase == DoudizhuPhase.PLAYING) FeltTag(if (seat.cardCount == 1) "报单" else "报双", bad = true, small = true)
        val shown = if (view.phase == DoudizhuPhase.SETTLED) seat.revealed else seat.lastPlay
        when {
            shown == null -> Spacer(Modifier.height(4.dp))
            shown.isEmpty() -> Text(if (view.phase == DoudizhuPhase.SETTLED) "已出完" else "不出", color = FeltInk.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            else -> CardRow(shown, Modifier.fillMaxWidth(), cardWidth = 26.dp, overlap = .5f, dealAnimation = false)
        }
        val net = view.lastResults.getOrNull(seat.seat)
        if (view.phase == DoudizhuPhase.SETTLED && net != null)
            Text(signedPoints(net) + if (showReady && seat.ready) " · 已准备" else "", color = netColor(net),
                fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DdzCenter(view: DoudizhuView, nameOf: (Int) -> String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val kitty = view.kitty
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.semantics { contentDescription = if (kitty.isEmpty()) "底牌未翻开" else "底牌" }) {
                if (kitty.isEmpty()) repeat(3) { PlayingCard(null, faceUp = false, width = 26.dp) }
                else kitty.forEach { PlayingCard(it, width = 26.dp) }
            }
            Column {
                Text("倍数 ×${view.multiple}", color = FeltInk.Gold, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    listOfNotNull(
                        "底分 ${view.rules.base}",
                        if (view.rules.bidMode == BidMode.SCORE && view.bid > 0) "叫 ${view.bid} 分" else null,
                        if (view.rules.bidMode == BidMode.GRAB && view.bid > 0) "抢 ${view.bid} 次" else null,
                        if (view.bombs > 0) "炸弹 ${view.bombs}" else null,
                    ).joinToString(" · "),
                    color = FeltInk.Muted, fontSize = 10.5.sp,
                )
            }
        }
        val lead = view.lead
        val line = when {
            view.phase == DoudizhuPhase.SETTLED ->
                (if (view.landlordWon) "地主胜" else "农民胜") + if (view.spring) (if (view.landlordWon) " · 春天" else " · 反春") else ""
            view.phase == DoudizhuPhase.BIDDING -> if (view.rules.bidMode == BidMode.SCORE) "叫分中" else "叫地主中"
            lead != null && view.leadSeat >= 0 -> "${nameOf(view.leadSeat)} 出了 ${lead.describe()}"
            view.active >= 0 -> "${nameOf(view.active)} 先出"
            else -> ""
        }
        if (line.isNotEmpty()) Text(line, color = FeltInk.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        // While a trick is on the table the line above already says what was played.
        if (lead == null || view.phase != DoudizhuPhase.PLAYING) view.log.lastOrNull()?.let {
            Text(it.withNames(3, nameOf), color = FeltInk.Muted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 记牌器: cards not yet seen by the viewer, big joker first. */
@Composable
private fun CardCounter(unseen: List<Int>) {
    Row(
        Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .22f), RoundedCornerShape(8.dp)).padding(horizontal = 4.dp, vertical = 1.dp)
            .semantics { contentDescription = "记牌器" },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        for (rank in 17 downTo 3) {
            val left = unseen[rank - 3]
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(rankLabel(rank), color = if (rank >= 16) FeltInk.Gold else FeltInk.Ink, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("$left", color = if (left == 0) FeltInk.Muted.copy(alpha = .45f) else FeltInk.Lose.takeIf { left == 4 && rank <= 15 } ?: FeltInk.Ink,
                    fontSize = 10.sp, lineHeight = 12.sp)
            }
        }
    }
}

@Composable
private fun DdzMySeat(view: DoudizhuView, seat: DoudizhuSeatView, name: String, selected: Set<Int>, onSelect: (Set<Int>) -> Unit, cardWidth: Dp) {
    val active = view.active == seat.seat
    val net = view.lastResults.getOrNull(seat.seat)?.takeIf { view.phase == DoudizhuPhase.SETTLED }
    FeltMySeat(
        name, "积分", signedPoints(seat.score), turn = active, winner = (net ?: 0) > 0, chips = false,
        tags = {
            RoleTag(view, seat.seat, small = false)
            if (view.phase == DoudizhuPhase.BIDDING) view.bidText(seat.bid)?.let { FeltTag(it) }
        },
        net = net, resultText = net?.let { "本手 ${signedPoints(it)}" },
    ) {
        val played = seat.lastPlay
        if (view.phase == DoudizhuPhase.PLAYING && played != null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("你出", color = FeltInk.Muted, fontSize = 11.sp)
                if (played.isEmpty()) Text("不出", color = FeltInk.Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                else CardRow(played, Modifier.weight(1f), cardWidth = 24.dp, overlap = .5f, dealAnimation = false)
            }
        if (view.myCards.isEmpty())
            Text(if (view.phase == DoudizhuPhase.SETTLED) "已出完" else "", color = FeltInk.Muted, fontSize = 12.sp)
        else
            // Overlapped cards only show a left strip, so they use the big-index face and wrap to two rows
            // rather than squeeze below the width a two-digit rank needs.
            CardRow(
                view.myCards, Modifier.fillMaxWidth(), cardWidth = cardWidth, overlap = .5f,
                selectedIndices = selected,
                onCardClick = if (view.phase == DoudizhuPhase.PLAYING) { i -> onSelect(if (i in selected) selected - i else selected + i) } else null,
                strip = true, wrapBelow = cardWidth * .5f,
            )
    }
}

@Composable
private fun DdzControls(
    view: DoudizhuView,
    nameOf: (Int) -> String,
    me: Int?,
    canAct: Boolean,
    message: String,
    selected: Set<Int>,
    onMove: (DoudizhuMove) -> Unit,
    onScores: (() -> Unit)?,
    showReady: Boolean,
    onHint: () -> Unit,
    onClear: () -> Unit,
) {
    val actions = if (canAct) view.actions else emptyList()
    val myTurn = me != null && view.active == me && canAct
    val picked = selected.sorted().mapNotNull { view.myCards.getOrNull(it) }
    val play = if (picked.isEmpty()) null else DoudizhuPatterns.classify(picked)
    val lead = view.lead
    val playable = play != null && (lead == null || DoudizhuPatterns.beats(play, lead))
    val heading = when {
        view.phase == DoudizhuPhase.SETTLED -> {
            val net = me?.let { view.lastResults.getOrNull(it) }
            (if (view.landlordWon) "地主胜" else "农民胜") + " · 倍数 ×${view.multiple}" + (net?.let { " · 你 ${signedPoints(it)}" } ?: "")
        }
        myTurn && view.phase == DoudizhuPhase.BIDDING -> if (view.rules.bidMode == BidMode.SCORE) "轮到你叫分" else if (!view.called) "要叫地主吗？" else "要抢地主吗？"
        myTurn -> if (lead == null) "轮到你出牌" else "轮到你 · 要压过${lead.describe()}"
        view.active >= 0 -> "${nameOf(view.active)} " + if (view.phase == DoudizhuPhase.BIDDING) "叫分中" else "出牌中"
        else -> "第 ${view.hand} 手"
    }
    val detail = listOf(
        message,
        when {
            !myTurn || view.phase != DoudizhuPhase.PLAYING -> ""
            picked.isEmpty() -> "点牌选择，或按「提示」"
            play == null -> "所选的牌不成牌型"
            !playable -> "${play.describe()} 压不过"
            else -> "将出：${play.describe()}"
        },
        if (showReady && view.phase == DoudizhuPhase.SETTLED && DoudizhuMove.Next !in actions && view.seats.any { !it.ready }) "等待其他玩家准备下一手" else "",
    ).filter { it.isNotBlank() }.joinToString(" · ")
    if (view.phase == DoudizhuPhase.SETTLED) {
        SettleBar(heading, detail, "底分 ${view.rules.base}", seated = me != null && canAct, canNext = DoudizhuMove.Next in actions,
            onNext = { onMove(DoudizhuMove.Next) }, onScores = onScores)
        return
    }
    TurnLine(heading, detail, Modifier.padding(top = 8.dp), warning = myTurn && picked.isNotEmpty() && !playable)
    when {
        myTurn && view.phase == DoudizhuPhase.BIDDING -> {
            val bids = actions.filterIsInstance<DoudizhuMove.Bid>().sortedBy { it.value }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                bids.forEach { b ->
                    val label = when {
                        view.rules.bidMode == BidMode.SCORE -> if (b.value == 0) "不叫" else "${b.value} 分"
                        b.value == 0 -> if (!view.called) "不叫" else "不抢"
                        else -> if (!view.called) "叫地主" else "抢地主"
                    }
                    if (b.value == bids.maxOf { it.value } && b.value > 0)
                        PrimaryAction(label, null, true, Modifier.weight(1.3f)) { onMove(b) }
                    else TableChoice(label, null, true, Modifier.weight(1f).height(56.dp)) { onMove(b) }
                }
            }
        }
        myTurn && view.phase == DoudizhuPhase.PLAYING ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TableChoice("不出", null, view.canPass, Modifier.weight(1f).height(56.dp)) { onClear(); onMove(DoudizhuMove.Pass) }
                TableChoice("提示", null, true, Modifier.weight(1f).height(56.dp), onClick = onHint)
                if (selected.isNotEmpty()) TableChoice("重选", null, true, Modifier.weight(.9f).height(56.dp), onClick = onClear)
                PrimaryAction("出牌", play?.takeIf { playable }?.describe(), playable, Modifier.weight(1.6f)) {
                    onMove(DoudizhuMove.Play(picked)); onClear()
                }
            }
        else -> Spacer(Modifier.height(4.dp))
    }
}
