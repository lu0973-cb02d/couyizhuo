package com.kc.board.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.games.chess.*
import com.kc.board.shared.games.gomoku.GomokuStone
import com.kc.board.shared.games.ludo.*
import com.kc.board.shared.table.*
import kotlinx.coroutines.delay

private fun sideName(game: TableGame, seat: Int): String =
    when (game) {
        TableGame.GOMOKU -> if (seat == 0) "黑方" else "白方"
        TableGame.XIANGQI -> if (seat == 0) "红方" else "黑方"
        TableGame.LUDO -> flightNames[seat]
        else -> "${seat + 1} 号位"
    }

internal fun flightResult(state: LudoGameState): String? {
    val idx = state.eventLog.indexOfLast { it is LudoEvent.Rolled }
    if (idx < 0) return null
    val roll = state.eventLog[idx] as LudoEvent.Rolled
    val name = flightNames[state.players[roll.playerIndex].player.color.ordinal]
    val extra = state.eventLog.subList(idx + 1, state.eventLog.size)
    val penalty = extra.firstNotNullOfOrNull { it as? LudoEvent.TripleSixPenalty }
    val summary =
        when {
            penalty != null ->
                if (penalty.returnedPieces.isEmpty()) "连续三次六点，回合结束"
                else "连续三次六点，本轮移动的飞机返航"
            extra.any { it is LudoEvent.ExtraTurn && it.reason == "six-without-move" } -> "没有飞机可行动，可再掷一次"
            extra.any { it is LudoEvent.FinishedPiece } -> "飞机抵达终点"
            extra.any { it is LudoEvent.ShortcutFlight } -> "完成飞越"
            extra.any { it is LudoEvent.Captured || it is LudoEvent.FlyoverCapture } -> "撞回对方飞机"
            extra.any { it is LudoEvent.SameColourJump } -> "同色跳格"
            extra.any { it is LudoEvent.TurnPassed && it.reason == "no-legal-move" } -> "没有飞机可行动"
            else -> null
        }
    return "${name}掷出 ${roll.value} 点" + (summary?.let { " · $it" } ?: "")
}

internal fun TableSession.moveCue(mySeat: Int?): StudioCue? =
    when (lastAction) {
        is TableAction.Place,
        is TableAction.Move,
        is TableAction.Fly ->
            if (mySeat == null || lastActorSeat == mySeat) StudioCue.PLACE_SELF
            else StudioCue.PLACE_OPPONENT
        is TableAction.Roll -> StudioCue.ROLL_DICE
        TableAction.Resign,
        null -> null
    }

internal val XiangqiCall.cue: StudioCue
    get() = when (this) {
        XiangqiCall.CAPTURE -> StudioCue.CALL_CAPTURE
        XiangqiCall.CHECK -> StudioCue.CALL_CHECK
        XiangqiCall.MATE -> StudioCue.CALL_MATE
        XiangqiCall.STALEMATE -> StudioCue.CALL_STALEMATE
    }

@Composable
private fun rememberTableResultVisible(session: TableSession, version: Int, mySeat: Int?): Boolean {
    val audio = LocalStudioAudio.current
    val motion = LocalMotion.current
    val context = LocalContext.current
    val prefs = remember(context) { studioPrefs(context) }
    val view = LocalView.current
    var seen by remember(session) { mutableIntStateOf(session.revision) }
    var visible by remember(session) { mutableStateOf(session.finished) }
    // The xiangqi position before the latest move, to tell what the move did.
    var chessBefore by remember(session) { mutableStateOf(session.chess) }

    // A restored game and a new authoritative snapshot start at the current revision.
    // Only a forward transition in the same live table represents a new action.
    LaunchedEffect(session, version) {
        val previous = seen
        seen = session.revision
        val before = chessBefore
        chessBefore = session.chess
        if (seen <= previous) {
            visible = session.finished
            return@LaunchedEffect
        }
        if (prefs.getBoolean("haptics", true)) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        session.moveCue(mySeat)?.let { audio.play(it) }
        val call = session.chess?.let { XiangqiCall.of(before, it) }
        if (call != null && prefs.getBoolean("voice", true)) audio.play(call.cue)
        if (session.finished) {
            val five =
                session.lastAction is TableAction.Place &&
                    !session.gomoku?.winningLine.isNullOrEmpty()
            if (five) audio.play(if (motion) StudioCue.WIN_LINE else StudioCue.WIN_LINE_REDUCED)
            // A spoken 绝杀 / 困毙 and its banner finish before the result sheet comes up.
            val called = call == XiangqiCall.MATE || call == XiangqiCall.STALEMATE
            delay(if (five && motion) 780L else if (called) 1500L else 180L)
            visible = true
            audio.play(if (five) StudioCue.RESULT_FIVE else StudioCue.RESULT_OTHER)
        } else visible = false
    }
    return visible
}

/** Set by the board while a move animates, so local computer turns wait for it. */
internal val LocalTableBusy = staticCompositionLocalOf<MutableState<Boolean>?> { null }

