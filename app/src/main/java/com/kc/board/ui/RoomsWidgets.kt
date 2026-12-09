package com.kc.board.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.net.BleSignal
import com.kc.board.net.NearbyRoom
import com.kc.board.net.NearbyTransport
import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomState
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.delay

internal val NearbyTransport.roomLabel: String get() = when (this) {
    NearbyTransport.LAN -> "Wi-Fi / 热点"
    NearbyTransport.BLE -> "蓝牙"
    NearbyTransport.INTERNET -> "互联网"
}
internal val TableGame.roomTitle: String get() = when (this) {
    TableGame.GOMOKU -> "五子棋"
    TableGame.XIANGQI -> "中国象棋"
    TableGame.LUDO -> "飞行棋"
    TableGame.BLACKJACK -> "21点"
    TableGame.ZHAJINHUA -> "炸金花"
    TableGame.DOUDIZHU -> "斗地主"
    TableGame.HOLDEM -> "德州扑克"
}
internal fun seatTitle(game: TableGame, index: Int): String {
    return when (game) {
        TableGame.GOMOKU -> if (index == 0) "黑方" else "白方"
        TableGame.XIANGQI -> if (index == 0) "红方" else "黑方"
        TableGame.LUDO -> listOf("红方", "黄方", "绿方", "蓝方").getOrElse(index) { "棋手" }
        else -> "${index + 1} 号位"
    }
}

@Composable
internal fun RoomHeader(title: String, onBack: () -> Unit, accessory: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "返回" },
        ) {
            val color = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.size(24.dp)) {
                val a = Offset(size.width * .63f, size.height * .22f)
                val b = Offset(size.width * .35f, size.height * .50f)
                val c = Offset(size.width * .63f, size.height * .78f)
                drawLine(color, a, b, 2.dp.toPx(), StrokeCap.Round)
                drawLine(color, b, c, 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Text(
            title, modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold,
        )
        accessory?.invoke()
    }
}

@Composable
internal fun RoomPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
    ) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content) }
}

@Composable
internal fun RoomSectionTitle(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() },
    )
}

