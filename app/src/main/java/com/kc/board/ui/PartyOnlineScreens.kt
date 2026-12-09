package com.kc.board.ui

import androidx.compose.material3.OutlinedTextField
import com.kc.board.shared.party.PartyLedger
import com.kc.board.shared.party.LedgerOp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.net.NearbyTransport
import com.kc.board.net.PartyController
import com.kc.board.net.PartyLink
import com.kc.board.net.PartyNearby
import com.kc.board.net.PartyPhase
import com.kc.board.net.PartyState
import com.kc.board.online.AccountStore
import com.kc.board.shared.party.LedgerMode

internal enum class OnlineSheet { HOST, JOIN }

private val LINKS = listOf(PartyLink.INTERNET, PartyLink.LAN, PartyLink.BLE)

internal fun partyLinkLabel(link: PartyLink) = when (link) {
    PartyLink.INTERNET -> "互联网"
    PartyLink.LAN -> "Wi-Fi 热点"
    PartyLink.BLE -> "蓝牙"
}

private fun partyLinkHelp(link: PartyLink, serverSet: Boolean) = when (link) {
    PartyLink.INTERNET -> if (serverSet) "各自用手机网络，需要先加入服务器"
        else "可选功能：需要自己部署的弈叙服务器，点「创建」或「加入」时可填写"
    PartyLink.LAN -> "大家连同一个 Wi-Fi 或热点，不需要账号，开账本的手机要一直开着"
    PartyLink.BLE -> "手机靠近即可，不需要账号"
}

/** "房间码 1234 · 互联网 · 3 人在线" */
internal fun partyInfoLine(code: String, link: PartyLink, onlineCount: Int) =
    "房间码 $code · ${partyLinkLabel(link)} · $onlineCount 人在线"

/** The nearby ledger a typed [code] means, among those found over [link]; null when none matches. */
internal fun matchNearby(found: List<PartyNearby>, link: PartyLink, code: String): PartyNearby? =
    found.firstOrNull { it.link == link && it.code == code.trim() }

private fun transportOf(link: PartyLink) = if (link == PartyLink.BLE) NearbyTransport.BLE else NearbyTransport.LAN

private fun copyCode(context: android.content.Context, code: String) {
    val clip = context.getSystemService(ClipboardManager::class.java)
    clip?.setPrimaryClip(ClipData.newPlainText("party-code", code))
    Toast.makeText(context, if (clip != null) "已复制房间码 $code" else "复制失败", Toast.LENGTH_SHORT).show()
}

// ---- list section ----