@Composable
internal fun PlayTableView(
    session: TableSession,
    version: Int,
    mySeat: Int?,
    network: Boolean,
    canPlay: Boolean,
    mode: String,
    onAction: (TableAction) -> Unit,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onNew: (() -> Unit)?,
    onUndo: (() -> Unit)?,
    sameDeviceProfileSeat: Int? = null,
    sameDeviceName: String = "",
    onScores: (() -> Unit)? = null,
    onEnd: (() -> Unit)? = null,
    /** Online: who sits at a seat (the room member's nickname); null keeps the generic word. */
    seatName: ((Int) -> String?)? = null,
    /** Online board game over: 再来一局 on the same seats; [onRematch] asks (true) or withdraws (false). */
    rematch: com.kc.board.net.RoomRematch? = null,
    onRematch: ((Boolean) -> Unit)? = null,
) {
    val p = KBoardColors
    val game = session.game
    val board = session.chess
    val liveLudo = session.ludo
    val chessEngine = remember { ChineseChessEngine() }
    val flightEngine = remember(liveLudo?.rules) { liveLudo?.let { LudoEngine(it.rules) } }
    val flightMotion = remember(session) { FlightMotion() }
    val finished = session.finished
    val resultVisible = rememberTableResultVisible(session, version, mySeat ?: sameDeviceProfileSeat)
    // While a flying-chess move animates, words and controls follow the state still on screen.
    val animating = liveLudo != null && (flightMotion.busy || (flightMotion.shown != null && flightMotion.shown !== liveLudo))
    LocalTableBusy.current?.let { gate -> SideEffect { gate.value = animating } }
    val ludo = if (animating) flightMotion.shown ?: liveLudo else liveLudo
    val settled = !animating
    val active = settled && canPlay && !finished && (mySeat == session.turnSeat || !network && mySeat == null)
    val canResign = canPlay && !finished && if (mySeat == null) !network else mySeat !in session.resignedSeats
    val turn = if (ludo != null) ludo.currentPlayerIndex else session.turnSeat
    val mover = sideName(game, if (ludo != null) ludo.players[turn].player.color.ordinal else turn)

    var tapToMove by rememberTablePref(TablePrefs.LUDO_TAP_TO_MOVE)
    var gomokuConfirm by rememberTablePref(TablePrefs.GOMOKU_CONFIRM)
    var xiangqiConfirm by rememberTablePref(TablePrefs.XIANGQI_CONFIRM)
    var gomokuNumbers by rememberTablePref(TablePrefs.GOMOKU_NUMBERS)

    var chessIndex by rememberSaveable(game, session.revision) { mutableIntStateOf(-1) }
    var chessTarget by rememberSaveable(game, session.revision) { mutableIntStateOf(-1) }
    var stonePreview by rememberSaveable(game, session.revision) { mutableIntStateOf(-1) }
    val selected = chessIndex.takeIf { it >= 0 }?.let(ChessPosition::fromIndex)
    val pendingTarget = chessTarget.takeIf { it >= 0 }?.let(ChessPosition::fromIndex)
    val targets =
        remember(board, selected) {
            if (board != null && selected != null) chessEngine.legalMovesFrom(board, selected).map { it.to }.toSet() else emptySet()
        }
    val legal = remember(liveLudo, settled) { if (liveLudo != null && settled) flightEngine!!.legalMoves(liveLudo) else emptyList() }
    var aircraft by rememberSaveable(game, session.revision) { mutableIntStateOf(-1) }
    // A single movable plane is chosen for the player; several wait for a tap.
    val chosen = aircraft.takeIf { it in legal } ?: legal.singleOrNull()
    val preview = remember(liveLudo, chosen, settled) { if (liveLudo != null && chosen != null && settled) previewScript(liveLudo, chosen) else null }
    var coordinates by rememberSaveable { mutableStateOf(false) }
    var resign by rememberSaveable { mutableStateOf(false) }
    var ending by rememberSaveable { mutableStateOf(false) }
    var showLog by rememberSaveable { mutableStateOf(false) }
    var note by rememberSaveable(game, session.revision) { mutableStateOf<String?>(null) }

    fun fly(id: Int) { aircraft = -1; onAction(TableAction.Fly(id)) }
    val tapPlane: (Int) -> Unit = { id -> if (tapToMove || id == chosen && aircraft == id) fly(id) else aircraft = id }
    val tapChessSquare: (ChessPosition) -> Unit = { position ->
        val currentBoard = session.chess
        if (active && currentBoard != null) {
            val from = chessIndex.takeIf { it >= 0 }?.let(ChessPosition::fromIndex)
            note = null
            when {
                position == from -> { chessIndex = -1; chessTarget = -1 }
                from != null && chessEngine.legalMovesFrom(currentBoard, from).any { it.to == position } -> {
                    if (xiangqiConfirm && chessTarget != position.index()) chessTarget = position.index()
                    else {
                        onAction(TableAction.Move(from.x, from.y, position.x, position.y))
                        chessIndex = -1; chessTarget = -1
                    }
                }
                currentBoard.pieceAt(position)?.side == currentBoard.sideToMove -> {
                    chessIndex = position.index(); chessTarget = -1
                    if (chessEngine.legalMovesFrom(currentBoard, position).isEmpty()) note = "这枚棋子没有合法落点"
                }
                else -> note = if (from == null) "先选择${mover}的棋子" else "此处不能落子，绿色标记为合法位置"
            }
        }
    }
    val dragChess: (ChessPosition, ChessPosition) -> Unit = { from, to ->
        val currentBoard = session.chess
        if (active && currentBoard != null && chessEngine.legalMovesFrom(currentBoard, from).any { it.to == to }) {
            onAction(TableAction.Move(from.x, from.y, to.x, to.y)); chessIndex = -1; chessTarget = -1
        }
    }
    val tapStone: (Int, Int) -> Unit = { r, c ->
        val g = session.gomoku!!
        when {
            g.stoneAt(r, c) != null -> note = "${squareName(c, r)} 已有棋子"
            gomokuConfirm && stonePreview != r * 15 + c -> { stonePreview = r * 15 + c; note = null }
            else -> { stonePreview = -1; onAction(TableAction.Place(r, c)) }
        }
    }

    val heading =
        when {
            finished && !resultVisible -> if (session.gomoku?.winningLine.isNullOrEmpty()) "对局结束" else "五子连线"
            finished -> session.winnerSeat?.let { w -> "${sideName(game, if (ludo != null) ludo.players[w].player.color.ordinal else w)}获胜" } ?: "和棋"
            game == TableGame.LUDO -> if (ludo!!.phase == LudoTurnPhase.NEED_ROLL) "${mover}掷骰" else "${mover}移动"
            game == TableGame.XIANGQI && chessEngine.isInCheck(board!!, board.sideToMove) -> "${mover}应将"
            else -> if (game == TableGame.GOMOKU) "${mover}落子" else "${mover}行棋"
        }
    val lastRoll = remember(ludo) { ludo?.let(::flightResult) }
    val subtitle =
        when {
            finished && !resultVisible -> ""
            finished && session.resignedSeats.isNotEmpty() && session.lastAction == TableAction.Resign -> "认输结束对局"
            finished && game == TableGame.GOMOKU -> if (session.winnerSeat == null) "棋盘已满" else "五子连线"
            finished && game == TableGame.XIANGQI ->
                when {
                    session.chessRepetition?.lossSide != null -> "重复局面，未变着方负"
                    session.winnerSeat == null -> "重复局面和棋"
                    chessEngine.isInCheck(board!!, board.sideToMove) -> "将死"
                    else -> "困毙"
                }
            finished -> "四架飞机全部抵达"
            animating -> if (flightMotion.dieRolling) "掷骰中…" else lastRoll ?: "飞机移动中…"
            session.chessRepetition?.warnedSide != null ->
                "${if (session.chessRepetition!!.warnedSide == ChessSide.RED) "红方" else "黑方"}须变着"
            !canPlay && network && mySeat == null -> "观战中"
            !canPlay && network -> "等待房间同步"
            mySeat != null && mySeat in session.resignedSeats -> "你已退出，其他机队继续飞行"
            mySeat != null && !active -> if (network) "等待对手 · 你执${sideName(game, if (ludo != null) ludo.players[mySeat].player.color.ordinal else mySeat)}" else "电脑思考中"
            ludo?.phase == LudoTurnPhase.NEED_MOVE ->
                lastRoll?.let { "$it · " + if (chosen == null) "点一架发光的飞机" else if (tapToMove) "点飞机即起飞" else "再点一次飞机即起飞" }
                    ?: "选择一架飞机，查看落点后移动"
            lastRoll != null -> lastRoll + if (ludo?.phase == LudoTurnPhase.NEED_ROLL) " · 点骰子掷骰" else ""
            selected != null && board?.pieceAt(selected) != null ->
                "已选${pieceLabel(board.pieceAt(selected)!!)} · ${targets.size} 个合法落点" + if (pendingTarget != null) " · 再点一次落点确认" else ""
            stonePreview >= 0 -> "${squareName(stonePreview % 15, stonePreview / 15)} · 再点一次或按确认落子"
            mySeat != null -> "轮到你 · ${sideName(game, if (ludo != null) ludo.players[mySeat].player.color.ordinal else mySeat)}"
            sameDeviceProfileSeat != null && game == TableGame.GOMOKU -> {
                val colour = if (turn == 0) "黑" else "白"
                if (turn == sameDeviceProfileSeat) {
                    val player = sameDeviceName.takeUnless { it.isBlank() || it == "棋友" } ?: "你"
                    "请${player}执${colour}落子"
                } else "请将手机交给${mover}棋手"
            }
            game == TableGame.GOMOKU -> "点击棋盘交叉点落子"
            game == TableGame.XIANGQI -> "选择棋子，再点标记的落点"
            else -> "掷出六点可以起飞"
        }
    val lastMove = session.lastAction as? TableAction.Move
    val lastChess = lastMove?.let { ChessPosition(it.toX, it.toY) }
    val originChess = lastMove?.let { ChessPosition(it.fromX, it.fromY) }
    val meta =
        when (game) {
            TableGame.GOMOKU -> "${session.gomoku!!.moveCount} 手"
            TableGame.XIANGQI -> "${board!!.ply} 手"
            TableGame.LUDO -> "第 ${ludo!!.turnNumber} 回合"
            else -> ""
        }
    val difficulty = mode.substringAfter("· ", "").takeIf { it.isNotEmpty() && mode.startsWith("人机") }
    fun role(seat: Int): String =
        when {
            // 飞行棋: a resigned fleet leaves while the rest fly on; in the two-player games it is just the result.
            seat in session.resignedSeats -> if (game == TableGame.LUDO) "已退出" else "已认输"
            network && mySeat == seat -> "你"
            network -> seatName?.invoke(seat) ?: "棋友"
            mySeat != null -> if (seat == mySeat) "你" else if (difficulty?.startsWith("AI ") == true) "AI · " + difficulty.removePrefix("AI ") else "电脑" + (difficulty?.let { " · $it" } ?: "")
            sameDeviceProfileSeat == seat -> "你" + sameDeviceName.takeUnless { it.isBlank() || it == "棋友" }?.let { " · $it" }.orEmpty()
            else -> "同桌"
        }
    val cards: List<SeatCard> =
        when (game) {
            TableGame.LUDO -> ludo!!.players.mapIndexed { seat, pl ->
                val color = pl.player.color.ordinal
                val on = !finished && seat == ludo.currentPlayerIndex
                SeatCard(
                    flightNames[color], role(seat), flightInk[color], on,
                    tag = when {
                        finished && session.winnerSeat == seat -> "获胜"
                        on && ludo.phase == LudoTurnPhase.NEED_ROLL -> "该掷骰"
                        on -> "选飞机"
                        else -> null
                    },
                    emblem = { m -> PlaneEmblem(flightInk[color], m) },
                    detail = { ProgressPips(pl.pieces.map { when { it.isFinished -> 2; it.progress >= 0 -> 1; else -> 0 } }, flightInk[color]) },
                )
            }
            TableGame.GOMOKU -> (0..1).map { seat ->
                val stones = session.gomoku!!.moves.count { (it.stone == GomokuStone.BLACK) == (seat == 0) }
                SeatCard(
                    if (seat == 0) "黑棋" else "白棋", role(seat), if (seat == 0) Color(0xFF3B3A33) else Color(0xFFB59A62),
                    !finished && seat == turn,
                    tag = when {
                        finished && session.winnerSeat == seat -> "获胜"
                        !finished && seat == turn -> if (mySeat == seat || sameDeviceProfileSeat == seat) "轮到你" else "落子中"
                        else -> null
                    },
                    emblem = { m -> StoneEmblem(seat == 0, m) },
                    detail = { Text("已下 $stones 手", color = p.mutedInk, fontSize = 10.5.sp) },
                )
            }
            TableGame.XIANGQI -> (0..1).map { seat ->
                val side = if (seat == 0) ChessSide.RED else ChessSide.BLACK
                val left = board!!.board.count { it != null && it.side != side }
                SeatCard(
                    if (seat == 0) "红方" else "黑方", role(seat), if (seat == 0) Color(0xFFB8432F) else Color(0xFF3B3A33),
                    !finished && seat == turn,
                    tag = when {
                        finished && session.winnerSeat == seat -> "获胜"
                        !finished && seat == turn && chessEngine.isInCheck(board, side) -> "被将军"
                        !finished && seat == turn -> if (mySeat == seat) "轮到你" else "行棋中"
                        else -> null
                    },
                    emblem = { m -> SideEmblem(if (seat == 0) Color(0xFFB8432F) else Color(0xFF3B3A33), if (seat == 0) "帥" else "將", m) },
                    detail = {
                        val taken = capturedBy(board)[side].orEmpty()
                        if (taken.isEmpty()) Text("未吃子", color = p.mutedInk, fontSize = 10.sp, lineHeight = 13.sp)
                        else CapturedPieces(taken)
                    },
                )
            }
            else -> emptyList()
        }

    @Composable
    fun Board(modifier: Modifier) {
        Box(modifier) {
            when (game) {
                TableGame.GOMOKU ->
                    GomokuBoard(
                        session.gomoku!!, version, active,
                        preview = stonePreview.takeIf { it >= 0 }?.let { it / 15 to it % 15 },
                        showNumbers = gomokuNumbers,
                    ) { r, c -> tapStone(r, c) }
                TableGame.XIANGQI ->
                    XiangqiBoard(board!!, selected, targets, lastChess, originChess, active, tapChessSquare, pendingTarget, dragChess,
                        flipped = mySeat == 1)
                TableGame.LUDO ->
                    FlightBoard(
                        liveLudo!!, session.revision, session.resignedSeats, legal, chosen, active, flightMotion,
                        onTapPlane = tapPlane,
                        onTapDestination = { chosen?.let(::fly) },
                        // Seen from my own seat; 同桌 and watching face the first seat.
                        viewColor = liveLudo.players.getOrNull(mySeat ?: 0)?.player?.color?.ordinal ?: 0,
                    )
                else -> Unit
            }
        }
    }

    @Composable
    fun Dock() {
        Column(Modifier.fillMaxWidth()) {
            if (game == TableGame.LUDO) {
                val view = ludo!!
                val turnColor = view.players[view.currentPlayerIndex].player.color.ordinal
                val dieColor = flightMotion.dieSeat.takeIf { it in view.players.indices }?.let { flightInk[view.players[it].player.color.ordinal] } ?: flightInk[turnColor]
                if (view.phase == LudoTurnPhase.NEED_MOVE && active && legal.size > 1)
                    PlaneChips(legal, chosen, flightInk[turnColor]) { aircraft = it }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val canRoll = active && view.phase == LudoTurnPhase.NEED_ROLL
                    FlightDie(
                        flightMotion.dieFace, if (canRoll) flightInk[turnColor] else dieColor, flightMotion.dieTumble,
                        onRoll = if (canRoll) ({ onAction(TableAction.Roll(0)) }) else null,
                        size = 58.dp,
                    )
                    when {
                        finished && resultVisible && rematch != null -> RematchDock(rematch, onRematch, Modifier.weight(1f))
                        finished && resultVisible && onNew != null -> PrimaryAction("再来一局", null, true, Modifier.weight(1f), onClick = onNew)
                        canRoll -> PrimaryAction(
                            "掷骰子",
                            "连续 6 点 " + "●".repeat(view.consecutiveSixes) + "○".repeat((3 - view.consecutiveSixes).coerceAtLeast(0)),
                            true, Modifier.weight(1f),
                        ) { onAction(TableAction.Roll(0)) }
                        view.phase == LudoTurnPhase.NEED_MOVE && active -> {
                            val piece = chosen?.let { view.currentPlayer.pieces[it] }
                            val verb = when {
                                piece == null -> "选择飞机"
                                piece.isInAirport -> "起飞"
                                preview?.first?.any { it is FlightStep.Finish } == true -> "抵达终点"
                                else -> "移动"
                            }
                            PrimaryAction(
                                if (chosen == null) verb else "$verb · ${chosen + 1} 号机",
                                preview?.first?.let(::moveSummary),
                                chosen != null,
                                Modifier.weight(1f),
                            ) { chosen?.let(::fly) }
                        }
                        else -> HintPanel(if (animating) "飞机移动中" else heading, if (mySeat != null && !active && !network && !finished) "电脑思考中…" else null, Modifier.weight(1f))
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val canCoordinate = !finished && (!network || mySeat != null)
                    if (canCoordinate)
                        GhostButton(if (game == TableGame.GOMOKU) "按坐标落子" else "按坐标行棋", active, Modifier.weight(.9f)) { coordinates = true }
                    val confirmStone = stonePreview.takeIf { it >= 0 && game == TableGame.GOMOKU }
                    when {
                        finished && resultVisible && rematch != null -> RematchDock(rematch, onRematch, Modifier.weight(1.1f))
                        finished && resultVisible && onNew != null -> PrimaryAction("再来一局", null, true, Modifier.weight(1.1f), onClick = onNew)
                        confirmStone != null -> PrimaryAction("确认落子 · ${squareName(confirmStone % 15, confirmStone / 15)}", "再点一次同一点也可确认", active, Modifier.weight(1.1f)) {
                            stonePreview = -1; onAction(TableAction.Place(confirmStone / 15, confirmStone % 15))
                        }
                        selected != null && pendingTarget != null -> PrimaryAction("确认走子 · ${squareName(pendingTarget.x, pendingTarget.y)}", "再点一次落点也可确认", active, Modifier.weight(1.1f)) {
                            onAction(TableAction.Move(selected.x, selected.y, pendingTarget.x, pendingTarget.y)); chessIndex = -1; chessTarget = -1
                        }
                        else -> HintPanel(
                            when { finished -> heading; !active -> if (mySeat != null && !network) "电脑思考中…" else "等待对手"; game == TableGame.GOMOKU -> "轻点交叉点落子"; selected != null -> "点绿色落点走子"; else -> "点己方棋子" },
                            null, Modifier.weight(1.1f),
                        )
                    }
                }
            }
            val actions = buildList {
                if (onUndo != null && session.revision > 0) add(DockAction("悔一步", TableIcon.UNDO, enabled = settled, onClick = onUndo))
                if (game == TableGame.LUDO) add(DockAction("动态", TableIcon.LOG) { showLog = true })
                if (game == TableGame.XIANGQI && session.revision > 0) add(DockAction("着法", TableIcon.LOG) { showLog = true })
                if (onNew != null && !finished) add(DockAction("另开一局", TableIcon.PLUS, onClick = onNew))
                if (canResign) add(DockAction("认输", TableIcon.FLAG, danger = true) { resign = true })
            }
            val menu = buildList {
                when (game) {
                    TableGame.LUDO -> add(MenuEntry("走之前预览路线", !tapToMove) { tapToMove = !tapToMove })
                    TableGame.GOMOKU -> {
                        add(MenuEntry("落子前确认（防误触）", gomokuConfirm) { gomokuConfirm = !gomokuConfirm; stonePreview = -1 })
                        add(MenuEntry("棋子上显示手数", gomokuNumbers) { gomokuNumbers = !gomokuNumbers })
                    }
                    TableGame.XIANGQI -> add(MenuEntry("走子前确认（防误触）", xiangqiConfirm) { xiangqiConfirm = !xiangqiConfirm; chessTarget = -1 })
                    else -> Unit
                }
                onScores?.let { add(MenuEntry("计分器", onClick = it)) }
                // A local game can be put away unfinished (认输 in 飞行棋 only takes one side out); the home card then stops saying 进行中.
                if (onEnd != null && !finished) add(MenuEntry("结束对局") { ending = true })
                add(MenuEntry("对局规则", onClick = onRules))
            }
            DockIcons(actions, menu)
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Keep the board composed for move and victory animations. An unplaced board
        // cannot intercept touches or enter the accessibility tree behind the editor.
        val boardLayer =
            Modifier.fillMaxSize().layout { measurable, constraints ->
                val boardContent = measurable.measure(constraints)
                layout(boardContent.width, boardContent.height) { if (!coordinates) boardContent.placeRelative(0, 0) }
            }
        val ratio = if (game == TableGame.XIANGQI) XIANGQI_RATIO else 1f
        Column(boardLayer.padding(horizontal = 14.dp)) {
            TableTopBar(game.title, if (network) "$mode · $meta" else meta, onBack, onRules)
            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (maxWidth >= 600.dp && maxWidth > maxHeight) {
                    val boardWidth = minOf(maxWidth * .58f, (maxHeight - 12.dp) * ratio)
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Board(Modifier.width(boardWidth).align(Alignment.CenterVertically))
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            PlayerStrip(cards)
                            TurnLine(heading, note ?: subtitle, warning = note != null)
                            if (game == TableGame.LUDO) EventTicker(describeFlightLog(liveLudo!!))
                            Dock()
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().widthIn(max = 600.dp).align(Alignment.TopCenter)) {
                        PlayerStrip(cards)
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                            Board(Modifier.width(minOf(maxWidth, maxHeight * ratio)))
                        }
                        TurnLine(heading, note ?: subtitle, warning = note != null)
                        if (game == TableGame.LUDO) EventTicker(describeFlightLog(liveLudo!!), Modifier.padding(top = 4.dp), maxLines = 1)
                        Spacer(Modifier.height(6.dp))
                        Dock()
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        if (coordinates) {
            val close = { coordinates = false }
            BackHandler(onBack = close)
            PositionEditor(session, selected, active, close) { action ->
                onAction(action)
                close()
            }
        }
    }
    if (showLog && game != TableGame.GOMOKU)
        AlertDialog(
            onDismissRequest = { showLog = false },
            title = { Text(if (game == TableGame.LUDO) "对局动态" else "着法记录") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val lines = if (liveLudo != null) describeFlightLog(liveLudo, limit = 60) else notationRounds(session.encode())
                    if (lines.isEmpty()) Text("还没有动态", color = p.mutedInk)
                    lines.forEach { Text(it, fontSize = 13.sp, lineHeight = 18.sp) }
                }
            },
            confirmButton = { TextButton(onClick = { showLog = false }) { Text("关闭") } },
        )
    if (resign)
        AlertDialog(
            onDismissRequest = { resign = false },
            title = { Text("确认认输？") },
            text = {
                Text(
                    if (game == TableGame.LUDO && session.resignedSeats.size < session.playerCount - 2) "本方飞机会退出，其他玩家继续本局。"
                    else "对手将赢得本局。"
                )
            },
            confirmButton = {
                TextButton(onClick = { resign = false; if (canResign) onAction(TableAction.Resign) }) { Text("确认认输", color = p.error) }
            },
            dismissButton = { TextButton(onClick = { resign = false }) { Text("继续对局", color = p.mutedInk) } },
        )
    if (ending)
        AlertDialog(
            onDismissRequest = { ending = false },
            title = { Text("结束这局？") },
            text = { Text("棋盘不再保留，本局不计胜负，首页不再显示「进行中」。") },
            confirmButton = { TextButton(onClick = { ending = false; onEnd?.invoke() }) { Text("结束对局", color = p.error) } },
            dismissButton = { TextButton(onClick = { ending = false }) { Text("继续对局", color = p.mutedInk) } },
        )
}

/** Xiangqi record in rounds: "1. 炮二平五　马8进7". */
private fun notationRounds(encoded: String): List<String> {
    val simple = mapOf('馬' to '马', '車' to '车', '帥' to '帅', '將' to '将')
    val moves = xiangqiNotation(encoded).map { m -> m.map { simple[it] ?: it }.joinToString("") }
    return moves.chunked(2).mapIndexed { i, pair -> "${i + 1}. " + pair.joinToString("　") }
}

/** "3 格 + 跳 4 → 撞回 1 架" style summary of a previewed move. */
private fun moveSummary(steps: List<FlightStep>): String =
    buildList {
        steps.forEach { s ->
            when (s) {
                is FlightStep.Hops -> add(if (s.progresses.singleOrNull() == 0 && s.points.size == 1) "到起飞点" else "${s.points.size} 格")
                is FlightStep.Jump -> add("跳 4")
                is FlightStep.Flight -> add("飞越")
                is FlightStep.Return -> add("撞回 ${s.planes.size} 架")
                is FlightStep.Finish -> add("到达终点")
                is FlightStep.Roll -> Unit
            }
        }
    }.joinToString(" → ")

@Composable
private fun PlaneEmblem(color: Color, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val u = size.minDimension
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(u * .5f, u * .04f); lineTo(u * .58f, u * .4f); lineTo(u * .96f, u * .6f); lineTo(u * .96f, u * .7f)
            lineTo(u * .58f, u * .58f); lineTo(u * .58f, u * .8f); lineTo(u * .7f, u * .9f); lineTo(u * .7f, u * .98f)
            lineTo(u * .5f, u * .92f); lineTo(u * .3f, u * .98f); lineTo(u * .3f, u * .9f); lineTo(u * .42f, u * .8f)
            lineTo(u * .42f, u * .58f); lineTo(u * .04f, u * .7f); lineTo(u * .04f, u * .6f); lineTo(u * .42f, u * .4f); close()
        }
        drawPath(path, color)
    }
}

