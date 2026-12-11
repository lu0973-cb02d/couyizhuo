package com.kc.board.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import com.kc.board.shared.deal.ComputerLineup
import com.kc.board.shared.deal.ComputerSeat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.SharedPreferences
import com.kc.board.online.AccountStore
import com.kc.board.online.AiBrain
import com.kc.board.online.AiOpponents
import com.kc.board.online.LocalAiModel
import com.kc.board.online.ServerAiModel
import com.kc.board.online.ServerAiAdminModel
import com.kc.board.shared.ai.AiAssist
import com.kc.board.shared.ai.AiThinking
import com.kc.board.shared.table.TableGame
import kotlinx.coroutines.launch

// ------------------------------------------------------------------ the brain chosen per game

internal fun SharedPreferences.brain(game: TableGame): AiBrain {
    val id = getString("brain.${game.name}", "") ?: ""
    return if (id.isEmpty()) AiBrain.BUILT_IN else AiBrain(id, getString("brainName.${game.name}", "AI") ?: "AI")
}

internal fun SharedPreferences.saveBrain(game: TableGame, brain: AiBrain) {
    edit().putString("brain.${game.name}", brain.id).putString("brainName.${game.name}", brain.name).apply()
}

/** How many computer seats the AI model takes at a card table (the rest stay with the built-in computer). */
internal fun SharedPreferences.aiSeats(game: TableGame): Int = getInt("aiSeats.${game.name}", 1)

/** The models the player can choose now: the server's (fetched once per showing) and this phone's. */
@Composable
internal fun rememberAiBrains(): List<AiBrain> = rememberAiBrainList().first

