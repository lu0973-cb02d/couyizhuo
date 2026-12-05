package com.kc.board.ui

import android.content.SharedPreferences
import com.kc.board.shared.deal.computerName
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.score.boardResultDeltas
import com.kc.board.shared.table.TableGame

/**
 * Local score sheets. Board games keep one sheet per game, mode and player count, with columns per
 * participant: against the computer "you" stay in the first column whichever side you choose.
 */
internal object LocalScores {
    fun boardKey(game: TableGame, ai: Boolean, players: Int) = "score.${game.name}.${if (ai) "ai" else "local"}.$players"

    fun boardNames(game: TableGame, ai: Boolean, players: Int, me: String): List<String> = when {
        ai && players == 2 -> listOf(me, "电脑")
        ai -> listOf(me) + (0 until players - 1).map(::computerName)
        else -> (0 until players).map { seatTitle(game, it) }
    }

    /** Column of a seat: against the computer your seat is column 0 and the others follow in seat order. */
    fun column(seat: Int, ai: Boolean, mySeat: Int): Int = when {
        !ai -> seat
        seat == mySeat -> 0
        seat < mySeat -> seat + 1
        else -> seat
    }

    fun load(prefs: SharedPreferences, key: String, names: List<String>): ScoreBook {
        val saved = prefs.getString(key, null)?.let(ScoreBook::decode)?.takeIf { it.seats == names.size }
        return (saved ?: ScoreBook(names)).also { book -> names.forEachIndexed { i, n -> book.rename(i, n) } }
    }

    fun save(prefs: SharedPreferences, key: String, book: ScoreBook) { prefs.edit().putString(key, book.encode()).apply() }

    /** Records a finished board game into its sheet, mapping seats to participant columns. */
    fun recordBoard(book: ScoreBook, game: TableGame, players: Int, winner: Int?, ai: Boolean, mySeat: Int) {
        val bySeat = boardResultDeltas(game, players, winner)
        val deltas = MutableList(players) { 0 }
        bySeat.forEachIndexed { seat, d -> deltas[column(seat, ai, mySeat)] = d }
        val outcome = winner?.let { "${book.names[column(it, ai, mySeat)]} 胜" } ?: "和棋"
        book.record(deltas, "第 ${book.rounds + 1} 局：$outcome", System.currentTimeMillis())
    }
}
