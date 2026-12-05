package com.kc.board.shared.party

import com.kc.board.shared.deal.DealText

/** A player's standing. In POINTS mode [balance] is the running score and [borrowed]/[bet] stay 0. */
data class PartyPlayer(
    val id: Int,
    val name: String,
    val balance: Int,
    val borrowed: Int,
    /** Chips this player currently has in the open pot. */
    val bet: Int,
    /** CHIPS: balance - initial - borrowed (pot excluded). POINTS: the score. */
    val net: Int,
)

/** One applied operation with its structured facts and a Chinese one-line description. */
data class LedgerEntry(
    val type: OpType,
    val op: LedgerOp,
    val playerIds: List<Int>,
    /** Main amount: bet/transfer/top-up amount, pot collected or refunded, biggest win of a scored round. */
    val amount: Int,
    /** CHIPS: the round (1-based) the operation belongs to. POINTS: the round it recorded, or the next one. */
    val round: Int,
    /** Caller supplied; the ledger never reads a clock. */
    val time: Long,
    val text: String,
)

/** "[from] pays [to] [amount]" in a settlement plan. */
data class Payment(val from: Int, val to: Int, val amount: Int)

/**
 * A deterministic party scoreboard, replayable from an operation log.
 *
 * Every mutation goes through [apply]; it validates against the current state and returns false
 * (changing nothing) for an illegal request, never throwing. The state is always the result of
 * replaying the log over the starting players, which is how [undo] works.
 *
 * Rules: 2..12 players, unique trimmed names of 1..24 chars. CHIPS balances never go negative; a
 * player short of chips tops up, which counts as borrowed. POINTS rounds must sum to zero.
 */