/** The models, and whether the server's list has been asked for (so a model missing from it is really gone). */
@Composable
internal fun rememberAiBrainList(): Pair<List<AiBrain>, Boolean> {
    val context = LocalContext.current
    val user by remember { AccountStore.userFlow(context) }.collectAsState()
    var server by remember { mutableStateOf(AiOpponents.serverCache) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(user != null) {
        server = if (user != null) AiOpponents.serverModels(context) else emptyList()
        ready = true
    }
    return remember(server) { AiOpponents.brains(context, server) } to ready
}

private val LEVELS = listOf("入门", "标准", "进阶")

/**
 * "对手" in a local setup: the built-in computer's three levels and every AI model in one grid, picked with one tap.
 * A model keeps the level last picked, for the moves the built-in computer makes when the model fails (and, at card
 * tables, for the computer seats the model does not take).
 */
@Composable
internal fun OpponentChoice(
    game: TableGame,
    brain: AiBrain,
    difficulty: Int,
    onBrain: (AiBrain) -> Unit,
    onDifficulty: (Int) -> Unit,
    title: String = "对手",
    otherSeats: Boolean = false,
) {
    val p = KBoardColors
    FieldTitle(title)
    if (game !in AiOpponents.supported) {
        ActionChoices(LEVELS, difficulty) { onDifficulty(it) }
        return
    }
    val (brains, ready) = rememberAiBrainList()
    val chosen = brains.indexOfFirst { it.id == brain.id }.takeIf { !brain.builtIn && it >= 0 }
    // A remembered model that is gone (deleted, or the server no longer offers it) falls back to the built-in computer.
    LaunchedEffect(brain.id, brains, ready) { if (!brain.builtIn && ready && chosen == null) onBrain(AiBrain.BUILT_IN) }
    GridChoices(LEVELS + brains.map { "AI · ${it.name}" }, chosen?.let { it + LEVELS.size } ?: difficulty) { i ->
        if (i < LEVELS.size) { onDifficulty(i); onBrain(AiBrain.BUILT_IN) } else onBrain(brains[i - LEVELS.size])
    }
    Text(
        when {
            chosen != null && otherSeats -> "其余电脑座位、以及模型出错时，由内置电脑（${LEVELS[difficulty]}）出手；想换水平先点上面的难度再点模型"
            chosen != null -> "模型出错时由内置电脑（${LEVELS[difficulty]}）代走一步；想换水平先点上面的难度再点模型"
            brains.isEmpty() -> "想让大模型当对手，可在 设置 › AI 对手 添加"
            else -> "也可以点 AI 模型，让大模型当对手"
        },
        color = p.mutedInk, fontSize = 12.sp, lineHeight = 17.sp,
    )
}

/**
 * Who plays each computer seat of a local card table. The top row sets every seat at once; below it each seat
 * has its own menu. A seat keeps its level when a model is picked for it: the built-in computer plays at that
 * level whenever the model cannot answer.
 */
@Composable
internal fun ComputerSeatsChoice(game: TableGame, seats: List<ComputerSeat>, onChange: (List<ComputerSeat>) -> Unit) {
    val p = KBoardColors
    val supported = game in AiOpponents.supported
    val (brains, ready) = if (supported) rememberAiBrainList() else emptyList<AiBrain>() to true
    // A remembered model that is gone (deleted, or no longer offered) goes back to the built-in computer.
    LaunchedEffect(brains, ready, seats) {
        if (ready) ComputerLineup.available(seats, brains.map { it.id }.toSet()).let { if (it != seats) onChange(it) }
    }
    val labels = LEVELS + brains.map { "AI · ${it.name}" }
    fun choose(option: Int, seat: ComputerSeat): ComputerSeat =
        if (option < LEVELS.size) ComputerSeat(option) else brains[option - LEVELS.size].let { ComputerSeat(seat.level, it.id, it.name) }
    fun optionOf(seat: ComputerSeat): Int =
        if (seat.usesModel) brains.indexOfFirst { it.id == seat.modelId }.let { if (it < 0) seat.level else it + LEVELS.size } else seat.level
    FieldTitle(if (seats.size > 1) "电脑玩家 · 全部设为" else "电脑玩家")
    val common = seats.map(::optionOf).distinct().singleOrNull() ?: -1
    GridChoices(labels, common) { option -> onChange(seats.map { choose(option, it) }) }
    if (seats.size > 1) {
        RuleLabel("逐个座位")
        val shape = RoundedCornerShape(10.dp)
        seats.forEachIndexed { i, seat ->
            var open by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 2} 号位", Modifier.width(60.dp), color = p.mutedInk, fontSize = 14.sp)
                Box(Modifier.weight(1f)) {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape).background(p.panel)
                            .border(1.dp, p.divider, shape)
                            .clickable(role = Role.DropdownList, onClickLabel = "选择${i + 2}号位的电脑") { open = true }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(seat.label, Modifier.weight(1f), color = p.ink, fontSize = 14.sp, maxLines = 1)
                            Text("▾", color = p.mutedInk, fontSize = 14.sp)
                        }
                    }
                    DropdownMenu(open, onDismissRequest = { open = false }) {
                        labels.forEachIndexed { option, label ->
                            DropdownMenuItem(
                                text = { Text(label, fontWeight = if (option == optionOf(seat)) androidx.compose.ui.text.font.FontWeight.Bold else null) },
                                onClick = { open = false; onChange(seats.toMutableList().also { it[i] = choose(option, seat) }) },
                                trailingIcon = if (option == optionOf(seat)) ({ TableIconImage(TableIcon.CHECK, p.amber, Modifier.size(18.dp)) }) else null,
                            )
                        }
                    }
                }
            }
        }
    }
    Text(
        when {
            !supported -> "${game.title}暂不支持 AI 模型，每个座位可以单独选难度"
            seats.any { it.usesModel } -> "模型出错时，由内置电脑按该座位原先的难度代走一步"
            brains.isEmpty() -> "想让大模型坐电脑座位，可在 设置 › AI 对手 添加"
            else -> "每个座位可以单独选难度或 AI 模型"
        },
        color = p.mutedInk, fontSize = 12.sp, lineHeight = 17.sp,
    )
}

/**
 * Who fills a room's empty seats: the built-in computer or one of the AI models (an internet room only the
 * server's, since the server runs it).
 */
@Composable
internal fun AiBrainChoice(game: TableGame, brain: AiBrain, serverOnly: Boolean = false, onChange: (AiBrain) -> Unit) {
    if (game !in AiOpponents.supported) return
    val p = KBoardColors
    val brains = rememberAiBrains().filter { !serverOnly || it.id.startsWith("s:") }
    // A phone-only model cannot follow into a server-run room.
    LaunchedEffect(serverOnly, brain.id) { if (serverOnly && !brain.builtIn && !brain.id.startsWith("s:")) onChange(AiBrain.BUILT_IN) }
    FieldTitle("补位的电脑")
    val options = listOf(AiBrain.BUILT_IN) + brains
    GridChoices(options.map { if (it.builtIn) "内置电脑" else "AI · ${it.name}" }, options.indexOfFirst { it.id == brain.id }.coerceAtLeast(0)) {
        onChange(options[it])
    }
    Text(
        when {
            !brain.builtIn -> "模型出错时由内置电脑代打一步"
            brains.isEmpty() && serverOnly -> "联网房间只能用服务器提供的 AI 模型"
            brains.isEmpty() -> "可在 设置 › AI 对手 添加大模型"
            else -> "也可以让 AI 模型坐补位的座位"
        },
        color = p.mutedInk, fontSize = 12.sp,
    )
}

