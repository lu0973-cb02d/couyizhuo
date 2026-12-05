package com.kc.board.ui

import android.content.SharedPreferences
import com.kc.board.shared.deal.DealText
import com.kc.board.shared.party.LedgerMode
import com.kc.board.shared.party.PartyLedger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** App-level facts about a saved ledger; kept out of the engine encoding on purpose. */
internal data class PartyMeta(val id: String, val title: String, val created: Long)

internal class PartyBook(val meta: PartyMeta, val ledger: PartyLedger)

/** One stored line: `PB1|id|created|title|ledger`, built on the same escaping as the ledger itself. */
internal object PartyRecord {
    private const val TAG = "PB1"

    fun encode(meta: PartyMeta, ledger: PartyLedger): String =
        DealText.Writer().raw(TAG).raw(meta.id).raw(meta.created.toString()).text(meta.title).text(ledger.encode()).toString()

    /** Null for anything malformed; never throws. */
    fun decode(text: String): PartyBook? = try {
        val r = DealText.Reader(text)
        require(r.raw() == TAG)
        val id = r.raw()
        require(id.isNotEmpty() && id.all { it.isLetterOrDigit() })
        val created = r.raw().toLong()
        val title = r.text()
        val ledger = PartyLedger.decode(r.text())
        r.end()
        ledger?.let { PartyBook(PartyMeta(id, title, created), it) }
    } catch (e: Exception) {
        null
    }
}

internal object PartyBooks {
    const val MAX_BOOKS = 30
    private const val PREFIX = "party.book."

    /** Newest first; anything beyond [MAX_BOOKS] is dropped. */
    fun newestFirst(books: List<PartyBook>): List<PartyBook> =
        books.sortedByDescending { it.meta.created }.take(MAX_BOOKS)

    fun list(prefs: SharedPreferences): List<PartyBook> =
        newestFirst(prefs.all.mapNotNull { (k, v) -> if (k.startsWith(PREFIX) && v is String) PartyRecord.decode(v) else null })

    fun save(prefs: SharedPreferences, meta: PartyMeta, ledger: PartyLedger) {
        prefs.edit().putString(PREFIX + meta.id, PartyRecord.encode(meta, ledger)).apply()
    }

    fun delete(prefs: SharedPreferences, id: String) { prefs.edit().remove(PREFIX + id).apply() }

    fun newId(now: Long = System.currentTimeMillis()): String = now.toString(36) + (0..999).random().toString(36)
}

internal fun partyStamp(time: Long, pattern: String): String = SimpleDateFormat(pattern, Locale.CHINA).format(Date(time))

internal fun defaultPartyTitle(now: Long) = partyStamp(now, "MM-dd HH:mm") + " 聚会"

internal val LedgerMode.label: String get() = if (this == LedgerMode.CHIPS) "筹码" else "积分"

/** Names problems for the new-ledger form: a message per index, or null when that name is fine. */
internal fun nameProblems(names: List<String>): List<String?> {
    val trimmed = names.map { it.trim() }
    return trimmed.map { n ->
        when {
            n.isEmpty() -> "名字不能为空"
            n.length > PartyLedger.MAX_NAME -> "名字最多 ${PartyLedger.MAX_NAME} 个字"
            trimmed.count { it == n } > 1 -> "名字重复"
            else -> null
        }
    }
}

/** Plain-text settlement for sharing: nets per player, then who pays whom. */
internal fun settlementText(title: String, ledger: PartyLedger): String {
    val names = ledger.playerList.associate { it.id to it.name }
    val nets = ledger.nets(includePot = true)
    return buildString {
        append(title).append(" · ").append(ledger.mode.label).append("结算\n")
        if (ledger.potOpen) append("底池 ${ledger.pot} 尚未收，按退回计算\n")
        nets.forEach { (id, n) -> append(names[id]).append("  ").append(if (n > 0) "+$n" else "$n").append('\n') }
        val pays = ledger.transfers()
        if (pays.isEmpty()) append("大家持平，无需转账")
        else pays.forEach { append(names[it.from]).append(" 付给 ").append(names[it.to]).append(" ").append(it.amount).append('\n') }
    }.trimEnd()
}
