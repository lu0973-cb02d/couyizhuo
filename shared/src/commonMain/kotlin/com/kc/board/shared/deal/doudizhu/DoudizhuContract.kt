package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText

/**
 * 斗地主 contract shared by the engine, the computer players and the Android table.
 * Declarations here are the interface between them: members may be added, but not renamed or removed.
 *
 * Points, not chips: every seat starts at 0 and a hand moves `base × multiple` between the landlord and each
 * farmer (zero-sum). [com.kc.board.shared.deal.DealSession.balance] is the running point total.
 */

/** Order used by 斗地主: 3 lowest … K, A, 2, small joker, big joker. */
fun Card.ddzRank(): Int = when (rank) { 2 -> 15; Card.SMALL_JOKER -> 16; Card.BIG_JOKER -> 17; else -> rank }

enum class BidMode(val title: String) {
    /** 叫分: each seat in turn bids 1, 2 or 3 (higher than the current bid) or passes; 3 ends bidding at once. */
    SCORE("叫分 1–3 分"),
    /** 叫地主/抢地主: the first to call may be out-grabbed; every grab doubles the multiple. */
    GRAB("叫地主 · 抢地主"),
}

data class DoudizhuRules(
    /** 底分. */
    val base: Int = 1,
    val bidMode: BidMode = BidMode.SCORE,
    /** 封顶倍数 for one hand; 0 = no cap. */
    val capMultiple: Int = 0,
    /** 春天 / 反春 double the multiple. */
    val spring: Boolean = true,
    /** Show the number of cards left in each seat's hand (otherwise only "报单/报双" under 3 cards). */
    val showCounts: Boolean = true,
    /** 记牌器: show remaining unseen cards per rank to the viewer. */
    val cardCounter: Boolean = true,
    val actionSeconds: Int = 0,
) {
    init {
        require(base in setOf(1, 2, 5, 10))
        require(capMultiple == 0 || capMultiple in setOf(8, 16, 32, 64, 128))
        require(actionSeconds in 0..120)
    }

    fun encode(): String = DealText.Writer().raw("DZ1").int(base).int(bidMode.ordinal).int(capMultiple).bool(spring)
        .bool(showCounts).bool(cardCounter).int(actionSeconds).toString()

    fun summary(): List<String> = listOf(
        "底分 $base · ${bidMode.title} · ${if (capMultiple == 0) "不封顶" else "封顶 $capMultiple 倍"}",
        listOfNotNull("炸弹、王炸翻倍", "春天/反春翻倍".takeIf { spring }).joinToString(" · "),
        listOfNotNull(if (showCounts) "显示余牌数" else "仅报单报双", "记牌器".takeIf { cardCounter },
            if (actionSeconds > 0) "行动限时 $actionSeconds 秒" else null).joinToString(" · "),
    )

    companion object {
        fun decode(text: String): DoudizhuRules? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "DZ1")
            DoudizhuRules(r.int(), BidMode.entries[r.int()], r.int(), r.bool(), r.bool(), r.bool(), r.int()).also { r.end() }
        }.getOrNull()
    }
}

enum class DoudizhuPlayType(val title: String) {
    SINGLE("单张"), PAIR("对子"), TRIPLE("三张"), TRIPLE_SINGLE("三带一"), TRIPLE_PAIR("三带二"),
    STRAIGHT("顺子"), PAIR_STRAIGHT("连对"), PLANE("飞机"), PLANE_SINGLES("飞机带单"), PLANE_PAIRS("飞机带对"),
    FOUR_TWO_SINGLES("四带二"), FOUR_TWO_PAIRS("四带两对"), BOMB("炸弹"), ROCKET("王炸"),
}

/**
 * A classified play. [rank] is the ddzRank of the deciding group (the highest card of a straight, the triple of
 * a triple-with-wings, the four of a four-with-two). [length] is the number of consecutive groups in chains
 * (straight cards, pairs, triples) and 1 otherwise.
 */
