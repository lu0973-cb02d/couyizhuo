package com.kc.board.net

import com.kc.board.shared.deal.DealGames
import com.kc.board.shared.deal.doudizhu.DoudizhuComputer
import com.kc.board.shared.deal.doudizhu.DoudizhuPhase
import com.kc.board.shared.deal.doudizhu.DoudizhuViewCodec
import com.kc.board.shared.deal.holdem.HoldemComputer
import com.kc.board.shared.deal.holdem.HoldemStreet
import com.kc.board.shared.deal.holdem.HoldemViewCodec
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaComputer
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaPhase
import com.kc.board.shared.deal.zhajinhua.ZhajinhuaViewCodec
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.score.ScoreKind
import com.kc.board.shared.table.TableGame
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class GameLink : RoomLink {
    val sent = mutableListOf<Update>()
    override fun send(bytes: ByteArray) { sent += checkNotNull(RoomWire.update(bytes)) { "undecodable frame" } }
    override fun close() {}
    fun lastView() = sent.filterIsInstance<Update.Deal>().lastOrNull()
    fun scores() = sent.filterIsInstance<Update.Scores>().lastOrNull()?.let { ScoreBook.decode(it.encoded) }
}

/**
 * Every deal game runs through the same host flow: a host and a guest play with computer fill-in, each deciding
 * only from the view their own device received, until several hands have been settled into the shared score sheet.
 */
class DealRoomGamesTest {
    private val instance = "0135789abcdef0"
    private var clock = 9_000_000L
    private var host = RoomState()
    private val queued = mutableListOf<Pair<Long, () -> Unit>>()

    private fun room(game: TableGame, seats: Int) =
        RoomAuthority("4321", game, seats, "房主", now = { clock }, instance = instance,
            rules = DealGames.defaultRules(game), fillComputers = true, random = Random(11),
            post = { delay, block -> queued += (clock + delay) to block }, onHost = { host = it }).also { it.refresh() }

    private fun join(room: RoomAuthority, name: String): GameLink {
        val link = GameLink(); val id = RoomIdentity.create()
        room.issueChallenge(link)
        val c = link.sent.filterIsInstance<Update.Challenge>().last()
        room.connect(link, Request.Join("4321", name, "", false, "p0", instance, id.publicKey, id.sign("4321", c.instance, c.nonce, "")))
        return link
    }

    private fun drain(limit: Int = 400) {
        var n = 0
        while (queued.isNotEmpty() && n++ < limit) {
            val next = queued.minBy { it.first }
            queued.remove(next)
            clock = maxOf(clock, next.first)
            next.second()
        }
    }

    /** Chips added by computer top-ups: old entries fold into `carried`, where zero-sum results cancel out. */
    private fun topUps(): Int = checkNotNull(host.scores).let { book ->
        val adjustments = book.entries.filter { it.kind == ScoreKind.ADJUST }
        assertTrue(adjustments.all { it.note == "电脑补充筹码" })
        book.carried.sum() + adjustments.sumOf { it.deltas.sum() }
    }

    /** Plays [rounds] decision rounds; [decide] turns an encoded seat view into a move (or null when not this seat's turn). */
    private fun play(game: TableGame, seats: Int, rounds: Int, decide: (String, Random) -> String?, check: (guestView: String) -> Unit = {}): RoomAuthority {
        val r = room(game, seats)
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true)); r.handle(guest, Request.Ready(true))
        assertTrue(host.canStart)
        r.start()
        assertEquals(RoomPhase.PLAYING, host.phase)
        val random = Random(5)
        // Stop once enough hands are in: if both people go broke the computers play on alone, hand after hand.
        for (round in 0 until rounds) {
            if ((host.scores?.rounds ?: 0) >= 12) break
            host.deal?.let { v -> decide(v, random)?.let { r.handle(null, Request.Act(host.matchId, host.dealRevision, it)) } }
            guest.lastView()?.let { v -> check(v.view); decide(v.view, random)?.let { r.handle(guest, Request.Act(host.matchId, v.revision, it)) } }
            drain()
        }
        val book = checkNotNull(host.scores)
        assertTrue("$game should settle several hands, got ${book.rounds}", book.rounds >= 3)
        // Only computer top-ups (logged as adjustments) add chips; everything else is zero-sum.
        assertEquals(topUps(), book.totals.sum())
        assertEquals(book.totals, checkNotNull(guest.scores()).totals)
        return r
    }

    @Test fun zhajinhuaRoomPlaysPrivatelyAndKeepsChipsBalanced() {
        var sawHidden = false
        play(TableGame.ZHAJINHUA, 4, 400, { text, random ->
            ZhajinhuaViewCodec.decode(text)?.let { ZhajinhuaComputer.decide(it, 1, random)?.encode() }
        }) { text ->
            val v = checkNotNull(ZhajinhuaViewCodec.decode(text))
            assertEquals(1, v.viewer)
            if (v.phase == ZhajinhuaPhase.BETTING && v.round == 1 && v.log.none { "比牌" in it }) {
                for (seat in v.seats) if (seat.seat != 1) assertNull("others' cards must stay hidden", seat.cards)
                sawHidden = true
            }
        }
        assertTrue(sawHidden)
        // Chips only move between seats: balances plus pot always equal the starting total.
        val view = checkNotNull(ZhajinhuaViewCodec.decode(checkNotNull(host.deal)))
        // Settled tables keep showing the pot that has already been paid out.
        val inPot = if (view.phase == ZhajinhuaPhase.SETTLED) 0 else view.pot
        assertEquals(4 * view.rules.initialBalance + topUps(), view.seats.sumOf { it.balance } + inPot)
    }

    @Test fun doudizhuRoomKeepsHandsPrivateAndScoresZeroSum() {
        var checked = 0
        play(TableGame.DOUDIZHU, 3, 600, { text, random ->
            DoudizhuViewCodec.decode(text)?.let { DoudizhuComputer.decide(it, 1, random)?.encode() }
        }) { text ->
            val v = checkNotNull(DoudizhuViewCodec.decode(text))
            assertEquals(1, v.viewer)
            if (v.phase != DoudizhuPhase.SETTLED) {
                for (seat in v.seats) assertNull("hands stay hidden until the end", seat.revealed)
                if (v.phase == DoudizhuPhase.BIDDING) assertTrue("kitty hidden while bidding", v.kitty.isEmpty())
                checked++
            }
        }
        assertTrue(checked > 0)
    }

    @Test fun holdemRoomHidesHoleCardsAndConservesChips() {
        var checked = 0
        play(TableGame.HOLDEM, 5, 600, { text, random ->
            HoldemViewCodec.decode(text)?.let { HoldemComputer.decide(it, 1, random)?.encode() }
        }) { text ->
            val v = checkNotNull(HoldemViewCodec.decode(text))
            assertEquals(1, v.viewer)
            if (v.street != HoldemStreet.SETTLED) {
                for (seat in v.seats) if (seat.seat != 1) assertNull("hole cards stay hidden before showdown", seat.cards)
                checked++
            }
        }
        assertTrue(checked > 0)
        val view = checkNotNull(HoldemViewCodec.decode(checkNotNull(host.deal)))
        // While settled the pots stay on show although the chips have already moved into the stacks.
        val inPots = if (view.street == HoldemStreet.SETTLED) 0 else view.pots.sumOf { it.amount }
        assertEquals(5 * view.rules.initialBalance + topUps(), view.seats.sumOf { it.stack } + inPots)
    }
}
