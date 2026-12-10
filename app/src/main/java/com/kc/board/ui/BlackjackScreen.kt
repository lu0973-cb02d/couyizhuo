package com.kc.board.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.blackjack.*

private val BjInk = Color(0xFFF3ECDA)
private val FeltMuted = Color(0xFFB9CEC0)
private val FeltGold = Color(0xFFE9C47E)
private val FeltWin = Color(0xFF9FE0B6)
private val FeltLose = Color(0xFFFFA897)

private fun signedChips(v: Int) = if (v > 0) "+$v" else v.toString()

/** "18" / "软 17" / "黑杰克" / "爆 24" for a set of face-up cards. */
private fun handLabel(cards: List<Card>, natural: Boolean): String {
    if (cards.isEmpty()) return ""
    val v = BlackjackMath.value(cards)
    return when {
        natural && cards.size == 2 && v.total == 21 -> "黑杰克"
        v.bust -> "爆 ${v.total}"
        v.soft && v.total < 21 -> "软 ${v.total}"
        else -> v.total.toString()
    }
}

/**
 * The 21点 table, shared by local play and nearby rooms. It renders one seat's [view] only
 * (the dealer's hole card stays a card back until the table reveals it) and reports moves.
 */
@Composable
internal fun BlackjackTableView(
    view: BlackjackView,
    names: List<String>,
    computers: Set<Int>,
    mode: String,
    canAct: Boolean,
    message: String,
    onMove: (BlackjackMove) -> Unit,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onScores: (() -> Unit)?,
    brokeHint: String,
    onTopUp: (() -> Unit)? = null,
    actions: List<DockAction> = emptyList(),
    menu: List<MenuEntry> = emptyList(),
    /** Seats the host refilled after the hand just settled; they get a neutral "已补码" tag. */
    toppedUp: Set<Int> = emptySet(),
    /** Nearby rooms only: show who has pressed "下一手". Against computers they ready up at once. */
    showReady: Boolean = false,
) {
    val me = view.viewer.takeIf { it >= 0 && it < view.seats.size }
    // The chips picked for this hand so far; the felt shows them in the betting circle, the controls edit them.
    var draft by rememberSaveable(view.hand) { mutableIntStateOf(0) }
    // Once settled the score sheet sits beside "下一手" in the settle bar instead of in the dock.
    val dock = actions + listOfNotNull(onScores?.takeUnless { view.phase == BlackjackPhase.SETTLED }?.let { DockAction("计分", TableIcon.LOG, onClick = it) })
    val fullMenu = menu + MenuEntry("对局规则", onClick = onRules)
    Column(Modifier.fillMaxSize()) {
        TableTopBar("21点", mode, onBack, onRules)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Wide screens put the controls beside the felt: under it, the big touch buttons would leave a strip of felt.
            val wide = maxWidth > maxHeight * 1.25f && maxWidth >= 560.dp
            if (wide)
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScaledFelt(Modifier.weight(1.45f).fillMaxHeight()) { Felt(view, names, computers, me, compact = true, draft, toppedUp, showReady, it) }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                        Controls(view, names, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady, draft) { draft = it }
                        DockIcons(dock, fullMenu)
                    }
                }
            else {
                val compact = maxHeight < 700.dp
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ScaledFelt(Modifier.weight(1f).fillMaxWidth().padding(top = 2.dp)) { Felt(view, names, computers, me, compact = compact, draft, toppedUp, showReady, it) }
                    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        Controls(view, names, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady, draft) { draft = it }
                        DockIcons(dock, fullMenu)
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun Felt(
    view: BlackjackView, names: List<String>, computers: Set<Int>, me: Int?, compact: Boolean, draft: Int,
    toppedUp: Set<Int>, showReady: Boolean, modifier: Modifier,
) {
    FeltSurface(modifier, TableGame.BLACKJACK) { ChipFlightLayer(Modifier.fillMaxSize()) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
        // Short felts (phones while the bet composer is open) shrink the cards before anything scrolls.
        val tight = compact && maxHeight < 380.dp
        val feltWidth = maxWidth
        val gap = if (compact) 6.dp else 10.dp
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = if (tight) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
            // Dealer and the other seats scroll if a full table does not fit; the viewer's own seat stays pinned below.
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(gap)) {
                DealerArea(view, when { tight -> 38.dp; compact -> 44.dp; else -> 54.dp })
                if (!compact) Text(
                    listOf(view.rules.blackjackPay.title, "保险赔 2:1".takeIf { view.rules.insurance },
                        "庄家软 17 ${if (view.rules.dealerHitsSoft17) "要牌" else "停牌"}").filterNotNull().joinToString(" · "),
                    Modifier.fillMaxWidth(), color = FeltGold.copy(alpha = .78f), fontSize = 11.sp, letterSpacing = 1.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                val others = view.seats.filter { it.seat != me }
                if (compact && others.size >= 3)
                    // A full table on a phone: one row of narrow seats instead of a two-row grid.
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        others.forEach { seat ->
                            MiniSeat(view, seat, names.getOrElse(seat.seat) { "${seat.seat + 1} 号位" }, seat.seat in computers,
                                seat.seat in toppedUp, showReady, Modifier.weight(1f))
                        }
                    }
                else if (others.isNotEmpty())
                    OthersGrid(view, others, names, computers, when { tight -> 24.dp; compact -> 26.dp; else -> 30.dp }, feltWidth, toppedUp, showReady)
            }
            if (me != null)
                MySeat(view, view.seats[me], names.getOrElse(me) { "你" }, when { tight -> 40.dp; compact -> 46.dp; else -> 56.dp }, draft, me in toppedUp)
        }
      }
    } }
}

