package com.kc.board.shared.deal.zhajinhua

import com.kc.board.shared.deal.Card
import com.kc.board.shared.deal.DealText

private const val NO_CARDS = "-"

/** 视图的文本形式；看不到的牌写作 "-"。 */
fun ZhajinhuaView.encode(): String {
    val w = DealText.Writer().raw("ZJV1").text(rules.encode()).int(viewer).int(revision).int(hand)
        .int(phase.ordinal).int(dealer).int(active).int(round).int(unit).int(pot).int(callCost)
        .raw(actions.joinToString(DealText.LIST.toString()) { it.encode() })
        .text(log.joinToString("\n"))
        .int(winner).ints(lastResults).int(seats.size)
    for (s in seats) {
        w.int(s.seat).int(s.balance).bool(s.inHand).bool(s.folded).bool(s.lost).bool(s.seen).int(s.stake)
            .raw(s.cards?.let { if (it.isEmpty()) "" else Card.encodeAll(it) } ?: NO_CARDS)
            .bool(s.handName != null).text(s.handName ?: "")
            .bool(s.broke).bool(s.ready)
    }
    return w.toString()
}

object ZhajinhuaViewCodec {
    fun decode(text: String): ZhajinhuaView? = runCatching {
        val r = DealText.Reader(text)
        require(r.raw() == "ZJV1")
        val rules = requireNotNull(ZhajinhuaRules.decode(r.text()))
        val viewer = r.int(-1..5)
        val revision = r.int(0..Int.MAX_VALUE)
        val hand = r.int(1..Int.MAX_VALUE)
        val phase = ZhajinhuaPhase.entries[r.int(0..ZhajinhuaPhase.entries.lastIndex)]
        val dealer = r.int(0..5)
        val active = r.int(-1..5)
        val round = r.int(1..rules.maxRounds)
        val unit = r.int(rules.ante..rules.maxUnit)
        val pot = r.int(0..Int.MAX_VALUE)
        val callCost = r.int(0..Int.MAX_VALUE)
        val actionText = r.raw()
        val actions = if (actionText.isEmpty()) emptyList() else
            actionText.split(DealText.LIST).map { requireNotNull(ZhajinhuaMove.decode(it)) }
        val logText = r.text()
        val log = if (logText.isEmpty()) emptyList() else logText.split("\n")
        require(log.size <= 12)
        val winner = r.int(-1..5)
        val lastResults = r.ints()
        val n = r.int(2..6)
        val seats = List(n) { i ->
            val seat = r.int(0..5)
            require(seat == i)
            val balance = r.int(0..Int.MAX_VALUE)
            val inHand = r.bool()
            val folded = r.bool()
            val lost = r.bool()
            val seen = r.bool()
            val stake = r.int(0..Int.MAX_VALUE)
            val cardsText = r.raw()
            val cards = if (cardsText == NO_CARDS) null else requireNotNull(Card.decodeAll(cardsText))
            require(cards == null || cards.size == 3)
            val hasName = r.bool()
            val handName = r.text()
            require(hasName == (cards != null))
            val broke = r.bool()
            val ready = r.bool()
            ZhajinhuaSeatView(seat, balance, inHand, folded, lost, seen, stake, cards,
                if (hasName) handName else null, broke, ready)
        }
        r.end()
        require(viewer < n && dealer < n && active < n && winner < n)
        require(lastResults.isEmpty() || lastResults.size == n)
        require(phase == ZhajinhuaPhase.BETTING || (active == -1 && callCost == 0))
        ZhajinhuaView(rules, viewer, revision, hand, phase, dealer, seats, active, round, unit, pot, callCost,
            actions, log, winner, lastResults)
    }.getOrNull()
}
