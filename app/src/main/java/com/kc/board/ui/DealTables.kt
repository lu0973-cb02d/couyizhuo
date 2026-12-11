package com.kc.board.ui

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.net.RoomController
import com.kc.board.net.inPlay
import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomState
import com.kc.board.shared.deal.DealGames
import com.kc.board.shared.deal.DealSession
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.ComputerLineup
import com.kc.board.shared.deal.ComputerSeat
import com.kc.board.shared.deal.blackjack.*
import com.kc.board.shared.deal.holdem.HoldemView
import com.kc.board.shared.deal.holdem.HoldemViewCodec
import com.kc.board.shared.deal.doudizhu.*
import com.kc.board.shared.deal.zhajinhua.*
import com.kc.board.shared.deal.computerName
import com.kc.board.shared.table.TableGame
import java.security.SecureRandom
import kotlin.random.asKotlinRandom
import com.kc.board.net.ComputerPace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Local deal-game choices: seats (you are seat 0, the rest are computers), who plays each computer seat, table rules. */
internal data class DealSetup(
    val seats: Int, val difficulty: Int, val rules: String,
    /** Who plays each computer seat, seat 1 first. Kept beside the encoded setup, so older saves stay readable. */
    val lineup: List<ComputerSeat> = emptyList(),
) {
    /** Who plays table seat [seat] (1 and up). */
    fun computer(seat: Int): ComputerSeat = lineup.getOrNull(seat - 1) ?: ComputerSeat(difficulty)
    val computers: List<ComputerSeat> get() = (1 until seats).map(::computer)
    /** Seats an AI model plays; the other computer seats stay with the built-in computer. */
    val modelSeats: Set<Int> get() = (1 until seats).filter { computer(it).usesModel }.toSet()
    fun encode(): String = DealText.Writer().int(seats).int(difficulty).text(rules).toString()

    companion object {
        fun defaults(game: TableGame) = DealSetup(when (game) { TableGame.BLACKJACK -> 3; TableGame.ZHAJINHUA -> 4; TableGame.HOLDEM -> 6; else -> game.seatRange.first }, 1, DealGames.defaultRules(game))
        fun decode(game: TableGame, text: String?): DealSetup? = runCatching {
            val r = DealText.Reader(requireNotNull(text))
            DealSetup(r.int(game.seatRange), r.int(0..2), r.text().also { require(DealGames.validRules(game, it)) }).also { r.end() }
        }.getOrNull()
    }
}

internal fun dealKey(game: TableGame) = "deal.1.${game.name}"
private fun setupKey(game: TableGame) = "deal.setup.${game.name}"
private fun dealScoreKey(game: TableGame, seats: Int) = "score.${game.name}.ai.$seats"

private fun lineupKey(game: TableGame) = "lineup.${game.name}"

internal fun SharedPreferences.dealSetup(game: TableGame): DealSetup {
    val base = DealSetup.decode(game, getString(setupKey(game), null)) ?: DealSetup.defaults(game)
    // Before seats were chosen one by one, one model took the first "aiSeats" computer seats.
    val saved = ComputerLineup.decode(getString(lineupKey(game), null))
        ?: brain(game).let { ComputerLineup.legacy(base.seats - 1, base.difficulty, it.id, it.name, aiSeats(game)) }
    return base.copy(lineup = ComputerLineup.fit(saved, base.seats - 1))
}

internal fun SharedPreferences.beginDeal(game: TableGame, setup: DealSetup) {
    edit().putString(setupKey(game), setup.encode()).remove(dealKey(game))
        .putString(lineupKey(game), ComputerLineup.encode(setup.computers)).apply()
}

private val tableRandom by lazy { SecureRandom().asKotlinRandom() }


