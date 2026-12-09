package com.kc.board.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.net.PartyController
import com.kc.board.net.PartyPhase
import com.kc.board.shared.party.LedgerMode
import com.kc.board.shared.party.LedgerOp
import com.kc.board.shared.party.PartyLedger
import com.kc.board.shared.party.PartyPlayer

/** Entry of the party scorer: the saved-ledger list, or one open ledger. Back steps from ledger to list to home. */
@Composable
internal fun PartyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { studioPrefs(context) }
    val controller = remember { PartyController.get(context) }
    val shared = controller.state
    var books by remember { mutableStateOf(PartyBooks.list(prefs)) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var inShared by rememberSaveable { mutableStateOf(false) }
    // Set when the person just asked to create/join: the book opens once the ledger arrives.
    var wantShared by remember { mutableStateOf(false) }
    var closedNotice by remember { mutableStateOf("") }
    val open = books.firstOrNull { it.meta.id == openId }
    val leave = {
        if (openId != null) { openId = null; books = PartyBooks.list(prefs) } else onBack()
    }
    BackHandler(onBack = leave)
    LaunchedEffect(shared.phase, shared.view != null) {
        if (wantShared && shared.phase == PartyPhase.CONNECTED && shared.view != null) {
            wantShared = false; inShared = true; closedNotice = ""
        } else if (inShared && shared.phase == PartyPhase.IDLE) {
            // Closed by the host or the server, or this phone left.
            inShared = false
            closedNotice = shared.message
            books = PartyBooks.list(prefs)
        }
    }
    if (inShared && shared.phase != PartyPhase.IDLE && shared.phase != PartyPhase.DISCOVERING) {
        SharedPartyBook(controller)
    } else if (open == null) {
        PartyList(
            books,
            onBack = onBack,
            onOpen = { openId = it.meta.id },
            onCreated = { book ->
                PartyBooks.save(prefs, book.meta, book.ledger)
                books = PartyBooks.list(prefs)
                openId = book.meta.id
            },
            onDelete = { PartyBooks.delete(prefs, it.meta.id); books = PartyBooks.list(prefs) },
            controller = controller,
            notice = if (closedNotice.isNotEmpty()) closedNotice else shared.message,
            onOnlineStarted = { wantShared = true; closedNotice = "" },
            onOpenShared = { inShared = true },
        )
    } else key(open.meta.id) { PartyBookScreen(open, prefs, leave) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PartyList(
    books: List<PartyBook>,
    onBack: () -> Unit,
    onOpen: (PartyBook) -> Unit,
    onCreated: (PartyBook) -> Unit,
    onDelete: (PartyBook) -> Unit,
    controller: PartyController,
    notice: String,
    onOnlineStarted: () -> Unit,
    onOpenShared: () -> Unit,
) {
    val p = KBoardColors
    var onlineSheet by remember { mutableStateOf<OnlineSheet?>(null) }
    var creating by remember { mutableStateOf<LedgerMode?>(null) }
    var deleting by remember { mutableStateOf<PartyBook?>(null) }
    var full by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        StudioHeader("聚会记分", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (books.isEmpty()) PartyEmptyHero { creating = it }
            books.forEach { b ->
                val shape = RoundedCornerShape(16.dp)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(shape).background(p.panel).border(1.dp, p.divider, shape)
                        .combinedClickable(role = Role.Button, onLongClick = { deleting = b }, onClick = { onOpen(b) })
                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(b.meta.title, color = p.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${b.ledger.mode.label} · ${b.ledger.playerList.size} 人 · ${partyStamp(b.meta.created, "MM-dd HH:mm")}",
                            color = p.mutedInk, fontSize = 14.sp,
                        )
                        if (b.ledger.potOpen) Text("有未结底池 ${b.ledger.pot}", color = p.amber, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = { deleting = b }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.error)) {
                        Text("删除", fontSize = 15.sp)
                    }
                }
            }
            if (books.isNotEmpty()) Text("长按账本也可删除", color = p.mutedInk, fontSize = 13.sp)
            OnlinePartySection(controller.state, notice, { onlineSheet = it }, onOpenShared)
        }
        if (full) Text("最多保留 ${PartyBooks.MAX_BOOKS} 本，请先删除旧账本。", color = p.error, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        PrimaryAction("新建记分", null, true, Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            if (books.size >= PartyBooks.MAX_BOOKS) full = true else creating = LedgerMode.CHIPS
        }
    }
    when (onlineSheet) {
        OnlineSheet.HOST -> OnlineHostSheet(controller, onDismiss = { onlineSheet = null }, onStarted = { onlineSheet = null; onOnlineStarted() })
        OnlineSheet.JOIN -> OnlineJoinSheet(controller, onDismiss = { onlineSheet = null }, onStarted = { onlineSheet = null; onOnlineStarted() })
        null -> {}
    }
    creating?.let { mode -> NewPartySheet(mode, onDismiss = { creating = null }) { creating = null; onCreated(it) } }
    deleting?.let { b ->
        ConfirmDialog(
            "删除账本", "删除「${b.meta.title}」后无法恢复。", "删除", destructive = true,
            onConfirm = { onDelete(b); deleting = null; full = false }, onDismiss = { deleting = null },
        )
    }
}

