package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.kc.board.shared.deal.holdem.*

/** The 德州扑克 table: up to nine seats around a board of five community cards. */
@Composable
internal fun HoldemTableView(
    view: HoldemView,
    names: List<String>,
    computers: Set<Int>,
    mode: String,
    canAct: Boolean,
    message: String,
    onMove: (HoldemMove) -> Unit,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onScores: (() -> Unit)?,
    brokeHint: String,
    onTopUp: (() -> Unit)? = null,
    actions: List<DockAction> = emptyList(),
    menu: List<MenuEntry> = emptyList(),
    /** Seats the host refilled after the hand just settled; they get a neutral "已补码" tag. */
    toppedUp: Set<Int> = emptySet(),
    /** Nearby rooms only: say who the table is still waiting for. Against computers they ready up at once. */
    showReady: Boolean = false,
) {
    val me = view.viewer.takeIf { it in view.seats.indices }
    fun nameOf(seat: Int) = names.getOrElse(seat) { "${seat + 1} 号位" }
    // Once settled the score sheet sits beside "下一手" in the settle bar instead of in the dock.
    val dock = actions + listOfNotNull(onScores?.takeUnless { view.street == HoldemStreet.SETTLED }?.let { DockAction("计分", TableIcon.LOG, onClick = it) })
    val fullMenu = menu + MenuEntry("对局规则", onClick = onRules)
    Column(Modifier.fillMaxSize()) {
        TableTopBar("德州扑克", mode, onBack, onRules)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Wide screens put the controls beside the felt: under it, the big touch buttons would leave a strip of felt.
            val wide = maxWidth > maxHeight * 1.25f && maxWidth >= 560.dp
            // Seats round the felt on a wide screen or an upright tablet, decided by the screen so the layout
            // never flips as the controls come and go.
            val tablet = maxWidth >= 600.dp
            if (wide)
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScaledFelt(Modifier.weight(1.5f).fillMaxHeight()) { HeFelt(view, ::nameOf, computers, me, toppedUp, ring = true, it) }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                        HeControls(view, ::nameOf, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady)
                        DockIcons(dock, fullMenu)
                    }
                }
            else
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ScaledFelt(Modifier.weight(1f).fillMaxWidth().padding(top = 2.dp)) { HeFelt(view, ::nameOf, computers, me, toppedUp, ring = tablet, it) }
                    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        HeControls(view, ::nameOf, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady)
                        DockIcons(dock, fullMenu)
                    }
                    Spacer(Modifier.height(6.dp))
                }
        }
    }
}

private fun HoldemView.roles(seat: Int): List<String> = listOfNotNull(
    "庄".takeIf { dealer == seat }, "小盲".takeIf { smallBlindSeat == seat }, "大盲".takeIf { bigBlindSeat == seat },
)

private fun HoldemSeatView.status(): String? = when {
    broke -> "筹码不足"
    !inHand -> "旁观本手"
    folded -> "弃牌"
    allIn -> "全下"
    else -> null
}

@Composable
private fun HeFelt(view: HoldemView, nameOf: (Int) -> String, computers: Set<Int>, me: Int?, toppedUp: Set<Int>, ring: Boolean, modifier: Modifier) {
    FeltSurface(modifier, TableGame.HOLDEM) { ChipFlightLayer(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tight = maxHeight < 380.dp
            val width = maxWidth
            // Opponents in playing order from the player's left, so the table reads clockwise around them.
            val n = view.seats.size
            val anchor = me ?: -1
            val clockwise = (1..n).map { view.seats[(anchor + it + n) % n] }.filter { it.seat != me }
            if (ring && clockwise.size >= 3 && maxWidth >= 360.dp && maxHeight >= 380.dp) {
                HeRing(view, clockwise, nameOf, computers, me, toppedUp, crowded = n > 6 && maxHeight < 500.dp)
                return@BoxWithConstraints
            }
            Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = if (tight) 6.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // Opponents scroll if there are many; the board and pots stay in view.
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val others = view.seats.filter { it.seat != me }
                    // 2-8 opponents: one row up to three; four share a row when it is wide enough; five and six are
                    // 3+2 and 3+3; more go four to a row. A short last row is centred, every seat the same width.
                    val columns = when {
                        others.size <= 3 -> maxOf(1, others.size)
                        others.size == 4 -> if (width >= 330.dp) 4 else 2
                        others.size <= 6 -> 3
                        else -> if (width >= 330.dp) 4 else 3
                    }
                    // Two rows of seats only fit above the board when each seat keeps to two lines.
                    val twoRows = others.size > columns
                    others.chunked(columns).forEach { row ->
                        EqualHeightRow(columns, row.size, 5.dp, centered = true) { i, cell ->
                            val seat = row[i]
                            HeSeat(view, seat, nameOf(seat.seat), seat.seat in computers, shortTags = twoRows || columns >= 4 || (columns == 3 && view.roles(seat.seat).size > 1),
                                toppedUp = seat.seat in toppedUp, modifier = cell, compact = twoRows)
                        }
                    }
                }
                val crowded = tight || view.seats.size > 5
                HeBoard(view, nameOf, if (crowded) 34.dp else 42.dp, showLog = !crowded)
                if (me != null) HeMySeat(view, view.seats[me], nameOf(me), if (crowded) 40.dp else 54.dp, me in toppedUp, compact = crowded)
            }
        }
    } }
}

