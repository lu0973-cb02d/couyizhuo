package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.FoldReveal

/**
 * 炸金花 contract shared by the engine, the computer players and the Android table.
 * Declarations here are the interface between them: members may be added, but not renamed or removed.
 */

/** Where A-2-3 ranks among straights. */
enum class A23Rule(val title: String) { LOWEST("A23 为最小顺子"), SECOND("A23 仅次于 QKA") }

/**
 * Table rules chosen when the table (or room) is opened. All chip values are virtual table chips.
 *
 * The betting unit ("当前注") starts at [ante]. A blind player calls with one unit, a player who has looked
 * calls with two. Raising lifts the unit, up to `ante * capMultiple`.
 */
data class ZhajinhuaRules(
    val initialBalance: Int = 1000,
    /** 底注: paid by every seat at the start of a hand; also the starting unit. */
    val ante: Int = 10,
    /** 单注封顶: the unit may rise to at most ante × this. */
    val capMultiple: Int = 10,
    /** 前 N 轮必闷: players may not look at their cards during the first N betting rounds (0 = may look any time). */
    val blindRounds: Int = 0,
    /** 第 N 轮起可比牌 (1 = from the first round). */
    val compareFromRound: Int = 2,
    /** After this many rounds the remaining players are compared automatically (强制开牌). */
    val maxRounds: Int = 15,
    val a23: A23Rule = A23Rule.LOWEST,
    /** 235 吃豹子: an off-suit 2-3-5 beats three of a kind (and loses to everything else). */
    val beats235: Boolean = true,
    val actionSeconds: Int = 0,
    /** Whether folded hands are shown to the table. */
    val foldReveal: FoldReveal = FoldReveal.NEVER,
) {
    init {
        require(initialBalance in 100..1_000_000)
        require(ante in 1..initialBalance / 10)
        require(capMultiple in 2..100)
        require(blindRounds in 0..5)
        require(compareFromRound in 1..5)
        require(maxRounds in 3..50 && maxRounds >= compareFromRound && maxRounds > blindRounds)
        require(actionSeconds in 0..120)
    }

    val maxUnit: Int get() = ante * capMultiple

    /** Units a raise may choose, ascending, all above [current]. */
    fun raiseSteps(current: Int): List<Int> =
        listOf(2, 3, 5, 10, 20, 50, 100).map { ante * it }.filter { it in (current + 1)..maxUnit }
            .ifEmpty { if (current < maxUnit) listOf(maxUnit) else emptyList() }

    fun encode(): String = DealText.Writer().raw("ZJ1").int(initialBalance).int(ante).int(capMultiple).int(blindRounds)
        .int(compareFromRound).int(maxRounds).int(a23.ordinal).bool(beats235).int(actionSeconds)
        // Appended only when set, so the default rules still read on 1.3.0.
        .apply { if (foldReveal != FoldReveal.NEVER) int(foldReveal.ordinal) }.toString()

    fun summary(): List<String> = listOf(
        "初始筹码 $initialBalance · 底注 $ante · 单注封顶 $maxUnit",
        "看牌后跟注翻倍 · ${if (blindRounds > 0) "前 $blindRounds 轮必闷 · " else ""}第 $compareFromRound 轮起可比牌",
        "最多 $maxRounds 轮后强制开牌 · ${a23.title}${if (beats235) " · 235 吃豹子" else ""}",
        (if (actionSeconds > 0) "行动限时 $actionSeconds 秒" else "不限时") + " · " + foldReveal.title,
    )

    companion object {
        fun decode(text: String): ZhajinhuaRules? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "ZJ1")
            ZhajinhuaRules(r.int(), r.int(), r.int(), r.int(), r.int(), r.int(), A23Rule.entries[r.int()], r.bool(), r.int(),
                if (r.more()) FoldReveal.entries[r.int(1 until FoldReveal.entries.size)] else FoldReveal.NEVER)
                .also { r.end() }
        }.getOrNull()
    }
}

