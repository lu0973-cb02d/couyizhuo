package com.kc.board.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.table.TableGame

@Composable
internal fun FieldTitle(text: String) {
    Text(
        text,
        Modifier.padding(top = 7.dp),
        color = KBoardColors.ink,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
internal fun SetupDialog(
    game: TableGame,
    initial: PlaySetup,
    replaces: Boolean,
    onClose: () -> Unit,
    onStart: (PlaySetup) -> Unit,
) {
    var ai by rememberSaveable { mutableStateOf(initial.ai) }
    var seat by rememberSaveable { mutableIntStateOf(initial.seat) }
    var difficulty by rememberSaveable { mutableIntStateOf(initial.difficulty) }
    var count by rememberSaveable { mutableIntStateOf(initial.players) }
    var brain by remember { mutableStateOf(initial.brain) }
    val p = KBoardColors
    var readingRules by rememberSaveable { mutableStateOf(false) }
    StudioSheet(
        title = game.title + if (readingRules) "规则" else "开局",
        onDismiss = { if (readingRules) readingRules = false else onClose() },
        confirm = if (readingRules) "返回开局" else "开始对局",
        onConfirm = {
            if (readingRules) readingRules = false
            // Without a computer nobody owns a side, so a stale stored pick must not carry over.
            else onStart(PlaySetup(ai, if (ai) seat else 0, difficulty, if (game == TableGame.LUDO) count else 2, if (ai) brain else com.kc.board.online.AiBrain.BUILT_IN))
        },
        cancel = if (readingRules) null else "取消",
        onRules = if (readingRules) null else ({ readingRules = true }),
        spacing = 9.dp,
    ) {
        RulesOrForm(readingRules, rules = { RuleSections(game) }) {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                FieldTitle("对局方式")
                val sameDevice = if (game == TableGame.LUDO) "本地同桌" else "同机双人"
                ActionChoices(listOf(sameDevice, "人机练习"), if (ai) 1 else 0) { ai = it == 1 }
                if (game == TableGame.LUDO) {
                    FieldTitle("参与人数")
                    ActionChoices(listOf("2 人", "3 人", "4 人"), count - 2) {
                        count = it + 2
                        seat = seat.coerceAtMost(count - 1)
                    }
                }
                // Two people sharing one phone take turns; there is no "me" to pick a colour for.
                val computerRows: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        FieldTitle(if (game == TableGame.LUDO) "你的机队" else "我的棋色")
                        val choices =
                            when (game) {
                                TableGame.GOMOKU -> listOf("黑棋 · 先手", "白棋 · 后手")
                                TableGame.XIANGQI -> listOf("红方 · 先手", "黑方 · 后手")
                                TableGame.LUDO -> flightNames.take(count)
                                else -> emptyList()
                            }
                        ActionChoices(choices, seat) { seat = it }
                        OpponentChoice(game, brain, difficulty, { brain = it }, { difficulty = it })
                        if (game == TableGame.LUDO)
                            Text("其余 ${count-1} 方由电脑执机。", color = p.mutedInk, fontSize = 14.sp)
                    }
                }
                val sharedRows: @Composable () -> Unit = {
                    val description =
                        when (game) {
                            TableGame.GOMOKU -> "黑棋先行，双方在这台设备上交替落子。"
                            TableGame.XIANGQI -> "红方先行，双方在这台设备上交替行棋。"
                            TableGame.LUDO -> "每人四架飞机，按红、黄、绿、蓝的顺序行动。"
                            else -> ""
                        }
                    Text(description, fontSize = 14.sp, lineHeight = 21.sp, color = p.mutedInk)
                }
                // Both modes reserve the taller block's height, so switching never resizes the sheet; a busy
                // phone could leave a grown sheet at its old height with 开始对局 pushed off screen.
                SteadyHeight(ai, computerRows, sharedRows)
                if (replaces)
                    Text(
                        "开始后会替换本机尚未结束的这盘${game.title}。",
                        color = p.error,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                    )
            }
        }
    }
}

