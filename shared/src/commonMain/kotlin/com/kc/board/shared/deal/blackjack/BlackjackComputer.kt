package com.kc.board.shared.deal.blackjack

import kotlin.random.Random

/**
 * Computer blackjack decisions. Works only from a [BlackjackView] (what the seat itself could see),
 * never from the table's hidden state.
 *
 * Level 0: minimum bet, naive hit/stand. Level 1: basic strategy (multi-deck, dealer stands on soft
 * 17), no insurance, small random bets. Level 2: level 1 play with Hi-Lo bet spread and insurance,
 * using the public running count carried by the view.
 */
internal object BlackjackComputer {

    fun decide(view: BlackjackView, level: Int, random: Random): BlackjackMove? {
        val actions = view.actions
        if (actions.isEmpty() || view.viewer !in view.seats.indices) return null
        return when {
            BlackjackMove.Next in actions -> BlackjackMove.Next
            actions.any { it is BlackjackMove.Bet } -> bet(view, level, random)
            actions.any { it is BlackjackMove.Insurance } -> insurance(view, level)
            else -> play(view, level, random)
        }
    }

    /** Hi-Lo true count: the public running count divided by the decks left in the shoe (at least 0.5). */
    fun trueCount(view: BlackjackView): Double =
        view.runningCount / maxOf(0.5, view.shoeRemaining / 52.0)

    private fun bet(view: BlackjackView, level: Int, random: Random): BlackjackMove {
        val rules = view.rules
        val min = rules.minBet
        if (level <= 0) return BlackjackMove.Bet(min)
        val balance = view.seats[view.viewer].balance
        val cap = minOf(if (rules.maxBet == 0) Int.MAX_VALUE else rules.maxBet, balance)
        var amount = min * random.nextInt(1, 4)
        amount = minOf(amount, maxOf(min, balance / 10))
        if (level >= 2 && trueCount(view) >= 2.0) amount *= 2
        return BlackjackMove.Bet(amount.coerceIn(min, maxOf(min, cap)))
    }

    private fun insurance(view: BlackjackView, level: Int): BlackjackMove {
        val take = BlackjackMove.Insurance(true)
        return if (level >= 2 && trueCount(view) >= 3.0 && take in view.actions) take
        else BlackjackMove.Insurance(false)
    }

    private fun play(view: BlackjackView, level: Int, random: Random): BlackjackMove {
        val hand = view.seats[view.viewer].hands[view.activeHand]
        val v = BlackjackMath.value(hand.cards)
        val move = if (level <= 0) {
            when {
                v.total < 12 -> BlackjackMove.Hit
                v.total >= 17 -> BlackjackMove.Stand
                else -> if (random.nextBoolean()) BlackjackMove.Hit else BlackjackMove.Stand
            }
        } else basic(view, hand)
        return when {
            move in view.actions -> move
            BlackjackMove.Hit in view.actions -> BlackjackMove.Hit
            else -> BlackjackMove.Stand
        }
    }

    private fun splitPair(point: Int, up: Int, das: Boolean): Boolean = when (point) {
        11, 8 -> true
        9 -> up in 2..6 || up in 8..9
        7 -> up in 2..7
        6 -> up in (if (das) 2..6 else 3..6)
        4 -> das && up in 5..6
        3, 2 -> up in (if (das) 2..7 else 4..7)
        else -> false
    }

    private fun basic(view: BlackjackView, hand: BlackjackHandView): BlackjackMove {
        val actions = view.actions
        val up = BlackjackMath.point(requireNotNull(view.dealer[0]))
        val v = BlackjackMath.value(hand.cards)
        fun dbl(fallback: BlackjackMove) = if (BlackjackMove.Double in actions) BlackjackMove.Double else fallback

        if (BlackjackMove.Split in actions &&
            splitPair(BlackjackMath.point(hand.cards[0]), up, view.rules.doubleAfterSplit)
        ) return BlackjackMove.Split

        if (BlackjackMove.Surrender in actions && !v.soft) {
            if ((v.total == 16 && up >= 9) || (v.total == 15 && up == 10)) return BlackjackMove.Surrender
        }

        if (v.soft) {
            return when {
                v.total <= 12 -> BlackjackMove.Hit
                v.total <= 14 -> if (up in 5..6) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
                v.total <= 16 -> if (up in 4..6) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
                v.total == 17 -> if (up in 3..6) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
                v.total == 18 -> when (up) {
                    in 3..6 -> dbl(BlackjackMove.Stand)
                    2, 7, 8 -> BlackjackMove.Stand
                    else -> BlackjackMove.Hit
                }
                else -> BlackjackMove.Stand
            }
        }
        return when (v.total) {
            in 0..8 -> BlackjackMove.Hit
            9 -> if (up in 3..6) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
            10 -> if (up in 2..9) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
            11 -> if (up in 2..10) dbl(BlackjackMove.Hit) else BlackjackMove.Hit
            12 -> if (up in 4..6) BlackjackMove.Stand else BlackjackMove.Hit
            in 13..16 -> if (up in 2..6) BlackjackMove.Stand else BlackjackMove.Hit
            else -> BlackjackMove.Stand
        }
    }
}
