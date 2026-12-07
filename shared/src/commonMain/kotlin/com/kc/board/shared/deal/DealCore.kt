package com.kc.board.shared.deal

import kotlin.random.Random

/** Card suits in the order used for tie-breaks that need one (spade highest). */
enum class Suit(val symbol: Char, val code: Char, val red: Boolean) {
    SPADE('♠', 'S', false), HEART('♥', 'H', true), CLUB('♣', 'C', false), DIAMOND('♦', 'D', true);

    companion object { fun of(code: Char): Suit? = entries.firstOrNull { it.code == code } }
}

/**
 * A playing card. [rank] is 2..14 (11 J, 12 Q, 13 K, 14 A); jokers use rank 16 (small) and 17 (big)
 * with a null [suit]. Encoded as two characters, e.g. "AS", "TH", "2C", "XJ" (small joker), "DJ" (big joker).
 */
data class Card(val rank: Int, val suit: Suit?) {
    init {
        require(if (suit == null) rank == SMALL_JOKER || rank == BIG_JOKER else rank in 2..14)
    }

    val isJoker: Boolean get() = suit == null
    val label: String get() = when (rank) {
        SMALL_JOKER -> "小王"; BIG_JOKER -> "大王"
        14 -> "A"; 13 -> "K"; 12 -> "Q"; 11 -> "J"; 10 -> "10"
        else -> rank.toString()
    }

    fun encode(): String = when (rank) {
        SMALL_JOKER -> "XJ"; BIG_JOKER -> "DJ"
        else -> "${RANKS[rank - 2]}${suit!!.code}"
    }

    override fun toString(): String = encode()

    companion object {
        const val SMALL_JOKER = 16
        const val BIG_JOKER = 17
        private const val RANKS = "23456789TJQKA"

        fun decode(text: String): Card? {
            if (text.length != 2) return null
            if (text == "XJ") return Card(SMALL_JOKER, null)
            if (text == "DJ") return Card(BIG_JOKER, null)
            val rank = RANKS.indexOf(text[0]).takeIf { it >= 0 }?.plus(2) ?: return null
            return Card(rank, Suit.of(text[1]) ?: return null)
        }

        /** One standard 52-card deck, optionally with the two jokers. */
        fun deck(jokers: Boolean = false): List<Card> = buildList {
            for (suit in Suit.entries) for (rank in 2..14) add(Card(rank, suit))
            if (jokers) { add(Card(SMALL_JOKER, null)); add(Card(BIG_JOKER, null)) }
        }

        fun encodeAll(cards: List<Card>): String = cards.joinToString("") { it.encode() }
        fun decodeAll(text: String): List<Card>? {
            if (text.length % 2 != 0) return null
            return text.chunked(2).map { decode(it) ?: return null }
        }
    }
}

/** Fisher–Yates with an injected source so room hosts can use a secure generator and tests a seeded one. */
fun <T> List<T>.shuffledWith(random: Random): List<T> {
    val out = toMutableList()
    for (i in out.lastIndex downTo 1) {
        val j = random.nextInt(i + 1)
        val t = out[i]; out[i] = out[j]; out[j] = t
    }
    return out
}

/**
 * A minimal, strict text codec for views, moves and saved state: fields separated by [SEP],
 * lists by [LIST]. Values must not contain either separator; [Writer.text] escapes free text.
 */
object DealText {
    const val SEP = '|'
    const val LIST = ','

    class Writer {
        private val fields = mutableListOf<String>()
        fun int(v: Int) = apply { fields += v.toString() }
        fun bool(v: Boolean) = apply { fields += if (v) "1" else "0" }
        fun raw(v: String) = apply { require(SEP !in v); fields += v }
        fun text(v: String) = apply { fields += escape(v) }
        fun ints(v: List<Int>) = apply { fields += v.joinToString(LIST.toString()) }
        fun cards(v: List<Card>) = apply { fields += Card.encodeAll(v) }
        override fun toString(): String = fields.joinToString(SEP.toString())
    }

