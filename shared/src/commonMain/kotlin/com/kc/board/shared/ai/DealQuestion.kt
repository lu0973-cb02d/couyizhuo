package com.kc.board.shared.ai

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.blackjack.*
import com.kc.board.shared.deal.holdem.*
import com.kc.board.shared.deal.zhajinhua.*
import com.kc.board.shared.table.TableGame
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Card-table questions (德州扑克, 炸金花, 21点), built from the encoded view of the seat the model plays — exactly
 * what a human in that seat would see, never the hidden cards. Bet sizes are offered as a few sensible amounts.
 * With [AiAssist.TACTICS] the hand's strength and the price of a call are spelled out; with [AiAssist.ENGINE]
 * the built-in computer's choice is marked.
 */
object DealQuestion {
    /** Games an AI model may play. */
    val games = setOf(TableGame.HOLDEM, TableGame.ZHAJINHUA, TableGame.BLACKJACK)

    fun build(game: TableGame, encodedView: String, assist: AiAssist, random: Random = Random.Default): AiQuestion? = when (game) {
        TableGame.HOLDEM -> HoldemViewCodec.decode(encodedView)?.let { holdem(it, assist, random) }
        TableGame.ZHAJINHUA -> ZhajinhuaViewCodec.decode(encodedView)?.let { zhajinhua(it, assist, random) }
        TableGame.BLACKJACK -> BlackjackViewCodec.decode(encodedView)?.let { blackjack(it, assist, random) }
        else -> null
    }

    private fun cards(list: List<Card?>): String = list.joinToString(" ") { c ->
        if (c == null) "（暗牌）" else if (c.isJoker) c.label else c.label + c.suit!!.symbol
    }

    private fun pct(v: Double) = "${(v * 100).roundToInt()}%"

    private fun mark(options: List<AiOption>, engineMove: String?): List<AiOption> =
        if (engineMove == null) options else options.map { if (it.move == engineMove) it.copy(label = it.label + "【内置电脑建议】") else it }

    // ------------------------------------------------------------------ 德州扑克

    private fun holdem(v: HoldemView, assist: AiAssist, random: Random): AiQuestion? {
        if (v.actions.isEmpty()) return null
        val me = v.seats.first { it.seat == v.viewer }
        val pot = v.pots.sumOf { it.amount }
        val currentBet = me.streetBet + v.toCall
        val options = ArrayList<AiOption>()
        for (a in v.actions) when (a) {
            HoldemMove.Fold -> options += AiOption("f", "弃牌")
            HoldemMove.Check -> options += AiOption("k", "过牌")
            HoldemMove.Call -> options += AiOption("c", "跟注 ${v.toCall}")
            HoldemMove.AllIn -> options += AiOption("a", "全下（再投入 ${me.stack}）")
            HoldemMove.Next -> options += AiOption("n", "准备下一手")
            is HoldemMove.Raise -> {
                val after = pot + v.toCall
                val sizes = linkedSetOf(v.minRaiseTo)
                for (f in listOf(0.5, 1.0, 2.0)) sizes += (currentBet + after * f).roundToInt().coerceIn(v.minRaiseTo, v.maxRaiseTo)
                val verb = if (v.toCall == 0 && currentBet == 0) "下注" else "加注到"
                for (to in sizes.sorted()) {
                    if (to >= me.streetBet + me.stack && HoldemMove.AllIn in v.actions) continue
                    val add = to - me.streetBet
                    val share = if (after > 0) "，约 ${pct((to - currentBet).toDouble() / after)} 底池" else ""
                    options += AiOption("r$to", "$verb $to（本次投入 $add$share）")
                }
            }
        }
        if (options.isEmpty()) return null
        val engineMove = if (assist == AiAssist.ENGINE) HoldemComputer.decide(v, 2, random)?.let { nearest(it, options) } else null
        val system = "你是德州扑克牌手，在「弈叙」的牌桌上和真人用虚拟筹码对局。像一个有经验、风格稳健但会适时施压的玩家那样决策。" +
            answerFormat(options.size)
        val user = buildString {
            appendLine("规则：" + v.rules.summary().joinToString("；") + "。当前盲注 ${v.smallBlind}/${v.bigBlind}。")
            appendLine("第 ${v.hand} 手，${v.street.title}。你是 ${v.viewer + 1} 号位" +
                when (v.viewer) { v.dealer -> "（庄位）"; v.smallBlindSeat -> "（小盲）"; v.bigBlindSeat -> "（大盲）"; else -> "" } + "。")
            appendLine("你的手牌：" + cards(me.cards.orEmpty()) + "；公共牌：" + (if (v.board.isEmpty()) "无" else cards(v.board)))
            appendLine("底池 $pot；你需跟注 ${v.toCall}；你的筹码 ${me.stack}。")
            appendLine("各座位：")
            for (s in v.seats.filter { it.inHand || it.stack > 0 }) {
                val state = when { !s.inHand -> "未参与"; s.folded -> "已弃牌"; s.allIn -> "已全下"; else -> "在局" }
                appendLine("  ${s.seat + 1} 号位${if (s.seat == v.viewer) "（你）" else ""}：筹码 ${s.stack}，本轮已下 ${s.streetBet}，$state" +
                    (s.lastAction?.let { "，上一动作：$it" } ?: ""))
            }
            if (v.log.isNotEmpty()) appendLine("最近动态：" + v.log.takeLast(8).joinToString("；"))
            if (assist != AiAssist.NONE) {
                val hole = me.cards
                if (hole != null && hole.size == 2) {
                    if (v.board.isEmpty()) {
                        val chen = HoldemComputer.chenScore(hole[0], hole[1])
                        appendLine("提示：起手牌评分（Chen 法）$chen，" + when {
                            chen >= 10 -> "很强"; chen >= 7 -> "较强"; chen >= 5 -> "一般"; else -> "偏弱"
                        } + "。")
                    } else {
                        val st = HoldemComputer.strength(hole, v.board)
                        appendLine("提示：当前牌型 ${me.handName ?: "—"}，对一名随机对手的大致胜率约 ${pct(st.equity)}" +
                            if (st.drawing) "（主要靠听牌）。" else "。")
                    }
                }
                val opponents = v.seats.count { it.seat != v.viewer && it.inHand && !it.folded }
                appendLine("提示：还有 $opponents 名对手在局" +
                    if (v.toCall > 0) "；跟注需要的最低胜率约 ${pct(v.toCall.toDouble() / (pot + v.toCall))}（底池赔率）。" else "。")
            }
            appendLine()
            appendLine("可选动作：")
            append(numbered(mark(options, engineMove)))
        }
        return AiQuestion(system, user, mark(options, engineMove))
    }

