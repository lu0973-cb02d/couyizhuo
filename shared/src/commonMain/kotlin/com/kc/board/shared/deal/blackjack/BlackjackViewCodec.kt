package com.kc.board.shared.deal.blackjack

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText

private const val HIDDEN = "??"

private fun bit(b: Boolean) = if (b) "1" else "0"

private fun BlackjackHandView.encodeHand(): String =
    "${Card.encodeAll(cards)}:$bet:${bit(doubled)}${bit(fromSplit)}${bit(finished)}${bit(surrendered)}" +
        ":${outcome?.ordinal ?: "-"}:$net"

private fun decodeHand(text: String): BlackjackHandView {
    val p = text.split(':')
    require(p.size == 5 && p[2].length == 4 && p[2].all { it == '0' || it == '1' })
    val f = p[2]
    return BlackjackHandView(
        cards = requireNotNull(Card.decodeAll(p[0])),
        bet = p[1].toInt(),
        doubled = f[0] == '1', fromSplit = f[1] == '1', finished = f[2] == '1', surrendered = f[3] == '1',
        outcome = if (p[3] == "-") null else HandOutcome.entries[p[3].toInt()],
        net = p[4].toInt(),
    )
}

/** Wire form of a view; the hidden dealer card is written as "??". */
fun BlackjackView.encode(): String {
    val w = DealText.Writer().raw("BJV1").text(rules.encode()).int(viewer).int(revision).int(hand)
        .int(phase.ordinal).raw(dealer.joinToString("") { it?.encode() ?: HIDDEN })
        .int(activeSeat).int(activeHand).int(shoeRemaining).int(shoeTotal).bool(reshuffled)
        .raw(actions.joinToString(DealText.LIST.toString()) { it.encode() })
        .ints(lastResults).bool(showingLast).int(runningCount).int(seats.size)
    for (s in seats) {
        w.int(s.seat).int(s.balance).int(s.pendingBet ?: -1).int(s.insurance ?: -1).bool(s.broke).int(s.hands.size)
        for (h in s.hands) w.raw(h.encodeHand())
    }
    // Appended only while settled so views of the other phases stay readable by clients that predate "next hand".
    if (phase == BlackjackPhase.SETTLED) w.ints(seats.map { if (it.ready) 1 else 0 })
    return w.toString()
}

object BlackjackViewCodec {
    fun decode(text: String): BlackjackView? = runCatching {
        val r = DealText.Reader(text)
        require(r.raw() == "BJV1")
        val rules = requireNotNull(BlackjackRules.decode(r.text()))
        val viewer = r.int(-1..4)
        val revision = r.int(0..Int.MAX_VALUE)
        val hand = r.int(1..Int.MAX_VALUE)
        val phase = BlackjackPhase.entries[r.int(0..BlackjackPhase.entries.lastIndex)]
        val dealerText = r.raw()
        require(dealerText.length % 2 == 0)
        val dealer = dealerText.chunked(2).map { if (it == HIDDEN) null else requireNotNull(Card.decode(it)) }
        val activeSeat = r.int(-1..4)
        val activeHand = r.int(-1..3)
        val shoeRemaining = r.int(0..Int.MAX_VALUE)
        val shoeTotal = r.int(0..Int.MAX_VALUE)
        val reshuffled = r.bool()
        val actionText = r.raw()
        val actions = if (actionText.isEmpty()) emptyList() else
            actionText.split(DealText.LIST).map { requireNotNull(BlackjackMove.decode(it)) }
        val lastResults = r.ints()
        val showingLast = r.bool()
        val runningCount = r.int()
        val n = r.int(1..5)
        val seats = List(n) {
            val seat = r.int(0..4)
            val balance = r.int(0..Int.MAX_VALUE)
            val pb = r.int(-1..Int.MAX_VALUE)
            val ins = r.int(-1..Int.MAX_VALUE)
            val broke = r.bool()
            val hc = r.int(0..4)
            BlackjackSeatView(seat, balance, if (pb < 0) null else pb, List(hc) { decodeHand(r.raw()) },
                if (ins < 0) null else ins, broke)
        }.let { list ->
            if (!r.more()) list else {
                val flags = r.ints()
                require(flags.size == n && flags.all { it == 0 || it == 1 })
                list.mapIndexed { i, s -> s.copy(ready = flags[i] == 1) }
            }
        }
        r.end()
        require(viewer < n && lastResults.let { it.isEmpty() || it.size == n })
        BlackjackView(rules, viewer, revision, hand, phase, dealer, seats, activeSeat, activeHand,
            shoeRemaining, shoeTotal, reshuffled, actions, lastResults, showingLast, runningCount)
    }.getOrNull()
}