/** A wide felt seats the opponents round it: up the left side, across the top, down the right side. */
@Composable
private fun HeRing(view: HoldemView, clockwise: List<HoldemSeatView>, nameOf: (Int) -> String, computers: Set<Int>, me: Int?, toppedUp: Set<Int>, crowded: Boolean) {
    val k = if (clockwise.size >= 7) 2 else 1
    val left = clockwise.take(k).reversed()
    val top = clockwise.subList(k, clockwise.size - k)
    val right = clockwise.takeLast(k)
    @Composable
    fun seat(s: HoldemSeatView, modifier: Modifier, short: Boolean) = HeSeat(view, s, nameOf(s.seat), s.seat in computers,
        shortTags = short || view.roles(s.seat).size > 1, toppedUp = s.seat in toppedUp, modifier = modifier, compact = crowded)
    Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (top.isNotEmpty())
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                // One or two seats across the top keep a seat's width instead of stretching over the felt.
                EqualHeightRow(top.size, top.size, 6.dp, Modifier.fillMaxWidth(if (top.size <= 2) .3f * top.size + .04f else 1f)) { i, cell ->
                    seat(top[i], cell, short = top.size >= 4)
                }
            }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(.28f), verticalArrangement = Arrangement.spacedBy(6.dp)) { left.forEach { seat(it, Modifier.fillMaxWidth(), short = true) } }
            BoxWithConstraints(Modifier.weight(.44f), contentAlignment = Alignment.Center) {
                HeBoard(view, nameOf, minOf(if (crowded) 34.dp else 40.dp, (maxWidth - 20.dp) / 5), narrow = true)
            }
            Column(Modifier.weight(.28f), verticalArrangement = Arrangement.spacedBy(6.dp)) { right.forEach { seat(it, Modifier.fillMaxWidth(), short = true) } }
        }
        if (me != null) HeMySeat(view, view.seats[me], nameOf(me), if (crowded) 44.dp else 54.dp, me in toppedUp, compact = crowded)
    }
}