/**
 * Shows [form], or [rules] in a scrolling box (with edge hairlines) of exactly the form's height, so opening or closing the rules
 * never resizes the sheet; a busy phone can leave a resized sheet at its old height with its buttons off screen.
 */
@Composable
internal fun RulesOrForm(reading: Boolean, rules: @Composable () -> Unit, form: @Composable () -> Unit) {
    val floor = with(androidx.compose.ui.platform.LocalDensity.current) { 240.dp.roundToPx() }
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val formParts = subcompose("form", form).map { it.measure(constraints.copy(minHeight = 0)) }
        val height = maxOf(formParts.sumOf { it.height }, floor)
        val shown = if (!reading) formParts else subcompose("rules") {
            // A hairline at whichever edge has more rules beyond it, as in the sheet's own scrolling body.
            EdgedScrollColumn(Modifier.fillMaxSize(), spacing = 9.dp) { rules() }
        }.map { it.measure(androidx.compose.ui.unit.Constraints.fixed(constraints.maxWidth, height)) }
        layout(constraints.maxWidth, height) {
            var y = 0
            shown.forEach { it.place(0, y); y += it.height }
        }
    }
}

/**
 * Shows [first] when [showFirst] and [second] otherwise, but always takes the height of the taller one. The
 * hidden block is measured only: it is not placed, so it neither draws, takes touches nor reaches TalkBack.
 */
@Composable
internal fun SteadyHeight(showFirst: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minHeight = 0)
        val a = subcompose("first", first).map { it.measure(loose) }
        val b = subcompose("second", second).map { it.measure(loose) }
        val shown = if (showFirst) a else b
        val height = maxOf(a.sumOf { it.height }, b.sumOf { it.height })
        layout(constraints.maxWidth, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            shown.forEach { it.place(0, y); y += it.height }
        }
    }
}

