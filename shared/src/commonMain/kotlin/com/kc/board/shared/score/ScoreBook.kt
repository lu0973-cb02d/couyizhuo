package com.kc.board.shared.score

import com.kc.board.shared.deal.DealText
import com.kc.board.shared.table.TableGame

enum class ScoreKind { RESULT, ADJUST, RESET }

/**
 * One line of the score history. [deltas] has one value per seat. For [ScoreKind.ADJUST] [author]
 * names who made the change; [note] is free text such as "补充筹码" or the hand summary.
 */
data class ScoreEntry(
    val kind: ScoreKind,
    val deltas: List<Int>,
    val note: String,
    val at: Long,
    val author: String = "",
)

/**
 * A running score sheet for one table (local game kind or a nearby room). Totals always equal
 * [carried] plus the sum of the kept entries; the oldest entries fold into [carried] past [LIMIT].
 * A reset keeps a single RESET marker so the history still shows when the sheet was cleared.
 */
class ScoreBook private constructor(
    names: List<String>,
    carried: List<Int>,
    entries: List<ScoreEntry>,
) {
    var names: List<String> = names
        private set
    var carried: List<Int> = carried
        private set
    private val log = entries.toMutableList()
    val entries: List<ScoreEntry> get() = log

    val seats: Int get() = names.size
    val totals: List<Int> get() = List(seats) { s -> carried[s] + log.sumOf { it.deltas[s] } }
    val rounds: Int get() = log.count { it.kind == ScoreKind.RESULT }

    constructor(names: List<String>) : this(names, List(names.size) { 0 }, emptyList())

    init {
        require(names.size in 1..MAX_SEATS && carried.size == names.size)
        require(log.all { it.deltas.size == names.size })
    }

    fun rename(seat: Int, name: String) {
        if (seat !in names.indices) return
        names = names.toMutableList().also { it[seat] = clean(name, 24) }
    }

    fun record(deltas: List<Int>, note: String, at: Long) {
        require(deltas.size == seats)
        append(ScoreEntry(ScoreKind.RESULT, deltas, clean(note, 80), at))
    }

    fun adjust(seat: Int, delta: Int, note: String, author: String, at: Long): Boolean {
        if (seat !in 0 until seats || delta == 0 || delta !in -MAX_ADJUST..MAX_ADJUST) return false
        append(ScoreEntry(ScoreKind.ADJUST, List(seats) { if (it == seat) delta else 0 }, clean(note, 40), at, clean(author, 24)))
        return true
    }

    /** Withdraws the newest automatic result (a finished game was taken back by undo). */
    fun retractLast(): Boolean {
        if (log.lastOrNull()?.kind != ScoreKind.RESULT) return false
        log.removeAt(log.lastIndex); return true
    }

    fun reset(author: String, at: Long) {
        log.clear(); carried = List(seats) { 0 }
        log += ScoreEntry(ScoreKind.RESET, List(seats) { 0 }, "清零", at, clean(author, 24))
    }

    private fun append(entry: ScoreEntry) {
        log += entry
        while (log.size > LIMIT) {
            val old = log.removeAt(0)
            carried = carried.mapIndexed { s, v -> v + old.deltas[s] }
        }
    }

    fun encode(): String {
        val w = DealText.Writer().raw("SB1").int(seats)
        names.forEach { w.text(it) }
        w.ints(carried).int(log.size)
        for (e in log) w.int(e.kind.ordinal).ints(e.deltas).text(e.note).raw(e.at.toString()).text(e.author)
        return w.toString()
    }

    fun copy(): ScoreBook = ScoreBook(names, carried, log.toList())

    companion object {
        const val LIMIT = 400
        const val MAX_SEATS = 9
        const val MAX_ADJUST = 1_000_000

        fun decode(text: String): ScoreBook? = runCatching {
            val r = DealText.Reader(text)
            require(r.raw() == "SB1")
            val seats = r.int(1..MAX_SEATS)
            val names = List(seats) { clean(r.text(), 24) }
            val carried = r.ints().also { require(it.size == seats) }
            val count = r.int(0..LIMIT)
            val entries = List(count) {
                ScoreEntry(ScoreKind.entries[r.int()], r.ints().also { require(it.size == seats) },
                    clean(r.text(), 80), r.raw().toLong(), clean(r.text(), 24))
            }
            r.end()
            ScoreBook(names, carried, entries)
        }.getOrNull()

        private fun clean(text: String, max: Int): String =
            text.filter { it >= ' ' }.trim().take(max)
    }
}

/** Zero-sum points for a finished board game: gomoku/xiangqi ±1; ludo winner +(n−1), others −1. */
fun boardResultDeltas(game: TableGame, players: Int, winner: Int?): List<Int> {
    if (winner == null || winner !in 0 until players) return List(players) { 0 }
    require(!game.isDeal)
    return List(players) { if (it == winner) players - 1 else -1 }
}