// ------------------------------------------------------------------ settings › AI 对手

@Composable
internal fun AiSettingsSection() {
    val context = LocalContext.current
    val p = KBoardColors
    val user by remember { AccountStore.userFlow(context) }.collectAsState()
    var server by remember { mutableStateOf<List<ServerAiModel>>(AiOpponents.serverCache) }
    var generation by remember { mutableIntStateOf(0) }
    var admin by remember { mutableStateOf(false) }
    var adminModels by remember { mutableStateOf<List<ServerAiAdminModel>>(emptyList()) }
    var adminNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(user != null, generation) {
        server = if (user != null) AiOpponents.serverModels(context) else emptyList()
        admin = user != null && AiOpponents.serverAdmin
        if (admin) {
            adminNote = null
            adminModels = try { AiOpponents.adminModels(context) } catch (e: com.kc.board.online.OnlineException) { adminNote = e.message; emptyList() }
        }
    }
    val local = remember(generation) { AiOpponents.localModels(context) }
    var editing by remember { mutableStateOf<LocalAiModel?>(null) }
    var editingServer by remember { mutableStateOf<ServerAiAdminModel?>(null) }
    Column(Modifier.fillMaxWidth().studioCard().padding(horizontal = 14.dp)) {
        Text(
            "让大模型当对手（中国象棋、德州扑克、炸金花、21 点）。程序列出所有合法着法，模型只做选择，不会走出违规的棋。",
            Modifier.padding(vertical = 10.dp), color = p.mutedInk, fontSize = 13.sp, lineHeight = 19.sp,
        )
        if (admin) {
            HorizontalDivider(color = p.divider)
            Text("服务器提供 · 你是 AI 管理员，改动对所有人立即生效", Modifier.padding(top = 10.dp), color = p.mutedInk, fontSize = 12.sp)
            adminModels.forEach { m ->
                val used = server.firstOrNull { it.id == m.id }
                val sub = "${m.model} · ${m.assist.title} · " + (if (m.dailyLimit == 0) "每人不限次数" else "每人每天 ${m.dailyLimit} 步") +
                    (if (m.reasoningEffort.isNotEmpty()) " · 思考${AiThinking.title(m.reasoningEffort)}" else "") + (if (!m.hasKey) " · 未填 key" else "") + (if (!m.editable) " · 写在配置文件里" else "") +
                    (used?.takeIf { it.remaining >= 0 }?.let { " · 你今日剩余 ${it.remaining}" } ?: "")
                AccountRow(m.name, sub) { editingServer = m }
            }
            adminNote?.let { Text(it, color = p.error, fontSize = 13.sp) }
            AccountRow("添加服务器模型", "key 加密保存在服务器上，不会再发回任何设备") {
                editingServer = ServerAiAdminModel("", "", "", "")
            }
        } else if (server.isEmpty() && user != null) {
            HorizontalDivider(color = p.divider)
            Text(
                "这台服务器还没有提供 AI 模型。服务器主人可以在 server.conf 里写 ai.admins=${user!!.username}" +
                    "（这是你的账号名），之后就能在这里添加和管理服务器的模型。",
                Modifier.padding(vertical = 10.dp), color = p.mutedInk, fontSize = 12.sp, lineHeight = 18.sp,
            )
        } else if (server.isNotEmpty()) {
            HorizontalDivider(color = p.divider)
            Text("服务器提供", Modifier.padding(top = 10.dp), color = p.mutedInk, fontSize = 12.sp)
            server.forEach { m ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = p.ink, fontSize = 15.sp)
                        Text(m.assist.title, color = p.mutedInk, fontSize = 12.sp)
                    }
                    Text(if (m.remaining < 0) "不限次数" else "今日剩余 ${m.remaining} 步", color = p.mutedInk, fontSize = 12.sp)
                }
            }
        }
        HorizontalDivider(color = p.divider)
        Text("本机自定义（OpenAI 兼容接口，key 只加密保存在这台手机上）", Modifier.padding(top = 10.dp), color = p.mutedInk, fontSize = 12.sp)
        local.forEach { m ->
            AccountRow(m.name, "${m.model} · ${m.assist.title}") { editing = m }
        }
        AccountRow("添加 AI 配置") { editing = LocalAiModel("", "", "", "") }
    }
    editing?.let { m ->
        AiModelEditor(m, onClose = { editing = null; generation++ })
    }
    editingServer?.let { m ->
        ServerAiModelEditor(m, onClose = { editingServer = null; generation++ })
    }
}

