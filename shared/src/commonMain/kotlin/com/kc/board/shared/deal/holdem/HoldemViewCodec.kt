package com.kc.board.shared.deal.holdem

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText

private const val NO_CARDS = "-"

/** 视图的文本形式；看不到的底牌写作 "-"。 */
fun HoldemView.encode(): String {
    val w = DealText.Writer().raw("HEV1").text(rules.encode()).int(viewer).int(revision).int(hand)
        .int(street.ordinal).int(dealer).int(smallBlindSeat).int(bigBlindSeat).int(smallBlind).int(bigBlind)
        .cards(board).int(active).int(toCall).int(minRaiseTo).int(maxRaiseTo)
        .raw(actions.joinToString(DealText.LIST.toString()) { it.encode() })
        .text(log.joinToString("\n")).text(results.joinToString("\n")).ints(lastResults)
        .int(pots.size)
    for (p in pots) w.int(p.amount).ints(p.eligible)
    w.int(seats.size)
    for (s in seats) {
        w.int(s.seat).int(s.stack).bool(s.inHand).bool(s.folded).bool(s.allIn).int(s.streetBet).int(s.handBet)
            .raw(s.cards?.let { Card.encodeAll(it) } ?: NO_CARDS)
            .bool(s.handName != null).text(s.handName ?: "")
            .bool(s.lastAction != null).text(s.lastAction ?: "")
            .bool(s.broke).bool(s.ready)
    }
    return w.toString()
}

object HoldemViewCodec {
    fun decode(text: String): HoldemView? = runCatching {
        val r = DealText.Reader(text)
        require(r.raw() == "HEV1")
        val rules = requireNotNull(HoldemRules.decode(r.text()))
        val viewer = r.int(-1..8)
        val revision = r.int(0..Int.MAX_VALUE)
        val hand = r.int(1..Int.MAX_VALUE)
        val street = HoldemStreet.entries[r.int(0..HoldemStreet.entries.lastIndex)]
        val dealer = r.int(0..8)
        val sbSeat = r.int(0..8)
        val bbSeat = r.int(0..8)
        val smallBlind = r.int(1..Int.MAX_VALUE)
        val bigBlind = r.int(1..Int.MAX_VALUE)
        val board = r.cards()
        require(board.size <= 5 && board.toSet().size == board.size)
        val active = r.int(-1..8)
        val toCall = r.int(0..Int.MAX_VALUE)
        val minRaiseTo = r.int(0..Int.MAX_VALUE)
        val maxRaiseTo = r.int(0..Int.MAX_VALUE)
        val actionText = r.raw()
        val actions = if (actionText.isEmpty()) emptyList() else
            actionText.split(DealText.LIST).map { requireNotNull(HoldemMove.decode(it)) }
        val logText = r.text()
        val log = if (logText.isEmpty()) emptyList() else logText.split("\n")
        require(log.size <= 12)
        val resText = r.text()
        val results = if (resText.isEmpty()) emptyList() else resText.split("\n")
        val lastResults = r.ints()
        val potCount = r.int(0..64)
        val pots = List(potCount) { HoldemPot(r.int(0..Int.MAX_VALUE), r.ints()) }
        val n = r.int(2..9)
        val seats = List(n) { i ->
            val seat = r.int(0..8)
            require(seat == i)
            val stack = r.int(0..Int.MAX_VALUE)
            val inHand = r.bool()
            val folded = r.bool()
            val allIn = r.bool()
            val streetBet = r.int(0..Int.MAX_VALUE)
            val handBet = r.int(0..Int.MAX_VALUE)
            val cardsText = r.raw()
            val cards = if (cardsText == NO_CARDS) null else requireNotNull(Card.decodeAll(cardsText))
            require(cards == null || cards.size == 2)
            val hasName = r.bool()
            val handName = r.text()
            require(!hasName || cards != null)
            require(hasName || handName.isEmpty())
            val hasAct = r.bool()
            val act = r.text()
            require(hasAct || act.isEmpty())
            val broke = r.bool()
            val ready = r.bool()
            HoldemSeatView(seat, stack, inHand, folded, allIn, streetBet, handBet, cards,
                if (hasName) handName else null, if (hasAct) act else null, broke, ready)
        }
        r.end()
        require(viewer < n && dealer < n && sbSeat < n && bbSeat < n && active < n)
        require(smallBlind <= bigBlind)
        require(pots.all { p -> p.eligible.all { it in 0 until n } })
        require(lastResults.isEmpty() || (lastResults.size == n && lastResults.sum() == 0))
        require(minRaiseTo <= maxRaiseTo)
        val settled = street == HoldemStreet.SETTLED
        require(!settled || (active == -1 && toCall == 0 && minRaiseTo == 0))
        require(settled || (results.isEmpty() && lastResults.isEmpty()))
        require(active != -1 || (toCall == 0 && minRaiseTo == 0))
        HoldemView(rules, viewer, revision, hand, street, dealer, sbSeat, bbSeat, smallBlind, bigBlind, board,
            seats, active, pots, toCall, minRaiseTo, maxRaiseTo, actions, log, results, lastResults)
    }.getOrNull()
}