@Composable
private fun HeSeat(view: HoldemView, seat: HoldemSeatView, name: String, computer: Boolean, shortTags: Boolean, toppedUp: Boolean, modifier: Modifier, compact: Boolean = false) {
    val active = view.active == seat.seat
    val out = seat.folded
    val net = view.lastResults.getOrNull(seat.seat)?.takeIf { view.street == HoldemStreet.SETTLED && seat.inHand }
    val fade = if (out) OUT_FADE else 1f
    FeltSeatFrame(active, modifier.chipSource(seat.seat, seat.handBet), winner = (net ?: 0) > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name + if (computer && !name.startsWith("电脑") && !name.startsWith("AI")) " · 电脑" else "", Modifier.weight(1f), color = FeltInk.Ink.copy(alpha = fade), fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${seat.stack}", color = FeltInk.Gold.copy(alpha = fade), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        AiSaid(name)
        val badge = seat.inHand && !out && view.street != HoldemStreet.SETTLED && (seat.streetBet > 0 || seat.lastAction != null)
        val line = seat.status() ?: seat.lastAction ?: seat.streetBet.takeIf { it > 0 }?.let { "已下 $it" }
        @Composable
        fun Outcome(modifier: Modifier = Modifier) = when {
            // A folded hand's category is left out at the showdown: "同花" next to a loss would read as beaten.
            out -> Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FeltTag("弃牌", muted = true, small = true)
                if (net != null) Text(signedPoints(net), Modifier.weight(1f, fill = false), color = FeltInk.Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, softWrap = false)
            }
            net != null ->
                // Squeezed onto one line, a losing hand keeps only its figure; the winner keeps its hand name.
                Text(signedPoints(net) + (seat.handName?.takeIf { !compact || net > 0 }?.let { " $it" } ?: ""), modifier, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 10.sp,
                    fontWeight = FontWeight.Bold, color = netColor(net))
            // The live bet and last action sit in their own bright badge below the cards.
            badge -> Spacer(modifier)
            else -> Text(line ?: " ", modifier, color = FeltInk.Ink, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            view.roles(seat.seat).forEach { FeltTag(if (shortTags) it.take(1) else it, gold = it == "庄", small = true) }
            if (compact) Outcome(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
            val shown = seat.cards
            // Face-up and face-down hands take the same room so the seats in a row line up; a hand turned up
            // after folding is drained of colour so it never reads as one still in play.
            if (seat.inHand && (!seat.folded || shown != null))
                CardRow(shown ?: List(2) { null }, Modifier.width(SEAT_CARDS_WIDTH).outOfPlay(out), cardWidth = SEAT_CARD,
                    overlap = .3f, faceUp = shown != null, dealAnimation = false)
            else Spacer(Modifier.height(SEAT_CARD * 1.4f))
        }
        if (!compact) Outcome()
        if (badge) FeltBetBadge(seat.streetBet, seat.lastAction)
        if (toppedUp && view.street == HoldemStreet.SETTLED) FeltTag("已补码", small = true)
    }
}

@Composable
private fun HeBoard(view: HoldemView, nameOf: (Int) -> String, cardWidth: Dp, showLog: Boolean = true, narrow: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.semantics { contentDescription = "公共牌 ${view.board.size} 张" }) {
            for (i in 0 until 5) {
                val card = view.board.getOrNull(i)
                if (card != null) PlayingCard(card, width = cardWidth)
                else Box(Modifier.size(cardWidth, cardWidth * 1.4f).border(1.dp, Color.White.copy(alpha = .14f), RoundedCornerShape(6.dp)))
            }
        }
        val total = view.pots.sumOf { it.amount }
        Row(Modifier.potTarget(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (total > 0) ChipStack(total, chipSize = 20.dp)
            Text("底池 $total", color = FeltInk.Gold, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (!narrow) Text("${view.street.title} · 盲注 ${view.smallBlind}/${view.bigBlind}", color = FeltInk.Muted, fontSize = 11.sp)
        }
        // Between two columns of seats the street goes under the pot.
        if (narrow) Text("${view.street.title} · 盲注 ${view.smallBlind}/${view.bigBlind}", color = FeltInk.Muted, fontSize = 11.sp)
        if (view.pots.size > 1)
            Text(view.pots.mapIndexed { i, p -> (if (i == 0) "主池 " else "边池 $i ") + p.amount }.joinToString(" · "),
                color = FeltInk.Muted, fontSize = 10.5.sp, textAlign = TextAlign.Center)
        if (view.street == HoldemStreet.SETTLED)
            view.results.forEach { Text(it.withNames(view.seats.size, nameOf), color = FeltInk.Ink, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
        else if (showLog) view.log.lastOrNull()?.let { Text(it.withNames(view.seats.size, nameOf), color = FeltInk.Muted, fontSize = 10.5.sp, maxLines = if (narrow) 2 else 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
    }
}

@Composable
private fun HeMySeat(view: HoldemView, seat: HoldemSeatView, name: String, cardWidth: Dp, toppedUp: Boolean, compact: Boolean = false) {
    val net = view.lastResults.getOrNull(seat.seat)?.takeIf { view.street == HoldemStreet.SETTLED && seat.inHand }
    FeltMySeat(
        name, "余额", "${seat.stack}", modifier = Modifier.chipSource(seat.seat, seat.handBet), turn = view.active == seat.seat, winner = (net ?: 0) > 0,
        tags = { view.roles(seat.seat).forEach { FeltTag(it, gold = it == "庄") } },
        net = net, resultText = net?.let { handResultText(it) }, compact = compact,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (seat.inHand) CardRow(seat.cards ?: List(2) { null }, Modifier.widthIn(max = cardWidth * 1.9f).outOfPlay(seat.folded), cardWidth = cardWidth, overlap = .15f, faceUp = seat.cards != null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    seat.status()?.let { FeltTag(it, bad = seat.folded) }
                    seat.handName?.let { FeltTag(it, gold = (net ?: 0) > 0, muted = seat.folded) }
                    if (toppedUp && view.street == HoldemStreet.SETTLED) FeltTag("已补码")
                }
                if (seat.inHand && !seat.folded && view.street != HoldemStreet.SETTLED && (seat.streetBet > 0 || seat.lastAction != null))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        FeltBetBadge(seat.streetBet, seat.lastAction, large = true)
                        if (seat.handBet > seat.streetBet) Text("本手共下 ${seat.handBet}", color = FeltInk.Muted, fontSize = 11.sp)
                    }
                else if (seat.handBet > 0 && view.street != HoldemStreet.SETTLED) Text("本手共下 ${seat.handBet}", color = FeltInk.Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun HeControls(
    view: HoldemView,
    nameOf: (Int) -> String,
    me: Int?,
    canAct: Boolean,
    message: String,
    onMove: (HoldemMove) -> Unit,
    brokeHint: String,
    onTopUp: (() -> Unit)?,
    onScores: (() -> Unit)?,
    showReady: Boolean,
) {
    val mine = me?.let { view.seats[it] }
    val actions = if (canAct) view.actions else emptyList()
    val myTurn = me != null && view.active == me && actions.isNotEmpty()
    var confirmAllIn by remember { mutableStateOf(false) }
    val raise = actions.filterIsInstance<HoldemMove.Raise>().firstOrNull()
    var composing by rememberSaveable(view.hand, view.street, view.active) { mutableStateOf(false) }
    var amount by rememberSaveable(view.hand, view.street, view.active) { mutableIntStateOf(view.minRaiseTo) }
    val heading = when {
        view.street == HoldemStreet.SETTLED -> {
            val winners = view.seats.filter { (view.lastResults.getOrNull(it.seat) ?: 0) > 0 }
            val mineNet = mine?.takeIf { it.inHand }?.let { view.lastResults.getOrNull(it.seat) }
            val head = when (winners.size) {
                0 -> "第 ${view.hand} 手结束"
                1 -> listOfNotNull(nameOf(winners[0].seat), winners[0].handName, "赢 ${view.lastResults[winners[0].seat]}").joinToString(" ")
                else -> winners.joinToString(" · ") { "${nameOf(it.seat)} +${view.lastResults[it.seat]}" }
            }
            head + (mineNet?.let { " · 你 ${signedPoints(it)}" } ?: "")
        }
        mine?.broke == true -> "筹码不足大盲 ${view.bigBlind}"
        myTurn -> "轮到你" + if (view.toCall > 0) " · 跟注 ${view.toCall}" else " · 可以过牌"
        view.active >= 0 -> "${nameOf(view.active)} 行动中"
        else -> view.street.title
    }
    val detail = listOf(
        message,
        if (mine?.broke == true) brokeHint else "",
        if (showReady && view.street == HoldemStreet.SETTLED && HoldemMove.Next !in actions && view.seats.any { !it.ready && !it.broke }) "等待其他玩家准备下一手" else "",
    ).filter { it.isNotBlank() }.joinToString(" · ")
    if (confirmAllIn && mine != null)
        AlertDialog(
            onDismissRequest = { confirmAllIn = false },
            title = { Text("确认全下？") },
            text = { Text("将投入你的全部筹码 ${mine.stack}，之后本手无法再加注。") },
            confirmButton = {
                TextButton(onClick = { confirmAllIn = false; onMove(HoldemMove.AllIn) }) { Text("全下 ${mine.stack}", color = KBoardColors.error) }
            },
            dismissButton = { TextButton(onClick = { confirmAllIn = false }) { Text("取消") } },
        )
    if (view.street == HoldemStreet.SETTLED) {
        SettleBar(heading, detail, "盲注 ${view.smallBlind}/${view.bigBlind}", seated = mine != null && !mine.broke && canAct, canNext = HoldemMove.Next in actions,
            onNext = { onMove(HoldemMove.Next) }, onScores = onScores)
        if (mine?.broke == true && onTopUp != null)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        return
    }
    TurnLine(heading, detail, Modifier.padding(top = 8.dp), warning = mine?.broke == true)
    when {
        myTurn && composing && raise != null -> {
            val low = view.minRaiseTo
            val high = maxOf(low, view.maxRaiseTo)
            val shown = amount.coerceIn(low, high)
            val pot = view.pots.sumOf { it.amount }
            val already = mine?.streetBet ?: 0
            // A pot-sized raise: call first, then put in the given share of the pot that call makes.
            fun potRaise(share: Double) = view.toCall + ((pot + view.toCall) * share).toInt() + already
            val presets = listOfNotNull(
                "最小" to low,
                ("⅓ 池" to potRaise(1 / 3.0)).takeIf { it.second in low..high },
                ("½ 池" to potRaise(.5)).takeIf { it.second in low..high },
                ("¾ 池" to potRaise(.75)).takeIf { it.second in low..high },
                ("1 池" to potRaise(1.0)).takeIf { it.second in low..high },
                "全部" to high,
            ).distinctBy { it.second }
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { (label, v) -> TableChoice(label, "$v", true, Modifier.widthIn(min = 70.dp), selected = v == shown) { amount = v } }
                }
                // Drag for any amount; it snaps to whole big blinds except at the two ends.
                if (high > low) androidx.compose.material3.Slider(
                    value = shown.toFloat(),
                    onValueChange = { raw ->
                        val v = raw.toInt()
                        val step = view.bigBlind.coerceAtLeast(1)
                        amount = if (v <= low || v >= high) v.coerceIn(low, high) else (v / step * step).coerceIn(low, high)
                    },
                    valueRange = low.toFloat()..high.toFloat(),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "下注金额 $shown" },
                    colors = androidx.compose.material3.SliderDefaults.colors(
                        thumbColor = KBoardColors.amber, activeTrackColor = KBoardColors.amber,
                        inactiveTrackColor = KBoardColors.amber.copy(alpha = .25f),
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val step = view.bigBlind
                    TableChoice("−", null, shown > low, Modifier.width(52.dp).height(52.dp)) { amount = (shown - step).coerceAtLeast(low) }
                    TableChoice("+", null, shown < high, Modifier.width(52.dp).height(52.dp)) { amount = (shown + step).coerceAtMost(high) }
                    PrimaryAction(if (view.toCall == 0 && (mine?.streetBet ?: 0) == 0) "下注 $shown" else "加注到 $shown", null, true, Modifier.weight(1f)) {
                        composing = false
                        // Raising to everything you have is an all-in, and gets the same confirmation.
                        if (shown >= (mine?.stack ?: 0) + (mine?.streetBet ?: 0) && HoldemMove.AllIn in actions) confirmAllIn = true
                        else onMove(HoldemMove.Raise(shown))
                    }
                }
                TableChoice("取消", null, true, Modifier.fillMaxWidth()) { composing = false }
            }
        }
        myTurn -> {
            // One row keeps the felt tall enough for a full ring of opponents. Checking or calling is the one gold
            // button; only when neither is possible (a short stack) does the all-in take that place.
            val allInIsMain = HoldemMove.Check !in actions && HoldemMove.Call !in actions && HoldemMove.AllIn in actions
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                TableChoice("弃牌", null, HoldemMove.Fold in actions, Modifier.weight(.8f).height(56.dp)) { onMove(HoldemMove.Fold) }
                when {
                    HoldemMove.Check in actions -> PrimaryAction("过牌", null, true, Modifier.weight(1.1f)) { onMove(HoldemMove.Check) }
                    allInIsMain -> TableChoice("跟注", "${view.toCall}", false, Modifier.weight(1.1f).height(56.dp)) {}
                    else -> PrimaryAction("跟注", "${view.toCall}", HoldemMove.Call in actions, Modifier.weight(1.1f)) { onMove(HoldemMove.Call) }
                }
                TableChoice(if (view.toCall == 0) "下注" else "加注", raise?.let { "至少 ${view.minRaiseTo}" }, raise != null, Modifier.weight(1.1f).height(56.dp)) {
                    amount = view.minRaiseTo
                    if (view.rules.limit == BettingLimit.FIXED_LIMIT && raise != null) onMove(raise) else composing = true
                }
                if (allInIsMain) PrimaryAction("全下", mine?.let { "${it.stack}" }, true, Modifier.weight(.9f)) { confirmAllIn = true }
                else TableChoice("全下", mine?.let { "${it.stack}" }, HoldemMove.AllIn in actions, Modifier.weight(.8f).height(56.dp)) { confirmAllIn = true }
            }
        }
        mine?.broke == true && onTopUp != null ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        else -> Spacer(Modifier.height(4.dp))
    }
}

/** Opponents' two cards, face up or down, always take this room. */
private val SEAT_CARD = 18.dp
private val SEAT_CARDS_WIDTH = 30.dp