/** The AI administrator's form for one of the server's models; the server checks every field again. */
@Composable
private fun ServerAiModelEditor(initial: ServerAiAdminModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = KBoardColors
    val isNew = initial.id.isEmpty()
    val readOnly = !initial.editable
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var url by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var model by rememberSaveable { mutableStateOf(initial.model) }
    var key by rememberSaveable { mutableStateOf("") }
    var assist by rememberSaveable { mutableIntStateOf(initial.assist.ordinal) }
    var limit by rememberSaveable { mutableStateOf(initial.dailyLimit.toString()) }
    var timeout by rememberSaveable { mutableStateOf(initial.timeoutSeconds.toString()) }
    var tokens by rememberSaveable { mutableStateOf(initial.maxTokens.toString()) }
    var thinking by rememberSaveable { mutableIntStateOf(AiThinking.keys.indexOf(initial.reasoningEffort).coerceAtLeast(0)) }
    var note by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun current() = initial.copy(
        name = name, baseUrl = url, model = model, assist = AiAssist.entries[assist],
        dailyLimit = limit.toIntOrNull() ?: -1, timeoutSeconds = timeout.toIntOrNull() ?: 0, maxTokens = tokens.toIntOrNull() ?: 0,
        reasoningEffort = AiThinking.keys[thinking],
    )
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true; note = null
        scope.launch {
            try { action() } catch (e: com.kc.board.online.OnlineException) { note = false to (e.message ?: "操作失败") }
            busy = false
        }
    }
    StudioSheet(
        title = when { isNew -> "添加服务器模型"; readOnly -> "服务器模型"; else -> "编辑服务器模型" },
        onDismiss = onClose,
        confirm = if (readOnly) null else if (busy) "请稍候…" else "保存",
        onConfirm = { run { AiOpponents.adminSave(context, current(), key); onClose() } },
        keepOpen = key.isNotEmpty() || name != initial.name || url != initial.baseUrl || model != initial.model,
        spacing = 6.dp,
    ) {
        if (readOnly) {
            Text("这个模型写在服务器的配置文件里，只能在文件里修改；这里可以测试它能不能用。", color = p.mutedInk, fontSize = 13.sp, lineHeight = 19.sp)
        }
        AccountField(name, { name = it }, "名称（显示在牌桌上）", enabled = !readOnly)
        AccountField(url, { url = it }, "接口地址", hint = "例如 https://api.example.com/v1（会请求 …/chat/completions）", enabled = !readOnly)
        AccountField(model, { model = it }, "模型名", enabled = !readOnly)
        if (!readOnly) {
            AccountField(key, { key = it }, if (initial.hasKey) "API Key（已保存，留空不改）" else "API Key", secret = true,
                hint = "只发给你的服务器，加密保存；之后任何设备都看不到原文")
        }
        FieldTitle("给模型的提示")
        ActionChoices(AiAssist.entries.map { it.title }, assist, minChoiceWidth = 96.dp) { if (!readOnly) assist = it }
        Text(
            "「附战术/牌力提示」会告诉模型每步吃什么、会不会被吃、牌力和底池赔率，通常明显更强；" +
                "「附内置电脑建议」再标出内置电脑的选择。",
            color = p.mutedInk, fontSize = 12.sp, lineHeight = 18.sp,
        )
        val digits = androidx.compose.ui.text.input.KeyboardType.Number
        AccountField(limit, { limit = it.filter(Char::isDigit).take(6) }, "每人每天最多步数", hint = "0 表示不限；用完后由内置电脑代走",
            keyboardType = digits, enabled = !readOnly)
        AccountField(timeout, { timeout = it.filter(Char::isDigit).take(3) }, "每步超时（秒）", hint = "5–300", keyboardType = digits, enabled = !readOnly)
        AccountField(tokens, { tokens = it.filter(Char::isDigit).take(5) }, "最多回复字数（max_tokens）",
            hint = "会先思考的推理模型请调大，例如 4000", keyboardType = digits, enabled = !readOnly)
        FieldTitle("思考强度")
        ActionChoices(AiThinking.titles, thinking) { if (!readOnly) thinking = it }
        Text("只对会先思考的模型有用（发送 reasoning_effort）。不指定就用厂商的默认值；越强越慢、越贵，可能要调大超时和 max_tokens。" +
            "个别接口不认这个参数，「测试连接」会报错。", color = p.mutedInk, fontSize = 12.sp, lineHeight = 18.sp)
        note?.let { (ok, text) -> Text(text, color = if (ok) p.jade else p.error, fontSize = 13.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SheetLink(if (busy) "请稍候…" else "测试连接") { run { note = AiOpponents.adminTest(context, current(), key) } }
            if (!isNew && !readOnly) SheetLink("删除") { confirmDelete = true }
        }
        if (confirmDelete) {
            Text("删除服务器模型「${initial.name}」和它的 key？正在用它的牌桌会改由内置电脑接手。", color = p.error, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SheetLink("确认删除") { run { AiOpponents.adminDelete(context, initial.id); onClose() } }
                SheetLink("不删") { confirmDelete = false }
            }
        }
    }
}

