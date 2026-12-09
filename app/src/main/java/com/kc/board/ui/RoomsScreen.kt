package com.kc.board.ui

import com.kc.board.net.rematch

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kc.board.net.ComputerPace
import com.kc.board.net.LanEndpoint
import com.kc.board.net.NearbyTransport
import com.kc.board.net.inPlay
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.kc.board.net.RoomController
import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomSignal
import com.kc.board.net.RoomState
import com.kc.board.shared.table.TableAction
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

private enum class RoomDialog { CREATE, JOIN, CODE, INVITE, LEAVE, END }
private const val DUPLICATE_ROOM = "附近有多个房间使用这个码。请一位房主重新开房，再用新的房间码加入。"

private val RoomState.retainsRoom: Boolean
    get() = when (phase) {
        RoomPhase.LOBBY, RoomPhase.PLAYING, RoomPhase.DISCONNECTED -> true
        RoomPhase.JOINING -> paused // Reconnecting with a saved seat, even before a board exists.
        RoomPhase.IDLE, RoomPhase.DISCOVERING -> false
    }

@Composable
fun RoomsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val controller = remember(context.applicationContext) { RoomController.get(context) }
    val state = controller.state
    val sound = LocalStudioAudio.current
    val sounds = remember(controller) { RoomSoundChanges(state) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) sounds.update(controller.state) {}
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    SideEffect { sounds.update(state, sound::play) }
    LaunchedEffect(controller, sound) {
        controller.signals.collect { signal ->
            sound.play(when (signal) {
                RoomSignal.SWAP_ACCEPTED -> StudioCue.SEAT_ACCEPTED
                RoomSignal.SWAP_REJECTED -> StudioCue.SEAT_REJECTED
                RoomSignal.CLOSED -> StudioCue.ROOM_CLOSED
                RoomSignal.CONNECTION_FAILED -> StudioCue.SCAN_INVALID
            })
        }
    }
    val table = state.table
    val inPlay = table != null || state.deal != null
    val playerName = readPlayerName(context)
    val playerAvatar = readPlayerAvatar(context)
    val linked = state.phase == RoomPhase.LOBBY || state.phase == RoomPhase.PLAYING
    val endpoints = controller.lanEndpoints
    var endpointIndex by rememberSaveable(state.roomCode) { mutableIntStateOf(0) }
    val target = (endpoints.getOrNull(endpointIndex) ?: endpoints.firstOrNull())?.forSharing()
    val invitation = remember(state.roomCode, state.transport, state.instance, target) {
        if (state.instance.isEmpty()) null else runCatching { RoomInvite(state.roomCode, state.transport, state.instance, target) }.getOrNull()
    }
    LaunchedEffect(state.roomCode, linked, playerName, playerAvatar) {
        if (linked) controller.updateProfile(playerName, playerAvatar)
    }
    var transport by rememberSaveable { mutableStateOf(state.transport) }
    var dialog by rememberSaveable { mutableStateOf<RoomDialog?>(null) }
    var operation by rememberSaveable { mutableStateOf<RoomOperation?>(null) }
    var game by rememberSaveable { mutableStateOf(TableGame.GOMOKU) }
    var players by rememberSaveable { mutableIntStateOf(2) }
    var dealSeats by rememberSaveable { mutableIntStateOf(4) }
    var fillComputers by rememberSaveable { mutableStateOf(true) }
    var roomBrain by remember { mutableStateOf(com.kc.board.online.AiBrain.BUILT_IN) }
    var pace by rememberSaveable { mutableStateOf(ComputerPace.STANDARD) }
    var dealRules by rememberSaveable { mutableStateOf("") }
    var watching by rememberSaveable { mutableStateOf(false) }
    var roomId by rememberSaveable { mutableStateOf("") }
    var selectedInstance by rememberSaveable { mutableStateOf("") }
    var roomTitle by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var viaAddress by rememberSaveable { mutableStateOf(false) }
    var directAddress by rememberSaveable { mutableStateOf("") }
    val directTarget = remember(directAddress) {
        LanEndpoint.parse(directAddress) ?: if ('#' in directAddress) RoomQrCodec.invitation(directAddress)?.endpoint else null
    }
    var copiedAddress by rememberSaveable(target?.address) { mutableStateOf(false) }
    var expectedInstance by rememberSaveable { mutableStateOf("") }
    var formMessage by rememberSaveable { mutableStateOf("") }
    var lookingFor by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf("") }
    var copiedCode by rememberSaveable(state.roomCode) { mutableStateOf(false) }
    var boardVisible by rememberSaveable { mutableStateOf(false) }
    var lastMatch by rememberSaveable { mutableStateOf("") }
    var lastSeat by rememberSaveable { mutableIntStateOf(-1) }
    var directoryRoom by rememberSaveable { mutableStateOf<String?>(null) }
    val roomKey = if (state.retainsRoom) "${state.transport}/${state.roomCode}/${state.instance}" else null
    val showingRoom = roomKey != null && roomKey != directoryRoom
    val incoming = RoomInviteInbox.pending
    val account by remember(context.applicationContext) { com.kc.board.online.AccountStore.userFlow(context) }.collectAsState()
    var accountSheet by rememberSaveable { mutableStateOf(false) }
    var onlineBusy by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val internet = transport == NearbyTransport.INTERNET
    val serverSet = onlineConfigured()
    /** Internet rooms need an account; otherwise the sign-in sheet opens first. */
    fun signedIn(): Boolean = (account != null).also { if (!it) accountSheet = true }
    fun onlineJoin(lookup: suspend () -> com.kc.board.online.OnlineRoom) {
        onlineBusy = true
        notice = ""
        controller.clearMessage()
        scope.launch {
            try {
                val room = lookup()
                controller.joinInternet(room.code, room.instance, playerName, watching, playerAvatar, room.game.roomTitle)
            } catch (e: com.kc.board.online.OnlineException) {
                sound.play(StudioCue.SCAN_INVALID)
                notice = e.message.orEmpty()
                if (e.status == 401) accountSheet = true
            } finally {
                onlineBusy = false
            }
        }
    }

    LaunchedEffect(roomKey) {
        if (roomKey == null) {
            directoryRoom = null
            if (state.message.isNotBlank()) notice = ""
            if (dialog == RoomDialog.LEAVE || dialog == RoomDialog.INVITE || dialog == RoomDialog.END) dialog = null
            if (operation == RoomOperation.RECONNECT) operation = null
        } else {
            lookingFor = null
            if (dialog == RoomDialog.CREATE || dialog == RoomDialog.JOIN || dialog == RoomDialog.CODE) dialog = null
            if (operation != RoomOperation.RECONNECT) operation = null
        }
    }

    fun fillInvitation(invite: RoomInvite) {
        if (invite.transport != null) {
            val current = controller.state
            if (current.phase == RoomPhase.DISCOVERING && current.transport != invite.transport) controller.leave()
            transport = invite.transport
        }
        code = invite.code
        expectedInstance = invite.instance
        directAddress = invite.endpoint?.address.orEmpty()
        viaAddress = invite.endpoint != null
        formMessage = if (invite.transport == null) "" else "已识别" + invite.transport.roomLabel + "棋桌邀请"
    }
    LaunchedEffect(incoming, state.phase, state.roomCode, state.instance) {
        val invite = incoming ?: return@LaunchedEffect
        val busy = linked || state.phase == RoomPhase.DISCONNECTED || state.phase == RoomPhase.JOINING
        if (busy) {
            if (linked && invite.matches(state.roomCode, state.transport, state.instance)) {
                RoomInviteInbox.consume(invite)
                directoryRoom = null
                notice = "你已经在这张棋桌中。"
            } else boardVisible = false
        } else {
            lookingFor = null
            fillInvitation(invite)
            watching = false
            dialog = RoomDialog.CODE
            RoomInviteInbox.consume(invite)
        }
    }

    fun exitPage() {
        when {
            operation != null -> operation = null
            showingRoom && boardVisible && inPlay -> boardVisible = false
            showingRoom -> {
                boardVisible = false
                directoryRoom = roomKey
            }
            else -> {
                val current = controller.state
                if (current.phase == RoomPhase.DISCOVERING || current.phase == RoomPhase.JOINING && !current.retainsRoom) {
                    lookingFor = null
                    controller.leave()
                }
                onBack()
            }
        }
    }
    BackHandler(enabled = dialog == null && state.swapFrom == null && !state.spectatorOffer && controller.directOffer == null) { exitPage() }

    LaunchedEffect(state.phase, roomKey, state.matchId, state.mySeat, inPlay) {
        if (state.phase == RoomPhase.PLAYING && inPlay) {
            val match = "$roomKey/${state.matchId}"
            val tookSeat = lastSeat < 0 && state.mySeat >= 0 && table?.finished != true && !state.endedEarly
            if (showingRoom && (lastMatch != match || tookSeat)) boardVisible = true
            lastMatch = match
            lastSeat = state.mySeat
        }
        if (state.phase == RoomPhase.IDLE || state.phase == RoomPhase.LOBBY && !inPlay) {
            lastMatch = ""
            lastSeat = -1
            boardVisible = false
        }
    }
    LaunchedEffect(lookingFor, state.nearby, state.phase) {
        val desired = lookingFor ?: return@LaunchedEffect
        if (state.phase != RoomPhase.DISCOVERING || state.transport != transport) return@LaunchedEffect
        val target = state.nearby.firstOrNull { it.id == desired && it.transport == transport } ?: return@LaunchedEffect
        lookingFor = null
        if (target.ambiguous) {
            notice = DUPLICATE_ROOM
            return@LaunchedEffect
        }
        if (expectedInstance.isNotEmpty() && expectedInstance != target.instance) {
            notice = "这份邀请已失效。同一房间码现在属于另一张棋桌。"
            return@LaunchedEffect
        }
        roomId = target.id
        selectedInstance = target.instance
        roomTitle = target.title
        operation = RoomOperation.JOIN
    }
    LaunchedEffect(lookingFor) {
        if (lookingFor == null) return@LaunchedEffect
        delay(20_000)
        lookingFor = null
        sound.play(StudioCue.SCAN_INVALID)
        notice = if (transport == NearbyTransport.LAN) "未发现这个房间。请核对四位房间码，并确认双方连接同一 Wi-Fi 或热点。"
        else "未发现这个房间。请核对四位房间码，并将两台设备移动到附近。"
    }
    val op = operation
    if (op != null) {
        RoomAccess(if (op == RoomOperation.RECONNECT) state.transport else transport, op,
            onCancel = { operation = null },
            onReady = ready@{
                operation = null
                if (op != RoomOperation.RECONNECT && controller.state.retainsRoom) return@ready
                notice = ""
                when (op) {
                    RoomOperation.SEARCH -> controller.discover(transport)
                    RoomOperation.FIND_CODE -> {
                        if (transport == NearbyTransport.INTERNET) {
                            val wanted = code
                            val expected = expectedInstance
                            onlineJoin {
                                com.kc.board.online.OnlineRooms.find(context, wanted).also {
                                    if (expected.isNotEmpty() && it.instance != expected)
                                        throw com.kc.board.online.OnlineException("stale", "这份邀请已失效。同一房间码现在属于另一个房间。")
                                }
                            }
                        } else if (viaAddress) {
                            val endpoint = directTarget
                            if (transport == NearbyTransport.LAN && endpoint != null) {
                                lookingFor = null
                                controller.joinDirect(endpoint, code, expectedInstance, playerName, watching, playerAvatar)
                            } else notice = "请核对房主提供的 IP 地址和端口。"
                        } else {
                        val visible = state.nearby.firstOrNull {
                            it.id == code && it.transport == transport && state.phase == RoomPhase.DISCOVERING
                        }
                        if (visible == null) {
                            lookingFor = code
                            controller.discover(transport)
                        } else if (visible.ambiguous) {
                            notice = DUPLICATE_ROOM
                        } else if (expectedInstance.isNotEmpty() && visible.instance != expectedInstance) {
                            notice = "这份邀请已失效。同一房间码现在属于另一张棋桌。"
                        } else {
                            roomId = visible.id
                            selectedInstance = visible.instance
                            roomTitle = visible.title
                            operation = RoomOperation.JOIN
                        }
                        }
                    }
                    RoomOperation.HOST -> if (transport == NearbyTransport.INTERNET) {
                        val seats = when { game == TableGame.LUDO -> players; game.isDeal -> dealSeats; else -> 2 }
                            .coerceIn(maxOf(2, game.seatRange.first), game.seatRange.last)
                        val rules = dealRules.takeIf { game.isDeal && com.kc.board.shared.deal.DealGames.validRules(game, it) }
                            ?: if (game.isDeal) roomDefaultRules(game) else ""
                        val chosen = game
                        val fill = fillComputers
                        val chosenPace = pace
                        val ai = roomBrain.id.takeIf { it.startsWith("s:") && fill && chosen in com.kc.board.online.AiOpponents.supported }?.substring(2)
                        onlineJoin { com.kc.board.online.OnlineRooms.create(context, chosen, seats, rules, fill, chosenPace, ai) }
                    } else controller.host(
                        transport, game, when { game == TableGame.LUDO -> players; game.isDeal -> dealSeats; else -> 2 },
                        name = playerName, spectator = watching, avatar = playerAvatar,
                        rules = dealRules.takeIf { game.isDeal && com.kc.board.shared.deal.DealGames.validRules(game, it) }
                            ?: if (game.isDeal) roomDefaultRules(game) else "",
                        fillComputers = fillComputers, pace = pace, brain = roomBrain,
                    )
                    RoomOperation.JOIN -> {
                        val target = state.nearby.firstOrNull { it.id == roomId && it.transport == transport }
                        if (target == null) notice = "棋桌已离开附近列表。请重新搜索。"
                        else if (target.ambiguous) notice = DUPLICATE_ROOM
                        else if (target.instance != selectedInstance) notice = "原棋桌已经关闭。相同房间码现在属于另一张棋桌，请重新选择。"
                        else controller.join(target, name = playerName, spectator = watching, avatar = playerAvatar)
                    }
                    RoomOperation.RECONNECT -> controller.reconnect()
                }
            },
        )
    }

    if (showingRoom && boardVisible && state.deal != null) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            if (state.phase == RoomPhase.DISCONNECTED || state.phase == RoomPhase.JOINING || state.mySeat < 0)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoomDetail(when (state.phase) {
                        RoomPhase.DISCONNECTED -> "连接中断，牌面保留至上次同步"
                        RoomPhase.JOINING -> "正在恢复连接"
                        else -> "正在观战"
                    }, Modifier.weight(1f))
                    if (state.phase == RoomPhase.DISCONNECTED) TextButton(onClick = { operation = RoomOperation.RECONNECT }) { Text("重连") }
                    else TextButton(onClick = { boardVisible = false }) { Text("房间") }
                }
            Box(Modifier.weight(1f)) { RoomDealTable(state, controller) { boardVisible = false } }
        }
    } else if (showingRoom && boardVisible && table != null) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            val blocked = state.phase != RoomPhase.PLAYING || state.paused || state.endedEarly
            val banner = when {
                state.phase == RoomPhase.DISCONNECTED -> "连接中断，棋盘保留至上次同步"
                state.phase == RoomPhase.JOINING -> "正在恢复连接"
                state.endedEarly -> "本局已中止"
                state.paused -> "棋手暂时离线，对局已暂停"
                state.mySeat < 0 -> "正在观战"
                else -> ""
            }
            if (banner.isNotBlank() || state.message.isNotBlank()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RoomDetail(listOf(banner, state.message).filter(String::isNotBlank).distinct().joinToString(" · "), Modifier.weight(1f))
                    if (state.phase == RoomPhase.DISCONNECTED) {
                        TextButton(onClick = { operation = RoomOperation.RECONNECT }) { Text("重连") }
                    } else {
                        TextButton(onClick = { boardVisible = false }) { Text("房间") }
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                NetworkTable(
                    session = table, canPlay = !blocked && !table.finished && state.mySeat >= 0,
                    mySeat = state.mySeat.takeIf { it >= 0 },
                    revision = state.revision,
                    onAction = { action ->
                        if (action is TableAction.Roll) controller.roll() else controller.submit(action)
                    },
                    onBack = { boardVisible = false },
                    scores = state.scores?.let { RoomScores(it, state.isHost && !state.inPlay(), controller::adjustScore, controller::resetScores) },
                    label = if (state.transport == NearbyTransport.INTERNET) "互联网联机" else "附近联机",
                    // The member's nickname on the seat card.
                    seatName = { seat ->
                        state.members.firstOrNull { it.seat == seat }?.let { m -> m.name + if (m.connected) "" else " · 离线" }
                    },
                    rematch = state.rematch(),
                    onRematch = controller::setReady,
                )
            }
        }
    } else {
        val scroll = key(showingRoom) { rememberScrollState() }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(scroll)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                RoomHeader(if (showingRoom) "棋桌房间" else "联机对局", { exitPage() }) {
                    if (!showingRoom) ProfileAvatar(size = 34.dp)
                    else if (linked && invitation != null) TextButton(onClick = { dialog = RoomDialog.INVITE }) { Text("邀请") }
                }
                if (showingRoom) {
                    Lobby(
                        state, controller, onOpen = { boardVisible = true },
                        copiedCode = copiedCode,
                        onCopyCode = { copiedCode = copyRoomText(context, "弈叙房间码", state.roomCode) },
                        onReconnect = { operation = RoomOperation.RECONNECT }, onLeave = { dialog = RoomDialog.LEAVE },
                        onEnd = { dialog = RoomDialog.END },
                    )
                } else if (roomKey != null) {
                    RetainedRoom(state) {
                        boardVisible = false
                        directoryRoom = null
                    }
                } else {
                    RoomPanel {
                        RoomSectionTitle("连接方式")
                        RoomChoices(NearbyTransport.entries, transport, { it.roomLabel }, enabled = state.phase != RoomPhase.JOINING) {
                            if (it != transport) {
                                if (state.phase == RoomPhase.DISCOVERING) controller.leave()
                                lookingFor = null
                                notice = ""
                                transport = it
                            }
                        }
                        RoomDetail(when (transport) {
                            NearbyTransport.LAN -> "和棋友连接同一个 Wi-Fi，或加入同一台手机的热点。"
                            NearbyTransport.BLE -> "两台设备打开蓝牙，靠近后即可发现棋桌。"
                            NearbyTransport.INTERNET -> if (serverSet) "经服务器和不在身边的朋友联机。房间由服务器保管，开房的人离开后大家也能继续。"
                                else "可选功能：需要你或朋友自己部署的弈叙服务器。不设置也不影响附近联机、同桌和人机。"
                        })
                        if (internet) {
                            val user = account
                            if (!serverSet) RoomSecondary("设置联机服务器", { accountSheet = true })
                            else if (user == null) RoomSecondary("加入服务器（联网账号）", { accountSheet = true })
                            else RoomDetail("已加入：" + user.nickname + "，房间里显示这个昵称。")
                        }
                    }
                    val joining = state.phase == RoomPhase.JOINING || onlineBusy
                    RoomPrimary("创建棋桌", {
                        lookingFor = null
                        watching = false
                        if (!internet || signedIn()) dialog = RoomDialog.CREATE
                    }, !joining)
                    if (internet) RoomPanel {
                        RoomSectionTitle("加入朋友的房间")
                        if (joining) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            RoomDetail(if (onlineBusy) "正在联系服务器…" else "正在进入房间…", Modifier.weight(1f))
                            if (!onlineBusy) TextButton(onClick = { controller.leave() }) { Text("取消", color = KBoardColors.mutedInk) }
                        } else RoomDetail("向房主索取四位房间码，或扫描房间邀请码。")
                        RoomSecondary("输入房间码或扫码", {
                            code = ""
                            directAddress = ""
                            viaAddress = false
                            expectedInstance = ""
                            formMessage = ""
                            watching = false
                            if (signedIn()) dialog = RoomDialog.CODE
                        }, enabled = !joining)
                    } else RoomPanel {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { RoomSectionTitle("附近的房间") }
                            TextButton(enabled = !joining, onClick = {
                                lookingFor = null
                                if (state.phase == RoomPhase.DISCOVERING) controller.leave() else operation = RoomOperation.SEARCH
                            }) { Text(if (state.phase == RoomPhase.DISCOVERING) "停止搜索" else "搜索") }
                        }
                        val visible = state.nearby.filter { state.transport == transport && it.transport == transport }
                        if (joining || lookingFor != null) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                RoomDetail(if (joining) "正在连接棋桌…" else "正在查找房间 " + lookingFor, Modifier.weight(1f))
                                TextButton(onClick = {
                                    lookingFor = null
                                    controller.leave()
                                }) { Text("取消", color = KBoardColors.mutedInk) }
                            }
                        } else if (visible.isEmpty()) {
                            RoomDetail(if (state.phase == RoomPhase.DISCOVERING) "正在搜索。棋友开房后，棋桌会出现在这里。" else "搜索同一连接方式的棋桌，也可以使用房间码加入。")
                        }
                        if (!joining) visible.forEach { room ->
                            RoomResult(room) {
                                lookingFor = null
                                roomId = room.id
                                selectedInstance = room.instance
                                roomTitle = room.title
                                watching = false
                                dialog = RoomDialog.JOIN
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RoomSecondary("输入房间码或扫码", {
                            lookingFor = null
                            code = ""
                            directAddress = ""
                            viaAddress = false
                            expectedInstance = ""
                            formMessage = ""
                            watching = false
                            dialog = RoomDialog.CODE
                        }, enabled = !joining)
                    }
                }
                // The room card already says a remembered room can be reconnected, and its 复制连接信息 carries the
                // diagnostics too: no second strip or copy link under it.
                val roomNote = state.message.takeUnless { showingRoom && it == com.kc.board.net.RoomController.RESTORED_HINT }.orEmpty()
                val message = listOf(notice, roomNote).filter(String::isNotBlank).distinct().joinToString("  ")
                RoomNotice(message)
                if (!showingRoom && message.isNotBlank()) RoomDiagnostics(state, if (roomKey != null) state.transport else transport, endpoints.isNotEmpty()) {
                    copyRoomText(context, "弈叙房间诊断", it)
                }
                if (incoming != null && (roomKey != null || state.phase == RoomPhase.JOINING)) {
                    RoomPanel {
                        val source = if (incoming.code.isEmpty()) "地址 " + incoming.endpoint?.address.orEmpty() else "房间 " + incoming.code
                        RoomDetail("收到" + source + " 的邀请。离开当前棋桌后可以确认加入。")
                        TextButton(onClick = { RoomInviteInbox.consume(incoming) }) { Text("忽略邀请") }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    when (dialog) {
        RoomDialog.CREATE -> RoomFormDialog((if (game.isDeal) "创建牌桌 · " else "创建棋桌 · ") + game.title, "创建", steady = true, onCancel = { dialog = null }, onConfirm = {
            dialog = null
            operation = RoomOperation.HOST
        }) {
            RoomDetail(transport.roomLabel + " · " + (account?.nickname?.takeIf { internet } ?: readPlayerName(context)))
            RoomSectionTitle("棋种")
            RoomChoices(TableGame.entries.filter { !it.isDeal }, game, { it.roomTitle }) { game = it }
            RoomSectionTitle("牌桌")
            RoomChoices(TableGame.entries.filter { it.isDeal }, game, { it.roomTitle }) { game = it }
            if (game == TableGame.LUDO) {
                RoomSectionTitle("棋手人数")
                RoomChoices(listOf(2, 3, 4), players, { it.toString() + " 人" }) { players = it }
            }
            if (game.isDeal) {
                val range = (maxOf(2, game.seatRange.first)..game.seatRange.last).toList()
                RoomSectionTitle("座位数")
                RoomChoices(range, dealSeats.coerceIn(range.first(), range.last()), { "$it 座" }) { dealSeats = it }
                RoomSectionTitle("空座")
                RoomChoices(listOf(true, false), fillComputers, { if (it) "允许电脑补位" else "坐满真人才开局" }) { fillComputers = it }
                if (fillComputers && game in com.kc.board.online.AiOpponents.supported) {
                    // An internet room is run by the server, so only the server's models can sit in it.
                    AiBrainChoice(game, roomBrain, serverOnly = transport == NearbyTransport.INTERNET) { roomBrain = it }
                }
                // Computers also stand in for players who drop out, so the pace matters even without fill-in.
                RoomSectionTitle("电脑出手（每步思考的快慢）")
                RoomChoices(ComputerPace.entries, pace, { it.title }) { pace = it }
                RoomSectionTitle("开桌规则")
                val current = dealRules.takeIf { com.kc.board.shared.deal.DealGames.validRules(game, it) } ?: roomDefaultRules(game)
                DealRulesEditor(game, current, room = true) { dealRules = it }
            }
            RoleChoices(watching) { watching = it }
        }
        RoomDialog.JOIN -> RoomFormDialog(roomTitle.ifBlank { "加入棋桌" }, "加入", onCancel = { dialog = null }, onConfirm = {
            dialog = null
            operation = RoomOperation.JOIN
        }) {
            RoomDetail(transport.roomLabel + " · 房间码 " + roomId)
            RoleChoices(watching) { watching = it }
        }
        RoomDialog.CODE -> RoomFormDialog(if (viaAddress) "通过地址直连" else "凭码加入", if (viaAddress) "连接此地址" else "查找并加入",
            enabled = if (viaAddress) directTarget != null && (code.isEmpty() || code.length == 4) else code.length == 4,
            onCancel = { dialog = null }, onConfirm = {
            dialog = null
            operation = RoomOperation.FIND_CODE
        }) {
            RoomDetail(when {
                viaAddress -> "连接同一 Wi-Fi 或热点，核对房主提供的地址。"
                transport == NearbyTransport.INTERNET -> "互联网房间：向房主索取四位房间码，或扫描房间邀请码。"
                else -> "向房主索取四位房间码，或扫描棋桌邀请码。"
            })
            if (viaAddress) {
                OutlinedTextField(value = directAddress, onValueChange = { value ->
                    if (value.length <= 100 && value != directAddress) {
                        directAddress = value.trim()
                        expectedInstance = ""
                        formMessage = ""
                    }
                }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("IP 地址和端口") },
                    placeholder = { Text("192.168.1.20:5138") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            }
            OutlinedTextField(
                value = code, onValueChange = { value ->
                    val text = value.trim()
                    if (text.length <= 4 && text.all { it in '0'..'9' }) {
                        if (text != code) { code = text; expectedInstance = ""; formMessage = "" }
                    } else {
                        val invite = RoomQrCodec.sharedInvitation(text)
                        if (invite != null) fillInvitation(invite)
                        else {
                            if (!text.all { it in '0'..'9' }) { code = ""; expectedInstance = "" }
                            formMessage = "请输入四位数字，或使用完整的弈叙邀请。"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (viaAddress) "四位房间码（选填）" else "四位房间码") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            ScanRoomInvitationButton { invite -> fillInvitation(invite) }
            if (transport == NearbyTransport.LAN) TextButton(onClick = {
                viaAddress = !viaAddress
                directAddress = ""
                expectedInstance = ""
                formMessage = ""
            }) { Text(if (viaAddress) "改用房间码查找" else "通过 IP 地址直连") }
            TextButton(onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
                val invite = text?.takeIf { it.length <= 512 }?.let { RoomQrCodec.sharedInvitation(it.toString()) }
                if (invite != null) fillInvitation(invite) else formMessage = "剪贴板中没有可识别的弈叙邀请。"
            }) { Text("粘贴邀请") }
            if (formMessage.isNotEmpty()) RoomDetail(formMessage)
            RoleChoices(watching) { watching = it }
        }
        RoomDialog.INVITE -> RoomFormDialog("邀请棋友", "完成", showCancel = false, onCancel = { dialog = null }, onConfirm = { dialog = null }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (invitation != null) RoomInviteQrCode(invitation, modifier = Modifier.size(168.dp))
                Text(state.roomCode, style = MaterialTheme.typography.headlineMedium, letterSpacing = 5.sp, fontFamily = FontFamily.Monospace)
            }
            RoomDetail(if (target != null) "同一 Wi-Fi 或热点下，扫码或打开邀请即可通过此地址加入。" else "扫描二维码或打开邀请链接会自动选择" + state.transport.roomLabel + "。手工加入时输入四位房间码。")
            if (target != null) OutgoingRoomAddress(target, endpoints.size > 1, copiedAddress,
                onCopy = { copiedAddress = copyRoomText(context, "弈叙直连地址", target.address) },
                onNext = { endpointIndex = (endpointIndex + 1) % endpoints.size })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoomSecondary(if (copiedCode) "已复制房间码" else "复制房间码", {
                    copiedCode = copyRoomText(context, "弈叙房间码", state.roomCode)
                }, modifier = Modifier.weight(1f))
                RoomSecondary("分享邀请", {
                    val message = "来弈叙一起下" + state.game.roomTitle + "，使用" + state.transport.roomLabel + "加入。房间码 " + state.roomCode +
                        (invitation?.let { "\n" + it.link } ?: "")
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message)
                    runCatching { context.startActivity(Intent.createChooser(send, "分享棋桌邀请")) }.onFailure { notice = "未找到可分享的应用，可以复制房间码。" }
                }, modifier = Modifier.weight(1f))
            }
        }
        RoomDialog.LEAVE -> {
            val online = state.transport == NearbyTransport.INTERNET
            val canHandOver = state.isHost && state.members.count { it.connected } + state.spectatorCount > 1
            // Mid-game the moderator has no power over the game: leaving is possible, dissolving is not.
            val playing = state.isHost && state.inPlay() && state.members.any { it.connected && it.seat >= 0 && it.seat != state.mySeat }
            val title = if (playing) "离开这张棋桌？" else if (canHandOver) "离开或解散棋桌？" else if (state.isHost) "解散这张棋桌？" else "离开这张棋桌？"
            fun clearView() {
                dialog = null
                boardVisible = false
                directoryRoom = null
                lastMatch = ""
                lastSeat = -1
                notice = ""
            }
            if (playing) RoomFormDialog(title, "离开，对局继续", destructive = true, onCancel = { dialog = null }, onConfirm = {
                clearView()
                if (online) controller.leave() else controller.leaveAndKeepRoom()
            }) {
                RoomDetail("对局进行中，房主不能解散棋桌，也不能调整分数。离开后对局继续，主持交给下一位在线的人；本局（本手）结束后才可以解散。")
            } else RoomFormDialog(title, if (state.isHost) "解散棋桌" else "离开棋桌", destructive = true, onCancel = { dialog = null }, onConfirm = {
                clearView()
                if (state.isHost) controller.dissolve() else controller.leave()
            }) {
                RoomDetail(if (state.isHost) "解散后，房间内的棋友将同时断开连接。" else if (table != null && !table.finished && state.mySeat >= 0) "离开后，你的席位可由候补棋友接替。" else if (online) "离开后，凭房间码可以重新加入。" else "返回附近联机后，可以重新搜索。")
                if (canHandOver && online) {
                    RoomDetail("也可以只是离开：房间由服务器保管，其他人继续，主持交给下一位在线的人。")
                    RoomSecondary("离开，保留房间", { clearView(); controller.leave() })
                } else if (canHandOver) {
                    RoomDetail("也可以把房主交给在线棋友。原建房设备需保持联网，并保留弈叙进程。")
                    RoomSecondary("离开并保留棋桌", { clearView(); controller.leaveAndKeepRoom() })
                }
            }
        }
        RoomDialog.END -> RoomFormDialog("结束这局中断的棋？", "结束本局", destructive = true, onCancel = { dialog = null }, onConfirm = {
            dialog = null
            controller.endInterrupted()
        }) { RoomDetail("棋手离线且当前没有候补。本局将中止，房主可开启下一局。") }
        null -> Unit
    }

    if (accountSheet) AccountSheet(onDismiss = { accountSheet = false }) { accountSheet = false }

    val requester = state.swapFrom
    val offered = controller.directOffer
    if (offered != null) {
        AlertDialog(onDismissRequest = controller::cancelJoin, title = { Text("确认加入这张棋桌？") },
            text = { Text(offered.title + " · 房间 " + offered.id + "\n" + directTarget?.address.orEmpty() + "\n棋桌标识 " + offered.instance) },
            confirmButton = { TextButton(onClick = controller::confirmDirectRoom) { Text("确认加入") } },
            dismissButton = { TextButton(onClick = controller::cancelJoin) { Text("取消", color = KBoardColors.mutedInk) } })
    } else if (state.spectatorOffer) {
        AlertDialog(onDismissRequest = controller::cancelJoin, title = { Text("棋手席已满") },
            text = { Text("这张棋桌暂时没有空席。你可以先观战，入场后也能申请上场。") },
            confirmButton = { TextButton(onClick = controller::joinAsSpectator) { Text("以观众身份加入") } },
            dismissButton = { TextButton(onClick = controller::cancelJoin) { Text("返回搜索", color = KBoardColors.mutedInk) } })
    } else if (requester != null && dialog == null) {
        fun answer(accept: Boolean) {
            sound.play(if (accept) StudioCue.SEAT_ACCEPTED else StudioCue.SEAT_REJECTED)
            controller.answerSwap(accept)
        }
        AlertDialog(onDismissRequest = { answer(false) }, title = { Text("换席请求") },
            text = { Text(requester + " 希望与你交换席位。换席后需要重新准备。") },
            confirmButton = { TextButton(onClick = { answer(true) }) { Text("同意换席") } },
            dismissButton = { TextButton(onClick = { answer(false) }) { Text("保留席位", color = KBoardColors.mutedInk) } })
    }
}

@Composable
private fun RoleChoices(watching: Boolean, onSelect: (Boolean) -> Unit) {
    RoomSectionTitle("入场身份")
    RoomChoices(listOf(false, true), watching, { if (it) "观众" else "棋手" }, onSelect = onSelect)
    RoomDetail("观众只看不下，不占座位。")
}

/** A room form as the shared bottom sheet: the confirm action is the screen's one solid button. */
@Composable
private fun RoomFormDialog(
    title: String, confirm: String, enabled: Boolean = true, showCancel: Boolean = true,
    destructive: Boolean = false,
    steady: Boolean = false,
    onCancel: () -> Unit, onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) = StudioSheet(
    title = title, onDismiss = onCancel, confirm = confirm, onConfirm = onConfirm, confirmEnabled = enabled,
    cancel = if (showCancel) "取消" else null, destructive = destructive, spacing = 12.dp, steady = steady,
) { content() }

private fun copyRoomText(context: Context, label: String, content: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, content))
    return true
}
