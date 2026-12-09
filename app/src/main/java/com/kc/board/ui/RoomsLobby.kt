package com.kc.board.ui

import com.kc.board.net.rematch

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.net.RoomController
import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomState

private val RoomState.roleLabel: String get() = when {
    isHost && mySeat < 0 -> "房主 · 观众"
    isHost -> "房主 · " + seatTitle(game, mySeat)
    mySeat >= 0 -> seatTitle(game, mySeat)
    else -> "观众"
}

@Composable
internal fun RetainedRoom(state: RoomState, onOpen: () -> Unit) {
    val status = when {
        state.phase == RoomPhase.DISCONNECTED -> "连接中断，可重连"
        state.phase == RoomPhase.JOINING -> "正在重连"
        state.deal != null -> "牌局进行中"
        state.table?.finished == true || state.endedEarly -> "本局已结束"
        state.paused -> "棋局已暂停"
        state.phase == RoomPhase.PLAYING -> "对局中"
        else -> "等候开局"
    }
    val hasRoster = state.isHost || state.members.isNotEmpty() || state.watchers.isNotEmpty()
    RoomPanel {
        RoomSectionTitle("房间 " + state.roomCode)
        RoomDetail(listOfNotNull(state.game.roomTitle.takeIf { hasRoster }, state.transport.roomLabel,
            state.roleLabel.takeIf { hasRoster }, status).joinToString(" · "))
        RoomPrimary("返回当前房间", onOpen)
    }
}