/** A local sitting against computer seats. The full table is saved after every change. */
@Composable
internal fun LocalDealTable(
    game: TableGame,
    prefs: SharedPreferences,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onNew: () -> Unit,
    onEnd: () -> Unit,
    paused: Boolean,
) {
    val setup = remember(game) { prefs.dealSetup(game) }
    val loaded by produceState<DealSession?>(null, game) {
        value = withContext(Dispatchers.Default) {
            prefs.getString(dealKey(game), null)?.let { DealGames.restore(game, it, tableRandom) }?.takeIf { it.seats == setup.seats }
                ?: requireNotNull(DealGames.create(game, setup.rules, setup.seats, tableRandom))
        }
    }
    val table = loaded ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val me = readPlayerName(LocalContext.current).ifBlank { "你" }
    val names = remember(me, setup) { listOf(me) + ComputerLineup.names(setup.computers) { computerName(it) } }
    val aiVoice = rememberAiVoice()
    var revision by remember(table) { mutableIntStateOf(table.revision) }
    val scoreKey = dealScoreKey(game, setup.seats)
    var scores by remember(scoreKey) { mutableStateOf(LocalScores.load(prefs, scoreKey, names)) }
    var showScores by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var ending by rememberSaveable { mutableStateOf(false) }

    fun commit() {
        table.takeSettlement()?.let { result ->
            scores = scores.copy().also { it.record(result.deltas, result.summary, System.currentTimeMillis()) }
            LocalScores.save(prefs, scoreKey, scores)
        }
        val topUps = DealGames.topUpComputers(game, setup.rules, table, (1 until setup.seats).toList())
        if (topUps.isNotEmpty()) {
            scores = scores.copy().also { book -> topUps.forEach { (seat, delta) -> book.adjust(seat, delta, "电脑补充筹码", "自动", System.currentTimeMillis()) } }
            LocalScores.save(prefs, scoreKey, scores)
        }
        prefs.edit().putString(dealKey(game), table.encode()).apply()
        revision = table.revision
    }
    fun adjust(seat: Int, delta: Int, note: String): Boolean {
        if (!table.adjustBalance(seat, delta)) { message = "筹码不能调成负数"; return false }
        scores = scores.copy().also { it.adjust(seat, delta, note, me, System.currentTimeMillis()) }
        LocalScores.save(prefs, scoreKey, scores)
        commit(); return true
    }
    LaunchedEffect(table, revision, paused) {
        if (paused) return@LaunchedEffect
        val seat = table.waiting().filter { it != 0 }.minOrNull() ?: return@LaunchedEffect
        val before = table.revision
        // The think time is the player's chosen 人机速度 and does not depend on the motion switch, which only governs animation.
        val player = setup.computer(seat)
        if (player.usesModel) {
            val asked = aiVoice.askMove(com.kc.board.online.AiBrain(player.modelId, player.modelName), game, table.view(seat), names[seat])
            if (table.revision != before) return@LaunchedEffect
            if (asked != null && table.act(seat, asked)) { commit(); return@LaunchedEffect }
            if (asked != null) aiVoice.fallback("AI 的选择现在不能执行")
        }
        val move = table.computerMove(seat, player.level, tableRandom) ?: return@LaunchedEffect
        delay(ComputerPace.of(prefs.getString(ComputerPace.PREF_KEY, null)).delayFor(game, move, tableRandom))
        if (table.revision != before) return@LaunchedEffect
        if (table.act(seat, move)) commit()
    }
    val view = remember(table, revision) { decodeView(game, table.view(0)) } ?: return
    val mode = ComputerLineup.summary(setup.computers)
    val computers = (1 until setup.seats).toSet()
    fun play(move: String) { message = ""; if (table.act(0, move)) commit() else message = "这一步现在不能走" }
    // Between hands it is a plain button; mid-hand it moves to the menu and says the hand is given up.
    val dock = listOfNotNull(DockAction("另开一桌", TableIcon.PLUS, onClick = onNew).takeIf { table.betweenHands })
    val menu = listOfNotNull(
        MenuEntry("另开一桌（放弃本手）", onClick = onNew).takeUnless { table.betweenHands },
        // Ends the sitting: the saved table goes, so the home card stops saying 进行中. The score book stays.
        MenuEntry("结束牌局", onClick = { ending = true }),
    )
    // Seats the computer refill reached after the hand just settled, read from the score book.
    val toppedUp = remember(scores, revision) { scores.toppedUpSeats() }
    when (view) {
        is BlackjackView -> BlackjackTableView(
            view, names, computers, mode, canAct = true, message = message,
            onMove = { play(it.encode()) },
            onBack = onBack, onRules = onRules, onScores = { showScores = true },
            brokeHint = "可以补充筹码继续",
            onTopUp = { adjust(0, view.rules.initialBalance - table.balance(0), "补充筹码") },
            actions = dock, menu = menu, toppedUp = toppedUp,
        )
        is ZhajinhuaView -> ZhajinhuaTableView(
            view, names, computers, mode, canAct = true, message = message,
            onMove = { play(it.encode()) },
            onBack = onBack, onRules = onRules, onScores = { showScores = true },
            brokeHint = "可以补充筹码继续",
            onTopUp = { adjust(0, view.rules.initialBalance - table.balance(0), "补充筹码") },
            actions = dock, menu = menu, toppedUp = toppedUp,
        )
        is DoudizhuView -> DoudizhuTableView(
            view, names, computers, mode, canAct = true, message = message,
            onMove = { play(it.encode()) },
            onBack = onBack, onRules = onRules, onScores = { showScores = true },
            actions = dock, menu = menu,
        )
        is HoldemView -> HoldemTableView(
            view, names, computers, mode, canAct = true, message = message,
            onMove = { play(it.encode()) },
            onBack = onBack, onRules = onRules, onScores = { showScores = true },
            brokeHint = "可以补充筹码继续",
            onTopUp = { adjust(0, view.rules.initialBalance - table.balance(0), "补充筹码") },
            actions = dock, menu = menu, toppedUp = toppedUp,
        )
    }
    if (showScores)
        ScoreSheetDialog(
            scores, "${game.title}计分 · 人机 ${setup.seats} 座", editable = true, chips = DealGames.usesChips(game),
            onAdjust = { s, d, n -> adjust(s, d, n) },
            onReset = {
                scores = scores.copy().also { it.reset(me, System.currentTimeMillis()) }
                LocalScores.save(prefs, scoreKey, scores)
            },
            onDismiss = { showScores = false },
        )
    if (ending)
        AlertDialog(
            onDismissRequest = { ending = false },
            title = { Text("结束这桌牌局？") },
            text = { Text(if (table.betweenHands) "牌桌和筹码不再保留，首页不再显示「进行中」。计分记录会保留。" else "本手作废，牌桌和筹码不再保留，首页不再显示「进行中」。计分记录会保留。") },
            confirmButton = { TextButton(onClick = { ending = false; onEnd() }) { Text("结束牌局", color = KBoardColors.error) } },
            dismissButton = { TextButton(onClick = { ending = false }) { Text("继续牌局", color = KBoardColors.mutedInk) } },
        )
}