    /** The offered option closest to a built-in decision (raise sizes differ). */
    private fun nearest(move: HoldemMove, options: List<AiOption>): String? {
        val code = move.encode()
        if (options.any { it.move == code }) return code
        if (move !is HoldemMove.Raise) return null
        return options.filter { it.move.startsWith("r") }.minByOrNull { kotlin.math.abs(it.move.substring(1).toInt() - move.to) }?.move
    }

    // ------------------------------------------------------------------ 炸金花

    private fun zhajinhua(v: ZhajinhuaView, assist: AiAssist, random: Random): AiQuestion? {
        if (v.actions.isEmpty()) return null
        val me = v.seats.first { it.seat == v.viewer }
        val factor = if (me.seen) 2 else 1
        val options = v.actions.map { a ->
            when (a) {
                ZhajinhuaMove.Look -> AiOption("k", "看牌（看完还轮到你，之后每次下注要付双倍）")
                ZhajinhuaMove.Call -> AiOption("c", "跟注（付 ${v.callCost}）")
                is ZhajinhuaMove.Raise -> AiOption(a.encode(), "加注：单注提到 ${a.unit}（付 ${a.unit * factor}）")
                ZhajinhuaMove.Fold -> AiOption("f", "弃牌")
                is ZhajinhuaMove.Compare -> {
                    val t = v.seats.first { it.seat == a.target }
                    AiOption(a.encode(), "和 ${a.target + 1} 号位比牌（对方${if (t.seen) "已看牌" else "未看牌（闷牌）"}，已投入 ${t.stake}；输了就出局）")
                }
                ZhajinhuaMove.Next -> AiOption("n", "准备下一手")
            }
        }
        val engineMove = if (assist == AiAssist.ENGINE) ZhajinhuaComputer.decide(v, 2, random)?.encode() else null
        val r = v.rules
        val system = "你是炸金花（三张牌）玩家，在「弈叙」的牌桌上和真人用虚拟筹码对局。牌型从大到小：豹子、同花顺、金花（同花）、顺子、对子、单张。" +
            (if (r.beats235) "不同花色的 235 可以吃豹子。" else "") + r.a23.title + "。没看牌（闷牌）时下注只付一份，看牌后付双倍。" +
            "可以诈唬，但要量力而行。" + answerFormat(options.size)
        val user = buildString {
            appendLine("规则：底注 ${r.ante}，单注封顶 ${r.maxUnit}" +
                (if (r.blindRounds > 0) "，前 ${r.blindRounds} 轮必须闷牌" else "") +
                "，第 ${r.compareFromRound} 轮起可比牌，第 ${r.maxRounds} 轮强制开牌。")
            appendLine("第 ${v.hand} 手，第 ${v.round} 轮。当前单注 ${v.unit}，底池 ${v.pot}。你是 ${v.viewer + 1} 号位，余额 ${me.balance}，本手已投入 ${me.stake}。")
            appendLine(if (me.seen && me.cards != null) "你的牌：${cards(me.cards)}（${me.handName ?: ""}）" else "你还没看牌。")
            appendLine("各座位：")
            for (s in v.seats.filter { it.inHand }) {
                val state = when { s.folded -> "已弃牌"; s.lost -> "比牌已输"; else -> if (s.seen) "已看牌" else "闷牌中" }
                appendLine("  ${s.seat + 1} 号位${if (s.seat == v.viewer) "（你）" else ""}：余额 ${s.balance}，已投入 ${s.stake}，$state")
            }
            if (v.log.isNotEmpty()) appendLine("最近动态：" + v.log.takeLast(8).joinToString("；"))
            if (assist != AiAssist.NONE) {
                if (me.seen && me.cards != null) {
                    val s = ZhajinhuaComputer.strength(me.cards, r)
                    appendLine("提示：你的牌力约胜过 ${pct(s)} 的随机三张牌。")
                }
                val left = v.seats.count { it.inHand && !it.folded && !it.lost }
                appendLine("提示：还有 $left 人在局（含你）。")
            }
            appendLine()
            appendLine("可选动作：")
            append(numbered(mark(options, engineMove)))
        }
        return AiQuestion(system, user, mark(options, engineMove))
    }