@Composable
private fun PlaneChips(legal: List<Int>, chosen: Int?, accent: Color, onPick: (Int) -> Unit) {
    val p = KBoardColors
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (id in legal) {
            val on = id == chosen
            Box(
                Modifier.weight(1f)
                    
                    .heightIn(min = 48.dp)
                    .background(if (on) accent else p.surface, RoundedCornerShape(10.dp))
                    .selectable(selected = on, role = Role.RadioButton) { onPick(id) },
                contentAlignment = Alignment.Center,
            ) { Text("${id + 1} 号机", color = if (on) Color.White else p.ink, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal) }
        }
    }
}

/**
 * A status line in the dock's button slot. It is plain centred text with no fill or outline, so it cannot be
 * mistaken for a disabled button; only a real action gets a solid [PrimaryAction].
 */
/**
 * The dock once an online board game is over: 再来一局 for a seated player, then 等对手同意 with a way to take it
 * back; the other side's request shows on the button; spectators and an absent opponent get words only.
 */
@Composable
private fun RematchDock(rematch: com.kc.board.net.RoomRematch, onRematch: ((Boolean) -> Unit)?, modifier: Modifier) {
    val sound = LocalStudioAudio.current
    // The other side asking is worth a sound: after a game people look away from the board.
    var heard by remember { mutableIntStateOf(rematch.agreed) }
    LaunchedEffect(rematch.agreed) {
        val others = rematch.agreed - (if (rematch.mine) 1 else 0)
        if (rematch.agreed > heard && others > 0 && rematch.seated) sound.play(StudioCue.READY_TOGGLED)
        heard = rematch.agreed
    }
    when {
        !rematch.seated || rematch.absent || onRematch == null -> HintPanel(rematch.title, rematch.detail, modifier)
        rematch.mine -> Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            HintPanel(rematch.title, rematch.detail, Modifier.weight(1f))
            if (rematch.agreed < rematch.needed) GhostButton("取消", true, Modifier.width(76.dp)) { onRematch(false) }
        }
        else -> PrimaryAction("再来一局", if (rematch.agreed > 0) rematch.title.takeIf { rematch.needed == 2 } ?: rematch.detail else null,
            true, modifier) {
            sound.play(StudioCue.READY_TOGGLED)
            onRematch(true)
        }
    }
}