@Composable
internal fun SettingsPage(
    theme: BoardTheme,
    motion: Boolean,
    changeTheme: (BoardTheme) -> Unit,
    changeMotion: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { studioPrefs(context) }
    var sound by remember { mutableStateOf(prefs.getBoolean("sound", true)) }
    var haptic by remember { mutableStateOf(prefs.getBoolean("haptics", true)) }
    var voice by remember { mutableStateOf(prefs.getBoolean("voice", true)) }
    var aiDefault by remember { mutableIntStateOf(prefs.getInt("aiDefault", 1).coerceIn(0, 2)) }
    var pace by remember { mutableStateOf(com.kc.board.net.ComputerPace.of(prefs.getString(com.kc.board.net.ComputerPace.PREF_KEY, null))) }
    val p = KBoardColors
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        StudioHeader("设置", onBack)
        WithImageEditor { editor ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProfileCard(editor)
                GroupTitle("外观")
                SettingsGroup {
                    ThemeChoices(theme, changeTheme)
                    HorizontalDivider(color = p.divider)
                    var backgroundsOpen by rememberSaveable { mutableStateOf(false) }
                    val count = backgroundCount()
                    FoldRow(
                        "自定义背景", "页面、牌桌、棋盘，可按游戏分别设置",
                        if (count == 0) "未设置" else "$count 张", backgroundsOpen,
                    ) { backgroundsOpen = !backgroundsOpen }
                    if (backgroundsOpen) BackgroundFields(editor)
                    HorizontalDivider(color = p.divider)
                    ToggleRow("页面与棋子动效", motion, changeMotion)
                }
                GroupTitle("声音与触感")
                SettingsGroup {
                    ToggleRow("对局与房间音效", sound) {
                        sound = it
                        prefs.edit().putBoolean("sound", it).apply()
                    }
                    VolumeRow()
                    HorizontalDivider(color = p.divider)
                    ToggleRow("象棋吃子、将军音效", voice) {
                        voice = it
                        prefs.edit().putBoolean("voice", it).apply()
                    }
                    HorizontalDivider(color = p.divider)
                    ToggleRow("按键震动", haptic) {
                        haptic = it
                        prefs.edit().putBoolean("haptics", it).apply()
                    }
                }
                GroupTitle("对局偏好")
                SettingsGroup {
                    Text("默认人机难度", Modifier.padding(top = 12.dp, bottom = 8.dp), color = p.ink, fontSize = 15.sp)
                    ActionChoices(listOf("入门", "标准", "进阶"), aiDefault) { choice ->
                        aiDefault = choice
                        prefs.edit().putInt("aiDefault", choice).apply()
                    }
                    Text("人机速度（电脑每步思考的快慢）", Modifier.padding(top = 12.dp, bottom = 8.dp), color = p.ink, fontSize = 15.sp)
                    ActionChoices(com.kc.board.net.ComputerPace.entries.map { it.title }, pace.ordinal) { choice ->
                        pace = com.kc.board.net.ComputerPace.entries[choice]
                        prefs.edit().putString(com.kc.board.net.ComputerPace.PREF_KEY, pace.name).apply()
                    }
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = p.divider)
                    var tapToMove by rememberTablePref(TablePrefs.LUDO_TAP_TO_MOVE)
                    var gomokuConfirm by rememberTablePref(TablePrefs.GOMOKU_CONFIRM)
                    var xiangqiConfirm by rememberTablePref(TablePrefs.XIANGQI_CONFIRM)
                    var numbers by rememberTablePref(TablePrefs.GOMOKU_NUMBERS)
                    ToggleRow("五子棋 · 落子前确认", gomokuConfirm) { gomokuConfirm = it }
                    HorizontalDivider(color = p.divider)
                    ToggleRow("五子棋 · 棋子上显示手数", numbers) { numbers = it }
                    HorizontalDivider(color = p.divider)
                    ToggleRow("象棋 · 走子前确认", xiangqiConfirm) { xiangqiConfirm = it }
                    HorizontalDivider(color = p.divider)
                    // The stored preference means "tap moves at once"; the switch shows the positive reading, "preview".
                    ToggleRow("飞行棋 · 走之前预览路线", !tapToMove) { tapToMove = !it }
                }
                GroupTitle("AI 对手（可选）")
                AiSettingsSection()
                GroupTitle("互联网联机（可选）")
                AccountSettingsSection()
                GroupTitle("关于")
                SettingsGroup {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(com.kc.board.shared.BuildInfo.appName, color = p.ink, fontSize = 15.sp)
                            Text("Yixu · MIT 开源", color = p.mutedInk, fontSize = 12.sp)
                        }
                        Text("版本 " + com.kc.board.shared.BuildInfo.versionName, color = p.mutedInk, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(36.dp))
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text, Modifier.padding(start = 4.dp, top = 8.dp),
        color = KBoardColors.mutedInk, fontSize = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.sp,
    )
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().studioCard().padding(horizontal = 14.dp), content = content)
}

/** A row that folds a block open below it, with a short summary of what the block holds. */
@Composable
private fun FoldRow(title: String, caption: String, summary: String, open: Boolean, toggle: () -> Unit) {
    val p = KBoardColors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .selectable(selected = open, role = Role.Button, onClick = toggle)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = p.ink, fontSize = 15.sp)
            Text(caption, color = p.mutedInk, fontSize = 12.sp)
        }
        Text(summary, color = p.mutedInk, fontSize = 12.sp)
        Text(if (open) "  收起" else "  展开", color = p.jade, fontSize = 12.sp)
    }
}

/** Portrait, nickname and account state; "编辑资料" opens the nickname and portrait choices in place. */
@Composable
private fun ProfileCard(editor: ImageEditor) {
    val context = LocalContext.current
    val p = KBoardColors
    val user by remember { com.kc.board.online.AccountStore.userFlow(context) }.collectAsState()
    var editing by rememberSaveable { mutableStateOf(false) }
    val name = remember(editing, editor.message) { readPlayerName(context) }
    Column(Modifier.fillMaxWidth().studioCard().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileAvatar(56.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = p.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(
                    user?.let { "已加入 · " + it.nickname } ?: if (onlineConfigured()) "未加入 · 用邀请码加入后可进入联网房间" else "本机资料",
                    color = p.mutedInk, fontSize = 12.sp, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(
                onClick = { editing = !editing },
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = p.ink),
            ) { Text(if (editing) "收起" else "编辑资料", fontSize = 13.sp) }
        }
        if (editing) {
            Spacer(Modifier.height(14.dp))
            ProfileFields(editor)
        }
    }
}