    class Reader(text: String) {
        private val fields = text.split(SEP)
        private var at = 0
        val remaining: Int get() = fields.size - at
        fun raw(): String { require(at < fields.size); return fields[at++] }
        fun int(): Int = raw().toInt()
        fun int(range: IntRange): Int = int().also { require(it in range) }
        fun bool(): Boolean = when (raw()) { "1" -> true; "0" -> false; else -> throw IllegalArgumentException() }
        fun text(): String = unescape(raw())
        fun ints(): List<Int> = raw().let { if (it.isEmpty()) emptyList() else it.split(LIST).map(String::toInt) }
        fun cards(): List<Card> = requireNotNull(Card.decodeAll(raw()))
        fun end() = require(at == fields.size)
        /** True while fields remain: lets a decoder read fields that newer versions append. */
        fun more(): Boolean = at < fields.size
    }

    fun escape(v: String): String = buildString {
        for (ch in v) when (ch) {
            '%' -> append("%25"); SEP -> append("%7C"); LIST -> append("%2C"); '\n' -> append("%0A")
            else -> append(ch)
        }
    }

    fun unescape(v: String): String = v.replace("%7C", SEP.toString()).replace("%2C", LIST.toString())
        .replace("%0A", "\n").replace("%25", "%")
}

/**
 * A hidden-information table for card and tile games, shared by local play and the room host.
 *
 * The full state (including undealt cards) lives only on the device that runs the table. Every
 * player, local or remote, only ever sees [view] for their own seat; spectators see the public view
 * ([PUBLIC]). Players submit compact move strings; the table validates them. Computer opponents and
 * stand-ins decide from the same per-seat view a human would get.
 */
interface DealSession {
    val seats: Int
    /** Increments on every accepted change; views carry it so stale moves are rejected. */
    val revision: Int
    /** Encoded view for [viewer] (a seat, or [PUBLIC]). */
    fun view(viewer: Int): String
    /** Applies a move for [seat]; returns false (and changes nothing) if it is not legal now. */
    fun act(seat: Int, move: String): Boolean
    /** Seats whose decision the table is waiting for right now (several during simultaneous phases). */
    fun waiting(): Set<Int>
    /** A computer decision for [seat] using only that seat's view; level 0..2. Null if nothing to do. */
    fun computerMove(seat: Int, level: Int, random: Random): String?
    /** The conservative choice used when a seat's action timer runs out. */
    fun timeoutMove(seat: Int): String?
    /** Chip changes of the most recently completed hand, consumed once by the score book. */
    fun takeSettlement(): HandResult?
    /** Changes a seat's chip balance outside play (host top-up or correction). */
    fun adjustBalance(seat: Int, delta: Int): Boolean
    fun balance(seat: Int): Int
    /** True between hands, when the host may end the sitting without abandoning a hand. */
    val betweenHands: Boolean
    /** Full secret state, for saving a local game. Never sent over the wire. */
    fun encode(): String

    companion object { const val PUBLIC = -1 }
}

/** The outcome of one completed hand: per-seat chip deltas and a one-line summary. */
data class HandResult(val hand: Int, val deltas: List<Int>, val summary: String)

/** Shared seat labels for computer players. */
fun computerName(index: Int): String = "电脑 ${"甲乙丙丁戊己庚辛壬".getOrElse(index) { '?' }}"

/**
 * When a folded hand is shown to the whole table. Chosen when the table or room is opened (炸金花, 德州扑克).
 * Since 1.7.0 every dealt-in hand is turned up once the hand is settled, so [NEVER] and [AT_SETTLE] behave
 * alike (both kept so older rule strings still decode); only [ON_FOLD] differs, turning a hand up at once.
 */
enum class FoldReveal(val title: String) {
    NEVER("一手结束后亮牌"),
    /** Same as [NEVER] since 1.7.0. */
    AT_SETTLE("一手结束后亮牌"),
    /** A hand is turned up the moment it is folded. */
    ON_FOLD("弃牌即亮"),
}
