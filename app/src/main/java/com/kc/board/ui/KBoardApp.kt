package com.kc.board.ui

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowInsetsController
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.kc.board.shared.table.*
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class Page {
    HOME,
    TABLE,
    ROOMS,
    PARTY,
    GUIDE,
    SETTINGS,
}

internal fun studioPrefs(context: Context): SharedPreferences =
    context.getSharedPreferences("kboard.settings", Context.MODE_PRIVATE)

internal data class PlaySetup(
    val ai: Boolean = false,
    val seat: Int = 0,
    val difficulty: Int = 1,
    val players: Int = 4,
    /** Who plays the computer side: the built-in computer or an AI model (xiangqi only). */
    val brain: com.kc.board.online.AiBrain = com.kc.board.online.AiBrain.BUILT_IN,
)

private fun SharedPreferences.setup(game: TableGame): PlaySetup {
    val count = if (game == TableGame.LUDO) getInt("players.${game.name}", 4).coerceIn(2, 4) else 2
    return PlaySetup(
        ai = getBoolean("ai.${game.name}", false),
        seat = getInt("seat.${game.name}", 0).coerceIn(0, count - 1),
        difficulty = getInt("difficulty.${game.name}", getInt("aiDefault", 1)).coerceIn(0, 2),
        players = count,
        brain = brain(game),
    )
}

private fun gameKey(g: TableGame) = if (g.isDeal) dealKey(g) else "table.1.${g.name}"

private fun SharedPreferences.begin(g: TableGame, s: PlaySetup) {
    val session = TableSession(g, if (g == TableGame.LUDO) s.players else 2)
    edit()
        .putString(gameKey(g), session.encode())
        .putBoolean("ai.${g.name}", s.ai)
        .putInt("seat.${g.name}", s.seat)
        .putInt("difficulty.${g.name}", s.difficulty)
        .putInt("players.${g.name}", s.players)
        .putString("brain.${g.name}", s.brain.id)
        .putString("brainName.${g.name}", s.brain.name)
        .putInt("revision.${g.name}", 0)
        .putBoolean("finished.${g.name}", false)
        .putBoolean("scored.${g.name}", false)
        .apply()
}

private fun SharedPreferences.loadTable(g: TableGame): TableSession? =
    getString(gameKey(g), null)?.let { TableSession.decode(it) }?.takeIf { it.game == g }

