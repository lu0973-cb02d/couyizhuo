package com.kc.board.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kc.board.shared.deal.blackjack.BlackjackRules
import com.kc.board.shared.deal.doudizhu.BidMode
import com.kc.board.shared.deal.doudizhu.DoudizhuRules
import com.kc.board.shared.deal.FoldReveal
import com.kc.board.shared.deal.holdem.BettingLimit
import com.kc.board.shared.deal.holdem.HoldemRules
import com.kc.board.shared.deal.zhajinhua.A23Rule
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaRules
import com.kc.board.shared.table.TableGame

/** Rule editor for any deal game; [rules] and [onChange] use the game's encoded rule string. */
@Composable
internal fun DealRulesEditor(game: TableGame, rules: String, room: Boolean, onChange: (String) -> Unit) {
    when (game) {
        TableGame.BLACKJACK -> BlackjackRulesEditor(BlackjackRules.decode(rules) ?: BlackjackRules(), room) { onChange(it.encode()) }
        TableGame.ZHAJINHUA -> ZhajinhuaRulesEditor(ZhajinhuaRules.decode(rules) ?: ZhajinhuaRules(), room) { onChange(it.encode()) }
        TableGame.DOUDIZHU -> DoudizhuRulesEditor(DoudizhuRules.decode(rules) ?: DoudizhuRules(), room) { onChange(it.encode()) }
        TableGame.HOLDEM -> HoldemRulesEditor(HoldemRules.decode(rules) ?: HoldemRules(), room) { onChange(it.encode()) }
        else -> Unit
    }
}

/** Rules a room starts with: like the local defaults, but with a 30 second action timer. */
internal fun roomDefaultRules(game: TableGame): String = when (game) {
    TableGame.BLACKJACK -> BlackjackRules(actionSeconds = 30).encode()
    TableGame.ZHAJINHUA -> ZhajinhuaRules(actionSeconds = 30).encode()
    TableGame.DOUDIZHU -> DoudizhuRules(actionSeconds = 30).encode()
    TableGame.HOLDEM -> HoldemRules(actionSeconds = 30).encode()
    else -> ""
}

/** A one-line collapsible row ("label  ›" closed, "label  ▾" open) in place of a long wrapping text button. */
@Composable
internal fun MoreRulesToggle(open: Boolean, label: String, onToggle: () -> Unit) {
    val p = KBoardColors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = if (open) "收起" else "展开", onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), color = p.jade, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(if (open) "▾" else "›", color = p.jade, fontSize = 18.sp)
    }
}

@Composable
private fun TimerChoice(seconds: Int, what: String, onPick: (Int) -> Unit) {
    RuleLabel("行动限时（超时自动$what）")
    val timers = listOf(0, 15, 30, 60)
    ActionChoices(timers.map { if (it == 0) "不限时" else "$it 秒" }, timers.indexOf(seconds)) { onPick(timers[it]) }
}

@Composable
private fun RulesSummary(lines: List<String>) {
    Text(lines.joinToString("\n"), fontSize = 12.sp, lineHeight = 18.sp, color = KBoardColors.mutedInk, modifier = Modifier.padding(top = 4.dp))
}

/** 炸金花: starting chips, ante, the betting cap ("跟注规则") and when looking and comparing are allowed. */
@Composable
internal fun ZhajinhuaRulesEditor(rules: ZhajinhuaRules, room: Boolean, onChange: (ZhajinhuaRules) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    fun set(change: ZhajinhuaRules.() -> ZhajinhuaRules) { runCatching { rules.change() }.getOrNull()?.let(onChange) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RuleLabel("初始筹码（虚拟筹码，仅用于计分）")
        val balances = listOf(500, 1000, 2000, 5000)
        ActionChoices(balances.map(Int::toString), balances.indexOf(rules.initialBalance)) {
            set { copy(initialBalance = balances[it], ante = ante.coerceAtMost(balances[it] / 10)) }
        }
        RuleLabel("底注（每手每人先交）")
        val antes = listOf(1, 5, 10, 20, 50).filter { it <= rules.initialBalance / 10 }
        ActionChoices(antes.map(Int::toString), antes.indexOf(rules.ante), minChoiceWidth = 46.dp) { set { copy(ante = antes[it]) } }
        RuleLabel("跟注封顶（当前注最高为底注的几倍）")
        val caps = listOf(5, 10, 20, 50)
        ActionChoices(caps.map { "${rules.ante * it}" }, caps.indexOf(rules.capMultiple)) { set { copy(capMultiple = caps[it]) } }
        RuleLabel("比牌")
        val compareRounds = listOf(1, 2, 3)
        ActionChoices(compareRounds.map { "第 $it 轮起" }, compareRounds.indexOf(rules.compareFromRound)) {
            set { copy(compareFromRound = compareRounds[it], maxRounds = maxOf(maxRounds, compareRounds[it])) }
        }
        if (room) TimerChoice(rules.actionSeconds, "弃牌 / 准备下一手") { s -> set { copy(actionSeconds = s) } }
        FoldRevealChoice(rules.foldReveal) { r -> set { copy(foldReveal = r) } }
        MoreRulesToggle(more, "更多规则（必闷轮数、A23、235等）") { more = !more }
        if (more) {
            RuleLabel("前几轮必须闷牌")
            val blinds = listOf(0, 1, 2, 3)
            ActionChoices(blinds.map { if (it == 0) "随时可看" else "前 $it 轮" }, blinds.indexOf(rules.blindRounds)) {
                set { copy(blindRounds = blinds[it], maxRounds = maxOf(maxRounds, blinds[it] + 1)) }
            }
            RuleLabel("最多轮数（到达后强制开牌）")
            val rounds = listOf(10, 15, 20, 30)
            ActionChoices(rounds.map { "$it 轮" }, rounds.indexOf(rules.maxRounds)) { set { copy(maxRounds = rounds[it]) } }
            RuleLabel("A23 顺子")
            ActionChoices(listOf("最小顺子", "仅次于 QKA"), rules.a23.ordinal) { set { copy(a23 = A23Rule.entries[it]) } }
            RuleLabel("235 吃豹子")
            ActionChoices(listOf("开启", "关闭"), if (rules.beats235) 0 else 1) { set { copy(beats235 = it == 0) } }
        }
        RulesSummary(rules.summary())
    }
}