private fun decodeView(game: TableGame, text: String): Any? = when (game) {
    TableGame.BLACKJACK -> BlackjackViewCodec.decode(text)
    TableGame.ZHAJINHUA -> ZhajinhuaViewCodec.decode(text)
    TableGame.DOUDIZHU -> DoudizhuViewCodec.decode(text)
    TableGame.HOLDEM -> HoldemViewCodec.decode(text)
    else -> null
}

/** The deal table inside a nearby room. Only this member's view ever reaches this device. */
@Composable
internal fun RoomDealTable(state: RoomState, controller: RoomController, onBack: () -> Unit) {
    var rules by rememberSaveable { mutableStateOf(false) }
    var showScores by rememberSaveable { mutableStateOf(false) }
    if (rules) {
        androidx.activity.compose.BackHandler { rules = false }
        RulesPage(state.game) { rules = false }
        return
    }
    val encoded = state.deal ?: return
    val view = remember(encoded) { decodeView(state.game, encoded) } ?: return
    val names = (0 until state.seats).map { seat -> state.members.firstOrNull { it.seat == seat }?.name ?: computerName(seat) }
    val canAct = state.phase == RoomPhase.PLAYING && state.mySeat >= 0
    val scores = state.scores?.let {
        RoomScores(it, state.isHost && !state.inPlay(), controller::adjustScore, controller::resetScores, "牌局进行中不能清零，请先结束牌局")
    }
    val menu = buildList {
        if (state.isHost) add(MenuEntry("结束牌局（回到等候室）", onClick = controller::backToLobby))
    }
    val mode = if (state.mySeat < 0) "观战"
        else if (state.transport == com.kc.board.net.NearbyTransport.INTERNET) "互联网联机" else "附近联机"
    val brokeHint = if (state.isHost) "可在计分器里给自己补充筹码" else "请房主在计分器里补充筹码"
    val onScores = scores?.let { { showScores = true } }
    val toppedUp = remember(state.scores) { state.scores?.toppedUpSeats().orEmpty() }
    when (view) {
        is BlackjackView -> BlackjackTableView(
            view, names, state.computers, mode, canAct = canAct, message = state.message,
            onMove = { controller.act(it.encode()) },
            onBack = onBack, onRules = { rules = true }, onScores = onScores, brokeHint = brokeHint, menu = menu,
            toppedUp = toppedUp, showReady = true,
        )
        is ZhajinhuaView -> ZhajinhuaTableView(
            view, names, state.computers, mode, canAct = canAct, message = state.message,
            onMove = { controller.act(it.encode()) },
            onBack = onBack, onRules = { rules = true }, onScores = onScores, brokeHint = brokeHint, menu = menu,
            toppedUp = toppedUp, showReady = true,
        )
        is DoudizhuView -> DoudizhuTableView(
            view, names, state.computers, mode, canAct = canAct, message = state.message,
            onMove = { controller.act(it.encode()) },
            onBack = onBack, onRules = { rules = true }, onScores = onScores, menu = menu, showReady = true,
        )
        is HoldemView -> HoldemTableView(
            view, names, state.computers, mode, canAct = canAct, message = state.message,
            onMove = { controller.act(it.encode()) },
            onBack = onBack, onRules = { rules = true }, onScores = onScores, brokeHint = brokeHint, menu = menu,
            toppedUp = toppedUp, showReady = true,
        )
    }
    if (showScores && scores != null) scores.Dialog(state.game) { showScores = false }
}

