package com.kc.board.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import com.kc.board.shared.table.TableGame
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.deal.zhajinhua.*

/**
 * The 炸金花 table, shared by local play and nearby rooms. Only [view] (one seat's knowledge) is rendered:
 * unseen cards stay card backs, including the viewer's own until they look.
 */
@Composable
internal fun ZhajinhuaTableView(
    view: ZhajinhuaView,
    names: List<String>,
    computers: Set<Int>,
    mode: String,
    canAct: Boolean,
    message: String,
    onMove: (ZhajinhuaMove) -> Unit,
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
    val me = view.viewer.takeIf { it in view.seats.indices }
    fun nameOf(seat: Int) = names.getOrElse(seat) { "${seat + 1} 号位" }
    // Once settled the score sheet sits beside "下一手" in the settle bar instead of in the dock.
    val dock = actions + listOfNotNull(onScores?.takeUnless { view.phase == ZhajinhuaPhase.SETTLED }?.let { DockAction("计分", TableIcon.LOG, onClick = it) })
    val fullMenu = menu + MenuEntry("对局规则", onClick = onRules)
    Column(Modifier.fillMaxSize()) {
        TableTopBar("炸金花", mode, onBack, onRules)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Wide screens put the controls beside the felt: under it, the big touch buttons would leave a strip of felt.
            val wide = maxWidth > maxHeight * 1.25f && maxWidth >= 560.dp
            val tablet = maxWidth >= 600.dp
            val tall = maxHeight >= 700.dp
            if (wide)
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScaledFelt(Modifier.weight(1.45f).fillMaxHeight()) { ZjFelt(view, ::nameOf, computers, me, compact = true, toppedUp, showReady, ring = true, it) }
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                        ZjControls(view, ::nameOf, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady)
                        DockIcons(dock, fullMenu)
                    }
                }
            else
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ScaledFelt(Modifier.weight(1f).fillMaxWidth().padding(top = 2.dp)) { ZjFelt(view, ::nameOf, computers, me, compact = !tall, toppedUp, showReady, ring = tablet, it) }
                    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                        ZjControls(view, ::nameOf, me, canAct, message, onMove, brokeHint, onTopUp, onScores, showReady)
                        DockIcons(dock, fullMenu)
                    }
                    Spacer(Modifier.height(6.dp))
                }
        }
    }
}

private fun ZhajinhuaSeatView.status(view: ZhajinhuaView): String? = when {
    broke -> "筹码不足"
    !inHand -> "旁观本手"
    lost -> "比牌输"
    folded -> "弃牌"
    view.phase == ZhajinhuaPhase.SETTLED -> null
    seen -> "已看牌"
    else -> "闷牌"
}

@Composable
private fun ZjFelt(
    view: ZhajinhuaView, nameOf: (Int) -> String, computers: Set<Int>, me: Int?, compact: Boolean,
    toppedUp: Set<Int>, showReady: Boolean, ring: Boolean, modifier: Modifier,
) {
    FeltSurface(modifier, TableGame.ZHAJINHUA) { ChipFlightLayer(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tight = compact && maxHeight < 380.dp
            val feltWidth = maxWidth
            // Opponents in playing order from the player's left, so the table reads clockwise around them.
            val n = view.seats.size
            val anchor = me ?: -1
            val clockwise = (1..n).map { view.seats[(anchor + it + n) % n] }.filter { it.seat != me }
            if (ring && clockwise.size >= 3 && maxWidth >= 360.dp && maxHeight >= 380.dp) {
                ZjRing(view, clockwise, nameOf, computers, me, toppedUp, showReady)
                return@BoxWithConstraints
            }
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = if (tight) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val others = view.seats.filter { it.seat != me }
                    val columns = when { others.size <= 2 -> maxOf(1, others.size); others.size <= 3 && feltWidth >= 330.dp -> 3; feltWidth >= 330.dp && others.size >= 4 -> 3; else -> 2 }
                    others.chunked(columns).forEach { row ->
                        EqualHeightRow(columns, row.size, 6.dp, centered = true) { i, cell ->
                            ZjSeat(view, row[i], nameOf(row[i].seat), row[i].seat in computers, if (tight) 20.dp else 24.dp,
                                row[i].seat in toppedUp, showReady, cell)
                        }
                    }
                    ZjLog(view, nameOf)
                }
                // Pot and round are pinned so the scroll edge never cuts them; the action log scrolls with the seats.
                ZjPot(view)
                if (me != null) ZjMySeat(view, view.seats[me], nameOf(me), if (tight) 40.dp else 54.dp, me in toppedUp, compact = tight)
            }
        }
    } }
}

