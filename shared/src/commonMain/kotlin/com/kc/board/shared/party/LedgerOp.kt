package com.kc.board.shared.party

import com.kc.board.shared.deal.DealText

/** Whether the party ledger tracks poker-style chips or plain per-round scores. */
enum class LedgerMode { CHIPS, POINTS }

/** The kind of a ledger operation, for filtering and icons in the history list. */
enum class OpType { ADD_PLAYER, RENAME, REMOVE_PLAYER, BET, COLLECT, TRANSFER, TOP_UP, VOID_ROUND, ROUND, DOUDIZHU }

/**
 * One request against a [PartyLedger]. Operations are plain values: they carry no timestamp and no
 * resulting ids, so applying the same list to the same starting ledger always gives the same
 * result. They encode to a single line so a room host can receive them as network requests.
 */
sealed class LedgerOp {
    abstract val type: OpType

    data class AddPlayer(val name: String) : LedgerOp() { override val type get() = OpType.ADD_PLAYER }
    data class Rename(val id: Int, val name: String) : LedgerOp() { override val type get() = OpType.RENAME }
    data class RemovePlayer(val id: Int) : LedgerOp() { override val type get() = OpType.REMOVE_PLAYER }
    data class Bet(val id: Int, val amount: Int) : LedgerOp() { override val type get() = OpType.BET }
    /** Winners take the pot; order matters because the remainder goes to the first winners. */
    data class Collect(val winnerIds: List<Int>) : LedgerOp() { override val type get() = OpType.COLLECT }
    data class Transfer(val from: Int, val to: Int, val amount: Int) : LedgerOp() { override val type get() = OpType.TRANSFER }
    data class TopUp(val id: Int, val amount: Int) : LedgerOp() { override val type get() = OpType.TOP_UP }
    object VoidRound : LedgerOp() {
        override val type get() = OpType.VOID_ROUND
        override fun toString() = "VoidRound"
    }
    /** A scored round: (player id, delta) pairs that must sum to zero. */
    data class Round(val deltas: List<Pair<Int, Int>>, val note: String = "") : LedgerOp() { override val type get() = OpType.ROUND }
    data class Doudizhu(
        val landlordId: Int,
        val landlordWins: Boolean,
        val base: Int,
        val multiplier: Int,
        val playerIds: List<Int>,
    ) : LedgerOp() { override val type get() = OpType.DOUDIZHU }

    /** Single-line text: a tag field followed by the operation's fields, in [DealText] format. */
    fun encode(): String {
        val w = DealText.Writer()
        when (this) {
            is AddPlayer -> w.raw("A").text(name)
            is Rename -> w.raw("N").int(id).text(name)
            is RemovePlayer -> w.raw("X").int(id)
            is Bet -> w.raw("B").int(id).int(amount)
            is Collect -> w.raw("C").ints(winnerIds)
            is Transfer -> w.raw("T").int(from).int(to).int(amount)
            is TopUp -> w.raw("U").int(id).int(amount)
            is VoidRound -> w.raw("V")
            is Round -> w.raw("R").text(note).ints(deltas.map { it.first }).ints(deltas.map { it.second })
            is Doudizhu -> w.raw("D").int(landlordId).bool(landlordWins).int(base).int(multiplier).ints(playerIds)
        }
        return w.toString()
    }

    companion object {
        /** Parses [encode] output; returns null for anything malformed, never throws. */
        fun decode(text: String): LedgerOp? {
            try {
                val r = DealText.Reader(text)
                val op: LedgerOp = when (r.raw()) {
                    "A" -> AddPlayer(r.text())
                    "N" -> Rename(r.int(), r.text())
                    "X" -> RemovePlayer(r.int())
                    "B" -> Bet(r.int(), r.int())
                    "C" -> Collect(r.ints())
                    "T" -> Transfer(r.int(), r.int(), r.int())
                    "U" -> TopUp(r.int(), r.int())
                    "V" -> VoidRound
                    "R" -> {
                        val note = r.text()
                        val ids = r.ints()
                        val ds = r.ints()
                        require(ids.size == ds.size)
                        Round(ids.zip(ds), note)
                    }
                    "D" -> Doudizhu(r.int(), r.bool(), r.int(), r.int(), r.ints())
                    else -> return null
                }
                r.end()
                return op
            } catch (e: Exception) {
                return null
            }
        }
    }
}
