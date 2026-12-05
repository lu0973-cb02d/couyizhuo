package com.kc.board.shared.deal.doudizhu

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText

private const val NONE = "-"

private fun cardsOrNone(cards: List<Card>?): String = cards?.let { Card.encodeAll(it) } ?: NONE

private fun decodeCardsOrNone(text: String): List<Card>? =
    if (text == NONE) null else requireNotNull(Card.decodeAll(text))

/** Wire form of a view. Other seats' hands never appear; a missing list is written as "-". */
fun DoudizhuView.encode(): String {
    val w = DealText.Writer().raw("DZV1").text(rules.encode()).int(viewer).int(revision).int(hand).int(phase.ordinal)
    w.int(seats.size)
    for (s in seats) {
        w.int(s.seat).int(s.score).int(s.cardCount).bool(s.landlord).int(s.bid ?: -1)
            .raw(cardsOrNone(s.lastPlay)).raw(cardsOrNone(s.revealed)).bool(s.ready)
    }
    w.cards(myCards).cards(kitty).int(landlord).int(active).int(bid).int(multiple).int(bombs)
    w.raw(lead?.let { "${it.type.ordinal}:${it.rank}:${it.length}:${Card.encodeAll(it.cards)}" } ?: NONE)
    w.int(leadSeat).ints(unseen)
    w.raw(actions.joinToString(DealText.LIST.toString()) { it.encode() })
    w.bool(canPass).int(log.size)
    for (l in log) w.text(l)
    w.bool(landlordWon).bool(spring).ints(lastResults)
    return w.toString()
}

object DoudizhuViewCodec {
    fun decode(text: String): DoudizhuView? = runCatching {
        val r = DealText.Reader(text)
        require(r.raw() == "DZV1")
        val rules = requireNotNull(DoudizhuRules.decode(r.text()))
        val viewer = r.int(-1..2)
        val revision = r.int(0..Int.MAX_VALUE)
        val hand = r.int(1..Int.MAX_VALUE)
        val phase = DoudizhuPhase.entries[r.int(0..DoudizhuPhase.entries.lastIndex)]
        val n = r.int(3..3)
        val seats = List(n) { i ->
            val seat = r.int(0..2)
            require(seat == i)
            val score = r.int()
            val cardCount = r.int(-1..20)
            val landlord = r.bool()
            val bid = r.int(-1..3)
            val lastPlay = decodeCardsOrNone(r.raw())
            val revealed = decodeCardsOrNone(r.raw())
            val ready = r.bool()
            DoudizhuSeatView(seat, score, cardCount, landlord, bid.takeIf { it >= 0 }, lastPlay, revealed, ready)
        }
        val myCards = r.cards()
        val kitty = r.cards()
        require(kitty.size == 0 || kitty.size == 3)
        val landlord = r.int(-1..2)
        val active = r.int(-1..2)
        val bid = r.int(0..3)
        val multiple = r.int(1..Int.MAX_VALUE)
        val bombs = r.int(0..20)
        val leadText = r.raw()
        val lead = if (leadText == NONE) null else {
            val p = leadText.split(':')
            require(p.size == 4)
            val type = DoudizhuPlayType.entries[p[0].toInt()]
            val cards = requireNotNull(Card.decodeAll(p[3]))
            val play = requireNotNull(DoudizhuPatterns.classify(cards))
            require(play.type == type && play.rank == p[1].toInt() && play.length == p[2].toInt())
            play
        }
        val leadSeat = r.int(-1..2)
        val unseen = r.ints()
        require(unseen.isEmpty() || (unseen.size == 15 && unseen.all { it in 0..4 }))
        val actionText = r.raw()
        val actions = if (actionText.isEmpty()) emptyList() else
            actionText.split(DealText.LIST).map { requireNotNull(DoudizhuMove.decode(it)) }
        require(actions.none { it is DoudizhuMove.Play })
        val canPass = r.bool()
        val logN = r.int(0..12)
        val log = List(logN) { r.text() }
        val landlordWon = r.bool()
        val spring = r.bool()
        val lastResults = r.ints()
        r.end()
        require(lastResults.isEmpty() || lastResults.size == 3)
        require((lead == null) == (leadSeat == -1))
        DoudizhuView(rules, viewer, revision, hand, phase, seats, myCards, kitty, landlord, active, bid, multiple,
            bombs, lead, leadSeat, unseen, actions, canPass, log, landlordWon, spring, lastResults)
    }.getOrNull()
}
