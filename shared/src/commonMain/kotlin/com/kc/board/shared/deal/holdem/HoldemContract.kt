package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.deal.FoldReveal

/**
 * 德州扑克 (no-limit / pot-limit / fixed-limit Texas Hold'em) contract shared by the engine, computer players and
 * the Android table. Declarations here are the interface: members may be added, but not renamed or removed.
 * All chip values are virtual table chips.
 */

enum class BettingLimit(val title: String) {
    NO_LIMIT("无限注"), POT_LIMIT("底池限注"), FIXED_LIMIT("固定限注"),
}

data class HoldemRules(
    val initialBalance: Int = 1000,
    val smallBlind: Int = 5,
    val bigBlind: Int = 10,
    /** 前注 paid by every dealt-in seat before the blinds; 0 = none. */
    val ante: Int = 0,
    val limit: BettingLimit = BettingLimit.NO_LIMIT,
    /** 盲注递增: every this many hands the blinds (and ante) double; 0 = never. */
    val blindLevelHands: Int = 0,
    val actionSeconds: Int = 0,
    /** Whether folded hands are shown to the table. */
    val foldReveal: FoldReveal = FoldReveal.NEVER,
) {
    init {
        require(initialBalance in 100..1_000_000)
        require(smallBlind in 1..initialBalance / 20)
        require(bigBlind in smallBlind * 2..initialBalance / 10 && bigBlind == smallBlind * 2)
        require(ante in 0..bigBlind)
        require(blindLevelHands == 0 || blindLevelHands in 5..100)
        require(actionSeconds in 0..120)
    }

    fun encode(): String = DealText.Writer().raw("HE1").int(initialBalance).int(smallBlind).int(bigBlind).int(ante)
        .int(limit.ordinal).int(blindLevelHands).int(actionSeconds)
        // Appended only when set, so the default rules still read on 1.3.0.
        .apply { if (foldReveal != FoldReveal.NEVER) int(foldReveal.ordinal) }.toString()

    fun summary(): List<String> = listOf(
        "初始筹码 $initialBalance · 盲注 $smallBlind/$bigBlind" + if (ante > 0) " · 前注 $ante" else "",
        limit.title + if (blindLevelHands > 0) " · 每 $blindLevelHands 手盲注翻倍" else " · 盲注不变",
        (if (actionSeconds > 0) "行动限时 $actionSeconds 秒" else "不限时") + " · " + foldReveal.title,
    )

    companion object {
        fun decode(text: String): HoldemRules? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "HE1")
            HoldemRules(r.int(), r.int(), r.int(), r.int(), BettingLimit.entries[r.int()], r.int(), r.int(),
                if (r.more()) FoldReveal.entries[r.int(1 until FoldReveal.entries.size)] else FoldReveal.NEVER).also { r.end() }
        }.getOrNull()
    }
}

/** Five-card hand categories, weakest first. */
enum class HoldemCategory(val title: String) {
    HIGH_CARD("高牌"), PAIR("一对"), TWO_PAIR("两对"), TRIPS("三条"), STRAIGHT("顺子"), FLUSH("同花"),
    FULL_HOUSE("葫芦"), QUADS("四条"), STRAIGHT_FLUSH("同花顺"), ROYAL_FLUSH("皇家同花顺"),
}

enum class HoldemStreet(val title: String) {
    PREFLOP("翻牌前"), FLOP("翻牌"), TURN("转牌"), RIVER("河牌"),
    /** The hand is over; results (and shown hands) stay until every seated player is ready for the next one. */
    SETTLED("结算"),
}

data class HoldemSeatView(
    val seat: Int,
    /** Chips behind (not yet in the pot). */
    val stack: Int,
    /** Dealt into the current (or just-finished) hand. */
    val inHand: Boolean,
    val folded: Boolean,
    val allIn: Boolean,
    /** Chips put in during the current street. */
    val streetBet: Int,
    /** Chips put in during the whole hand. */
    val handBet: Int,
    /** Hole cards the viewer may see: their own, or anyone's shown at showdown. */
    val cards: List<Card>?,
    /** Best-hand name when [cards] are visible and the board allows (e.g. "两对"), else null. */
    val handName: String?,
    /** Short public description of this seat's last action this street, e.g. "加注到 40", "过牌"; null if none yet. */
    val lastAction: String?,
    /** Stack below the big blind and not in a hand: sits out until topped up. */
    val broke: Boolean,
    val ready: Boolean,
)

/** A main or side pot and the seats that can still win it. */
data class HoldemPot(val amount: Int, val eligible: List<Int>)

data class HoldemView(
    val rules: HoldemRules,
    val viewer: Int,
    val revision: Int,
    val hand: Int,
    val street: HoldemStreet,
    val dealer: Int,
    val smallBlindSeat: Int,
    val bigBlindSeat: Int,
    /** Current blinds (they may have risen with blind levels). */
    val smallBlind: Int,
    val bigBlind: Int,
    val board: List<Card>,
    val seats: List<HoldemSeatView>,
    /** Seat to act, -1 when none. */
    val active: Int,
    /** Pots including the chips of the street in progress, main pot first. */
    val pots: List<HoldemPot>,
    /** Chips the viewer needs to call (0 when they may check or it is not their turn). */
    val toCall: Int,
    /** For a bet/raise by the viewer: the smallest and largest legal street totals ("raise to"), 0 if none. */
    val minRaiseTo: Int,
    val maxRaiseTo: Int,
    val actions: List<HoldemMove>,
    /** Recent public events, oldest first, at most 12 lines, seats written as "2 号位". */
    val log: List<String>,
    /** During SETTLED: one line per pot, e.g. "主池 240：2 号位 同花 赢"; else empty. */
    val results: List<String>,
    /** During SETTLED: net chips per seat for the finished hand; else empty. */
    val lastResults: List<Int>,
)

/**
 * Moves on the wire: Fold "f", Check "k", Call "c", Raise/bet to a street total "r<total>", All-in "a", Next hand "n".
 * In [HoldemView.actions], [Raise] appears once with the minimum legal total; any total in
 * `minRaiseTo..maxRaiseTo` is accepted (fixed limit: exactly the one amount).
 */
sealed interface HoldemMove {
    data object Fold : HoldemMove
    data object Check : HoldemMove
    data object Call : HoldemMove
    data class Raise(val to: Int) : HoldemMove
    data object AllIn : HoldemMove
    data object Next : HoldemMove

    fun encode(): String = when (this) {
        Fold -> "f"; Check -> "k"; Call -> "c"; AllIn -> "a"; Next -> "n"
        is Raise -> "r$to"
    }

    companion object {
        fun decode(text: String): HoldemMove? = when {
            text == "f" -> Fold; text == "k" -> Check; text == "c" -> Call; text == "a" -> AllIn; text == "n" -> Next
            text.length in 2..9 && text[0] == 'r' && text.substring(1).all { it in '0'..'9' } && text[1] != '0' -> Raise(text.substring(1).toInt())
            else -> null
        }
    }
}