@Composable
private fun AiModelEditor(initial: LocalAiModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = KBoardColors
    val isNew = initial.id.isEmpty()
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var url by rememberSaveable { mutableStateOf(initial.baseUrl) }
    var model by rememberSaveable { mutableStateOf(initial.model) }
    var key by rememberSaveable { mutableStateOf("") }
    var assist by rememberSaveable { mutableIntStateOf(initial.assist.ordinal) }
    var tokens by rememberSaveable { mutableStateOf(initial.maxTokens.toString()) }
    var thinking by rememberSaveable { mutableIntStateOf(AiThinking.keys.indexOf(initial.reasoningEffort).coerceAtLeast(0)) }
    var note by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val hadKey = !isNew && AiOpponents.hasKey(context, initial.id)
    fun current() = initial.copy(name = name, baseUrl = url, model = model, assist = AiAssist.entries[assist],
        maxTokens = tokens.toIntOrNull()?.coerceIn(16, 32000) ?: 800, reasoningEffort = AiThinking.keys[thinking])
    StudioSheet(
        title = if (isNew) "添加 AI 配置" else "编辑 AI 配置",
        onDismiss = onClose,
        confirm = "保存",
        onConfirm = {
            val problem = AiOpponents.check(name, url, model)
            if (problem != null) note = problem
            // The key is sealed with the Android Keystore, which on some phones takes seconds the first time:
            // never on the main thread.
            else if (!testing) {
                testing = true
                val m = current(); val k = key.takeIf { it.isNotBlank() }
                scope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AiOpponents.saveLocal(context, m, k) }
                    onClose()
                }
            }
        },
        keepOpen = key.isNotEmpty() || name != initial.name || url != initial.baseUrl || model != initial.model,
        spacing = 6.dp,
    ) {
        AccountField(name, { name = it }, "名称（显示在牌桌上）")
        AccountField(url, { url = it }, "接口地址", hint = "例如 https://api.example.com/v1（会请求 …/chat/completions）")
        AccountField(model, { model = it }, "模型名")
        AccountField(key, { key = it }, if (hadKey) "API Key（已保存，留空不改）" else "API Key", secret = true)
        FieldTitle("给模型的提示")
        ActionChoices(AiAssist.entries.map { it.title }, assist, minChoiceWidth = 96.dp) { assist = it }
        Text(
            "「附战术/牌力提示」会告诉模型每步吃什么、会不会被吃、牌力和底池赔率，通常明显更强；" +
                "「附内置电脑建议」再标出内置电脑的选择。",
            color = p.mutedInk, fontSize = 12.sp, lineHeight = 18.sp,
        )
        AccountField(tokens, { tokens = it.filter(Char::isDigit).take(5) }, "最多回复字数（max_tokens）",
            hint = "会先思考的推理模型请调大，例如 4000", keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        FieldTitle("思考强度")
        ActionChoices(AiThinking.titles, thinking) { thinking = it }
        Text("只对会先思考的模型有用（发送 reasoning_effort）。不指定就用厂商的默认值；越强越慢、越贵，可能要调大超时和 max_tokens。" +
            "个别接口不认这个参数，「测试连接」会报错。", color = p.mutedInk, fontSize = 12.sp, lineHeight = 18.sp)
        note?.let { Text(it, color = if (it.startsWith("连接成功")) p.jade else p.error, fontSize = 13.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            SheetLink(if (testing) "测试中…" else "测试连接") {
                val problem = AiOpponents.check(name, url, model)
                if (problem != null) { note = problem; return@SheetLink }
                if (testing) return@SheetLink
                testing = true; note = null
                scope.launch {
                    note = AiOpponents.test(context, current(), key.takeIf { it.isNotBlank() }) ?: "连接成功，模型能按要求作答"
                    testing = false
                }
            }
            if (!isNew) SheetLink("删除") { confirmDelete = true }
        }
        if (confirmDelete) {
            Text("删除「${initial.name}」和它保存的 key？", color = p.error, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SheetLink("确认删除") { AiOpponents.deleteLocal(context, initial.id); onClose() }
                SheetLink("不删") { confirmDelete = false }
            }
        }
    }
}

// ------------------------------------------------------------------ at the table

/**
 * Asks the model for a move and tells the player, briefly, what it said or why the built-in computer stepped in.
 * Fallback notes are not repeated more than once every 20 seconds, so a used-up daily limit does not nag every move.
 */
internal class AiVoice(private val context: android.content.Context) {
    private var lastNote = 0L

    /**
     * The move the model chose (in the game's encoding, decoded for board games), or null after a fallback note.
     * What the model says goes on its seat as a speech bubble, under [speaker], the name that seat shows.
     */
    suspend fun ask(brain: AiBrain, game: TableGame, state: String, speaker: String): com.kc.board.shared.table.TableAction? =
        when (val answer = AiOpponents.decide(context, brain, game, state)) {
            is com.kc.board.online.AiAnswer.Move -> {
                answer.say?.let { AiSpeech.say(speaker, it) }
                com.kc.board.shared.table.TableAction.decode(answer.move) ?: run { fallback("AI 的着法无法识别"); null }
            }
            is com.kc.board.online.AiAnswer.Fallback -> { fallback(answer.reason); null }
        }

    /** For card tables: the move string itself. */
    suspend fun askMove(brain: AiBrain, game: TableGame, view: String, speaker: String): String? =
        when (val answer = AiOpponents.decide(context, brain, game, view)) {
            is com.kc.board.online.AiAnswer.Move -> { answer.say?.let { AiSpeech.say(speaker, it) }; answer.move }
            is com.kc.board.online.AiAnswer.Fallback -> { fallback(answer.reason); null }
        }

    fun fallback(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastNote < 20_000) return
        lastNote = now
        say("$reason，这一步由内置电脑代走")
    }

    private fun say(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
}

@Composable
internal fun rememberAiVoice(): AiVoice {
    val context = LocalContext.current
    return remember { AiVoice(context.applicationContext) }
}

/** What the AI opponents just said, by the name their seat shows, and when. */
internal object AiSpeech {
    const val SHOW_MS = 8000L
    val said = androidx.compose.runtime.mutableStateMapOf<String, Pair<String, Long>>()
    fun say(speaker: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || clean == "null") return
        said[speaker] = clean to android.os.SystemClock.uptimeMillis()
    }
}