@Composable
internal fun ConfirmDialog(title: String, body: String, confirm: String, destructive: Boolean = false, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val p = KBoardColors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.mutedInk,
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = { Text(body, fontSize = 16.sp, lineHeight = 23.sp) },
        confirmButton = {
            TextButton(onConfirm, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = if (destructive) p.error else p.amber)) {
                Text(confirm, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.mutedInk)) { Text("取消", fontSize = 16.sp) }
        },
    )
}

// ---- new ledger ----

internal val CHIP_PRESETS = listOf(500, 1000, 2000, 5000)

@Composable
internal fun Stepper(value: Int, onChange: (Int) -> Unit, min: Int, max: Int, label: String) {
    val p = KBoardColors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = p.ink, fontSize = 16.sp)
        TableChoice("−", null, value > min, Modifier.width(56.dp)) { onChange(value - 1) }
        Text(value.toString(), Modifier.widthIn(min = 52.dp), color = p.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        TableChoice("+", null, value < max, Modifier.width(56.dp)) { onChange(value + 1) }
    }
}

@Composable
private fun NewPartySheet(initial: LedgerMode, onDismiss: () -> Unit, onCreate: (PartyBook) -> Unit) {
    val p = KBoardColors
    var modeIdx by remember { mutableIntStateOf(if (initial == LedgerMode.CHIPS) 0 else 1) }
    val names = remember { mutableStateListOf("玩家1", "玩家2", "玩家3", "玩家4") }
    var chipIdx by remember { mutableIntStateOf(1) }
    var custom by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    val mode = if (modeIdx == 0) LedgerMode.CHIPS else LedgerMode.POINTS
    val chips = if (chipIdx < CHIP_PRESETS.size) CHIP_PRESETS[chipIdx] else custom.toIntOrNull() ?: 0
    val problems = nameProblems(names)
    val chipsOk = mode == LedgerMode.POINTS || chips in 1..1_000_000
    val ready = problems.all { it == null } && chipsOk
    StudioSheet(
        "新建记分", onDismiss, "开始记分",
        onConfirm = {
            val now = System.currentTimeMillis()
            val ledger = PartyLedger.create(mode, names.map { it.trim() }, if (mode == LedgerMode.CHIPS) chips else 1000)
            if (ledger != null) onCreate(PartyBook(PartyMeta(PartyBooks.newId(now), title.trim().ifEmpty { defaultPartyTitle(now) }.take(30), now), ledger))
        },
        confirmEnabled = ready,
    ) {
        Text("模式", color = p.mutedInk, fontSize = 14.sp)
        ActionChoices(listOf("筹码（下注收池）", "积分（每局得分）"), modeIdx, 120.dp) { modeIdx = it }
        Stepper(names.size, { n ->
            if (n > names.size) {
                var k = 1
                while ("玩家$k" in names) k++
                names.add("玩家$k")
            } else names.removeAt(names.lastIndex)
        }, 2, PartyLedger.MAX_PLAYERS, "人数")
        names.forEachIndexed { i, n ->
            OutlinedTextField(
                n, { names[i] = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("玩家 ${i + 1}") },
                isError = problems[i] != null, supportingText = problems[i]?.let { m -> { Text(m) } },
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 17.sp),
            )
        }
        if (mode == LedgerMode.CHIPS) {
            Text("初始筹码", color = p.mutedInk, fontSize = 14.sp)
            ActionChoices(CHIP_PRESETS.map { it.toString() } + "自定义", chipIdx, 52.dp) { chipIdx = it }
            if (chipIdx == CHIP_PRESETS.size)
                AmountField(custom, { custom = it }, "自定义筹码", isError = !chipsOk, error = "请输入 1 到 1000000")
        }
        OutlinedTextField(
            title, { title = it.take(30) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("标题（可选）") }, placeholder = { Text(defaultPartyTitle(System.currentTimeMillis())) },
        )
    }
}

