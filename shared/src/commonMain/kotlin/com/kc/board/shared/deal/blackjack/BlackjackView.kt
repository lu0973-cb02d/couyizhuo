package com.kc.board.shared.deal.blackjack

import com.kc.board.shared.deal.Card

enum class BlackjackPhase { BETTING, INSURANCE, PLAYING, DEALER, SETTLED }

/** Outcome of one player hand once the round is settled. */
enum class HandOutcome(val title: String) {
    BLACKJACK("黑杰克"), WIN("赢"), PUSH("平"), LOSE("输"), BUST("爆牌"), SURRENDER("投降"), DEALER_BLACKJACK("庄家黑杰克")
}

data class BlackjackHandView(
    val cards: List<Card>,
    val bet: Int,
    val doubled: Boolean,
    val fromSplit: Boolean,
    val finished: Boolean,
    val surrendered: Boolean,
    /** Set once the round is settled. */
    val outcome: HandOutcome?,
    /** Net chips won (positive) or lost (negative) by this hand once settled, else 0. */
    val net: Int,
)

data class BlackjackSeatView(
    val seat: Int,
    val balance: Int,
    /** Bet placed during [BlackjackPhase.BETTING]; null while still deciding. 0 = sitting this hand out. */
    val pendingBet: Int?,
    val hands: List<BlackjackHandView>,
    /** Insurance stake for this round (0 if none or not offered); null while still deciding. */
    val insurance: Int?,
    /** True when the balance is below the minimum bet: the seat sits out until topped up. */
    val broke: Boolean,
    /** Settled phase only: this seat has pressed "next hand". Seats that sit out (broke) are never waited for. */
    val ready: Boolean = false,
)

/**
 * What one viewer may know. The dealer's hole card is null until revealed; the shoe is a count only.
 * [actions] lists the moves legal for the viewer right now (empty for spectators and waiting seats).
 */
data class BlackjackView(
    val rules: BlackjackRules,
    val viewer: Int,
    val revision: Int,
    val hand: Int,
    val phase: BlackjackPhase,
    /** Dealer cards in deal order; index 1 (the hole card) is null while hidden. */
    val dealer: List<Card?>,
    val seats: List<BlackjackSeatView>,
    /** Seat and hand index currently acting during [BlackjackPhase.PLAYING], else -1. */
    val activeSeat: Int,
    val activeHand: Int,
    val shoeRemaining: Int,
    val shoeTotal: Int,
    /** True when the shoe was reshuffled before this hand. */
    val reshuffled: Boolean,
    val actions: List<BlackjackMove>,
    /** Net result of each seat in the hand that was just settled (same order as [seats]), else empty. */
    val lastResults: List<Int>,
    /** Kept only for the wire format: the table now waits in [BlackjackPhase.SETTLED], so this is always false. */
    val showingLast: Boolean = false,
    /** Public Hi-Lo running count of every face-up card since the last shuffle (hole card counts once revealed). */
    val runningCount: Int = 0,
)

/**
 * Moves, encoded as short strings on the wire:
 * Bet "b<amount>", Hit "h", Stand "s", Double "d", Split "p", Surrender "r", Insurance "i1"/"i0",
 * Next hand "n" (once the hand is settled; the table clears when every seat that can play on has sent it).
 * [Bet] with amount 0 is not allowed; a seat that cannot afford the minimum is skipped automatically.
 */
sealed interface BlackjackMove {
    data class Bet(val amount: Int) : BlackjackMove
    data object Hit : BlackjackMove
    data object Stand : BlackjackMove
    data object Double : BlackjackMove
    data object Split : BlackjackMove
    data object Surrender : BlackjackMove
    data class Insurance(val take: Boolean) : BlackjackMove
    data object Next : BlackjackMove

    fun encode(): String = when (this) {
        is Bet -> "b$amount"
        Hit -> "h"; Stand -> "s"; Double -> "d"; Split -> "p"; Surrender -> "r"
        is Insurance -> if (take) "i1" else "i0"
        Next -> "n"
    }

    companion object {
        fun decode(text: String): BlackjackMove? = when {
            text == "h" -> Hit; text == "s" -> Stand; text == "d" -> Double; text == "p" -> Split; text == "r" -> Surrender
            text == "n" -> Next; text == "i1" -> Insurance(true); text == "i0" -> Insurance(false)
            text.length in 2..8 && text[0] == 'b' && text.substring(1).all { it in '0'..'9' } && text[1] != '0' ->
                Bet(text.substring(1).toInt())
            else -> null
        }
    }
}