/** Hand categories, weakest first. */
enum class ZhajinhuaCategory(val title: String) {
    HIGH("散牌"), PAIR("对子"), STRAIGHT("顺子"), FLUSH("金花"), STRAIGHT_FLUSH("顺金"), TRIPS("豹子")
}

enum class ZhajinhuaPhase {
    /** Betting rounds of the current hand. */
    BETTING,
    /** The hand is over; the result is shown until every seated player is ready for the next one. */
    SETTLED,
}

data class ZhajinhuaSeatView(
    val seat: Int,
    val balance: Int,
    /** Dealt into the current (or just-finished) hand. False for seats sitting out. */
    val inHand: Boolean,
    val folded: Boolean,
    /** Lost a comparison (比牌输) this hand. */
    val lost: Boolean,
    /** Has looked at their cards (看牌). Public information. */
    val seen: Boolean,
    /** Chips this seat has put into the pot this hand (ante included). */
    val stake: Int,
    /** Cards the viewer may see: their own after looking, a comparison opponent's, or everyone's at showdown. */
    val cards: List<Card>?,
    /** Category name when [cards] are visible, e.g. "金花". */
    val handName: String?,
    /** Balance below the ante: sits out until topped up. */
    val broke: Boolean,
    /** During [ZhajinhuaPhase.SETTLED]: has pressed "next hand". */
    val ready: Boolean,
)

/**
 * What one viewer may know. [actions] are the moves legal for the viewer right now.
 * [callCost] / raise costs already account for the viewer's seen status (seen players pay double).
 */
data class ZhajinhuaView(
    val rules: ZhajinhuaRules,
    val viewer: Int,
    val revision: Int,
    val hand: Int,
    val phase: ZhajinhuaPhase,
    /** Seat that started this hand (the first to act sits after it). */
    val dealer: Int,
    val seats: List<ZhajinhuaSeatView>,
    /** Seat to act during betting, else -1. */
    val active: Int,
    /** Betting round, 1-based. */
    val round: Int,
    /** Current blind unit (当前注). */
    val unit: Int,
    val pot: Int,
    /** Chips the viewer would pay to call now (0 if not their turn). */
    val callCost: Int,
    val actions: List<ZhajinhuaMove>,
    /** Recent public events, oldest first, at most 12 lines (e.g. "电脑 甲 加注到 40", "小明 与 电脑 乙 比牌，电脑 乙 输"). */
    val log: List<String>,
    /** Winner of the finished hand during SETTLED, else -1. */
    val winner: Int,
    /** Net chips per seat for the finished hand during SETTLED, else empty. */
    val lastResults: List<Int>,
)

/**
 * Moves on the wire: Look "k", Call "c", Raise "r<unit>", Fold "f", Compare "p<seat>", Next hand "n".
 * Look does not end the turn. A seat that cannot afford a call may only fold or compare with what it has left.
 */
sealed interface ZhajinhuaMove {
    data object Look : ZhajinhuaMove
    data object Call : ZhajinhuaMove
    data class Raise(val unit: Int) : ZhajinhuaMove
    data object Fold : ZhajinhuaMove
    data class Compare(val target: Int) : ZhajinhuaMove
    data object Next : ZhajinhuaMove

    fun encode(): String = when (this) {
        Look -> "k"; Call -> "c"; Fold -> "f"; Next -> "n"
        is Raise -> "r$unit"
        is Compare -> "p$target"
    }

    companion object {
        fun decode(text: String): ZhajinhuaMove? = when {
            text == "k" -> Look; text == "c" -> Call; text == "f" -> Fold; text == "n" -> Next
            text.length in 2..8 && text[0] == 'r' && text.substring(1).all { it in '0'..'9' } && text[1] != '0' -> Raise(text.substring(1).toInt())
            text.length == 2 && text[0] == 'p' && text[1] in '0'..'8' -> Compare(text[1] - '0')
            else -> null
        }
    }
}