data class DoudizhuPlay(val type: DoudizhuPlayType, val rank: Int, val length: Int, val cards: List<Card>)

enum class DoudizhuPhase {
    BIDDING,
    PLAYING,
    /** The hand is over; all hands are shown until every seat is ready for the next one. */
    SETTLED,
}

data class DoudizhuSeatView(
    val seat: Int,
    /** Running point total for the sitting. */
    val score: Int,
    /** Cards left in hand (shown only when rules.showCounts, or when 1–2 are left; otherwise -1). */
    val cardCount: Int,
    val landlord: Boolean,
    /**
     * Bidding: null = not acted yet, 0 = pass, 1..3 = score bid (SCORE mode), or for GRAB mode 1 = called / grabbed,
     * 0 = declined.
     */
    val bid: Int?,
    /** This seat's play in the current trick: null = not acted yet in this trick, empty = passed. */
    val lastPlay: List<Card>?,
    /** Cards revealed at the end of the hand (remaining hand), else null. */
    val revealed: List<Card>?,
    val ready: Boolean,
)

data class DoudizhuView(
    val rules: DoudizhuRules,
    val viewer: Int,
    val revision: Int,
    val hand: Int,
    val phase: DoudizhuPhase,
    val seats: List<DoudizhuSeatView>,
    /** The viewer's own cards, sorted by ddzRank descending (empty for spectators). */
    val myCards: List<Card>,
    /** The three 底牌: shown face up to everyone once the landlord is known, else empty. */
    val kitty: List<Card>,
    /** Landlord seat, -1 while bidding. */
    val landlord: Int,
    /** Seat to act, -1 when none (e.g. SETTLED). */
    val active: Int,
    /** Current bid (SCORE mode: 0..3) or number of grabs (GRAB mode). */
    val bid: Int,
    /** Current total multiple (bid × 2^bombs × spring …). */
    val multiple: Int,
    val bombs: Int,
    /** The play the active seat must beat, or null when they lead a new trick. */
    val lead: DoudizhuPlay?,
    /** Seat that made [lead], else -1. */
    val leadSeat: Int,
    /** 记牌器: count of cards not yet seen by the viewer, per ddzRank 3..17 (index 0 = rank 3); empty if disabled. */
    val unseen: List<Int>,
    /** Simple legal moves for the viewer (bids, pass, next). Playing cards uses [DoudizhuMove.Play] with any legal selection. */
    val actions: List<DoudizhuMove>,
    /** True if the viewer is to act in PLAYING and may pass (someone else leads the trick). */
    val canPass: Boolean,
    val log: List<String>,
    /** During SETTLED: true if the landlord won; spring/anti-spring flag; net points per seat. */
    val landlordWon: Boolean,
    val spring: Boolean,
    val lastResults: List<Int>,
)

/**
 * Moves on the wire: Bid "b0".."b3" (SCORE mode; also GRAB mode where b1 = call/grab, b0 = decline),
 * Play "p<cards>" (e.g. "p3S3H3D9C"), Pass "x", Next hand "n".
 */
sealed interface DoudizhuMove {
    data class Bid(val value: Int) : DoudizhuMove
    data class Play(val cards: List<Card>) : DoudizhuMove
    data object Pass : DoudizhuMove
    data object Next : DoudizhuMove

    fun encode(): String = when (this) {
        is Bid -> "b$value"
        is Play -> "p" + Card.encodeAll(cards)
        Pass -> "x"; Next -> "n"
    }

    companion object {
        fun decode(text: String): DoudizhuMove? = when {
            text == "x" -> Pass; text == "n" -> Next
            text.length == 2 && text[0] == 'b' && text[1] in '0'..'3' -> Bid(text[1] - '0')
            text.length in 3..41 && text[0] == 'p' -> Card.decodeAll(text.substring(1))?.takeIf { it.isNotEmpty() }?.let(::Play)
            else -> null
        }
    }
}