@Composable
internal fun Lobby(
    state: RoomState, controller: RoomController,
    onOpen: () -> Unit, copiedCode: Boolean, onCopyCode: () -> Unit, onReconnect: () -> Unit,
    onLeave: () -> Unit, onEnd: () -> Unit,
) {
    val table = state.table
    val deal = state.deal
    val inPlay = table != null || deal != null
    val sound = LocalStudioAudio.current
    val connected = state.phase == RoomPhase.PLAYING || state.phase == RoomPhase.LOBBY
    val own = state.members.firstOrNull { it.seat >= 0 && it.seat == state.mySeat }
    // A room remembered from last time (or still being entered) knows only its code until the host answers:
    // its game, seats and this member's role are defaults then, so they are not shown.
    val unsynced = state.members.isEmpty() && !state.isHost && inPlay.not() &&
        (state.phase == RoomPhase.DISCONNECTED || state.phase == RoomPhase.JOINING)
    val role = if (unsynced) "等待同步席位" else state.roleLabel
    val detail = when {
        state.phase == RoomPhase.DISCONNECTED -> "与房主的连接已中断。重连后将同步最新棋盘和席位。"
        state.phase == RoomPhase.JOINING -> "正在与房主同步席位和棋局。"
        deal != null -> "牌局进行中。离线的座位由电脑暂代，重连后自动交还；旁观者可以接替电脑座位。"
        state.endedEarly -> "本局因棋手离线中止。"
        table?.finished == true -> if (state.mySeat >= 0) "本局已结束。双方都点「再来一局」就在原座位开下一局；要换座或改规则，由房主回到等候室。"
            else "本局已结束。棋手都同意后会在原座位开下一局。"
        state.paused -> "有棋手离线，棋局暂时保留。超过 30 秒后可安排候补棋友接手。"
        table != null -> "棋局进行中。"
        state.mySeat < 0 -> if (state.canTakeSeat) "你正在观战。可以申请上场，空位按申请顺序安排。" else "已加入候补，空位将按申请顺序安排。"
        state.canStart && state.fillComputers && state.members.size < state.seats -> "在座玩家已准备。开局后空座由电脑补位。"
        state.canStart -> "所有棋手均已准备，可以开局。"
        own?.ready == true -> "你已准备，等待房主开局。"
        else -> "就座后请准备，所有棋手准备好后由房主开局。"
    }
    RoomPanel {
        RoomSectionTitle(if (!unsynced) state.game.roomTitle else if (state.phase == RoomPhase.JOINING) "正在进入棋桌" else "上次的棋桌")
        RoomDetail(state.transport.roomLabel + " · " + role)
        if (state.roomCode.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(state.roomCode, modifier = Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium, letterSpacing = 4.sp)
                TextButton(onClick = onCopyCode) { Text(if (copiedCode) "已复制" else "复制房间码") }
            }
        }
        RoomDetail(detail)
        if (state.game.isDeal && !unsynced) {
            com.kc.board.shared.deal.DealGames.summary(state.game, state.rules).forEach { RoomDetail(it) }
            if (state.fillComputers) RoomDetail("空座由电脑补位")
        }
    }

    if (state.phase == RoomPhase.DISCONNECTED) {
        RoomPrimary("重新连接", onReconnect)
        if (inPlay) RoomSecondary("查看上次同步的牌面或棋盘", onOpen)
    } else if (state.phase == RoomPhase.JOINING) {
        RoomNotice("正在恢复这张棋桌的连接")
    } else {
        if (deal != null) {
            RoomPrimary(if (state.mySeat < 0) "进入观战" else "回到牌桌", onOpen)
            if (state.isHost) RoomSecondary("结束牌局，回到等候室", controller::backToLobby)
            if (state.mySeat < 0) {
                state.computers.filter { seat -> state.members.none { it.seat == seat } }.sorted().forEach { seat ->
                    RoomSecondary("接替 ${seat + 1} 号位（电脑）", { controller.takeOver(seat) })
                }
            }
        } else if (table != null) {
            RoomPrimary(if (table.finished || state.endedEarly) "查看终局" else if (state.mySeat < 0) "进入观战" else "回到棋盘", onOpen)
            val rematch = state.rematch()
            if (rematch != null && rematch.seated) {
                if (rematch.mine) RoomSecondary("取消再来一局", { controller.setReady(false) })
                else RoomSecondary(if (rematch.agreed > 0) "再来一局（${rematch.title}）" else "再来一局", {
                    sound.play(StudioCue.READY_TOGGLED); controller.setReady(true)
                }, !rematch.absent)
            }
            if ((table.finished || state.endedEarly) && state.isHost) {
                RoomSecondary("回到等候室", controller::backToLobby)
            }
        } else if (state.isHost && own?.ready != false) {
            RoomPrimary("开始对局", controller::startGame, connected && state.canStart)
        }
        if (!inPlay && own != null) {
            val toggle = {
                sound.play(StudioCue.READY_TOGGLED)
                controller.setReady(!own.ready)
            }
            if (own.ready) RoomSecondary("取消准备", toggle, connected)
            else RoomPrimary("准备", toggle, connected)
        }
    }

    if (!unsynced) SeatList(state, onSwap = controller::askSwap, onReplace = controller::replaceDisconnected, onTakeOver = controller::takeOver)
    if (connected) {
        if (state.mySeat < 0 && deal == null && table?.finished != true && !state.endedEarly) {
            if (state.canTakeSeat) RoomSecondary("申请上场", controller::requestSeat)
            else if (state.phase == RoomPhase.LOBBY) RoomSecondary("取消候补", controller::standUp)
            else RoomDetail("你已在候补队列。")
        } else if (state.mySeat >= 0 && state.phase == RoomPhase.LOBBY) {
            RoomSecondary("让座并观战", controller::standUp)
        }
        if (state.canEndInterrupted) RoomSecondary("结束中断的对局", onEnd)
    }
    val context = LocalContext.current
    var copied by rememberSaveable(state.roomCode) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = {
            val diagnostics = buildString {
                @Suppress("DEPRECATION")
                val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
                appendLine("弈叙 $version · Android API ${android.os.Build.VERSION.SDK_INT}")
                appendLine((if (unsynced) "未同步" else state.game.roomTitle) + " / " + state.transport.roomLabel + " / " + role)
                appendLine("房间 " + state.roomCode + " / " + state.phase.name)
                appendLine("棋手 " + state.members.count { it.connected } + " / " + state.seats + " · 旁观 " + state.spectatorCount)
                appendLine("传输 " + state.transport.name)
                if (table != null) appendLine("棋局步数 " + state.revision)
                if (state.message.isNotBlank()) appendLine(state.message)
            }
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("弈叙连接信息", diagnostics))
            copied = clipboard != null
        }) { Text(if (copied) "已复制连接信息" else "复制连接信息") }
        TextButton(onClick = onLeave) {
            val online = state.members.count { it.connected } + state.spectatorCount
            val label = if (state.isHost && online > 1) "退出或解散" else if (state.isHost) "解散棋桌" else "离开棋桌"
            Text(label, color = MaterialTheme.colorScheme.error)
        }
    }
}