/** The four themes as small previews of their page colour and accent, with the mood and dark or light under each. */
@Composable
private fun ThemeChoices(current: BoardTheme, onSelect: (BoardTheme) -> Unit) {
    val p = KBoardColors
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BoardTheme.entries.forEach { option ->
            val active = option == current
            Column(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .selectable(selected = active, role = Role.RadioButton) { onSelect(option) }
                    .padding(bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val swatch = RoundedCornerShape(12.dp)
                Box(
                    Modifier.fillMaxWidth().height(58.dp)
                        .border(2.dp, if (active) p.amber else Color.Transparent, swatch)
                        .padding(if (active) 4.dp else 0.dp)
                        .clip(RoundedCornerShape(if (active) 9.dp else 12.dp))
                        .background(option.colors.background)
                        .border(1.dp, if (active) Color.Transparent else p.divider, RoundedCornerShape(12.dp))
                        .padding(6.dp),
                    contentAlignment = Alignment.BottomEnd,
                ) { Box(Modifier.size(16.dp).background(option.colors.amber, CircleShape)) }
                Spacer(Modifier.height(6.dp))
                Text(
                    option.title, color = p.ink, fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                )
                Text(
                    option.mood + " · " + if (option.dark) "深" else "浅",
                    color = p.mutedInk, fontSize = 10.sp, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = change)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = KBoardColors.ink, fontSize = 15.sp)
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
internal fun RulesPage(game: TableGame, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        StudioHeader(game.title + "规则", onBack)
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(top = 10.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            RuleSections(game)
        }
    }
}

@Composable
internal fun RuleSections(game: TableGame) {
    val p = KBoardColors
    val rules =
        when (game) {
            TableGame.GOMOKU ->
                listOf(
                    "落子" to "黑方先手。在十五路棋盘的空交叉点上落一子，双方交替，已经落下的棋子固定在原位。",
                    "连线" to "横、竖或斜线连续五子或更多即胜。双方均无禁手，棋盘下满仍未连成五子则和棋。",
                    "同桌与人机" to "同机时两人轮流执棋。人机练习可选择先后手和难度。离开对局后可从首页续盘。",
                )
            TableGame.XIANGQI ->
                listOf(
                    "行棋" to "同桌双人或人机均由红方先行。点击本方棋子查看合法落点，再点绿点走子，或点绿圈吃子。",
                    "车、马、炮" to "车沿直线行走。马走日，直邻处有子会蹩马腿。炮走直线，吃子须恰隔一枚炮架。",
                    "相、仕、帅" to "相走田，不得过河或塞象眼。仕斜走一格，帅直走一格，两者均在九宫内。将帅之间必须隔子。",
                    "兵卒" to "兵卒每次向前一格，过河后也可左右移动，全程不得后退。",
                    "胜负" to
                        "被将时须解将。将死或困毙均负。相同局面反复出现时，界面会提示单方持续将军或被判定持续捉子的玩家变着，继续同样循环将判负；其他重复按本桌规则判和。",
                )
            TableGame.LUDO ->
                listOf(
                    "起飞与行进" to "同桌或人机可选择二至四人。每方四架飞机，掷六点可让一架飞机从机场飞到旁边的起飞点，之后顺时针沿外圈前进，也可走已有飞机。选中编号即可看到落点，确认后才移动。",
                    "同色跳格与飞越" to "落在可跳的本色格可再前进四格。星标是本方飞越起点，沿虚线飞十二格。直接落在星标可飞后再跳；先跳至星标则跳后再飞。",
                    "撞机与叠机" to
                        "停在有对方飞机的格子会把它们送回机场（起飞点上的飞机不会被撞）；经过普通单机可通行。敌方同色叠机阻挡经过，恰好停上可撞回。飞越对面终点通道的第三格可撞回单架飞机，叠机则阻飞。",
                    "奖励与连六" to "六点、撞机或抵达终点均可再掷。连续第三个六点结束本轮，将这轮由六点移动且尚未抵达的飞机送回。",
                    "降落" to "绕行一圈后从本色箭头格转入专属通道，点数刚好才可抵达中心，超出时不能移动该机。先让四架飞机全部抵达的一方获胜。",
                )
            TableGame.BLACKJACK ->
                listOf(
                    "目标" to "每位玩家各自和电脑庄家比点数：手牌尽量接近 21 点但不超过。2–10 按面值，J、Q、K 记 10 点，A 记 1 点或 11 点（记 11 点时称“软”点数）。",
                    "一手牌的流程" to "所有座位先同时下注；每人两张明牌，庄家一明一暗。轮到你时可要牌、停牌、加倍、分牌或投降；超过 21 点即爆牌输掉本注。玩家都行动完后，庄家翻开暗牌，按规则补牌到 17 点或以上。",
                    "黑杰克与赔付" to "首两张恰为 A 加 10 点牌即黑杰克，按开桌设定赔 3:2 或 6:5；普通赢牌 1:1，点数相同退回下注。分牌后凑成的 21 点不算黑杰克。",
                    "加倍、分牌、投降" to "加倍：再押一份原注，只补一张牌。分牌：两张点数相同可拆成两手，各押一份；分 A 每手只补一张。投降：首两张时放弃，退回一半下注。可用与否以开桌规则为准。",
                    "保险" to "庄家明牌是 A 时可买保险（原注的一半）。庄家若是黑杰克，保险赔 2:1；否则保险金输掉，牌局继续。",
                    "筹码与计分" to "筹码是桌面上的虚拟计分，不能充值或兑换。每手结束自动记入计分器；筹码不足最小注时本手旁观，可在计分器里补充筹码（会留下记录）。联机房间里只有房主能调整筹码。",
                )
            TableGame.ZHAJINHUA ->
                listOf(
                    "目标" to "每人三张牌，靠跟注、加注把对手逼退，或比牌胜出，最后留下的人赢得底池。每手开始各交一份底注。",
                    "牌型大小" to "豹子（三张同点）> 顺金（同花顺）> 金花（同花）> 顺子 > 对子 > 散牌。同牌型先比大的点数，A 最大；QKA 是最大的顺子，A23 的大小按开桌规则。完全同点时视为平局。若开启“235 吃豹子”，不同花的 2、3、5 能赢豹子，但输给其他所有牌型。",
                    "闷牌与看牌" to "不看牌叫闷牌，跟注只付当前注；看牌后跟注、加注都要付双倍。轮到你时可以看牌，看牌不算一次行动。开桌可设前几轮必须闷牌。",
                    "跟注、加注、弃牌" to "按座位顺序依次行动：跟注按当前注下注；加注把当前注提高到更高一档（不超过封顶）；弃牌放弃本手，已下的筹码留在底池。",
                    "比牌" to "到开桌设定的轮次后，可以付一次跟注额，与任意一位仍在局中的对手比牌，输的一方出局；点数完全相同时发起者输。比牌双方能看到对方的牌，其他人看不到。筹码不够跟注时，可以用剩余筹码直接比牌。",
                    "开牌与结算" to "达到最多轮数后，仍在局中的人强制开牌，牌最大者赢得底池（并列时平分）。每手输赢自动记入计分器；筹码是虚拟计分，不能充值或兑换，不足底注时可在计分器里补充。",
                    "亮牌" to "一手结束后（摊牌或其他人都弃牌），桌上所有人的牌都会亮出，包括弃牌的人，停留到下一局开始；自己弃牌后仍能看到自己的牌。开桌时还可选“弃牌即亮”：弃牌的同时就亮给全桌。亮出的牌只供查看，不影响输赢。",
                )
            TableGame.DOUDIZHU ->
                listOf(
                    "目标" to "三人用一副 54 张牌。一人当地主，另外两人是农民合作。谁先出完手里的牌，谁的一方获胜。",
                    "叫地主" to "每人 17 张，留 3 张底牌。叫分模式下按顺序叫 1、2、3 分或不叫，叫 3 分立即成为地主；抢地主模式下先叫地主，之后每抢一次倍数翻倍。都不叫则重新发牌。地主拿走底牌（底牌对所有人公开）并先出牌。",
                    "牌的大小" to "大王 > 小王 > 2 > A > K > Q > J > 10 > … > 3，不分花色。",
                    "牌型" to "单张、对子、三张（不带牌）、三带一（带一张单牌）、三带二（带一对）、顺子、连对、飞机、四带二、四带两对、炸弹（四张同点）、王炸（大小王）。",
                    "顺子、连对、飞机" to "顺子：5 张及以上连续的单牌，最长是 3 到 A 共 12 张。连对：3 对及以上连续的对子。飞机：2 组及以上连续的三张，可以不带牌，也可以每组带一张单牌或一对（带的数量与组数相同，单牌不能带大小王一对）。这三种牌型都只能在 3 到 A 之间连接，不能含 2 和大小王。",
                    "四带" to "四带二：四张同点加两张单牌，两张可以是一对，但不能是大小王。四带两对：四张同点加两个对子，共 8 张。四带二和四带两对是两种牌型，只能由更大的同类压过。",
                    "出牌" to "下家必须出同牌型、同张数且更大的牌，或者选择不出。炸弹可压任何非炸弹的牌，炸弹之间比点数；王炸最大。两家都不出时，最后出牌的人重新自由出牌。",
                    "倍数与计分" to "每手积分 = 底分 × 倍数。倍数从叫分（或 1）开始，每个炸弹、王炸翻倍；地主一张不让农民出完叫春天，农民让地主只出一手叫反春，可按开桌规则再翻倍，并可设封顶。地主赢则两位农民各付，输则地主付给每位农民。积分自动记入计分器。",
                )
            TableGame.HOLDEM ->
                listOf(
                    "目标" to "每人两张底牌，与桌面五张公共牌组成最好的五张牌。靠下注逼退对手，或在摊牌时牌最大者赢得底池。",
                    "盲注与位置" to "庄位按顺时针轮换；庄位下家下小盲注，再下家下大盲注（两人对局时庄位下小盲注）。开桌可设前注和盲注递增。",
                    "四轮下注" to "翻牌前（发底牌后）、翻牌（三张公共牌）、转牌（第四张）、河牌（第五张）。每轮可过牌、下注、跟注、加注、弃牌或全下；加注至少要加到上一次加注的幅度。",
                    "限注方式" to "无限注：可以加到全部筹码。底池限注：最多加到当前底池大小。固定限注：翻牌前和翻牌圈每次加一个大盲注，转牌、河牌每次加两个大盲注，每轮最多加注 4 次。",
                    "牌型大小" to "皇家同花顺 > 同花顺 > 四条 > 葫芦 > 同花 > 顺子 > 三条 > 两对 > 一对 > 高牌。A 可作 A2345 最小顺子。同牌型依次比较五张牌的点数，完全相同则平分。",
                    "全下与边池" to "筹码不足跟注时可以全下，只能赢取自己投入份额对应的主池，多出的部分组成边池，由其余玩家争夺。",
                    "筹码与计分" to "筹码是桌面上的虚拟计分，不能充值或兑换。每手结束自动记入计分器；筹码不足大盲注时本手旁观，可在计分器里补充筹码（会留下记录）。",
                    "亮牌" to "一手结束后（摊牌或其他人都弃牌），桌上所有人的牌都会亮出，包括弃牌的人，停留到下一局开始；自己弃牌后仍能看到自己的牌。开桌时还可选“弃牌即亮”：弃牌的同时就亮给全桌。亮出的牌只供查看，不影响输赢。",
                )
            else -> emptyList()
        }
    rules.forEachIndexed { index, (title, body) ->
        if (index > 0) HorizontalDivider(color = p.divider)
        Column(
            Modifier.fillMaxWidth().padding(vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(title, color = p.jade, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(body, color = p.ink, fontSize = 15.sp, lineHeight = 24.sp)
        }
    }
}