@Composable
internal fun RuleLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = KBoardColors.mutedInk, modifier = Modifier.padding(top = 6.dp))
}

/** Table rules for 21点, used both when starting a local table and when opening a room. */
@Composable
internal fun BlackjackRulesEditor(rules: BlackjackRules, room: Boolean, onChange: (BlackjackRules) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    fun set(change: BlackjackRules.() -> BlackjackRules) { runCatching { rules.change() }.getOrNull()?.let(onChange) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RuleLabel("初始筹码（虚拟筹码，仅用于计分）")
        val balances = listOf(500, 1000, 2000, 5000)
        ActionChoices(balances.map(Int::toString), balances.indexOf(rules.initialBalance)) {
            set { copy(initialBalance = balances[it], minBet = minBet.coerceAtMost(balances[it] / 10)) }
        }
        RuleLabel("底注（每手最小下注）")
        val mins = listOf(5, 10, 25, 50, 100).filter { it <= rules.initialBalance / 10 }
        ActionChoices(mins.map(Int::toString), mins.indexOf(rules.minBet), minChoiceWidth = 46.dp) {
            val min = mins[it]
            set { copy(minBet = min, maxBet = if (maxBet == 0) 0 else maxOf(maxBet, min)) }
        }
        RuleLabel("单手下注上限")
        val factors = listOf(10, 20, 50, 0)
        val currentFactor = if (rules.maxBet == 0) 0 else rules.maxBet / rules.minBet
        ActionChoices(factors.map { if (it == 0) "不限" else "${rules.minBet * it}" }, factors.indexOf(currentFactor).takeIf { it >= 0 } ?: -1) {
            set { copy(maxBet = if (factors[it] == 0) 0 else minBet * factors[it]) }
        }
        if (room) {
            RuleLabel("行动限时（超时自动停牌 / 下最小注）")
            val timers = listOf(0, 15, 30, 60)
            ActionChoices(timers.map { if (it == 0) "不限时" else "$it 秒" }, timers.indexOf(rules.actionSeconds)) {
                set { copy(actionSeconds = timers[it]) }
            }
        }
        MoreRulesToggle(more, "更多规则（牌副数、赔率等）") { more = !more }
        if (more) {
            RuleLabel("牌副数")
            val decks = listOf(1, 2, 4, 6, 8)
            ActionChoices(decks.map { "$it 副" }, decks.indexOf(rules.decks), minChoiceWidth = 46.dp) { set { copy(decks = decks[it]) } }
            RuleLabel("庄家软 17")
            ActionChoices(listOf("停牌", "要牌"), if (rules.dealerHitsSoft17) 1 else 0) { set { copy(dealerHitsSoft17 = it == 1) } }
            RuleLabel("黑杰克赔率")
            ActionChoices(BlackjackPay.entries.map { "${it.numerator}:${it.denominator}" }, rules.blackjackPay.ordinal) {
                set { copy(blackjackPay = BlackjackPay.entries[it]) }
            }
            RuleLabel("加倍")
            ActionChoices(listOf("任意两张", "仅 9–11 点"), rules.doubleRule.ordinal) { set { copy(doubleRule = DoubleRule.entries[it]) } }
            ActionChoices(listOf("分牌后可加倍", "分牌后不可加倍"), if (rules.doubleAfterSplit) 0 else 1) { set { copy(doubleAfterSplit = it == 0) } }
            RuleLabel("分牌")
            val hands = listOf(1, 2, 3, 4)
            ActionChoices(hands.map { if (it == 1) "不可分牌" else "最多 $it 手" }, hands.indexOf(rules.maxHands)) { set { copy(maxHands = hands[it]) } }
            RuleLabel("保险与投降")
            ActionChoices(listOf("可买保险", "无保险"), if (rules.insurance) 0 else 1) { set { copy(insurance = it == 0) } }
            ActionChoices(listOf("可投降", "不可投降"), if (rules.lateSurrender) 0 else 1) { set { copy(lateSurrender = it == 0) } }
        }
        Text(rules.summary().joinToString("\n"), fontSize = 12.sp, lineHeight = 18.sp, color = KBoardColors.mutedInk, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
internal fun DealSetupDialog(game: TableGame, current: DealSetup, replaces: Boolean, onDismiss: () -> Unit, onStart: (DealSetup) -> Unit) {
    var seats by rememberSaveable { mutableIntStateOf(current.seats) }
    var rules by rememberSaveable { mutableStateOf(current.rules) }
    // Long enough for the largest table, so going down to fewer seats and back keeps each seat's choice.
    var lineup by remember { mutableStateOf(ComputerLineup.fit(current.computers, game.seatRange.last - 1)) }
    var readingRules by rememberSaveable { mutableStateOf(false) }
    StudioSheet(
        title = if (readingRules) "${game.title}规则" else "开一桌 ${game.title}",
        onDismiss = { if (readingRules) readingRules = false else onDismiss() },
        confirm = if (readingRules) "返回开局" else "开局",
        onConfirm = { if (readingRules) readingRules = false else onStart(lineup.take(seats - 1).let { DealSetup(seats, it.firstOrNull()?.level ?: current.difficulty, rules, it) }) },
        cancel = if (readingRules) null else "取消",
        onRules = if (readingRules) null else ({ readingRules = true }),
        spacing = 4.dp,
    ) {
        RulesOrForm(readingRules, rules = { RuleSections(game) }) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val range = game.seatRange.toList()
                if (range.size > 1) {
                    RuleLabel("座位")
                    ActionChoices(range.map { if (it == 1) "单人" else "$it 座" }, range.indexOf(seats), minChoiceWidth = 46.dp) { seats = range[it] }
                }
                Text(if (seats == 1) "你一个人对庄家。" else "你坐 1 号位，其余 ${seats - 1} 个座位由电脑玩家坐。", fontSize = 12.sp, color = KBoardColors.mutedInk)
                if (seats > 1) ComputerSeatsChoice(game, lineup.take(seats - 1)) { changed -> lineup = changed + lineup.drop(changed.size) }
                DealRulesEditor(game, rules, room = false) { rules = it }
                if (replaces) Text("开始后会替换本机正在进行的这桌${game.title}（计分器记录保留）。", color = KBoardColors.error, fontSize = 13.sp)
            }
        }
    }
}