@Composable
internal fun RoomDetail(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RoomNotice(message: String) {
    if (message.isBlank()) return
    Text(
        message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
            .clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.secondary.copy(alpha = .09f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
internal fun <T> RoomChoices(options: List<T>, selected: T, label: (T) -> String, enabled: Boolean = true, onSelect: (T) -> Unit) {
    // More than four choices wrap into rows of three, and four with a long name into rows of two, so
    // four-character names stay on one line.
    val perRow = when {
        options.size > 4 -> 3
        options.size == 4 && options.any { label(it).length >= 4 } -> 2
        else -> options.size.coerceAtLeast(1)
    }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) { options.chunked(perRow).forEach { row ->
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        row.forEach { choice ->
            val active = choice == selected
            val shape = RoundedCornerShape(14.dp)
            val colors = MaterialTheme.colorScheme
            // The same look as the rule choices below them: solid amber when chosen, an outlined slot otherwise.
            val p = KBoardColors
            val border = if (active) Color.Transparent else p.divider
            val background = if (active) p.amber else p.panel
            Box(
                Modifier.weight(1f).clip(shape).background(background).border(1.dp, border, shape)
                    .selectable(active, enabled = enabled, role = Role.RadioButton) { onSelect(choice) }
                    .heightIn(min = 48.dp).padding(5.dp), contentAlignment = Alignment.Center,
            ) {
                Text(label(choice), style = MaterialTheme.typography.labelLarge,
                    color = if (active) p.onAccent else colors.onSurface, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
            }
        }
        repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
    }
    } }
}

@Composable
internal fun RoomPrimary(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth()) {
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(14.dp)) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun RoomSecondary(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth()) {
    OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(14.dp)) {
        Text(label)
    }
}

@Composable
internal fun RoomResult(room: NearbyRoom, onSelect: () -> Unit) {
    val title = room.title.ifBlank { "附近房间" }
    val signal = room.signal.takeIf { room.transport == NearbyTransport.BLE && !room.ambiguous }
    val signalLabel = if (signal == null) Modifier else Modifier.semantics {
        contentDescription = "$title，房间码 ${room.id}，${signal.description}"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !room.ambiguous, role = Role.Button, onClickLabel = "加入棋桌", onClick = onSelect)
            .then(signalLabel)
            .heightIn(min = 60.dp).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondary.copy(alpha = .13f)), contentAlignment = Alignment.Center) {
            val color = MaterialTheme.colorScheme.secondary
            Canvas(Modifier.size(20.dp)) {
                val w = size.width
                val h = size.height
                val a = Offset(w * .30f, h * .65f)
                val b = Offset(w * .70f, h * .35f)
                drawLine(color, a, b, 1.5.dp.toPx(), StrokeCap.Round)
                drawCircle(color, 3.dp.toPx(), a)
                drawCircle(color, 3.dp.toPx(), b)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            RoomDetail(if (room.ambiguous) "房间码 " + room.id + " 重复，请一位房主重新开房。" else "房间码 " + room.id)
        }
        if (signal != null) {
            SignalBars(signal)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (room.ambiguous) "同码" else "加入",
            color = if (room.ambiguous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
            style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun SignalBars(signal: BleSignal) {
    val active = MaterialTheme.colorScheme.secondary
    val inactive = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.size(23.dp, 18.dp)) {
        val stroke = 3.5.dp.toPx()
        val pitch = stroke + 3.dp.toPx()
        repeat(4) { index ->
            val x = stroke / 2 + pitch * index
            val height = 7.dp.toPx() + index * stroke
            drawLine(if (index < signal.bars) active else inactive,
                Offset(x, size.height - height + stroke / 2), Offset(x, size.height - stroke / 2), stroke, StrokeCap.Round)
        }
    }
}

@Composable
internal fun SeatList(
    state: RoomState,
    onSwap: (Int) -> Unit,
    onReplace: (Int) -> Unit,
    onTakeOver: (Int) -> Unit,
) {
    val own = state.members.firstOrNull { it.seat == state.mySeat && it.seat >= 0 }
    RoomPanel {
        RoomSectionTitle("棋手席")
        repeat(state.seats.coerceIn(2, 4)) { index ->
            val occupant = state.members.firstOrNull { it.seat == index }
            val self = state.mySeat == index
            val grace = occupant?.remainingGraceSeconds ?: 0
            var remaining by remember(state.roomCode, index, occupant?.name, grace) { mutableIntStateOf(grace) }
            LaunchedEffect(state.roomCode, index, occupant?.name, grace) {
                val deadline = android.os.SystemClock.elapsedRealtime() + grace * 1_000L
                while (remaining > 0) {
                    delay(1_000)
                    remaining = ((deadline - android.os.SystemClock.elapsedRealtime() + 999L) / 1_000L)
                        .coerceAtLeast(0L).toInt()
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                if (occupant != null) MemberAvatar(occupant.avatar, 36.dp)
                else Box(Modifier.size(36.dp).clip(CircleShape).border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .30f), CircleShape), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f)))
                }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    val title = if (occupant == null) "等待入座" else occupant.name + if (self) " · 你" else ""
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val status = when {
                        occupant == null -> ""
                        !occupant.connected -> when {
                            occupant.replaceable -> "可替补"
                            remaining > 0 -> "等待重连 · " + remaining + " 秒"
                            else -> "已离线"
                        }
                        state.phase == RoomPhase.LOBBY -> if (occupant.ready) "已准备" else "未准备"
                        state.table?.finished == false && state.table.turnSeat == index && !state.endedEarly -> "当前回合"
                        else -> ""
                    }
                    RoomDetail(listOf(seatTitle(state.game, index), status).filter(String::isNotEmpty).joinToString(" · "))
                }
                when {
                    occupant == null -> Unit
                    !occupant.connected && occupant.replaceable && state.mySeat < 0 && state.phase == RoomPhase.PLAYING && !state.endedEarly && state.table?.finished == false ->
                        TextButton(onClick = { onTakeOver(index) }) { Text("顶替上场") }
                    !occupant.connected && occupant.replaceable && (state.isHost || state.mySeat >= 0) && state.waitingCount > 0 ->
                        TextButton(onClick = { onReplace(index) }) { Text("安排候补") }
                    !occupant.connected -> Unit
                    state.phase == RoomPhase.LOBBY && !self && (own?.connected == true || state.mySeat < 0) ->
                        TextButton(onClick = { onSwap(index) }) { Text("换席") }
                    else -> Unit
                }
            }
        }
        if (state.watchers.isNotEmpty()) {
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            RoomSectionTitle("观众席")
            state.watchers.forEach { watcher ->
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                    MemberAvatar(watcher.avatar, 28.dp)
                    Text(watcher.name, modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (watcher.queued) Text("候补中", color = MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        } else {
            RoomDetail("暂无观众")
        }
    }
}