/** A wide felt seats them round it: one on the left, the rest across the top, one on the right. */
@Composable
private fun ZjRing(view: ZhajinhuaView, clockwise: List<ZhajinhuaSeatView>, nameOf: (Int) -> String, computers: Set<Int>, me: Int?, toppedUp: Set<Int>, showReady: Boolean) {
    val top = clockwise.subList(1, clockwise.size - 1)
    @Composable
    fun seat(s: ZhajinhuaSeatView, modifier: Modifier) = ZjSeat(view, s, nameOf(s.seat), s.seat in computers, 24.dp, s.seat in toppedUp, showReady, modifier)
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            EqualHeightRow(top.size, top.size, 6.dp, Modifier.fillMaxWidth(if (top.size <= 2) .3f * top.size + .04f else 1f)) { i, cell -> seat(top[i], cell) }
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            seat(clockwise.first(), Modifier.weight(.3f))
            Column(Modifier.weight(.4f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ZjPot(view)
                view.log.lastOrNull()?.let {
                    Text(it.withNames(view.seats.size, nameOf), color = FeltInk.Ink, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
            seat(clockwise.last(), Modifier.weight(.3f))
        }
        if (me != null) ZjMySeat(view, view.seats[me], nameOf(me), 54.dp, me in toppedUp)
    }
}

@Composable
private fun ZjSeat(
    view: ZhajinhuaView, seat: ZhajinhuaSeatView, name: String, computer: Boolean, cardWidth: Dp,
    toppedUp: Boolean, showReady: Boolean, modifier: Modifier,
) {
    val active = view.active == seat.seat
    val out = seat.folded || seat.lost
    val settledNet = view.lastResults.getOrNull(seat.seat)?.takeIf { view.phase == ZhajinhuaPhase.SETTLED && seat.inHand }
    val betting = view.phase != ZhajinhuaPhase.SETTLED
    FeltSeatFrame(active, modifier.chipSource(seat.seat, seat.stake), winner = (settledNet ?: 0) > 0) {
        FeltSeatHeader(name + if (computer && !name.startsWith("电脑") && !name.startsWith("AI")) " · 电脑" else "", "${seat.balance}", out = out)
        // Status on the left, the three cards on the right: keeps each opponent to three short lines.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (view.dealer == seat.seat) FeltTag("庄", gold = true, small = true)
                    seat.status(view)?.let { FeltTag(it, bad = seat.folded || seat.lost, small = true) }
                }
                val net = view.lastResults.getOrNull(seat.seat)
                when {
                    view.phase == ZhajinhuaPhase.SETTLED && net != null && seat.inHand ->
                        Text(signedPoints(net) + if (showReady && seat.ready) " ✓" else "", color = netColor(net),
                            fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    // The stake and last action get their own bright badge below the cards.
                    betting && seat.inHand && !out -> Unit
                    seat.inHand && seat.stake > 0 -> Text("已下 ${seat.stake}", color = FeltInk.Muted, fontSize = 10.sp, maxLines = 1)
                    showReady && view.phase == ZhajinhuaPhase.SETTLED && seat.ready -> Text("已准备", color = FeltInk.Muted, fontSize = 10.sp)
                }
                if (toppedUp && view.phase == ZhajinhuaPhase.SETTLED) FeltTag("已补码", small = true)
            }
            val shown = seat.cards
            // A folded or beaten hand that nobody saw needs no card backs; the room goes to the status tags.
            if (seat.inHand && (shown != null || !(seat.folded || seat.lost)))
                CardRow(shown ?: List(3) { null }, Modifier.width(cardWidth * 2f).outOfPlay(out && shown == null), cardWidth = cardWidth, overlap = .5f, faceUp = shown != null)
        }
        // Cards turned face up are shown in full even if their seat folded or lost: everyone wants to see them.
        seat.handName?.let { FeltTag(it, gold = view.winner == seat.seat, muted = out && seat.cards == null, small = true) }
        if (betting && seat.inHand && !out) FeltBetBadge(seat.stake, zjLastAction(view, seat.seat), amountLabel = "已下")
    }
}

/**
 * A seat's latest betting action this hand, read from the public log ("2 号位 跟注 20" and so on), in the engine's
 * wording ([shortBetAction] shortens it). Null before the seat has acted. Reading the log keeps the wire format as it is.
 */