@Composable
private fun HintPanel(title: String, detail: String?, modifier: Modifier) {
    val p = KBoardColors
    Column(
        modifier.heightIn(min = 56.dp).padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = p.mutedInk, fontSize = 14.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (!detail.isNullOrEmpty()) Text(detail, color = p.mutedInk.copy(alpha = .85f), fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun GhostButton(label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = KBoardColors
    Box(
        modifier.height(56.dp)
            .border(1.dp, p.divider, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TableIconImage(TableIcon.GRID, if (enabled) p.ink else p.mutedInk, Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, color = if (enabled) p.ink else p.mutedInk, fontSize = 13.5.sp)
        }
    }
}

@Composable
private fun PositionEditor(
    session: TableSession,
    initial: ChessPosition?,
    active: Boolean,
    onClose: () -> Unit,
    submit: (TableAction) -> Unit,
) {
    val gomoku = session.gomoku
    val chess = session.chess
    val w = gomoku?.size ?: 9
    val h = gomoku?.size ?: 10
    var x by rememberSaveable { mutableIntStateOf(initial?.x ?: w / 2) }
    var y by rememberSaveable { mutableIntStateOf(initial?.y ?: if (chess == null) h / 2 else 9) }
    var toX by rememberSaveable { mutableIntStateOf(x) }
    var toY by rememberSaveable { mutableIntStateOf(y) }
    val current = if (chess != null) ChessPosition(x, y) else null
    val possible =
        remember(chess, current) {
            if (chess != null && current != null)
                ChineseChessEngine().legalMovesFrom(chess, current)
            else emptyList()
        }
    val dest = if (chess != null) ChessPosition(toX, toY) else null
    val legal =
        active &&
            if (gomoku != null) gomoku.stoneAt(y, x) == null else possible.any { it.to == dest }
    val ink = KBoardColors
    Surface(modifier = Modifier.fillMaxSize(), color = ink.background) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 550.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                StudioHeader(if (gomoku != null) "坐标落子" else "坐标行棋", onClose)
                Column(
                    Modifier.fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        if (gomoku != null) "列从左到右，行从上到下。" else "红方位于下方，第 1 行在黑方底线。",
                        color = ink.mutedInk,
                        fontSize = 14.sp,
                    )
                    if (chess != null) Text("起点", color = ink.ink)
                    CoordinatePair(w, h, x, y, { x = it }, { y = it })
                    if (chess != null) {
                        val piece = chess.pieceAt(current!!)
                        Text(
                            if (piece == null) "起点为空"
                            else
                                "${if(piece.side==ChessSide.RED)"红方" else "黑方"}${pieceLabel(piece)}",
                            color = ink.mutedInk,
                            fontSize = 13.sp,
                        )
                        Text("终点", color = ink.ink)
                        CoordinatePair(w, h, toX, toY, { toX = it }, { toY = it })
                        if (possible.isNotEmpty())
                            Text(
                                "可走 " + possible.joinToString("、") { squareName(it.to.x, it.to.y) },
                                color = ink.mutedInk,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                            )
                    } else if (gomoku != null) {
                        val piece = gomoku.stoneAt(y, x)
                        Text(
                            "${squareName(x,y)} · " +
                                when (piece) {
                                    GomokuStone.BLACK -> "已有黑子"
                                    GomokuStone.WHITE -> "已有白子"
                                    null -> "空点"
                                },
                            color = ink.mutedInk,
                            fontSize = 14.sp,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            submit(
                                if (chess != null) TableAction.Move(x, y, toX, toY)
                                else TableAction.Place(y, x)
                            )
                        },
                        enabled = legal,
                        modifier = Modifier.weight(1.6f).heightIn(min = 48.dp),
                    ) {
                        Text("确认落子")
                    }
                }
            }
        }
    }
}

