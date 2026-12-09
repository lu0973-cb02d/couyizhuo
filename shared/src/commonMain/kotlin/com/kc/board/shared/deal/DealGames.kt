package com.kc.board.shared.deal

import com.kc.board.shared.deal.blackjack.BlackjackRules
import com.kc.board.shared.deal.blackjack.BlackjackTable
import com.kc.board.shared.deal.blackjack.BlackjackViewCodec
import com.kc.board.shared.deal.holdem.HoldemViewCodec
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaViewCodec
import com.kc.board.shared.deal.doudizhu.DoudizhuRules
import com.kc.board.shared.deal.doudizhu.DoudizhuTable
import com.kc.board.shared.deal.holdem.HoldemRules
import com.kc.board.shared.deal.holdem.HoldemTable
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaRules
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaTable
import com.kc.board.shared.table.TableGame
import kotlin.random.Random

/** Creates and restores deal tables by game, and answers the per-game questions the room needs. */
object DealGames {
    fun defaultRules(game: TableGame): String = when (game) {
        TableGame.BLACKJACK -> BlackjackRules().encode()
        TableGame.ZHAJINHUA -> ZhajinhuaRules().encode()
        TableGame.DOUDIZHU -> DoudizhuRules().encode()
        TableGame.HOLDEM -> HoldemRules().encode()
        else -> error("not a deal game")
    }

    fun validRules(game: TableGame, rules: String): Boolean = when (game) {
        TableGame.BLACKJACK -> BlackjackRules.decode(rules) != null
        TableGame.ZHAJINHUA -> ZhajinhuaRules.decode(rules) != null
        TableGame.DOUDIZHU -> DoudizhuRules.decode(rules) != null
        TableGame.HOLDEM -> HoldemRules.decode(rules) != null
        else -> false
    }

    fun create(game: TableGame, rules: String, seats: Int, random: Random): DealSession? {
        if (!game.isDeal || seats !in game.seatRange) return null
        return when (game) {
            TableGame.BLACKJACK -> BlackjackRules.decode(rules)?.let { BlackjackTable(it, seats, random) }
            TableGame.ZHAJINHUA -> ZhajinhuaRules.decode(rules)?.let { ZhajinhuaTable(it, seats, random) }
            TableGame.DOUDIZHU -> DoudizhuRules.decode(rules)?.let { DoudizhuTable(it, random) }
            TableGame.HOLDEM -> HoldemRules.decode(rules)?.let { HoldemTable(it, seats, random) }
            else -> null
        }
    }

    fun restore(game: TableGame, encoded: String, random: Random): DealSession? = when (game) {
        TableGame.BLACKJACK -> BlackjackTable.decode(encoded, random)
        TableGame.ZHAJINHUA -> ZhajinhuaTable.decode(encoded, random)
        TableGame.DOUDIZHU -> DoudizhuTable.decode(encoded, random)
        TableGame.HOLDEM -> HoldemTable.decode(encoded, random)
        else -> null
    }

    /** Seconds a seat may think before the conservative move is made for it; 0 = no timer. */
    fun actionSeconds(game: TableGame, rules: String): Int = when (game) {
        TableGame.BLACKJACK -> BlackjackRules.decode(rules)?.actionSeconds ?: 0
        TableGame.ZHAJINHUA -> ZhajinhuaRules.decode(rules)?.actionSeconds ?: 0
        TableGame.DOUDIZHU -> DoudizhuRules.decode(rules)?.actionSeconds ?: 0
        TableGame.HOLDEM -> HoldemRules.decode(rules)?.actionSeconds ?: 0
        else -> 0
    }

    /** Human-readable rule lines for room cards and table headers. */
    fun summary(game: TableGame, rules: String): List<String> = when (game) {
        TableGame.BLACKJACK -> BlackjackRules.decode(rules)?.summary().orEmpty()
        TableGame.ZHAJINHUA -> ZhajinhuaRules.decode(rules)?.summary().orEmpty()
        TableGame.DOUDIZHU -> DoudizhuRules.decode(rules)?.summary().orEmpty()
        TableGame.HOLDEM -> HoldemRules.decode(rules)?.summary().orEmpty()
        else -> emptyList()
    }

    /** Chip games keep balances that manual score changes also move. */
    /** Whether a seat's encoded [view] shows a hand being played (not settled, not waiting for bets). */
    fun viewInPlay(game: TableGame, view: String): Boolean = when (game) {
        TableGame.HOLDEM -> HoldemViewCodec.decode(view)?.let { it.street != com.kc.board.shared.deal.holdem.HoldemStreet.SETTLED }
        TableGame.ZHAJINHUA -> ZhajinhuaViewCodec.decode(view)?.let { it.phase != com.kc.board.shared.deal.zhajinhua.ZhajinhuaPhase.SETTLED }
        TableGame.BLACKJACK -> BlackjackViewCodec.decode(view)?.let {
            it.phase != com.kc.board.shared.deal.blackjack.BlackjackPhase.SETTLED && it.phase != com.kc.board.shared.deal.blackjack.BlackjackPhase.BETTING
        }
        TableGame.DOUDIZHU -> com.kc.board.shared.deal.doudizhu.DoudizhuViewCodec.decode(view)?.let { it.phase != com.kc.board.shared.deal.doudizhu.DoudizhuPhase.SETTLED }
        else -> null
    } ?: false

    fun usesChips(game: TableGame): Boolean = game == TableGame.BLACKJACK || game == TableGame.ZHAJINHUA || game == TableGame.HOLDEM

    /** The starting chips of a chip game, 0 otherwise. */
    fun initialBalance(game: TableGame, rules: String): Int = when (game) {
        TableGame.BLACKJACK -> BlackjackRules.decode(rules)?.initialBalance ?: 0
        TableGame.ZHAJINHUA -> ZhajinhuaRules.decode(rules)?.initialBalance ?: 0
        TableGame.HOLDEM -> HoldemRules.decode(rules)?.initialBalance ?: 0
        else -> 0
    }

    /** Whether [seat] has too few chips to be dealt into the next hand, as its own view reports it. */
    fun broke(game: TableGame, session: DealSession, seat: Int): Boolean = when (game) {
        TableGame.BLACKJACK -> BlackjackViewCodec.decode(session.view(seat))?.seats?.firstOrNull { it.seat == seat }?.broke
        TableGame.ZHAJINHUA -> ZhajinhuaViewCodec.decode(session.view(seat))?.seats?.firstOrNull { it.seat == seat }?.broke
        TableGame.HOLDEM -> HoldemViewCodec.decode(session.view(seat))?.seats?.firstOrNull { it.seat == seat }?.broke
        else -> null
    } == true

    /**
     * Between hands, computer seats that ran out of chips are topped back up to the starting amount so a table
     * never stalls for lack of opponents. Applies the change to [session] and returns (seat, delta) pairs for the
     * score sheet.
     */
    fun topUpComputers(game: TableGame, rules: String, session: DealSession, seats: Collection<Int>): List<Pair<Int, Int>> {
        if (!usesChips(game) || !session.betweenHands) return emptyList()
        val initial = initialBalance(game, rules)
        return seats.filter { it in 0 until session.seats && broke(game, session, it) }
            .map { it to initial - session.balance(it) }
            .filter { (seat, delta) -> delta > 0 && session.adjustBalance(seat, delta) }
    }
}