/** 斗地主: base points, bidding style, cap and table aids. */
@Composable
internal fun DoudizhuRulesEditor(rules: DoudizhuRules, room: Boolean, onChange: (DoudizhuRules) -> Unit) {
    fun set(change: DoudizhuRules.() -> DoudizhuRules) { runCatching { rules.change() }.getOrNull()?.let(onChange) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RuleLabel("底分")
        val bases = listOf(1, 2, 5, 10)
        ActionChoices(bases.map { "$it 分" }, bases.indexOf(rules.base)) { set { copy(base = bases[it]) } }
        RuleLabel("叫地主方式")
        ActionChoices(listOf("叫分 1–3", "叫地主·抢地主"), rules.bidMode.ordinal) { set { copy(bidMode = BidMode.entries[it]) } }
        RuleLabel("封顶倍数")
        val caps = listOf(0, 16, 32, 64)
        ActionChoices(caps.map { if (it == 0) "不封顶" else "$it 倍" }, caps.indexOf(rules.capMultiple)) { set { copy(capMultiple = caps[it]) } }
        RuleLabel("春天 / 反春")
        ActionChoices(listOf("翻倍", "不翻倍"), if (rules.spring) 0 else 1) { set { copy(spring = it == 0) } }
        RuleLabel("桌面辅助")
        ActionChoices(listOf("显示余牌数", "只报单报双"), if (rules.showCounts) 0 else 1) { set { copy(showCounts = it == 0) } }
        ActionChoices(listOf("开记牌器", "关记牌器"), if (rules.cardCounter) 0 else 1) { set { copy(cardCounter = it == 0) } }
        if (room) TimerChoice(rules.actionSeconds, "不叫 / 不出或出最小单张") { s -> set { copy(actionSeconds = s) } }
        RulesSummary(rules.summary())
    }
}

/** 德州扑克: starting stacks, blinds and ante, the betting limit and blind levels. */
@Composable
internal fun HoldemRulesEditor(rules: HoldemRules, room: Boolean, onChange: (HoldemRules) -> Unit) {
    var more by rememberSaveable { mutableStateOf(false) }
    fun set(change: HoldemRules.() -> HoldemRules) { runCatching { rules.change() }.getOrNull()?.let(onChange) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RuleLabel("初始筹码（虚拟筹码，仅用于计分）")
        val stacks = listOf(500, 1000, 2000, 5000)
        ActionChoices(stacks.map(Int::toString), stacks.indexOf(rules.initialBalance)) {
            val stack = stacks[it]
            set {
                val sb = smallBlind.coerceAtMost(stack / 20)
                copy(initialBalance = stack, smallBlind = sb, bigBlind = sb * 2, ante = ante.coerceAtMost(sb * 2))
            }
        }
        RuleLabel("盲注（小盲 / 大盲）")
        val blinds = listOf(1, 5, 10, 25, 50).filter { it <= rules.initialBalance / 20 }
        ActionChoices(blinds.map { "$it/${it * 2}" }, blinds.indexOf(rules.smallBlind), minChoiceWidth = 56.dp) {
            set { copy(smallBlind = blinds[it], bigBlind = blinds[it] * 2, ante = ante.coerceAtMost(blinds[it] * 2)) }
        }
        RuleLabel("限注方式")
        ActionChoices(BettingLimit.entries.map { it.title }, rules.limit.ordinal) { set { copy(limit = BettingLimit.entries[it]) } }
        if (room) TimerChoice(rules.actionSeconds, "过牌或弃牌 / 准备下一手") { s -> set { copy(actionSeconds = s) } }
        FoldRevealChoice(rules.foldReveal) { r -> set { copy(foldReveal = r) } }
        MoreRulesToggle(more, "更多规则（前注、盲注递增）") { more = !more }
        if (more) {
            RuleLabel("前注（每手每人先交）")
            val antes = listOf(0, rules.smallBlind / 5, rules.smallBlind / 2, rules.smallBlind).filter { it == 0 || it >= 1 }.distinct()
            ActionChoices(antes.map { if (it == 0) "无" else "$it" }, antes.indexOf(rules.ante), minChoiceWidth = 46.dp) { set { copy(ante = antes[it]) } }
            RuleLabel("盲注递增（锦标赛式，每隔几手翻倍）")
            val levels = listOf(0, 10, 20, 30)
            ActionChoices(levels.map { if (it == 0) "不递增" else "每 $it 手" }, levels.indexOf(rules.blindLevelHands)) { set { copy(blindLevelHands = levels[it]) } }
        }
        RulesSummary(rules.summary())
    }
}

/** When a folded hand is turned up for the table: with everyone's once the hand is over, or straight away. */
@Composable
private fun FoldRevealChoice(current: FoldReveal, onChange: (FoldReveal) -> Unit) {
    RuleLabel("亮牌（一手结束后所有人的牌都会亮出）")
    val choices = listOf(FoldReveal.NEVER, FoldReveal.ON_FOLD)
    ActionChoices(choices.map { it.title }, if (current == FoldReveal.ON_FOLD) 1 else 0, minChoiceWidth = 76.dp) { onChange(choices[it]) }
}