@Composable
internal fun AmountField(value: String, onChange: (String) -> Unit, label: String, isError: Boolean = false, error: String? = null) {
    OutlinedTextField(
        value, { onChange(it.filter(Char::isDigit).take(9)) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, isError = isError, supportingText = if (isError && error != null) ({ Text(error) }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    )
}

// ---- one ledger ----

private sealed interface PartySheet {
    data class Player(val id: Int) : PartySheet
    object Collect : PartySheet
    object Round : PartySheet
    object History : PartySheet
    object Settle : PartySheet
    data class Result(val lines: List<String>) : PartySheet
}

private enum class PartyConfirm { UNDO, VOID }

/** A saved single-device ledger: every change is written to the books. */
@Composable
private fun PartyBookScreen(book: PartyBook, prefs: android.content.SharedPreferences, onBack: () -> Unit) {
    val ledger = book.ledger
    var rev by remember { mutableIntStateOf(0) }
    // Every change goes through apply(); the revision only tells Compose to read the ledger again.
    val apply: (LedgerOp) -> Boolean = { op ->
        val ok = ledger.apply(op, System.currentTimeMillis())
        if (ok) { PartyBooks.save(prefs, book.meta, ledger); rev++ }
        ok
    }
    PartyBookBody(
        ledger, book.meta.title, rev, apply, ledger.canUndo,
        onUndo = { if (ledger.undo()) { PartyBooks.save(prefs, book.meta, ledger); rev++ } },
        shared = null, onBack = onBack,
    )
}

/** Who is who on a shared ledger; absent for a single-device one. */
internal class PartyShared(val me: Int?, val online: Set<Int>, val bound: Set<Int>, val faces: Map<Int, String> = emptyMap())

/**
 * The ledger page, for both saved and shared ledgers. [revision] changes whenever [ledger] was changed
 * (shared ledgers replace the object, saved ones mutate it), so the page reads it again.
 */
@Composable
internal fun PartyBookBody(
    ledger: PartyLedger,
    title: String,
    revision: Int,
    apply: (LedgerOp) -> Boolean,
    canUndo: Boolean,
    onUndo: () -> Unit,
    shared: PartyShared?,
    onBack: () -> Unit,
    header: @Composable ColumnScope.() -> Unit = {},
) {
    val p = KBoardColors
    var sheet by remember { mutableStateOf<PartySheet?>(null) }
    var confirm by remember { mutableStateOf<PartyConfirm?>(null) }
    val chipsMode = ledger.mode == LedgerMode.CHIPS
    @Suppress("UNUSED_VARIABLE") val tick = revision
    val players = ledger.playerList
    val pot = ledger.pot
    val lastText = ledger.history.lastOrNull()?.text
    // Players another phone plays as: only that phone may bet, top up or transfer for them.
    fun lockedFor(id: Int) = shared != null && id in shared.bound && id != shared.me

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        StudioHeader(title, onBack)
        header()
        Text(
            if (chipsMode) "第 ${ledger.round} 轮 · 底池 $pot" else "第 ${ledger.round} 局 · 累计分",
            color = if (chipsMode) p.amber else p.mutedInk, fontSize = 22.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        // Before anyone has bet, say what tapping a player does: the cards look like plain read-outs otherwise.
        if (chipsMode && pot == 0) Text("点玩家下注、补码或转账", color = p.mutedInk, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (chipsMode) {
                players.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach {
                            PlayerCard(it, Modifier.weight(1f), mine = shared?.me == it.id, online = shared != null && it.id in shared.online, face = shared?.faces?.get(it.id)) { sheet = PartySheet.Player(it.id) }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                players.forEach { pl ->
                    val shape = RoundedCornerShape(14.dp)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(shape).background(p.panel).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerName(pl.name, shared?.me == pl.id, shared != null && pl.id in shared.online, 20.sp, Modifier.weight(1f), shared?.faces?.get(pl.id))
                        Text(signedPoints(pl.net), color = partyNetColor(pl.net), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TableChoice("撤销", null, canUndo, Modifier.weight(1f)) { confirm = PartyConfirm.UNDO }
            TableChoice("历史", null, true, Modifier.weight(1f)) { sheet = PartySheet.History }
            TableChoice("结算", null, true, Modifier.weight(1f)) { sheet = PartySheet.Settle }
            if (chipsMode) TableChoice("作废本轮", null, pot > 0, Modifier.weight(1f), danger = true) { confirm = PartyConfirm.VOID }
        }
        if (chipsMode) PrimaryAction("收池", if (pot > 0) "底池 $pot" else "先下注再收池", pot > 0, Modifier.fillMaxWidth().padding(vertical = 10.dp)) { sheet = PartySheet.Collect }
        else PrimaryAction("记一局", null, true, Modifier.fillMaxWidth().padding(vertical = 10.dp)) { sheet = PartySheet.Round }
    }

    val close = { sheet = null }
    when (val s = sheet) {
        is PartySheet.Player -> players.firstOrNull { it.id == s.id }?.let { pl ->
            PlayerSheet(pl, players.filter { it.id != pl.id }, ledger.initialChips, apply, close, locked = lockedFor(pl.id))
        }
        PartySheet.Collect -> CollectSheet(players, pot, apply, close) { sheet = PartySheet.Result(it) }
        PartySheet.Round -> RoundSheet(players, apply, close)
        PartySheet.History -> StudioSheet("历史记录", close, null, {}, cancel = "关闭") {
            val entries = ledger.history.asReversed()
            if (entries.isEmpty()) Text("还没有记录", color = p.mutedInk, fontSize = 16.sp)
            entries.forEach { e ->
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(partyStamp(e.time, "HH:mm"), Modifier.width(56.dp), color = p.mutedInk, fontSize = 15.sp)
                    Text(e.text, Modifier.weight(1f), color = p.ink, fontSize = 16.sp, lineHeight = 22.sp)
                }
            }
        }
        PartySheet.Settle -> SettleSheet(title, ledger, close)
        is PartySheet.Result -> StudioSheet("分配结果", close, null, {}, cancel = "完成") {
            s.lines.forEach { Text(it, color = p.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
        }
        null -> {}
    }
    when (confirm) {
        PartyConfirm.UNDO -> ConfirmDialog(
            "撤销上一步", "撤销「${lastText ?: ""}」？", "撤销", destructive = true,
            onConfirm = { onUndo(); confirm = null },
            onDismiss = { confirm = null },
        )
        PartyConfirm.VOID -> ConfirmDialog(
            "作废本轮", "本轮底池 $pot 将按各自下注退回，轮数加一。", "作废本轮", destructive = true,
            onConfirm = { apply(LedgerOp.VoidRound); confirm = null },
            onDismiss = { confirm = null },
        )
        null -> {}
    }
}

/** Player name with "（我）" and an online dot on shared ledgers. */
@Composable
private fun PlayerName(name: String, mine: Boolean, online: Boolean, size: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier,
                       face: String? = null) {
    val p = KBoardColors
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (online) Box(Modifier.padding(end = 6.dp).size(8.dp).clip(RoundedCornerShape(4.dp)).background(p.jade))
        if (face != null) Box(Modifier.padding(end = 6.dp)) { MemberAvatar(face, (size.value * 1.4f).dp) }
        Text(
            if (mine) "$name（我）" else name, Modifier.weight(1f, fill = false), color = p.ink, fontSize = size,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun partyNetColor(v: Int) = KBoardColors.let { if (v > 0) it.jade else if (v < 0) it.error else it.ink }

@Composable
private fun PlayerCard(pl: PartyPlayer, modifier: Modifier, mine: Boolean, online: Boolean, face: String? = null, onClick: () -> Unit) {
    val p = KBoardColors
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.heightIn(min = 104.dp).clip(shape).background(p.panel).border(1.dp, if (pl.bet > 0) p.amber else p.divider, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        PlayerName(pl.name, mine, online, 17.sp, face = face)
        Text(pl.balance.toString(), color = p.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text("本轮已下 ${pl.bet}", color = if (pl.bet > 0) p.amber else p.mutedInk, fontSize = 14.sp)
        if (pl.borrowed > 0) Text("借入 ${pl.borrowed}", color = p.error, fontSize = 14.sp)
    }
}

@Composable
private fun PlayerSheet(pl: PartyPlayer, others: List<PartyPlayer>, initial: Int, apply: (LedgerOp) -> Boolean, onDismiss: () -> Unit, locked: Boolean = false) {
    val p = KBoardColors
    var tab by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var to by remember { mutableStateOf<Int?>(null) }
    val amount = text.toIntOrNull() ?: 0
    val short = tab != 1 && amount > pl.balance
    val valid = amount >= 1 && !short && (tab != 2 || to != null) && amount <= PartyLedger.MAX_AMOUNT
    val label = listOf("下注", "补码", "转账")[tab] + if (amount > 0) " $amount" else ""
    if (locked) {
        StudioSheet(pl.name, onDismiss, null, {}, cancel = "关闭") {
            Text("余额 ${pl.balance} · 本轮已下 ${pl.bet}" + if (pl.borrowed > 0) " · 借入 ${pl.borrowed}" else "", color = p.mutedInk, fontSize = 16.sp)
            Text("只有本人可以操作", color = p.amber, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("下注、补码和转账只能由这位玩家自己的手机完成。", color = p.mutedInk, fontSize = 14.sp)
        }
        return
    }
    StudioSheet(
        pl.name, onDismiss, label,
        onConfirm = {
            val op = when (tab) {
                0 -> LedgerOp.Bet(pl.id, amount)
                1 -> LedgerOp.TopUp(pl.id, amount)
                else -> LedgerOp.Transfer(pl.id, to ?: return@StudioSheet, amount)
            }
            if (apply(op)) onDismiss()
        },
        confirmEnabled = valid,
    ) {
        Text("余额 ${pl.balance} · 本轮已下 ${pl.bet}" + if (pl.borrowed > 0) " · 借入 ${pl.borrowed}" else "", color = p.mutedInk, fontSize = 16.sp)
        ActionChoices(listOf("下注", "补码", "转给别人"), tab, 80.dp) { tab = it; text = "" }
        if (tab == 2) {
            Text("转给", color = p.mutedInk, fontSize = 14.sp)
            others.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { o -> TableChoice(o.name, null, true, Modifier.weight(1f), selected = to == o.id) { to = o.id } }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        val quick = listOf(10, 50, 100, 500, 1000).let { if (tab == 1) listOf(initial / 2, initial, initial * 2).filter { it > 0 }.distinct() else it }
        quick.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { q -> TableChoice("$q", null, tab == 1 || q <= pl.balance, Modifier.weight(1f), selected = amount == q) { text = q.toString() } }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (tab == 0 && pl.balance > 0) TableChoice("全下 ${pl.balance}", null, true, Modifier.fillMaxWidth()) { text = pl.balance.toString() }
        AmountField(text, { text = it }, "金额", isError = short, error = if (tab == 0) "余额不足，可先补码" else "余额不足")
        if (tab == 1) Text("补码记为借入，结算时会扣除。", color = p.mutedInk, fontSize = 14.sp)
    }
}

@Composable
private fun CollectSheet(players: List<PartyPlayer>, pot: Int, apply: (LedgerOp) -> Boolean, onDismiss: () -> Unit, onDone: (List<String>) -> Unit) {
    val p = KBoardColors
    val winners = remember { mutableStateListOf<Int>() }
    val n = winners.size
    val share = if (n > 0) pot / n else 0
    val extra = if (n > 0) pot % n else 0
    fun gain(i: Int) = share + if (i < extra) 1 else 0
    StudioSheet(
        "收池 $pot", onDismiss, "确认收池",
        onConfirm = {
            val order = winners.toList()
            val lines = order.mapIndexed { i, id -> "${players.first { it.id == id }.name} +${gain(i)}" }
            if (apply(LedgerOp.Collect(order))) onDone(lines)
        },
        confirmEnabled = n > 0,
    ) {
        Text("选择赢家，可多选平分", color = p.mutedInk, fontSize = 15.sp)
        players.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { pl ->
                    TableChoice(pl.name, null, true, Modifier.weight(1f), selected = pl.id in winners) {
                        if (pl.id in winners) winners.remove(pl.id) else winners.add(pl.id)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (n > 0) {
            winners.forEachIndexed { i, id -> Text("${players.first { it.id == id }.name} +${gain(i)}", color = p.jade, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            if (extra > 0) Text("无法整除，余 $extra 按点选顺序每人多分 1", color = p.mutedInk, fontSize = 14.sp)
        }
    }
}

@Composable
private fun RoundSheet(players: List<PartyPlayer>, apply: (LedgerOp) -> Boolean, onDismiss: () -> Unit) {
    val p = KBoardColors
    var tab by remember { mutableIntStateOf(0) }
    // Doudizhu quick entry
    val parts = remember { mutableStateListOf<Int>().apply { addAll(players.take(3).map { it.id }) } }
    var landlord by remember { mutableStateOf<Int?>(null) }
    var wins by remember { mutableIntStateOf(0) }
    var base by remember { mutableIntStateOf(1) }
    var mult by remember { mutableIntStateOf(1) }
    // Free entry
    val vals = remember { mutableStateMapOf<Int, String>() }
    fun parse(s: String): Int? = if (s.isEmpty()) 0 else s.toIntOrNull()?.takeIf { kotlin.math.abs(it) <= PartyLedger.MAX_AMOUNT }
    val free = players.map { parse(vals[it.id] ?: "") }
    val sum = free.sumOf { it ?: 0 }
    val ids = players.map { it.id }.filter { it in parts }
    val landlordWins = wins == 0
    val unit = base * mult
    val farmers = ids.size - 1
    val dz: List<Pair<Int, Int>>? = if (landlord in ids && ids.size >= 2)
        ids.map { it to if (it == landlord) farmers * unit * (if (landlordWins) 1 else -1) else unit * (if (landlordWins) -1 else 1) } else null
    val op: LedgerOp? = if (tab == 0) landlord?.takeIf { dz != null }?.let { LedgerOp.Doudizhu(it, landlordWins, base, mult, ids) }
    else if (free.all { it != null } && sum == 0 && free.any { it != 0 }) LedgerOp.Round(players.map { it.id }.zip(free.map { it ?: 0 })) else null
    StudioSheet("记一局", onDismiss, "保存这一局", onConfirm = { if (op != null && apply(op)) onDismiss() }, confirmEnabled = op != null) {
        ActionChoices(listOf("斗地主", "自由录入"), tab, 100.dp) { tab = it }
        if (tab == 0) {
            if (players.size > 3) {
                Text("本局三位玩家", color = p.mutedInk, fontSize = 14.sp)
                players.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { pl ->
                            TableChoice(pl.name, null, true, Modifier.weight(1f), selected = pl.id in parts) {
                                if (pl.id in parts) { parts.remove(pl.id); if (landlord == pl.id) landlord = null } else parts.add(pl.id)
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Text("地主", color = p.mutedInk, fontSize = 14.sp)
            ids.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { id -> TableChoice(players.first { it.id == id }.name, null, true, Modifier.weight(1f), selected = landlord == id) { landlord = id } }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            ActionChoices(listOf("地主胜", "地主负"), wins, 100.dp) { wins = it }
            Stepper(base, { base = it }, 1, 1000, "底分")
            Stepper(mult, { mult = it }, 1, 1000, "倍数")
            if (dz != null) dz.forEach { (id, d) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(players.first { it.id == id }.name + if (id == landlord) "（地主）" else "", Modifier.weight(1f), color = p.ink, fontSize = 17.sp)
                    Text(signedPoints(d), color = partyNetColor(d), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            } else Text(if (ids.size < 2) "至少选两位玩家" else "请选择地主", color = p.mutedInk, fontSize = 15.sp)
        } else {
            players.forEachIndexed { i, pl ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(pl.name, Modifier.weight(1f), color = p.ink, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TableChoice("−", null, true, Modifier.width(48.dp)) { vals[pl.id] = ((free[i] ?: 0) - 1).toString() }
                    OutlinedTextField(
                        vals[pl.id] ?: "", { v -> vals[pl.id] = v.filter { it.isDigit() || it == '-' }.take(10) },
                        Modifier.width(96.dp), singleLine = true, isError = free[i] == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                        placeholder = { Text("0", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                    )
                    TableChoice("+", null, true, Modifier.width(48.dp)) { vals[pl.id] = ((free[i] ?: 0) + 1).toString() }
                }
            }
            Text(
                if (sum == 0) "合计 0" else "合计 ${signedPoints(sum)}，需要等于 0 才能保存",
                color = if (sum == 0) p.jade else p.error, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SettleSheet(title: String, ledger: PartyLedger, onDismiss: () -> Unit) {
    val p = KBoardColors
    val context = LocalContext.current
    val names = ledger.playerList.associate { it.id to it.name }
    val nets = ledger.nets(includePot = true)
    val pays = ledger.transfers()
    StudioSheet(
        "结算", onDismiss, "复制结算文字", cancel = "关闭",
        onConfirm = {
            val clip = context.getSystemService(ClipboardManager::class.java)
            clip?.setPrimaryClip(ClipData.newPlainText("settlement", settlementText(title, ledger)))
            Toast.makeText(context, if (clip != null) "已复制" else "复制失败", Toast.LENGTH_SHORT).show()
        },
    ) {
        if (ledger.potOpen) Text("底池 ${ledger.pot} 尚未收，结算按退回计算", color = p.amber, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text("净输赢", color = p.mutedInk, fontSize = 14.sp)
        nets.forEach { (id, n) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(names[id] ?: "", Modifier.weight(1f), color = p.ink, fontSize = 18.sp)
                Text(signedPoints(n), color = partyNetColor(n), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
        }
        HorizontalDivider(color = p.divider)
        Text("谁付给谁", color = p.mutedInk, fontSize = 14.sp)
        if (pays.isEmpty()) Text("大家持平，无需转账", color = p.ink, fontSize = 17.sp)
        pays.forEach {
            Text("${names[it.from]} 付给 ${names[it.to]}  ${it.amount}", color = p.ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.heightIn(min = 36.dp))
        }
    }
}