@Composable
private fun DealerArea(view: BlackjackView, cardWidth: Dp) {
    val revealed = view.dealer.all { it != null }
    val visible = view.dealer.filterNotNull()
    // Settled bets are collected here and winners paid from here.
    Row(Modifier.potTarget(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(64.dp)) {
            Text("庄家", color = BjInk, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            if (visible.isNotEmpty()) {
                val label = handLabel(visible, revealed) + if (revealed) "" else " + ?"
                TotalPill(label, gold = revealed && BlackjackMath.value(visible).total == 21)
            }
        }
        Box(Modifier.weight(1f).height(cardWidth * 1.4f), contentAlignment = Alignment.CenterStart) {
            if (view.dealer.isEmpty())
                Text(if (view.phase == BlackjackPhase.BETTING) "下注后发牌" else "", color = FeltMuted, fontSize = 13.sp)
            view.dealer.forEachIndexed { i, card ->
                key(view.hand, i) {
                    DealtIn(i, Modifier.offset(x = cardWidth * .62f * i)) {
                        FlippableCard(card, faceUp = card != null, width = cardWidth)
                    }
                }
            }
        }
        ShoeBadge(view)
    }
}

/** New cards glide in from the shoe side; skipped when motion is off. */
@Composable
private fun DealtIn(index: Int, modifier: Modifier, content: @Composable () -> Unit) {
    val animate = LocalMotion.current
    val progress = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { if (animate) { kotlinx.coroutines.delay(index * 70L); progress.animateTo(1f, tween(260)) } }
    Box(modifier.graphicsLayer {
        alpha = progress.value
        translationX = (1f - progress.value) * 90f
        translationY = (1f - progress.value) * -40f
        rotationZ = (1f - progress.value) * 8f
    }) { content() }
}

@Composable
private fun ShoeBadge(view: BlackjackView) {
    val left = view.shoeRemaining
    val decks = view.rules.decks
    Column(
        Modifier.semantics { contentDescription = "牌靴剩余 $left 张" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 34.dp, height = 42.dp)) {
            for (i in 0 until 3) PlayingCard(null, Modifier.offset(x = (i * 2).dp, y = (i * 2).dp), faceUp = false, width = 28.dp)
        }
        Text("$left 张", color = FeltMuted, fontSize = 10.sp, lineHeight = 12.sp)
        Text(if (view.reshuffled) "已重新洗牌" else "$decks 副牌", color = if (view.reshuffled) FeltGold else FeltMuted, fontSize = 10.sp, lineHeight = 12.sp)
    }
}

@Composable
private fun TotalPill(text: String, gold: Boolean = false, bad: Boolean = false, small: Boolean = false) {
    Text(
        text, fontSize = if (small) 10.5.sp else 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        color = when { gold -> Color(0xFF2B2410); bad -> Color(0xFF3A1410); else -> BjInk },
        modifier = Modifier.clip(RoundedCornerShape(9.dp))
            .background(when { gold -> FeltGold; bad -> FeltLose; else -> Color.Black.copy(alpha = .32f) })
            .padding(horizontal = if (small) 5.dp else 7.dp, vertical = 2.dp),
    )
}

