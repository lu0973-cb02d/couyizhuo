package com.kc.board.net

import com.kc.board.shared.table.TableGame
import kotlin.random.Random

/**
 * How long the host's computer players take before each move in a room, chosen when the room is opened.
 * Every move waits a random time inside the band so the table feels like people thinking; raises, all-ins and
 * compares take longer, and getting ready for the next hand is quicker.
 */
enum class ComputerPace(val title: String, private val minMs: Int, private val maxMs: Int, private val weightyMs: Int) {
    FAST("快", 800, 1300, 300),
    STANDARD("标准", 1500, 2800, 1000),
    SLOW("慢", 2800, 4500, 1500);

    fun delayFor(game: TableGame, move: String, random: Random): Long {
        // Getting ready for the next hand, or a 炸金花 look (the real decision follows it), is quick.
        if (move == NEXT_HAND || (game == TableGame.ZHAJINHUA && move == "k")) return (minMs / 2 + random.nextInt(minMs / 2 + 1)).toLong()
        val base = minMs + random.nextInt(maxMs - minMs + 1)
        return (base + if (weighty(game, move)) weightyMs else 0).toLong()
    }

    private fun weighty(game: TableGame, move: String): Boolean = when (game) {
        // Raise "r<unit>" and compare "p<seat>".
        TableGame.ZHAJINHUA -> move.startsWith("r") || move.startsWith("p")
        // Raise "r<to>" and all-in "a".
        TableGame.HOLDEM -> move.startsWith("r") || move == "a"
        else -> false
    }

    companion object {
        /** Every deal game's "ready for the next hand" move. */
        private const val NEXT_HAND = "n"
        /** The local-play preference holding the chosen pace's name. */
        const val PREF_KEY = "computerPace"
        fun of(name: String?): ComputerPace = entries.firstOrNull { it.name == name } ?: STANDARD
    }
}