@Composable
internal fun OnlinePartySection(state: PartyState, notice: String, onSheet: (OnlineSheet) -> Unit, onOpen: () -> Unit) {
    val p = KBoardColors
    val card = RoundedCornerShape(22.dp)
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth().clip(card).background(p.surface).border(1.dp, p.divider, card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(p.panel), contentAlignment = Alignment.Center) {
                PeopleIcon(p.jade, Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text("多人联机记分", color = p.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("每人用自己的手机记账，账本实时同步。", color = p.mutedInk, fontSize = 14.sp)
            }
        }
        if (state.phase == PartyPhase.CONNECTED || state.phase == PartyPhase.CONNECTING || state.phase == PartyPhase.DISCONNECTED) {
            val shape = RoundedCornerShape(16.dp)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(shape).background(p.panel).border(1.5.dp, p.amber, shape)
                    .clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("正在进行的联机账本 · 房间码 ${state.code}", color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        (state.view?.title?.let { "$it · " } ?: "") + partyLinkLabel(state.link) +
                            if (state.phase == PartyPhase.CONNECTED) "" else " · 连接中断",
                        color = p.mutedInk, fontSize = 14.sp,
                    )
                }
                Text("打开", color = p.amber, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (notice.isNotEmpty()) Text(notice, color = p.amber, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TableChoice("开联机账本", null, true, Modifier.weight(1f)) { onSheet(OnlineSheet.HOST) }
            TableChoice("加入联机账本", null, true, Modifier.weight(1f)) { onSheet(OnlineSheet.JOIN) }
        }
    }
}

@Composable
private fun LinkChoices(link: PartyLink, onChange: (PartyLink) -> Unit) {
    val p = KBoardColors
    Text("连接方式", color = p.mutedInk, fontSize = 14.sp)
    ActionChoices(LINKS.map(::partyLinkLabel), LINKS.indexOf(link), 90.dp) { onChange(LINKS[it]) }
    Text(partyLinkHelp(link, onlineConfigured()), color = p.mutedInk, fontSize = 14.sp, lineHeight = 20.sp)
}

/** Runs [action] right away, or after signing in when [link] is the internet and nobody is signed in. */
@Composable
private fun rememberLoginGate(link: PartyLink): Pair<(() -> Unit) -> Unit, @Composable () -> Unit> {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var asking by remember { mutableStateOf(false) }
    val run: (() -> Unit) -> Unit = { action ->
        if (link == PartyLink.INTERNET && AccountStore.user(context) == null) { pending = action; asking = true } else action()
    }
    val sheet: @Composable () -> Unit = {
        if (asking) AccountSheet(onDismiss = { asking = false }, onSignedIn = { asking = false; pending?.invoke(); pending = null })
    }
    return run to sheet
}

// ---- host ----

@Composable
internal fun OnlineHostSheet(controller: PartyController, onDismiss: () -> Unit, onStarted: () -> Unit) {
    val p = KBoardColors
    val serverSet = onlineConfigured()
    var link by remember { mutableStateOf(if (serverSet) PartyLink.INTERNET else PartyLink.LAN) }
    var modeIdx by remember { mutableIntStateOf(0) }
    var chipIdx by remember { mutableIntStateOf(1) }
    var custom by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var access by remember { mutableStateOf(false) }
    val mode = if (modeIdx == 0) LedgerMode.CHIPS else LedgerMode.POINTS
    val chips = if (mode == LedgerMode.POINTS) 1000 else if (chipIdx < CHIP_PRESETS.size) CHIP_PRESETS[chipIdx] else custom.toIntOrNull() ?: 0
    val chipsOk = mode == LedgerMode.POINTS || chips in 1..1_000_000
    val (gate, loginSheet) = rememberLoginGate(link)
    val start = {
        if (link == PartyLink.INTERNET) controller.createOnline(title.trim(), mode, chips)
        else controller.hostNearby(link, title.trim(), mode, chips)
        onStarted()
    }
    StudioSheet(
        "开联机账本", onDismiss, "开始记分",
        onConfirm = { if (link == PartyLink.INTERNET) gate(start) else access = true },
        confirmEnabled = chipsOk,
    ) {
        LinkChoices(link) { link = it }
        OutlinedTextField(
            title, { title = it.take(24) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("标题（可选）" ) }, placeholder = { Text("聚会记分") },
        )
        Text("模式", color = p.mutedInk, fontSize = 14.sp)
        ActionChoices(listOf("筹码（下注收池）", "积分（每局得分）"), modeIdx, 120.dp) { modeIdx = it }
        if (mode == LedgerMode.CHIPS) {
            Text("初始筹码", color = p.mutedInk, fontSize = 14.sp)
            ActionChoices(CHIP_PRESETS.map { it.toString() } + "自定义", chipIdx, 52.dp) { chipIdx = it }
            if (chipIdx == CHIP_PRESETS.size)
                AmountField(custom, { custom = it }, "自定义筹码", isError = !chipsOk, error = "请输入 1 到 1000000")
        }
    }
    loginSheet()
    if (access) RoomAccess(transportOf(link), RoomOperation.HOST, onCancel = { access = false }, onReady = { access = false; start() })
}

// ---- join ----

@Composable
internal fun OnlineJoinSheet(controller: PartyController, onDismiss: () -> Unit, onStarted: () -> Unit) {
    val p = KBoardColors
    val serverSet = onlineConfigured()
    var link by remember { mutableStateOf(if (serverSet) PartyLink.INTERNET else PartyLink.LAN) }
    var code by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf<PartyLink?>(null) }
    var error by remember { mutableStateOf("") }
    val state = controller.state
    val nearby = state.nearby.filter { it.link == link }
    val (gate, loginSheet) = rememberLoginGate(link)
    LaunchedEffect(link) { error = ""; if (link != PartyLink.INTERNET) searching = link else controller.stopSearch() }
    // Closing the sheet stops the radio search (joining has already moved the phase on).
    DisposableEffect(controller) { onDispose { controller.stopSearch() } }
    val join = {
        if (link == PartyLink.INTERNET) { controller.joinOnline(code.trim()); onStarted() }
        else {
            val hit = matchNearby(state.nearby, link, code)
            if (hit == null) error = "未找到这个房间码，请确认在同一 Wi-Fi/热点或靠近对方"
            else { controller.joinNearby(hit); onStarted() }
        }
    }
    StudioSheet(
        "加入联机账本", onDismiss, "加入",
        onConfirm = { if (link == PartyLink.INTERNET) gate(join) else join() },
        confirmEnabled = code.trim().length == 4,
    ) {
        LinkChoices(link) { link = it; code = "" }
        if (link != PartyLink.INTERNET) {
            Text(if (nearby.isEmpty()) "正在附近寻找账本…" else "附近的账本", color = p.mutedInk, fontSize = 14.sp)
            nearby.forEach { n ->
                val shape = RoundedCornerShape(12.dp)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(shape).background(p.panel).border(1.dp, p.divider, shape)
                        .clickable(role = Role.Button) { controller.joinNearby(n); onStarted() }.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(n.title, Modifier.weight(1f), color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(n.code, color = p.amber, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
            TextButton({ searching = link }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) { Text("重新搜索", fontSize = 15.sp) }
        }
        OutlinedTextField(
            code, { code = it.filter(Char::isDigit).take(4); error = "" }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("房间码（4 位数字）") }, isError = error.isNotEmpty(), supportingText = if (error.isNotEmpty()) ({ Text(error) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
        )
        if (state.message.isNotEmpty() && state.phase != PartyPhase.CONNECTED) Text(state.message, color = p.amber, fontSize = 14.sp)
    }
    loginSheet()
    searching?.let { l ->
        RoomAccess(transportOf(l), RoomOperation.SEARCH, onCancel = { searching = null }, onReady = { searching = null; controller.stopSearch(); controller.discover(l) })
    }
}

// ---- shared book ----

@Composable
internal fun SharedPartyBook(controller: PartyController) {
    val p = KBoardColors
    val context = LocalContext.current
    val state = controller.state
    val view = state.view
    var leaving by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    BackHandler { leaving = true }
    if (view == null) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            StudioHeader("联机账本", { leaving = true })
            Text(if (state.phase == PartyPhase.DISCONNECTED) "连接已中断" else "正在连接…", color = p.mutedInk, fontSize = 17.sp, modifier = Modifier.padding(vertical = 16.dp))
            if (state.phase == PartyPhase.DISCONNECTED) TableChoice("重新连接", null, true, Modifier.fillMaxWidth()) { controller.reconnect() }
        }
    } else {
        val me = view.me.takeIf { it >= 0 }
        PartyBookBody(
            view.ledger, view.title, view.revision,
            apply = { controller.send(it) },
            canUndo = view.canUndo,
            onUndo = { controller.undo() },
            shared = PartyShared(me, view.online, view.bound, state.faces),
            onBack = { leaving = true },
            header = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(partyInfoLine(state.code, state.link, view.online.size), Modifier.weight(1f), color = p.mutedInk, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (view.ledger.playerList.size < PartyLedger.MAX_PLAYERS && state.phase == PartyPhase.CONNECTED)
                        TextButton({ adding = true }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) {
                            Text("加人", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    TextButton({ copyCode(context, state.code) }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) {
                        Text("邀请", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (state.phase != PartyPhase.CONNECTED) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.panel).padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (state.phase == PartyPhase.CONNECTING) "正在连接…" else "连接已中断", Modifier.weight(1f), color = p.error, fontSize = 15.sp)
                        TextButton({ controller.reconnect() }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) {
                            Text("重新连接", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (state.message.isNotEmpty()) Text(state.message, color = p.amber, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
        )
    }
    if (leaving) LeaveDialog(controller, state.hosting, onDismiss = { leaving = false })
    if (adding && view != null) AddGuestDialog(view.ledger.playerList.map { it.name }, onDismiss = { adding = false }) { name ->
        controller.send(LedgerOp.AddPlayer(name))
    }
}

/** Adds someone who plays without a phone; anyone at the table may then record for them. */
@Composable
private fun AddGuestDialog(taken: List<String>, onDismiss: () -> Unit, add: (String) -> Boolean) {
    val p = KBoardColors
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.panel,
        title = { Text("添加没带手机的人", color = p.ink) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("大家都可以替这位玩家下注和补码。", color = p.mutedInk, fontSize = 15.sp)
                OutlinedTextField(
                    name, { name = it.take(PartyLedger.MAX_NAME); error = "" }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("名字") }, isError = error.isNotEmpty(), supportingText = if (error.isNotEmpty()) ({ Text(error) }) else null,
                )
            }
        },
        confirmButton = {
            TextButton({
                val problem = nameProblems(taken + name).last()
                when {
                    problem != null -> error = problem
                    !add(name.trim()) -> error = "现在无法添加，请稍后再试"
                    else -> onDismiss()
                }
            }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) { Text("添加", fontSize = 16.sp) }
        },
        dismissButton = {
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.mutedInk)) { Text("取消", fontSize = 16.sp) }
        },
    )
}

@Composable
private fun LeaveDialog(controller: PartyController, hosting: Boolean, onDismiss: () -> Unit) {
    val p = KBoardColors
    val context = LocalContext.current
    fun saveCopy() {
        val ok = controller.saveLocalCopy()
        Toast.makeText(context, if (ok) "已保存到本机" else "保存失败（账本数量已满？）", Toast.LENGTH_SHORT).show()
        if (ok) controller.leave()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surface, titleContentColor = p.ink, textContentColor = p.mutedInk,
        title = { Text(if (hosting) "结束账本？" else "离开账本？", fontWeight = FontWeight.SemiBold) },
        text = {
            Text(
                if (hosting) "你的手机保管着这本账，结束后所有人都会断开。" else "离开后可以用房间码重新加入。",
                fontSize = 16.sp, lineHeight = 23.sp,
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton({ controller.leave() }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.error)) {
                    Text(if (hosting) "结束账本" else "离开", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                TextButton({ saveCopy() }, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.amber)) {
                    Text("保存一份到本机", fontSize = 16.sp)
                }
                TextButton(onDismiss, Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = p.mutedInk)) { Text("取消", fontSize = 16.sp) }
            }
        },
    )
}