@Composable
private fun OutcomeTag(hand: BlackjackHandView) {
    val outcome = hand.outcome ?: return
    val good = hand.net > 0
    val bad = hand.net < 0
    Text(
        outcome.title + if (hand.net != 0) " ${signedChips(hand.net)}" else "",
        fontSize = 11.sp, fontWeight = FontWeight.Bold,
        color = when { good -> FeltWin; bad -> FeltLose; else -> BjInk },
    )
}

@Composable
private fun OthersGrid(
    view: BlackjackView, others: List<BlackjackSeatView>, names: List<String>, computers: Set<Int>, cardWidth: Dp, width: Dp,
    toppedUp: Set<Int>, showReady: Boolean,
) {
    // Three opponents share one row when there is room; four use two rows of two.
    val columns = when { others.size <= 2 -> others.size; others.size == 3 && width >= 330.dp -> 3; else -> 2 }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        others.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { seat ->
                    SeatPanel(view, seat, names.getOrElse(seat.seat) { "${seat.seat + 1} 号位" }, seat.seat in computers, cardWidth,
                        inline = columns <= 2, seat.seat in toppedUp, showReady, Modifier.weight(1f))
                }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun BlackjackView.waitingOn(seat: BlackjackSeatView): Boolean = when (phase) {
    BlackjackPhase.BETTING -> seat.pendingBet == null && !seat.broke
    BlackjackPhase.INSURANCE -> seat.hands.isNotEmpty() && seat.insurance == null
    BlackjackPhase.PLAYING -> activeSeat == seat.seat
    else -> false
}

/** The signed result of the settled hand for [seat], null while a hand is still being played. */
private fun BlackjackView.netOf(seat: Int): Int? = lastResults.getOrNull(seat)?.takeIf { phase == BlackjackPhase.SETTLED }

@Composable
private fun SeatPanel(
    view: BlackjackView, seat: BlackjackSeatView, name: String, computer: Boolean, cardWidth: Dp, inline: Boolean,
    toppedUp: Boolean, showReady: Boolean, modifier: Modifier,
) {
    val active = view.waitingOn(seat)
    FeltSeatFrame(active, modifier.chipPayout(seat.seat, view.hand, view.netOf(seat.seat)), corner = 14.dp, winner = (view.netOf(seat.seat) ?: 0) > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), color = BjInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Computer seats in local play are already called "电脑 甲…"; rooms keep the tag for stand-ins.
            if (computer && !name.startsWith("电脑")) Text("电脑 · ", color = FeltMuted, fontSize = 10.sp)
            Text("${seat.balance}", color = FeltGold.copy(alpha = .9f), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
        AiSaid(name)
        if (seat.hands.isEmpty()) {
            Text(
                when {
                    seat.broke -> "筹码不足，本手旁观"
                    seat.pendingBet != null -> "已下注 ${seat.pendingBet}"
                    view.phase == BlackjackPhase.BETTING -> "下注中…"
                    else -> "本手未参与"
                },
                color = if (seat.broke) FeltLose else BjInk, fontSize = 11.sp,
            )
        }
        seat.hands.forEachIndexed { index, hand ->
            val current = view.phase == BlackjackPhase.PLAYING && view.activeSeat == seat.seat && view.activeHand == index
            Row(verticalAlignment = Alignment.CenterVertically) {
                CardRow(hand.cards, Modifier.weight(1f), cardWidth = cardWidth, overlap = .45f)
                @Composable
                fun Detail() {
                    TotalPill(handLabel(hand.cards, !hand.fromSplit), gold = current)
                    // Once settled the outcome replaces the stake line, keeping the panel the same height.
                    if (hand.outcome != null) OutcomeTag(hand)
                    else Text("注 ${hand.bet}${if (hand.doubled) " ×2" else ""}", color = FeltMuted, fontSize = 10.sp)
                }
                // Wide panels keep total and stake on the card line, so a full table needs less height.
                if (inline) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) { Detail() }
                else Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) { Detail() }
            }
        }
        if (view.phase == BlackjackPhase.SETTLED && (toppedUp || (showReady && seat.ready))) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (toppedUp) FeltTag("已补码", small = true)
                if (showReady && seat.ready) Text("已准备", color = FeltMuted, fontSize = 10.sp)
            }
        }
    }
}