internal fun zjLastAction(view: ZhajinhuaView, seat: Int): String? {
    val prefix = "${seat + 1} 号位 "
    for (line in view.log.asReversed()) {
        if (line.contains("手开始")) return null
        if (!line.startsWith(prefix)) continue
        val act = line.removePrefix(prefix)
        return when {
            act.contains("比牌") -> "比牌"
            act.startsWith("加注到 ") -> "加注到 " + act.removePrefix("加注到 ").substringBefore("（").trim()
            act.startsWith("跟注 ") || act == "看牌" || act == "弃牌" -> act
            else -> continue   // 准备好了 and the like
        }
    }
    return null
}

@Composable
private fun ZjPot(view: ZhajinhuaView) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.potTarget().semantics { contentDescription = "底池 ${view.pot}" }) {
            if (view.pot > 0) ChipStack(view.pot, chipSize = 24.dp)
            Text("底池 ${view.pot}", color = FeltInk.Gold, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        val r = view.rules
        Text(
            if (view.phase == ZhajinhuaPhase.SETTLED) "第 ${view.hand} 手结束"
            else "第 ${view.round}/${r.maxRounds} 轮 · 当前注 ${view.unit}（看牌后 ${view.unit * 2}）",
            color = FeltInk.Muted, fontSize = 11.5.sp, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ZjLog(view: ZhajinhuaView, nameOf: (Int) -> String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        view.log.takeLast(2).reversed().forEachIndexed { i, line ->
            Text(line.withNames(view.seats.size, nameOf), color = if (i == 0) FeltInk.Ink else FeltInk.Muted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** Engine logs say "2 号位"; show the seat's name instead. */
internal fun String.withNames(seats: Int, nameOf: (Int) -> String): String {
    var text = this
    for (seat in seats - 1 downTo 0) text = text.replace("${seat + 1} 号位", nameOf(seat))
    return text
}

@Composable
private fun ZjMySeat(view: ZhajinhuaView, seat: ZhajinhuaSeatView, name: String, cardWidth: Dp, toppedUp: Boolean, compact: Boolean = false) {
    val net = view.lastResults.getOrNull(seat.seat)?.takeIf { view.phase == ZhajinhuaPhase.SETTLED && seat.inHand }
    val won = (net ?: 0) > 0
    val out = seat.folded || seat.lost
    FeltMySeat(
        name, "余额", "${seat.balance}", modifier = Modifier.chipSource(seat.seat, seat.stake), turn = view.active == seat.seat, winner = won,
        tags = { if (view.dealer == seat.seat) FeltTag("庄", gold = true) },
        net = net, resultText = net?.let { handResultText(it) }, compact = compact,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (seat.inHand) CardRow(seat.cards ?: List(3) { null }, Modifier.widthIn(max = cardWidth * 2.4f).outOfPlay(out && seat.cards == null), cardWidth = cardWidth, overlap = .25f, faceUp = seat.cards != null)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    seat.status(view)?.let { FeltTag(it, bad = out) }
                    seat.handName?.let { FeltTag(it, gold = won, muted = out && seat.cards == null) }
                    if (toppedUp && view.phase == ZhajinhuaPhase.SETTLED) FeltTag("已补码")
                }
                if (seat.inHand && !out && view.phase != ZhajinhuaPhase.SETTLED)
                    FeltBetBadge(seat.stake, zjLastAction(view, seat.seat), large = true, amountLabel = "已下")
                else if (seat.inHand && seat.stake > 0)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        ChipStack(seat.stake, chipSize = 18.dp)
                        Text("已下 ${seat.stake}", color = FeltInk.Muted, fontSize = 11.sp)
                    }
                // The 闷牌 tag already says so; on a crowded table the line goes.
                if (!compact && seat.inHand && seat.cards == null && !seat.folded && !seat.lost)
                    Text("还没看牌", color = FeltInk.Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ZjControls(
    view: ZhajinhuaView,
    nameOf: (Int) -> String,
    me: Int?,
    canAct: Boolean,
    message: String,
    onMove: (ZhajinhuaMove) -> Unit,
    brokeHint: String,
    onTopUp: (() -> Unit)?,
    onScores: (() -> Unit)?,
    showReady: Boolean,
) {
    val mine = me?.let { view.seats[it] }
    val actions = if (canAct) view.actions else emptyList()
    var picking by rememberSaveable(view.hand, view.round, view.active) { mutableStateOf(false) }
    val myTurn = me != null && view.active == me && actions.isNotEmpty()
    val heading = when {
        view.phase == ZhajinhuaPhase.SETTLED -> {
            val mineNet = mine?.takeIf { it.inHand }?.let { view.lastResults.getOrNull(it.seat) }
            val head = if (view.winner >= 0)
                listOfNotNull(nameOf(view.winner), view.seats[view.winner].handName, "赢 ${view.pot}").joinToString(" ")
            else "第 ${view.hand} 手结束"
            head + (mineNet?.let { " · 你 ${signedPoints(it)}" } ?: "")
        }
        mine?.broke == true -> "筹码不足底注 ${view.rules.ante}"
        myTurn -> "轮到你" + if (view.callCost > 0) " · 跟注 ${view.callCost}" else ""
        view.active >= 0 -> "${nameOf(view.active)} 行动中"
        else -> "第 ${view.hand} 手"
    }
    val waitingNext = view.phase == ZhajinhuaPhase.SETTLED && view.seats.any { !it.ready && !it.broke && it.seat != me }
    val detail = listOf(
        message,
        if (mine?.broke == true) brokeHint else "",
        if (showReady && view.phase == ZhajinhuaPhase.SETTLED && waitingNext && ZhajinhuaMove.Next !in actions) "等待其他玩家准备下一手" else "",
        if (myTurn && mine?.seen == false && ZhajinhuaMove.Look !in actions && view.phase == ZhajinhuaPhase.BETTING)
            "前 ${view.rules.blindRounds} 轮必须闷牌" else "",
    ).filter { it.isNotBlank() }.joinToString(" · ")
    if (view.phase == ZhajinhuaPhase.SETTLED) {
        SettleBar(heading, detail, "底注 ${view.rules.ante}", seated = mine != null && !mine.broke && canAct, canNext = ZhajinhuaMove.Next in actions,
            onNext = { onMove(ZhajinhuaMove.Next) }, onScores = onScores)
        if (mine?.broke == true && onTopUp != null)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        return
    }
    TurnLine(heading, detail, Modifier.padding(top = 8.dp), warning = mine?.broke == true)
    when {
        myTurn && picking -> {
            val targets = actions.filterIsInstance<ZhajinhuaMove.Compare>()
            Text("选择比牌对象（花费 ${view.callCost.coerceAtMost(mine?.balance ?: 0)}，平局发起者输）", color = KBoardColors.mutedInk, fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                targets.forEach { t ->
                    val target = view.seats[t.target]
                    TableChoice(nameOf(t.target), if (target.seen) "已看牌" else "闷牌", true, Modifier.widthIn(min = 92.dp)) { picking = false; onMove(t) }
                }
                TableChoice("取消", null, true, Modifier.widthIn(min = 72.dp)) { picking = false }
            }
        }
        myTurn -> {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Calling is the one gold button; looking at the cards is a quieter choice beside it.
                    if (ZhajinhuaMove.Look in actions)
                        TableChoice("看牌", "之后跟注翻倍", true, Modifier.weight(1f).height(56.dp)) { onMove(ZhajinhuaMove.Look) }
                    PrimaryAction("跟注 ${view.callCost}", if (mine?.seen == true) "已看牌 · 当前注 ×2" else "闷牌 · 当前注", ZhajinhuaMove.Call in actions, Modifier.weight(1f)) {
                        onMove(ZhajinhuaMove.Call)
                    }
                }
                val raises = actions.filterIsInstance<ZhajinhuaMove.Raise>()
                // Up to four raises share the row evenly; more than that scroll.
                if (raises.isNotEmpty()) {
                    val fits = raises.size <= 4
                    Row(Modifier.fillMaxWidth().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState())), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        raises.forEach { r ->
                            // Same measure as the call button: what leaves your stack comes first, the stake it raises to second.
                            val cost = if (mine?.seen == true) r.unit * 2 else r.unit
                            TableChoice("付 $cost", "加注到 ${r.unit}", true, if (fits) Modifier.weight(1f) else Modifier.widthIn(min = 76.dp)) { onMove(r) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val compare = actions.any { it is ZhajinhuaMove.Compare }
                    // Folding sits at the left, outlined in red and away from the busy lower right.
                    TableChoice("弃牌", "放弃本手", ZhajinhuaMove.Fold in actions, Modifier.weight(1f), danger = true) { onMove(ZhajinhuaMove.Fold) }
                    TableChoice("比牌", if (compare) "选一位对手" else "第 ${view.rules.compareFromRound} 轮起", compare, Modifier.weight(1f)) { picking = true }
                }
            }
        }
        mine?.broke == true && onTopUp != null ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                PrimaryAction("补充筹码", "补到初始 ${view.rules.initialBalance}，记入计分器", true, Modifier.weight(1f), onClick = onTopUp)
            }
        else -> Spacer(Modifier.height(4.dp))
    }
}
