package com.kc.board.ui

import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.table.TableGame

internal val TableGame.title: String
    get() =
        when (this) {
            TableGame.GOMOKU -> "五子棋"
            TableGame.XIANGQI -> "中国象棋"
            TableGame.LUDO -> "飞行棋"
            TableGame.BLACKJACK -> "21点"
            TableGame.ZHAJINHUA -> "炸金花"
            TableGame.DOUDIZHU -> "斗地主"
            TableGame.HOLDEM -> "德州扑克"
        }

internal enum class Glyph {
    BACK,
    NEXT,
    RULES,
    RADIO,
    SETTINGS,
    DICE,
    LEDGER,
}

@Composable
internal fun GlyphImage(glyph: Glyph, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 24f
        fun p(x: Int, y: Int) = Offset(x * u, y * u)
        fun line(ax: Int, ay: Int, bx: Int, by: Int) =
            drawLine(tint, p(ax, ay), p(bx, by), u * 1.65f, StrokeCap.Round)
        when (glyph) {
            Glyph.BACK -> {
                line(15, 5, 8, 12)
                line(8, 12, 15, 19)
            }
            Glyph.NEXT -> {
                line(4, 12, 19, 12)
                line(13, 6, 19, 12)
                line(13, 18, 19, 12)
            }
            Glyph.RULES -> {
                drawCircle(tint, 9 * u, p(12, 12), style = Stroke(u * 1.5f))
                drawCircle(tint, u, p(12, 8))
                line(12, 12, 12, 16)
            }
            Glyph.RADIO -> {
                drawCircle(tint, 1.7f * u, p(12, 13))
                for (r in listOf(5f, 9f)) {
                    val box = androidx.compose.ui.geometry.Size(2 * r * u, 2 * r * u)
                    val org = p(12, 13) - Offset(r * u, r * u)
                    drawArc(
                        tint,
                        137f,
                        86f,
                        false,
                        org,
                        box,
                        style = Stroke(1.6f * u, cap = StrokeCap.Round),
                    )
                    drawArc(
                        tint,
                        317f,
                        86f,
                        false,
                        org,
                        box,
                        style = Stroke(1.6f * u, cap = StrokeCap.Round),
                    )
                }
            }
            Glyph.SETTINGS -> {
                for ((x, y) in listOf(8 to 7, 16 to 16)) {
                    line(3, y, 21, y)
                    drawCircle(tint, 3f * u, p(x, y))
                }
            }
            Glyph.DICE -> {
                drawRoundRect(
                    tint,
                    p(3, 3),
                    androidx.compose.ui.geometry.Size(18 * u, 18 * u),
                    androidx.compose.ui.geometry.CornerRadius(4 * u),
                    style = Stroke(u * 1.6f),
                )
                for ((x, y) in listOf(8 to 8, 16 to 8, 12 to 12, 8 to 16, 16 to 16)) drawCircle(
                    tint,
                    u * 1.3f,
                    p(x, y),
                )
            }
            Glyph.LEDGER -> {
                drawRoundRect(
                    tint,
                    p(4, 3),
                    androidx.compose.ui.geometry.Size(16 * u, 18 * u),
                    androidx.compose.ui.geometry.CornerRadius(3 * u),
                    style = Stroke(u * 1.6f),
                )
                line(8, 9, 16, 9)
                line(8, 13, 16, 13)
                line(8, 17, 13, 17)
            }
        }
    }
}

@Composable
internal fun RoundButton(label: String, glyph: Glyph, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(39.dp)
                .background(KBoardColors.surface, CircleShape)
                .border(1.dp, KBoardColors.divider, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            GlyphImage(glyph, KBoardColors.ink, Modifier.size(22.dp))
        }
    }
}

@Composable
internal fun StudioHeader(
    title: String,
    onBack: () -> Unit,
    extra: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton("返回", Glyph.BACK, onBack)
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 10.dp),
            color = KBoardColors.ink,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )
        extra?.invoke()
    }
}