/** Narrow seat for four or five player tables on phones: name, chips, cards and total stacked. */
@Composable
private fun MiniSeat(
    view: BlackjackView, seat: BlackjackSeatView, name: String, computer: Boolean,
    toppedUp: Boolean, showReady: Boolean, modifier: Modifier,
) {
    val active = view.waitingOn(seat)
    FeltSeatFrame(active, modifier.chipPayout(seat.seat, view.hand, view.netOf(seat.seat)), winner = (view.netOf(seat.seat) ?: 0) > 0) {
        Text(
            if (computer && !name.startsWith("电脑")) "$name · 电脑" else name,
            color = BjInk, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text("${seat.balance}", color = FeltGold.copy(alpha = .9f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, lineHeight = 12.sp)
        AiSaid(name)
        if (seat.hands.isEmpty())
            Text(
                when {
                    seat.broke -> "筹码不足"
                    seat.pendingBet != null -> "已下注 ${seat.pendingBet}"
                    view.phase == BlackjackPhase.BETTING -> "下注中…"
                    else -> "本手未参与"
                },
                color = if (seat.broke) FeltLose else FeltMuted, fontSize = 10.sp, lineHeight = 12.sp,
            )
        seat.hands.forEachIndexed { index, hand ->
            val current = view.phase == BlackjackPhase.PLAYING && view.activeSeat == seat.seat && view.activeHand == index
            CardRow(hand.cards, Modifier.fillMaxWidth(), cardWidth = 22.dp, overlap = .5f)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                TotalPill(handLabel(hand.cards, !hand.fromSplit), gold = current, small = true)
                val outcome = hand.outcome
                // Narrow seats show only the signed result; the full outcome name is in the score sheet.
                if (outcome != null)
                    Text(
                        if (hand.net != 0) signedChips(hand.net) else outcome.title, maxLines = 1, softWrap = false, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        color = when { hand.net > 0 -> FeltWin; hand.net < 0 -> FeltLose; else -> BjInk },
                    )
                else Text("${hand.bet}", color = FeltMuted, fontSize = 10.sp, maxLines = 1)
            }
        }
        if (view.phase == BlackjackPhase.SETTLED && (toppedUp || (showReady && seat.ready)))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (toppedUp) FeltTag("已补码", small = true)
                if (showReady && seat.ready) Text("已准备", color = FeltMuted, fontSize = 10.sp)
            }
    }
}

@Composable
private fun MySeat(view: BlackjackView, seat: BlackjackSeatView, name: String, cardWidth: Dp, draft: Int, toppedUp: Boolean) {
    val active = view.waitingOn(seat)
    val net = view.netOf(seat.seat)
    FeltMySeat(
        name, "余额", "${seat.balance}", modifier = Modifier.chipPayout(seat.seat, view.hand, net), turn = active, turnLabel = if (view.phase == BlackjackPhase.BETTING) "该你下注" else "轮到你",
        // Only a settled win earns the heavy gold frame; betting and playing use the thin turn outline.
        winner = (net ?: 0) > 0,
        tags = { if (toppedUp && view.phase == BlackjackPhase.SETTLED) FeltTag("已补码") },
        net = net, resultText = net?.takeIf { seat.hands.isNotEmpty() }?.let { handResultText(it) },
    ) {
        if (seat.hands.isEmpty()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val staked = seat.pendingBet?.takeIf { it > 0 } ?: draft
                BetSpot(staked, if (seat.broke) "筹码不足" else "下注", active = active, size = cardWidth * 1.35f)
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                seat.hands.forEachIndexed { index, hand ->
                    val current = view.phase == BlackjackPhase.PLAYING && view.activeSeat == seat.seat && view.activeHand == index
                    val single = seat.hands.size == 1
                    @Composable
                    fun Summary() {
                        val v = BlackjackMath.value(hand.cards)
                        TotalPill(handLabel(hand.cards, !hand.fromSplit), gold = current || (v.total == 21 && !v.bust), bad = v.bust)
                        // Settled hands show the outcome in place of the stake.
                        if (hand.outcome != null) OutcomeTag(hand)
                        else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            ChipStack(hand.bet, chipSize = 18.dp)
                            Text("${hand.bet}${if (hand.doubled) " 加倍" else ""}", color = FeltMuted, fontSize = 11.sp)
                        }
                    }
                    val frame = Modifier.clip(RoundedCornerShape(12.dp))
                        .border(if (current) 1.5.dp else 0.dp, if (current) FeltGold else Color.Transparent, RoundedCornerShape(12.dp))
                        .padding(4.dp)
                    val width = if (seat.hands.size > 2) cardWidth * .8f else cardWidth
                    if (single)
                        // One hand: total and stake sit beside the cards so the seat stays short on phones.
                        Row(frame, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CardRow(hand.cards, Modifier.widthIn(min = width * 1.6f), cardWidth = width, overlap = .4f)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { Summary() }
                        }
                    else
                        Column(frame, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            CardRow(hand.cards, Modifier.widthIn(min = width * 1.6f), cardWidth = width, overlap = .4f)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { Summary() }
                        }
                }
            }
            if ((seat.insurance ?: 0) > 0) Text("保险 ${seat.insurance}", color = FeltGold, fontSize = 11.sp)
        }
    }
}