class PartyLedger private constructor(
    val mode: LedgerMode,
    val initialChips: Int,
    private val startNames: List<String>,
) {
    private class P(var name: String, var balance: Int, var borrowed: Int = 0, var bet: Int = 0)
    private class Logged(val op: LedgerOp, val time: Long)

    private val players = LinkedHashMap<Int, P>()
    private var nextId = 1
    private var roundNo = 1
    private val log = ArrayList<Logged>()
    private val entries = ArrayList<LedgerEntry>()

    init { reset() }

    private fun reset() {
        players.clear(); nextId = 1; roundNo = 1; entries.clear()
        for (n in startNames) players[nextId++] = P(n, if (mode == LedgerMode.CHIPS) initialChips else 0)
    }

    // ---- read side ----

    val playerList: List<PartyPlayer> get() = players.map { (id, p) -> view(id, p) }
    val history: List<LedgerEntry> get() = entries.toList()
    val canUndo: Boolean get() = log.isNotEmpty()
    /** Chips currently in the open pot (always 0 in POINTS mode). */
    val pot: Int get() = players.values.sumOf { it.bet }
    /** CHIPS: the round being played (1-based; bumped by collect/void). POINTS: the next round number. */
    val round: Int get() = roundNo
    /** True when chips are in the pot, so nets exclude money that is still in play. */
    val potOpen: Boolean get() = pot > 0

    fun player(id: Int): PartyPlayer? = players[id]?.let { view(id, it) }

    private fun view(id: Int, p: P) = PartyPlayer(
        id, p.name, p.balance, p.borrowed, p.bet,
        if (mode == LedgerMode.CHIPS) p.balance - initialChips - p.borrowed else p.balance,
    )

    /** Per-player net by id. With [includePot] a player's open bet counts as still theirs, so the nets sum to zero. */
    fun nets(includePot: Boolean = false): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        for ((id, p) in players) {
            val n = view(id, p).net
            out[id] = if (includePot && mode == LedgerMode.CHIPS) n + p.bet else n
        }
        return out
    }

    fun net(id: Int): Int? = players[id]?.let { view(id, it).net }

    /**
     * A near-minimal "who pays whom" plan: the biggest debtor pays the biggest creditor until all are
     * settled (ties go to the lower id). Open bets are treated as returned. Payments sum to the
     * total owed and number at most (people with a non-zero net) - 1.
     */
    fun transfers(): List<Payment> {
        val owe = ArrayList<IntArray>() // [id, amount]
        val get = ArrayList<IntArray>()
        for ((id, n) in nets(includePot = true)) {
            if (n < 0) owe += intArrayOf(id, -n) else if (n > 0) get += intArrayOf(id, n)
        }
        val out = ArrayList<Payment>()
        fun biggest(l: List<IntArray>): IntArray = l.maxWithOrNull(compareBy({ it[1] }, { -it[0] }))!!
        while (owe.isNotEmpty() && get.isNotEmpty()) {
            val d = biggest(owe)
            val c = biggest(get)
            val pay = minOf(d[1], c[1])
            out += Payment(d[0], c[0], pay)
            d[1] -= pay; c[1] -= pay
            if (d[1] == 0) owe.remove(d)
            if (c[1] == 0) get.remove(c)
        }
        return out
    }

    // ---- write side ----

    /** Validates and applies [op]; false (and no change) if illegal in the current state. */
    fun apply(op: LedgerOp, time: Long = 0L): Boolean {
        val e = step(op, time) ?: return false
        log += Logged(op, time)
        entries += e
        return true
    }

    /** Removes the latest operation and rebuilds the state by replay. False when nothing to undo. */
    fun undo(): Boolean {
        if (log.isEmpty()) return false
        log.removeAt(log.size - 1)
        reset()
        for (l in log) entries += checkNotNull(step(l.op, l.time)) { "replay diverged" }
        return true
    }

    /** Returns the new player's id, or null if refused. */
    fun addPlayer(name: String, time: Long = 0L): Int? {
        val id = nextId
        return if (apply(LedgerOp.AddPlayer(name), time)) id else null
    }
    fun rename(id: Int, name: String, time: Long = 0L): Boolean = apply(LedgerOp.Rename(id, name), time)
    fun removePlayer(id: Int, time: Long = 0L): Boolean = apply(LedgerOp.RemovePlayer(id), time)
    fun bet(id: Int, amount: Int, time: Long = 0L): Boolean = apply(LedgerOp.Bet(id, amount), time)
    fun collect(winnerIds: List<Int>, time: Long = 0L): Boolean = apply(LedgerOp.Collect(winnerIds), time)
    fun transfer(from: Int, to: Int, amount: Int, time: Long = 0L): Boolean = apply(LedgerOp.Transfer(from, to, amount), time)
    fun topUp(id: Int, amount: Int, time: Long = 0L): Boolean = apply(LedgerOp.TopUp(id, amount), time)
    fun voidRound(time: Long = 0L): Boolean = apply(LedgerOp.VoidRound, time)
    fun recordRound(deltas: Map<Int, Int>, note: String = "", time: Long = 0L): Boolean =
        apply(LedgerOp.Round(deltas.toList(), note), time)
    fun recordDoudizhu(
        landlordId: Int, landlordWins: Boolean, base: Int, multiplier: Int, playerIds: List<Int>, time: Long = 0L,
    ): Boolean = apply(LedgerOp.Doudizhu(landlordId, landlordWins, base, multiplier, playerIds), time)

    private fun cleanName(raw: String): String? {
        val t = raw.trim()
        return if (t.isNotEmpty() && t.length <= MAX_NAME && t.none { it.isISOControl() }) t else null
    }

    private fun nameFree(name: String, except: Int = -1) = players.none { (id, p) -> id != except && p.name == name }
    private fun ok(v: Long) = v in -MAX_TOTAL..MAX_TOTAL
    private fun ids(l: List<Int>) = l.distinct().size == l.size && l.all { it in players }
    private fun nm(id: Int) = players.getValue(id).name
    private fun names(l: List<Int>) = l.joinToString("、") { nm(it) }

    /** Applies [op] if legal and returns its history entry, else null leaving the state untouched. */
    private fun step(op: LedgerOp, time: Long): LedgerEntry? {
        val chips = mode == LedgerMode.CHIPS
        fun entry(ids: List<Int>, amount: Int, round: Int, text: String) = LedgerEntry(op.type, op, ids, amount, round, time, text)
        when (op) {
            is LedgerOp.AddPlayer -> {
                val n = cleanName(op.name) ?: return null
                if (players.size >= MAX_PLAYERS || !nameFree(n)) return null
                val id = nextId++
                players[id] = P(n, if (chips) initialChips else 0)
                return entry(listOf(id), 0, roundNo, "$n 加入")
            }
            is LedgerOp.Rename -> {
                val p = players[op.id] ?: return null
                val n = cleanName(op.name) ?: return null
                if (!nameFree(n, op.id)) return null
                val old = p.name
                p.name = n
                return entry(listOf(op.id), 0, roundNo, "$old 改名为 $n")
            }
            is LedgerOp.RemovePlayer -> {
                val p = players[op.id] ?: return null
                if (players.size <= MIN_PLAYERS) return null
                // Only a player who is square with the table may leave; otherwise totals would stop adding up.
                val square = if (chips) p.bet == 0 && p.balance == initialChips + p.borrowed else p.balance == 0
                if (!square) return null
                players.remove(op.id)
                return entry(listOf(op.id), 0, roundNo, "${p.name} 离开")
            }
            is LedgerOp.Bet -> {
                val p = players[op.id] ?: return null
                if (!chips || op.amount < 1 || op.amount > p.balance) return null
                p.balance -= op.amount; p.bet += op.amount
                return entry(listOf(op.id), op.amount, roundNo, "第 $roundNo 轮 · ${p.name} 下注 ${op.amount}")
            }
            is LedgerOp.Collect -> {
                val total = pot
                if (!chips || total <= 0 || op.winnerIds.isEmpty() || !ids(op.winnerIds)) return null
                val share = total / op.winnerIds.size
                val extra = total % op.winnerIds.size
                if (op.winnerIds.any { !ok(players.getValue(it).balance.toLong() + share + 1) }) return null
                op.winnerIds.forEachIndexed { i, id -> players.getValue(id).balance += share + if (i < extra) 1 else 0 }
                players.values.forEach { it.bet = 0 }
                val r = roundNo++
                val who = if (op.winnerIds.size == 1) "${nm(op.winnerIds[0])} 赢得底池" else "${names(op.winnerIds)} 平分底池"
                return entry(op.winnerIds, total, r, "第 $r 轮 · $who $total")
            }
            is LedgerOp.Transfer -> {
                val a = players[op.from] ?: return null
                val b = players[op.to] ?: return null
                if (!chips || op.from == op.to || op.amount < 1 || op.amount > a.balance) return null
                if (!ok(b.balance.toLong() + op.amount)) return null
                a.balance -= op.amount; b.balance += op.amount
                return entry(listOf(op.from, op.to), op.amount, roundNo, "${a.name} 转给 ${b.name} ${op.amount}")
            }
            is LedgerOp.TopUp -> {
                val p = players[op.id] ?: return null
                if (!chips || op.amount < 1 || op.amount > MAX_AMOUNT) return null
                if (!ok(p.balance.toLong() + op.amount) || !ok(p.borrowed.toLong() + op.amount)) return null
                p.balance += op.amount; p.borrowed += op.amount
                return entry(listOf(op.id), op.amount, roundNo, "${p.name} 补码 ${op.amount}")
            }
            is LedgerOp.VoidRound -> {
                val total = pot
                if (!chips || total <= 0) return null
                val involved = players.filter { it.value.bet > 0 }.keys.toList()
                val detail = involved.joinToString("、") { "${nm(it)} ${players.getValue(it).bet}" }
                for (p in players.values) { p.balance += p.bet; p.bet = 0 }
                val r = roundNo++
                return entry(involved, total, r, "第 $r 轮 作废，退回 $detail")
            }
            is LedgerOp.Round -> {
                if (chips) return null
                val note = op.note.trim()
                if (note.length > MAX_NOTE || note.any { it.isISOControl() }) return null
                return scored(op, time, op.deltas) { r ->
                    "第 $r 局 · " + op.deltas.joinToString("、") { (id, d) -> "${nm(id)} ${if (d > 0) "+" else ""}$d" } +
                        if (note.isEmpty()) "" else " · $note"
                }
            }
            is LedgerOp.Doudizhu -> {
                if (chips || op.playerIds.size < 2 || op.landlordId !in op.playerIds || !ids(op.playerIds)) return null
                if (op.base < 1 || op.multiplier < 1) return null
                val unit = op.base.toLong() * op.multiplier
                if (unit > MAX_UNIT) return null
                val farmers = op.playerIds.size - 1
                val sign = if (op.landlordWins) 1 else -1
                val landlord = (farmers * unit).toInt() * sign
                val each = (unit * -sign).toInt()
                val deltas = op.playerIds.map { it to if (it == op.landlordId) landlord else each }
                return scored(op, time, deltas) {
                    "斗地主 · 地主 ${nm(op.landlordId)} ${if (op.landlordWins) "胜" else "负"} · 底分 ${op.base} ×${op.multiplier}"
                }
            }
        }
    }

    /** Shared by scored rounds: checks ids, zero sum and overflow, then adds the deltas. */
    private fun scored(op: LedgerOp, time: Long, deltas: List<Pair<Int, Int>>, text: (Int) -> String): LedgerEntry? {
        if (deltas.isEmpty() || !ids(deltas.map { it.first })) return null
        if (deltas.sumOf { it.second.toLong() } != 0L || deltas.all { it.second == 0 }) return null
        if (deltas.any { (id, d) -> d.toLong() !in -MAX_AMOUNT.toLong()..MAX_AMOUNT.toLong() || !ok(players.getValue(id).balance.toLong() + d) }) return null
        val line = text(roundNo)
        for ((id, d) in deltas) players.getValue(id).balance += d
        val r = roundNo++
        return LedgerEntry(op.type, op, deltas.map { it.first }, deltas.maxOf { it.second }, r, time, line)
    }

    // ---- persistence ----

    /**
     * Full text: `PL1|mode(C/P)|initialChips|nameCount|name...|opCount|(time|op)...` where each op is
     * itself an escaped [LedgerOp.encode] line. Trailing extra fields are ignored for forward compatibility.
     */
    fun encode(): String {
        val w = DealText.Writer().raw(VERSION).raw(if (mode == LedgerMode.CHIPS) "C" else "P")
            .int(initialChips).int(startNames.size)
        startNames.forEach { w.text(it) }
        w.int(log.size)
        for (l in log) w.raw(l.time.toString()).text(l.op.encode())
        return w.toString()
    }

    companion object {
        const val VERSION = "PL1"
        const val MIN_PLAYERS = 2
        const val MAX_PLAYERS = 12
        const val MAX_NAME = 24
        const val MAX_NOTE = 60
        const val MAX_AMOUNT = 100_000_000
        private const val MAX_TOTAL = 1_000_000_000L
        private const val MAX_UNIT = 1_000_000L

        /**
         * A fresh ledger, or null if the names (2..12, trimmed, unique) or chip count are unusable.
         * Online ledgers start with just their creator ([minPlayers] = 1); others join later.
         */
        fun create(mode: LedgerMode, names: List<String>, initialChips: Int = 1000, minPlayers: Int = MIN_PLAYERS): PartyLedger? {
            if (names.size !in minPlayers.coerceAtLeast(1)..MAX_PLAYERS || initialChips !in 1..MAX_AMOUNT) return null
            val clean = names.map { it.trim() }
            if (clean.distinct().size != clean.size) return null
            if (clean.any { it.isEmpty() || it.length > MAX_NAME || it.any(Char::isISOControl) }) return null
            return PartyLedger(mode, initialChips, clean)
        }

        /** Parses [encode] output, replaying every operation; null if anything is malformed or illegal. */
        fun decode(text: String): PartyLedger? {
            try {
                val r = DealText.Reader(text)
                if (r.raw() != VERSION) return null
                val mode = when (r.raw()) { "C" -> LedgerMode.CHIPS; "P" -> LedgerMode.POINTS; else -> return null }
                val chips = r.int()
                val count = r.int(1..MAX_PLAYERS)
                val names = List(count) { r.text() }
                val ledger = create(mode, names, chips, minPlayers = 1) ?: return null
                val n = r.int(0..Int.MAX_VALUE)
                if (n > r.remaining) return null
                repeat(n) {
                    val time = r.raw().toLong()
                    val op = LedgerOp.decode(r.text()) ?: return null
                    if (!ledger.apply(op, time)) return null
                }
                return ledger
            } catch (e: Exception) {
                return null
            }
        }
    }
}