    // ------------------------------------------------------------------ 21点

    /** Best total of a hand and whether an ace still counts 11. */
    internal fun total(cards: List<Card>): Pair<Int, Boolean> {
        var sum = 0; var aces = 0
        for (c in cards) when {
            c.rank == 14 -> { sum += 11; aces++ }
            c.rank >= 10 -> sum += 10
            else -> sum += c.rank
        }
        while (sum > 21 && aces > 0) { sum -= 10; aces-- }
        return sum to (aces > 0)
    }

    private fun blackjack(v: BlackjackView, assist: AiAssist, random: Random): AiQuestion? {
        if (v.actions.isEmpty()) return null
        val me = v.seats.first { it.seat == v.viewer }
        // The table offers only the minimum as its bet action (the screen adds chips); the model gets a few sizes.
        val cap = minOf(if (v.rules.maxBet > 0) v.rules.maxBet else Int.MAX_VALUE, me.balance)
        val options = v.actions.flatMap { a ->
            when (a) {
                is BlackjackMove.Bet -> listOf(1, 2, 5, 10, 25).map { it * a.amount }.filter { it <= cap }.ifEmpty { listOf(a.amount) }
                    .distinct().map { AiOption(BlackjackMove.Bet(it).encode(), "下注 $it") }
                BlackjackMove.Hit -> listOf(AiOption("h", "要牌"))
                BlackjackMove.Stand -> listOf(AiOption("s", "停牌"))
                BlackjackMove.Double -> listOf(AiOption("d", "加倍（下注翻倍，只再要一张）"))
                BlackjackMove.Split -> listOf(AiOption("p", "分牌"))
                BlackjackMove.Surrender -> listOf(AiOption("r", "投降（收回一半下注）"))
                is BlackjackMove.Insurance -> listOf(AiOption(a.encode(), if (a.take) "买保险" else "不买保险"))
                BlackjackMove.Next -> listOf(AiOption("n", "准备下一手"))
            }
        }
        val engineMove = if (assist == AiAssist.ENGINE) BlackjackComputer.decide(v, 2, random)?.let { m ->
            if (m is BlackjackMove.Bet) options.filter { it.move.startsWith("b") }.minByOrNull { kotlin.math.abs(it.move.substring(1).toInt() - m.amount) }?.move
            else m.encode()
        } else null
        val r = v.rules
        val system = "你是 21 点玩家，在「弈叙」的牌桌上用虚拟筹码和庄家对局。目标是长期赢筹码。" +
            (if (r.dealerHitsSoft17) "庄家软 17 要牌。" else "庄家 17 点及以上停牌。") + r.blackjackPay.title + "。" +
            answerFormat(options.size)
        val user = buildString {
            appendLine("规则：" + listOf("${r.decks} 副牌", "下注 ${r.minBet}–${if (r.maxBet == 0) "不限" else r.maxBet.toString()}", r.doubleRule.title,
                if (r.doubleAfterSplit) "分牌后可加倍" else "分牌后不可加倍", if (r.lateSurrender) "可投降" else "不可投降").joinToString("，") + "。")
            appendLine("第 ${v.hand} 手。你是 ${v.viewer + 1} 号位，余额 ${me.balance}。")
            if (v.dealer.isNotEmpty()) appendLine("庄家的牌：" + cards(v.dealer))
            me.hands.forEachIndexed { i, h ->
                val (t, soft) = total(h.cards)
                val active = v.activeSeat == v.viewer && v.activeHand == i
                appendLine("你的第 ${i + 1} 手${if (active) "（当前）" else ""}：${cards(h.cards)}，${if (soft) "软" else ""}$t 点，下注 ${h.bet}" +
                    if (h.doubled) "（已加倍）" else "")
            }
            if (assist != AiAssist.NONE) {
                val decks = (v.shoeRemaining / 52.0).coerceAtLeast(0.5)
                appendLine("提示：牌靴剩余约 ${(decks * 10).roundToInt() / 10.0} 副，Hi-Lo 真数约 ${((v.runningCount / decks) * 10).roundToInt() / 10.0}（越高越利于玩家）。")
            }
            appendLine()
            appendLine("可选动作：")
            append(numbered(mark(options, engineMove)))
        }
        return AiQuestion(system, user, mark(options, engineMove))
    }
}
