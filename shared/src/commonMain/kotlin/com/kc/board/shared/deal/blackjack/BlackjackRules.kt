package com.kc.board.shared.deal.blackjack

import com.kc.board.shared.deal.DealText

enum class DoubleRule(val title: String) { ANY_TWO("任意两张可加倍"), NINE_TO_ELEVEN("仅 9–11 点可加倍") }
enum class BlackjackPay(val title: String, val numerator: Int, val denominator: Int) {
    THREE_TO_TWO("黑杰克赔 3:2", 3, 2), SIX_TO_FIVE("黑杰克赔 6:5", 6, 5)
}

/**
 * Table rules chosen when the table (or room) is opened. All chip values are virtual table chips.
 * [maxBet] 0 means "no limit other than the balance". [actionSeconds] 0 means no action timer.
 */
data class BlackjackRules(
    val initialBalance: Int = 1000,
    val minBet: Int = 10,
    val maxBet: Int = 500,
    val decks: Int = 4,
    val dealerHitsSoft17: Boolean = false,
    val blackjackPay: BlackjackPay = BlackjackPay.THREE_TO_TWO,
    val doubleRule: DoubleRule = DoubleRule.ANY_TWO,
    val doubleAfterSplit: Boolean = true,
    /** Maximum hands one seat can hold after splitting (2 = split once). */
    val maxHands: Int = 4,
    val insurance: Boolean = true,
    val lateSurrender: Boolean = true,
    /** Reshuffle before a hand once this percentage of the shoe has been dealt. */
    val penetration: Int = 75,
    val actionSeconds: Int = 0,
) {
    init {
        require(initialBalance in 100..1_000_000)
        require(minBet in 1..initialBalance)
        require(maxBet == 0 || maxBet in minBet..1_000_000)
        require(decks in setOf(1, 2, 4, 6, 8))
        require(maxHands in 1..4)
        require(penetration in 50..85)
        require(actionSeconds in 0..120)
    }

    fun encode(): String = DealText.Writer().raw("BJ1").int(initialBalance).int(minBet).int(maxBet).int(decks)
        .bool(dealerHitsSoft17).int(blackjackPay.ordinal).int(doubleRule.ordinal).bool(doubleAfterSplit)
        .int(maxHands).bool(insurance).bool(lateSurrender).int(penetration).int(actionSeconds).toString()

    /** Short lines for the room card and the table header. */
    fun summary(): List<String> = listOf(
        "初始筹码 $initialBalance · 下注 $minBet–${if (maxBet == 0) "不限" else maxBet}",
        "${decks} 副牌 · 庄家软 17 ${if (dealerHitsSoft17) "要牌" else "停牌"} · ${blackjackPay.title}",
        buildString {
            append(doubleRule.title)
            append(if (doubleAfterSplit) "（分牌后可加倍）" else "（分牌后不可加倍）")
            append(" · 最多分到 $maxHands 手")
        },
        listOfNotNull(if (insurance) "可买保险" else "无保险", if (lateSurrender) "可投降" else "不可投降",
            if (actionSeconds > 0) "行动限时 ${actionSeconds} 秒" else null).joinToString(" · "),
    )

    companion object {
        fun decode(text: String): BlackjackRules? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "BJ1")
            BlackjackRules(
                initialBalance = r.int(), minBet = r.int(), maxBet = r.int(), decks = r.int(),
                dealerHitsSoft17 = r.bool(), blackjackPay = BlackjackPay.entries[r.int()],
                doubleRule = DoubleRule.entries[r.int()], doubleAfterSplit = r.bool(), maxHands = r.int(),
                insurance = r.bool(), lateSurrender = r.bool(), penetration = r.int(), actionSeconds = r.int(),
            ).also { r.end() }
        }.getOrNull()
    }
}