@Composable
private fun Controls(
    view: BlackjackView,
    names: List<String>,
    me: Int?,
    canAct: Boolean,
    message: String,
    onMove: (BlackjackMove) -> Unit,
    brokeHint: String,
    onTopUp: (() -> Unit)?,
    onScores: (() -> Unit)?,
    showReady: Boolean,
    draft: Int,
    onDraft: (Int) -> Unit,
) {
    val mine = me?.let { view.seats[it] }
    val actions = if (canAct) view.actions else emptyList()
    fun nameOf(seat: Int) = names.getOrElse(seat) { "${seat + 1} 号位" }
    val waitingNames = view.seats.filter { view.waitingOn(it) && it.seat != me }.map { nameOf(it.seat) }
    val heading = when {
        view.phase == BlackjackPhase.SETTLED -> settledConclusion(view, mine)
        mine?.broke == true && view.phase == BlackjackPhase.BETTING -> "筹码不足最小注 ${view.rules.minBet}"
        actions.any { it is BlackjackMove.Bet } -> if (draft > 0) "本手下注 $draft" else "请下注"
        actions.any { it is BlackjackMove.Insurance } -> "庄家明牌是 A，要买保险吗？"
        view.phase == BlackjackPhase.PLAYING && view.activeSeat == me && actions.isNotEmpty() -> {
            val hand = mine?.hands?.getOrNull(view.activeHand)
            "轮到你" + (if (mine != null && mine.hands.size > 1) " · 第 ${view.activeHand + 1} 手" else "") +
                (hand?.let { " · ${handLabel(it.cards, !it.fromSplit)}" } ?: "")
        }
        waitingNames.isNotEmpty() -> when (view.phase) {
            BlackjackPhase.BETTING -> "等待 ${waitingNames.joinToString("、")} 下注"
            BlackjackPhase.INSURANCE -> "等待 ${waitingNames.joinToString("、")} 决定保险"
            else -> "${waitingNames.first()} 行动中"
        }
        else -> "第 ${view.hand} 手"
    }
    val detail = listOf(
        message,
        if (mine?.broke == true) brokeHint else "",
        "点筹码累加 · 限额 ${view.rules.minBet}–${if (view.rules.maxBet == 0) "不限" else view.rules.maxBet}".takeIf { actions.any { it is BlackjackMove.Bet } }.orEmpty(),
        if (showReady && view.phase == BlackjackPhase.SETTLED && BlackjackMove.Next !in actions) {
            val pending = view.seats.filter { it.seat != me && !it.ready && !it.broke }.map { nameOf(it.seat) }
            if (pending.isNotEmpty()) "等待 ${pending.joinToString("、")} 准备下一手" else ""
        } else "",
    ).filter { it.isNotBlank() }.joinToString(" · ")
    if (view.phase == BlackjackPhase.SETTLED) {
        SettleBar(heading, detail, "最小注 ${view.rules.minBet}", seated = mine != null && !mine.broke && canAct, canNext = BlackjackMove.Next in actions,
            onNext = { onMove(BlackjackMove.Next) }, onScores = onScores)
        if (mine?.broke == true && onTopUp != null)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        return
    }
    TurnLine(heading, detail, Modifier.padding(top = 8.dp), warning = mine?.broke == true)
    when {
        actions.any { it is BlackjackMove.Bet } && mine != null -> BetComposer(view, mine, draft, onDraft, onMove)
        actions.any { it is BlackjackMove.Insurance } && mine != null -> {
            val stake = mine.hands.firstOrNull()?.bet?.div(2) ?: 0
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Declining is the usual right answer, so it is the gold button; buying is the quieter choice.
                TableChoice("买保险", "支付 $stake，赔 2:1", BlackjackMove.Insurance(true) in actions, Modifier.weight(1f).height(56.dp)) {
                    onMove(BlackjackMove.Insurance(true))
                }
                PrimaryAction("不买", null, true, Modifier.weight(1f)) { onMove(BlackjackMove.Insurance(false)) }
            }
        }
        view.phase == BlackjackPhase.PLAYING && actions.isNotEmpty() -> {
            val hand = mine?.hands?.getOrNull(view.activeHand)
            // The gold button follows the hand: hit while it is small, stand once it is 17 or more.
            PlayButtons(actions, hand?.let { BlackjackMath.value(it.cards).total >= 17 } == true, onMove)
        }
        mine?.broke == true && onTopUp != null ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        else -> Spacer(Modifier.height(4.dp))
    }
}