/**
 * What [speaker] said in the last few seconds, as a small speech bubble on its seat (white on the felt, amber on a
 * board's name card); nothing otherwise. It goes away on its own after [AiSpeech.SHOW_MS].
 */
@Composable
internal fun AiSaid(speaker: String, onFelt: Boolean = true) {
    val entry = AiSpeech.said[speaker] ?: return
    var shown by remember(entry) { mutableStateOf(android.os.SystemClock.uptimeMillis() - entry.second < AiSpeech.SHOW_MS) }
    LaunchedEffect(entry) {
        val left = AiSpeech.SHOW_MS - (android.os.SystemClock.uptimeMillis() - entry.second)
        if (left > 0) kotlinx.coroutines.delay(left)
        shown = false
    }
    androidx.compose.animation.AnimatedVisibility(shown, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        Text(
            "「${entry.first}」",
            Modifier.padding(top = 2.dp)
                .background(
                    if (onFelt) androidx.compose.ui.graphics.Color.White.copy(alpha = .9f) else KBoardColors.amber.copy(alpha = .22f),
                    androidx.compose.foundation.shape.RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomEnd = 10.dp, bottomStart = 2.dp),
                )
                .padding(horizontal = 7.dp, vertical = 2.dp),
            color = if (onFelt) androidx.compose.ui.graphics.Color(0xFF2B2410) else KBoardColors.ink,
            fontSize = 11.sp, lineHeight = 14.sp, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
    }
}