/** Choices laid out [columns] to a row, every cell the same width, so a long list wraps into a tidy grid. */
@Composable
internal fun GridChoices(labels: List<String>, current: Int, columns: Int = 3, onSelect: (Int) -> Unit) {
    val p = KBoardColors
    val shape = RoundedCornerShape(10.dp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.indices.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { i ->
                    val active = i == current
                    Box(
                        Modifier.weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(shape)
                            .background(if (active) p.amber else p.panel)
                            .border(1.dp, if (active) Color.Transparent else p.divider, shape)
                            .selectable(selected = active, role = Role.RadioButton) { onSelect(i) }
                            .padding(horizontal = 3.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            labels[i],
                            color = if (active) p.onAccent else p.ink,
                            fontSize = 14.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun ActionChoices(labels: List<String>, current: Int, minChoiceWidth: Dp = 67.dp, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val vertical = maxWidth / labels.size < minChoiceWidth
        @Composable
        fun Choice(i: Int, modifier: Modifier) {
            val active = i == current
            val p = KBoardColors
            val shape = RoundedCornerShape(10.dp)
            Box(
                modifier
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .background(if (active) p.amber else p.panel)
                    // Unselected choices keep an outline so each one reads as something to tap.
                    .border(1.dp, if (active) Color.Transparent else p.divider, shape)
                    .selectable(selected = active, role = Role.RadioButton) { onSelect(i) }
                    .padding(horizontal = 3.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    labels[i],
                    color = if (active) p.onAccent else p.ink,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
        if (vertical)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                labels.indices.forEach { Choice(it, Modifier.fillMaxWidth()) }
            }
        else
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.indices.forEach { Choice(it, Modifier.weight(1f)) }
            }
    }
}

/**
 * A dialog body that scrolls, with a hairline at whichever edge has more content beyond it, so a choice cut by
 * the edge reads as "more below" rather than as a broken control.
 */
@Composable
internal fun EdgedScrollColumn(modifier: Modifier = Modifier, spacing: Dp = 4.dp, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val line = KBoardColors.divider
    Column(modifier) {
        HorizontalDivider(color = if (scroll.canScrollBackward) line else Color.Transparent)
        Column(
            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(spacing), content = content,
        )
        HorizontalDivider(color = if (scroll.canScrollForward) line else Color.Transparent)
    }
}

/**
 * Tells a deliberate close of a [StudioSheet] (a swipe down, Back with no keyboard about) from one that only
 * meant to drop the keyboard. Times come from [clock] so the rules can be tested.
 */
internal class SheetCloseWatch(private val clock: () -> Long = android.os.SystemClock::uptimeMillis) {
    private var imeUp = false
    private var imeDownAt = Long.MIN_VALUE / 2
    private var swipedAt = Long.MIN_VALUE / 2

    /** The keyboard as the sheet's window reports it; a change from up to down starts the grace period. */
    fun keyboard(up: Boolean) {
        if (imeUp && !up) imeDownAt = clock()
        imeUp = up
    }

    /** The keyboard was just closed by its own key, whatever the window insets say yet. */
    fun keyboardClosed() { imeDownAt = clock() }

    /** Clears focus and hides the keyboard in the sheet's window; set by the sheet once it is composed. */
    var dropKeyboard: () -> Unit = {}

    /** The finger is dragging the sheet itself down. */
    fun swiped() { swipedAt = clock() }

    /** Whether a request to hide the sheet, arriving now, may close it. */
    fun mayClose(keepOpen: Boolean): Boolean {
        val now = clock()
        if (now - swipedAt < SWIPE_MS) return true
        if (keepOpen) return false
        return !imeUp && now - imeDownAt >= KEYBOARD_MS
    }

    companion object {
        /** A keyboard that sends Back for its hide key does so at once; a deliberate Back comes later. */
        const val KEYBOARD_MS = 800L
        /** From the last movement of a drag to the sheet settling hidden after the finger lifts. */
        const val SWIPE_MS = 1500L
    }
}

/**
 * Marks [watch] while a finger on this element drags the sheet down (the sheet's own offset grows; the finger's
 * position within the sheet barely changes, as the sheet moves with it). Observes only, consumes nothing.
 */
@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.watchSwipe(watch: SheetCloseWatch, state: SheetState): Modifier = pointerInput(watch, state) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val start = runCatching { state.requireOffset() }.getOrNull() ?: return@awaitEachGesture
        var dragged = false
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            val moved = (runCatching { state.requireOffset() }.getOrNull() ?: start) - start
            if (moved > slop) dragged = true
            if (dragged) watch.swiped()
            if (!change.pressed) break
        }
    }
}

/**
 * The bottom drawer every form and sheet uses (room forms, table setup, the score sheet): full width, at most
 * ~90% of the screen, a scrolling body and a pinned action bar. [confirm] is the one solid gold button
 * (red when [destructive]); [cancel] is a quiet text button, or - with no [confirm] - a plain outlined "close".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StudioSheet(
    title: String,
    onDismiss: () -> Unit,
    confirm: String?,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    cancel: String? = "取消",
    destructive: Boolean = false,
    onRules: (() -> Unit)? = null,
    spacing: Dp = 12.dp,
    steady: Boolean = false,
    keepOpen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = KBoardColors
    // Closing the keyboard must never close the sheet. Many Chinese keyboards implement their own "hide" key by
    // sending Back, which reached the sheet and threw the form away; a tap on the dimmed page to drop the
    // keyboard did the same. So Back or a tap above the sheet while the keyboard is up, or within a moment of
    // it going down, only drops the keyboard. A swipe down is a deliberate gesture and always closes the sheet.
    // [keepOpen] (a form with typed input) additionally ignores Back and taps above it at any time: only its
    // buttons or a swipe close it.
    val guard by rememberUpdatedState(keepOpen)
    val watch = remember { SheetCloseWatch() }
    // A refused close (a tap above the sheet to drop the keyboard) still drops the keyboard.
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = {
        it != SheetValue.Hidden || watch.mayClose(guard) || run { watch.dropKeyboard(); false }
    })
    // The tallest body that still fits under the status bar together with the drag handle (48dp) and a
    // little air: a taller one first lays out under the status bar and then drops back, which shows as a jolt.
    val screen = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val maxHeight = minOf(screen * .9f, screen - statusBar - 72.dp)
    // A sheet that has slid away must also leave: its window otherwise stays up, invisible, and takes every touch
    // and Back, so the whole app looks frozen. The usual close calls [onDismiss] at once and this never fires; it
    // catches any path where the sheet ended Hidden but nobody asked to close it.
    val dismissNow by rememberUpdatedState(onDismiss)
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.currentValue }.first { it == SheetValue.Expanded }
        while (true) {
            androidx.compose.runtime.snapshotFlow { state.currentValue == SheetValue.Hidden && state.targetValue == SheetValue.Hidden }
                .first { it }
            kotlinx.coroutines.delay(250)
            if (state.currentValue == SheetValue.Hidden && state.targetValue == SheetValue.Hidden) { dismissNow(); break }
        }
    }
    ModalBottomSheet(
        // Material3 1.4 still asks to dismiss even when Hidden was refused: only a sheet that really went away (or
        // may) closes; otherwise just drop the keyboard. The 取消 button calls [onDismiss] directly.
        onDismissRequest = {
            if (!state.isVisible || watch.mayClose(guard)) onDismiss() else watch.dropKeyboard()
        },
        sheetState = state,
        containerColor = p.surface,
        contentColor = p.ink,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { Box(Modifier.watchSwipe(watch, state)) { BottomSheetDefaults.DragHandle() } },
    ) {
        // The keyboard as this sheet's window sees it, for [SheetCloseWatch.mayClose].
        val imeUp = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
        // Focus and keyboard of the sheet's own window (it is a separate window from the page under it).
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        SideEffect {
            watch.keyboard(imeUp)
            watch.dropKeyboard = { focus.clearFocus(); keyboard?.hide() }
        }
        // Back is taken here, before the sheet's own handler sees it, while it must not close the sheet: the
        // keyboard is up or just went down (a keyboard's hide key passing Back on), or a typed form is open.
        // Letting the sheet refuse it instead started a close animation that raced the keyboard going down.
        var keyboardGrace by remember { mutableStateOf(true) }
        LaunchedEffect(imeUp) {
            if (imeUp) keyboardGrace = true
            else { keyboardGrace = true; kotlinx.coroutines.delay(SheetCloseWatch.KEYBOARD_MS); keyboardGrace = false }
        }
        androidx.activity.compose.BackHandler(enabled = guard || imeUp || keyboardGrace) {
            watch.dropKeyboard()
        }
        // When the content grows (e.g. choosing 人机练习 adds rows), the sheet can stay at its old
        // offset on a slow phone and push the buttons off screen. Settle it again after each change.
        var contentHeight by remember { mutableIntStateOf(0) }
        LaunchedEffect(contentHeight) {
            if (contentHeight == 0) return@LaunchedEffect
            withFrameNanos { }
            if (state.targetValue == SheetValue.Expanded && state.currentValue == SheetValue.Expanded) runCatching { state.expand() }
        }
        // [steady] sheets (forms whose rows change with the choices, such as creating a room) keep one height,
        // so switching between a short and a long form never resizes the sheet under the finger.
        val body = if (steady) Modifier.height(maxHeight) else Modifier.heightIn(max = maxHeight)
        Column(
            Modifier.fillMaxWidth().then(body).onSizeChanged { contentHeight = it.height }
                .watchSwipe(watch, state)
                // A keyboard's own hide key arrives as Back flagged as coming from the soft keyboard: it only
                // drops the keyboard (the focused field is inside this column, so the event passes here first).
                .onPreviewKeyEvent { e ->
                    val native = e.nativeKeyEvent
                    if (native.keyCode == android.view.KeyEvent.KEYCODE_BACK && native.flags and android.view.KeyEvent.FLAG_SOFT_KEYBOARD != 0) {
                        watch.keyboardClosed()
                        if (native.action == android.view.KeyEvent.ACTION_UP) watch.dropKeyboard()
                        true
                    } else false
                },
        ) {
            // One height with or without the 查看规则 link, so switching to the rules never resizes the sheet.
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    Modifier.weight(1f).padding(vertical = 6.dp),
                    color = p.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                )
                if (onRules != null) SheetLink("查看规则", onRules)
            }
            EdgedScrollColumn(Modifier.weight(1f, fill = steady).padding(horizontal = 20.dp), spacing) { content() }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (confirm == null) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = p.ink),
                    ) { Text(cancel ?: "关闭") }
                } else {
                    if (cancel != null)
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = p.mutedInk),
                        ) { Text(cancel) }
                    Button(
                        onClick = onConfirm,
                        enabled = confirmEnabled,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (destructive) p.error else p.amber,
                            contentColor = p.onAccent,
                        ),
                    ) { Text(confirm, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}

/** A quiet in-sheet text link such as "查看规则", with a 48dp target. */
@Composable
internal fun SheetLink(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = KBoardColors.jade),
    ) { Text(label, fontSize = 14.sp) }
}