/** "庄家 20 点 · 你 +10" for the settle bar. */
private fun settledConclusion(view: BlackjackView, mine: BlackjackSeatView?): String {
    val dealer = view.dealer.filterNotNull()
    val v = BlackjackMath.value(dealer)
    val what = when {
        dealer.size == 2 && v.total == 21 -> "庄家黑杰克"
        v.bust -> "庄家爆牌 ${v.total}"
        else -> "庄家 ${v.total} 点"
    }
    val net = mine?.takeIf { it.hands.isNotEmpty() }?.let { view.lastResults.getOrNull(it.seat) }
    return what + (net?.let { " · 你 ${signedChips(it)}" } ?: "")
}

@Composable
private fun PlayButtons(actions: List<BlackjackMove>, standIsMain: Boolean, onMove: (BlackjackMove) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            @Composable
            fun Main(label: String, move: BlackjackMove, main: Boolean) {
                if (main) PrimaryAction(label, null, move in actions, Modifier.weight(1f)) { onMove(move) }
                else TableChoice(label, null, move in actions, Modifier.weight(1f).height(56.dp)) { onMove(move) }
            }
            Main("要牌", BlackjackMove.Hit, !standIsMain)
            Main("停牌", BlackjackMove.Stand, standIsMain)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TableChoice("加倍", "押双倍 补一张", BlackjackMove.Double in actions, Modifier.weight(1f)) { onMove(BlackjackMove.Double) }
            TableChoice("分牌", "拆成两手", BlackjackMove.Split in actions, Modifier.weight(1f)) { onMove(BlackjackMove.Split) }
            TableChoice("投降", "退回一半", BlackjackMove.Surrender in actions, Modifier.weight(1f)) { onMove(BlackjackMove.Surrender) }
        }
    }
}

/**
 * Chips add up to this hand's stake (never past the table limit or the balance); "清零" takes it back to nothing and
 * the gold button places it. A chip worth less than the minimum bet is greyed out.
 */
@Composable
private fun BetComposer(view: BlackjackView, mine: BlackjackSeatView, draft: Int, onDraft: (Int) -> Unit, onMove: (BlackjackMove) -> Unit) {
    val rules = view.rules
    val limit = minOf(mine.balance, if (rules.maxBet == 0) mine.balance else rules.maxBet)
    val shown = draft.coerceIn(0, limit)
    val fitting = listOf(1, 5, 10, 25, 100, 500, 1000, 5000).filter { it <= limit }
    val useful = fitting.filter { it >= rules.minBet }
    val denominations = (if (useful.size >= 3) useful else fitting).takeLast(5)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            denominations.forEach { d ->
                val usable = d >= rules.minBet && shown < limit
                Box(
                    Modifier.touchTarget().clip(CircleShape).alpha(if (usable) 1f else .35f)
                        .clickable(enabled = usable, role = Role.Button) { onDraft((shown + d).coerceAtMost(limit)) }
                        .semantics { contentDescription = "加注 $d" }.padding(3.dp),
                ) { Chip(d, 40.dp) }
            }
            TableChoice("清零", null, shown > 0, Modifier.width(60.dp)) { onDraft(0) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TableChoice("最小", null, true, Modifier.width(60.dp)) { onDraft(rules.minBet.coerceAtMost(limit)) }
            TableChoice("×2", null, shown < limit, Modifier.width(52.dp)) { onDraft((maxOf(shown, rules.minBet / 2) * 2).coerceAtMost(limit)) }
            TableChoice("最大", null, shown < limit, Modifier.width(60.dp)) { onDraft(limit) }
            PrimaryAction("下注 $shown", "余额 ${mine.balance}", shown in rules.minBet..limit, Modifier.weight(1f)) {
                onMove(BlackjackMove.Bet(shown))
            }
        }
    }
}