@Composable
fun KBoardApp() {
    val context = LocalContext.current
    val prefs = remember { studioPrefs(context) }
    // The signed-in account follows this phone's portrait (preset or photo), quietly and best effort.
    val account by remember(context) { com.kc.board.online.AccountStore.userFlow(context) }.collectAsState()
    val face = savedString("avatar", "p0")
    LaunchedEffect(face, account?.id) {
        if (account == null) return@LaunchedEffect
        delay(1500)
        try { com.kc.board.online.AccountApi.syncFace(context) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) {} // offline or refused: the next change or sign-in tries again
    }
    var themeName by remember { mutableStateOf(prefs.getString("theme", BoardTheme.INK.name)) }
    val theme = BoardTheme.fromStored(themeName)
    var motion by remember { mutableStateOf(prefs.getBoolean("motion", true)) }
    val resolver = context.contentResolver
    val scaleSetting = Settings.Global.ANIMATOR_DURATION_SCALE
    fun animationsEnabled() = Settings.Global.getFloat(resolver, scaleSetting, 1f) > 0f
    val systemMotion by produceState(initialValue = animationsEnabled(), key1 = resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { value = animationsEnabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(scaleSetting), false, observer)
        value = animationsEnabled()
        awaitDispose { resolver.unregisterContentObserver(observer) }
    }
    val view = LocalView.current
    SideEffect {
        val window = (context as? Activity)?.window
        if (window != null && Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = theme.colors.background.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor =
                if (Build.VERSION.SDK_INT >= 26) theme.colors.background.toArgb()
                else BoardTheme.INK.colors.background.toArgb()
        }
        if (Build.VERSION.SDK_INT >= 30) {
            val mask =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window?.insetsController?.setSystemBarsAppearance(if (theme.dark) 0 else mask, mask)
        } else {
            @Suppress("DEPRECATION")
            val light =
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    if (Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
            @Suppress("DEPRECATION")
            view.systemUiVisibility =
                if (theme.dark) view.systemUiVisibility and light.inv()
                else view.systemUiVisibility or light
        }
    }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var kind by rememberSaveable { mutableStateOf(TableGame.GOMOKU) }
    var rulesFrom by rememberSaveable { mutableStateOf(Page.HOME) }
    var setupGame by rememberSaveable { mutableStateOf<TableGame?>(null) }
    var generation by rememberSaveable { mutableIntStateOf(0) }
    val activeTables = remember { mutableMapOf<TableGame, TableSession>() }
    val roomViewState = rememberSaveableStateHolder()
    val pendingInvite = RoomInviteInbox.pending
    LaunchedEffect(pendingInvite) {
        if (pendingInvite != null) {
            setupGame = null
            page = Page.ROOMS
        }
    }
    val back: () -> Unit = { page = if (page == Page.GUIDE) rulesFrom else Page.HOME }
    BackHandler(
        enabled = page != Page.HOME && page != Page.ROOMS && page != Page.PARTY && setupGame == null,
        onBack = back,
    )
    KBoardTheme(theme) {
        CompositionLocalProvider(LocalMotion provides (motion && systemMotion)) {
            StudioAudio(prefs) {
                Box(
                    Modifier.fillMaxSize().background(KBoardColors.background),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    PageBackdrop(Modifier.matchParentSize())
                    PageTransition(page, motion && systemMotion, onReturn = { page = it }) { shown ->
                        val width =
                            if (shown == Page.TABLE || shown == Page.ROOMS) 1000.dp else 640.dp
                        Box(Modifier.widthIn(max = width).fillMaxSize()) {
                            when (shown) {
                                Page.HOME -> {
                                    val previous =
                                        remember(shown, generation) {
                                            TableGame.entries
                                                .filter { prefs.contains(gameKey(it)) }
                                                .associateWith { g ->
                                                    if (g.isDeal) "继续牌局"
                                                    else if (
                                                        prefs.getBoolean(
                                                            "finished.${g.name}",
                                                            false,
                                                        )
                                                    )
                                                        "查看棋局"
                                                    else "继续对局"
                                                }
                                        }
                                    val last = remember(shown, generation) {
                                        TableGame.entries.firstOrNull { it.name == prefs.getString("lastGame", null) }
                                    }
                                    HomeScreen(
                                        previous,
                                        last,
                                        { g ->
                                            prefs.edit().putString("lastGame", g.name).apply()
                                            kind = g
                                            if (previous.containsKey(g)) page = Page.TABLE
                                            else setupGame = g
                                        },
                                        { page = Page.ROOMS },
                                        { page = Page.PARTY },
                                        { page = Page.SETTINGS },
                                    )
                                }
                                Page.ROOMS ->
                                    roomViewState.SaveableStateProvider("nearby") {
                                        RoomsScreen(onBack = back)
                                    }
                                Page.PARTY -> PartyScreen(onBack = back)
                                Page.TABLE ->
                                    if (kind.isDeal) key(kind, generation) {
                                        LocalDealTable(
                                            kind, prefs, back,
                                            { rulesFrom = Page.TABLE; page = Page.GUIDE },
                                            { setupGame = kind },
                                            {
                                                // Leave first so the table stops (its computer turn is keyed on the page), then drop the save.
                                                page = Page.HOME
                                                prefs.edit().remove(dealKey(kind)).apply()
                                            },
                                            paused = setupGame != null || page != Page.TABLE,
                                        )
                                    } else key(kind, generation) {
                                        val saved by
                                            produceState<TableSession?>(
                                                activeTables[kind],
                                                kind,
                                                generation,
                                            ) {
                                                if (value == null) {
                                                    val loaded =
                                                        withContext(Dispatchers.Default) {
                                                            prefs.loadTable(kind)
                                                                ?: TableSession(kind)
                                                        }
                                                    activeTables[kind] = loaded
                                                    value = loaded
                                                }
                                            }
                                        saved?.let { table ->
                                            LocalTable(
                                                table,
                                                prefs.setup(kind),
                                                prefs,
                                                back,
                                                {
                                                    rulesFrom = Page.TABLE
                                                    page = Page.GUIDE
                                                },
                                                { setupGame = kind },
                                                {
                                                    page = Page.HOME
                                                    activeTables.remove(kind)
                                                    prefs.edit().remove(gameKey(kind)).remove("revision.${kind.name}").apply()
                                                },
                                                paused = setupGame != null || page != Page.TABLE,
                                            )
                                        }
                                            ?: Box(
                                                Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                CircularProgressIndicator()
                                            }
                                    }
                                Page.GUIDE -> RulesPage(kind, back)
                                Page.SETTINGS ->
                                    SettingsPage(
                                        theme,
                                        motion,
                                        {
                                            themeName = it.name
                                            prefs.edit().putString("theme", it.name).apply()
                                        },
                                        {
                                            motion = it
                                            prefs.edit().putBoolean("motion", it).apply()
                                        },
                                        back,
                                    )
                            }
                        }
                    }
                }
                setupGame?.takeIf { it.isDeal }?.let { target ->
                    DealSetupDialog(
                        target, remember(target, generation) { prefs.dealSetup(target) }, prefs.contains(dealKey(target)),
                        { setupGame = null },
                        { chosen ->
                            prefs.beginDeal(target, chosen)
                            kind = target
                            generation++
                            setupGame = null
                            page = Page.TABLE
                        },
                    )
                }
                setupGame?.takeIf { !it.isDeal }?.let { target ->
                    val replaces =
                        prefs.getInt("revision.${target.name}", 0) > 0 &&
                            !prefs.getBoolean("finished.${target.name}", false)
                    val config = remember(target, generation) {
                        prefs.setup(target).copy(difficulty = prefs.getInt("aiDefault", 1).coerceIn(0, 2))
                    }
                    SetupDialog(
                        target,
                        config,
                        replaces,
                        { setupGame = null },
                        { chosen ->
                            prefs.begin(target, chosen)
                            activeTables.remove(target)
                            kind = target
                            generation++
                            setupGame = null
                            page = Page.TABLE
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PageTransition(
    page: Page,
    animate: Boolean,
    onReturn: (Page) -> Unit,
    content: @Composable (Page) -> Unit,
) {
    var displayed by remember { mutableStateOf(page) }
    val opacity = remember { Animatable(1f) }
    val offset = with(LocalDensity.current) { 5.dp.toPx() }
    LaunchedEffect(page, animate) {
        if (!animate) {
            displayed = page
            opacity.snapTo(1f)
        } else {
            if (displayed != page) {
                opacity.animateTo(0f, tween(75))
                displayed = page
            }
            if (opacity.value < 1f) opacity.animateTo(1f, tween(135))
        }
    }
    val shown = if (animate) displayed else page
    val leaving = shown != page
    Box(
        Modifier.fillMaxSize().safeDrawingPadding().graphicsLayer {
            alpha = if (animate) opacity.value else 1f
            translationY = (1f - alpha) * offset * if (leaving) -1f else 1f
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        content(shown)
        if (leaving) {
            BackHandler { onReturn(shown) }
            Spacer(Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            })
        }
    }
}

@Composable
private fun LocalTable(
    session: TableSession,
    setup: PlaySetup,
    prefs: SharedPreferences,
    onBack: () -> Unit,
    onRules: () -> Unit,
    onNew: () -> Unit,
    onEnd: () -> Unit,
    paused: Boolean,
) {
    var version by remember(session) { mutableIntStateOf(session.revision) }
    val animate = LocalMotion.current
    fun save() {
        version++
        prefs
            .edit()
            .putString(gameKey(session.game), session.encode())
            .putBoolean("finished.${session.game.name}", session.finished)
            .putInt("revision.${session.game.name}", session.revision)
            .apply()
    }
    val players = session.playerCount
    val scoreKey = LocalScores.boardKey(session.game, setup.ai, players)
    val me = readPlayerName(LocalContext.current).ifBlank { "你" }
    var scores by remember(scoreKey) {
        mutableStateOf(LocalScores.load(prefs, scoreKey, LocalScores.boardNames(session.game, setup.ai, players, if (setup.ai) me else "")))
    }
    var showScores by rememberSaveable { mutableStateOf(false) }
    val scoredKey = "scored.${session.game.name}"
    fun updateScores(change: (com.kc.board.shared.score.ScoreBook) -> Unit) {
        val next = scores.copy().also(change)
        LocalScores.save(prefs, scoreKey, next); scores = next
    }
    fun submit(action: TableAction, seat: Int): Boolean {
        val wasFinished = session.finished
        if (!session.apply(action, seat)) return false
        if (!wasFinished && session.finished && !prefs.getBoolean(scoredKey, false)) {
            updateScores { LocalScores.recordBoard(it, session.game, players, session.winnerSeat, setup.ai, setup.seat) }
            prefs.edit().putBoolean(scoredKey, true).apply()
        }
        save()
        return true
    }
    /** Taking back a finished game also withdraws the result it scored. */
    fun undone(ok: Boolean, wasFinished: Boolean) {
        if (!ok) return
        if (wasFinished && !session.finished && prefs.getBoolean(scoredKey, false)) {
            updateScores { it.retractLast() }
            prefs.edit().putBoolean(scoredKey, false).apply()
        }
        save()
    }
    val busy = remember(session) { mutableStateOf(false) }
    val aiVoice = rememberAiVoice()
    LaunchedEffect(session, version, setup, paused) {
        if (!paused && setup.ai && !session.finished && session.turnSeat != setup.seat) {
            val actingSeat = session.turnSeat
            val before = version
            // Let the board finish showing the previous action before the computer acts again.
            withFrameNanos { }
            snapshotFlow { busy.value }.first { !it }
            val choose = session.planComputerTurn(setup.difficulty)
            if (animate) delay(if (setup.seat in session.resignedSeats) 110 else 320)
            val useModel = !setup.brain.builtIn && session.game in com.kc.board.online.AiOpponents.supported
            val modelMove = if (useModel) aiVoice.ask(setup.brain, session.game, session.encode(), "AI · " + setup.brain.name) else null
            fun current() = version == before && session.turnSeat == actingSeat && !session.finished
            // A model move that no longer fits (or a failed model) leaves the step to the built-in computer.
            if (modelMove != null && current() && submit(modelMove, actingSeat)) return@LaunchedEffect
            if (useModel && modelMove != null && current()) aiVoice.fallback("AI 的着法无效")
            val decision = withContext(Dispatchers.Default) { choose() }
            if (decision != null && current())
                submit(decision, actingSeat)
        }
    }
    CompositionLocalProvider(LocalTableBusy provides busy) { PlayTableView(
        session,
        version,
        if (setup.ai) setup.seat else null,
        false,
        canPlay = !session.finished,
        mode = when {
            !setup.ai -> "本地同桌"
            !setup.brain.builtIn && session.game in com.kc.board.online.AiOpponents.supported -> "人机 · AI ${setup.brain.name}"
            else -> "人机 · ${listOf("入门","标准","进阶")[setup.difficulty]}"
        },
        onAction = { intent ->
            val action =
                if (intent is TableAction.Roll) TableAction.Roll(Random.nextInt(1, 7)) else intent
            submit(action, if (setup.ai) setup.seat else session.turnSeat)
        },
        onBack = onBack,
        onRules = onRules,
        onNew = onNew,
        onUndo =
            when {
                session.game == TableGame.GOMOKU -> null
                setup.ai && !session.canUndoToSeat(setup.seat) -> null
                setup.ai -> ({ val was = session.finished; undone(session.undoToSeat(setup.seat), was) })
                else -> ({ val was = session.finished; undone(session.undo(), was) })
            },
        sameDeviceProfileSeat = setup.seat.takeIf { !setup.ai && session.game == TableGame.GOMOKU },
        sameDeviceName = readPlayerName(LocalContext.current),
        onScores = { showScores = true },
        onEnd = onEnd,
    ) }
    if (showScores)
        ScoreSheetDialog(
            scores, "${session.game.title}计分 · ${if (setup.ai) "人机" else "同桌"}${if (session.game == TableGame.LUDO) " $players 人" else ""}",
            editable = true, chips = false,
            onAdjust = { s, d, n -> updateScores { it.adjust(s, d, n, me, System.currentTimeMillis()) } },
            onReset = { updateScores { it.reset(me, System.currentTimeMillis()) } },
            onDismiss = { showScores = false },
        )
}

@Composable
internal fun NetworkTable(
    session: TableSession,
    canPlay: Boolean,
    onAction: (TableAction) -> Unit,
    onBack: () -> Unit,
    mySeat: Int? = null,
    revision: Int = session.revision,
    scores: RoomScores? = null,
    label: String = "附近联机",
    seatName: ((Int) -> String?)? = null,
    rematch: com.kc.board.net.RoomRematch? = null,
    onRematch: ((Boolean) -> Unit)? = null,
) {
    var rules by rememberSaveable { mutableStateOf(false) }
    var showScores by rememberSaveable { mutableStateOf(false) }
    if (showScores && scores != null) scores.Dialog(session.game) { showScores = false }
    if (rules) {
        BackHandler { rules = false }
        RulesPage(session.game) { rules = false }
    } else
        PlayTableView(
            session,
            revision,
            mySeat,
            true,
            canPlay,
            if (mySeat == null) "观战" else label,
            onAction,
            onBack,
            { rules = true },
            null,
            null,
            onScores = scores?.let { { showScores = true } },
            seatName = seatName,
            rematch = rematch,
            onRematch = onRematch,
        )
}

/** A room's score sheet as the room UI sees it: the shared book and what this member may do with it. */
internal class RoomScores(
    val book: com.kc.board.shared.score.ScoreBook,
    val editable: Boolean,
    val onAdjust: (Int, Int, String) -> Unit,
    val onReset: () -> Unit,
    val resetBlockedReason: String? = null,
) {
    @Composable
    fun Dialog(game: TableGame, onDismiss: () -> Unit) =
        ScoreSheetDialog(book, "${game.title}计分 · 房间", editable,
            chips = com.kc.board.shared.deal.DealGames.usesChips(game), onAdjust, onReset, onDismiss, resetBlockedReason)
}