@Composable
private fun CoordinatePair(
    w: Int,
    h: Int,
    x: Int,
    y: Int,
    changeX: (Int) -> Unit,
    changeY: (Int) -> Unit,
) {
    var axis by rememberSaveable { mutableIntStateOf(-1) }
    fun label(column: Boolean, value: Int) =
        if (column) "${('A'.code + value).toChar()} 列" else "第 ${value + 1} 行"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (index in 0..1) {
                OutlinedButton(
                    onClick = { axis = if (axis == index) -1 else index },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    Text(label(index == 0, if (index == 0) x else y))
                }
            }
        }
        if (axis >= 0) {
            val column = axis == 0
            val values = 0 until if (column) w else h
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns =
                    when {
                        maxWidth < 210.dp -> 2
                        maxWidth < 285.dp -> 3
                        else -> 4
                    }
                Column(Modifier.fillMaxWidth()) {
                    for (row in values.chunked(columns)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            for (value in row) {
                                val selected = value == if (column) x else y
                                TextButton(
                                    onClick = {
                                        if (column) changeX(value) else changeY(value)
                                        axis = -1
                                    },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    colors =
                                        ButtonDefaults.textButtonColors(
                                            containerColor =
                                                if (selected) KBoardColors.panel
                                                else Color.Transparent,
                                            contentColor =
                                                if (selected) KBoardColors.ink
                                                else KBoardColors.jade,
                                        ),
                                    contentPadding =
                                        PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                                ) {
                                    Text(label(column, value), fontSize = 14.sp)
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}
