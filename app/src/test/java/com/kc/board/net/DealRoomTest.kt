package com.kc.board.net

import com.kc.board.shared.deal.blackjack.BlackjackMove
import com.kc.board.shared.deal.blackjack.BlackjackPhase
import com.kc.board.shared.deal.blackjack.BlackjackRules
import com.kc.board.shared.deal.blackjack.BlackjackViewCodec
import com.kc.board.shared.score.ScoreBook
import com.kc.board.shared.score.ScoreKind
import com.kc.board.shared.table.TableGame
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class DealLink : RoomLink {
    val sent = mutableListOf<Update>()
    override fun send(bytes: ByteArray) { sent += checkNotNull(RoomWire.update(bytes)) { "undecodable frame" } }
    override fun close() {}
    fun views() = sent.filterIsInstance<Update.Deal>()
    fun scores() = sent.filterIsInstance<Update.Scores>().lastOrNull()?.let { ScoreBook.decode(it.encoded) }
}

/** Host-side deal-game flow: computer fill-in, per-seat views, stand-ins, timers and the score sheet. */
class DealRoomTest {
    private val instance = "0135789abcdef0"
    private var clock = 5_000_000L
    private var host = RoomState()
    private val queued = mutableListOf<Pair<Long, () -> Unit>>()

    private fun room(seats: Int = 3, rules: BlackjackRules = BlackjackRules(), fill: Boolean = true) =
        RoomAuthority("1234", TableGame.BLACKJACK, seats, "房主", now = { clock }, instance = instance,
            rules = rules.encode(), fillComputers = fill, random = Random(7),
            post = { delay, block -> queued += (clock + delay) to block }, onHost = { host = it }).also { it.refresh() }

    private fun join(room: RoomAuthority, name: String, watching: Boolean = false): DealLink {
        val link = DealLink(); val id = RoomIdentity.create()
        room.issueChallenge(link)
        val c = link.sent.filterIsInstance<Update.Challenge>().last()
        room.connect(link, Request.Join("1234", name, "", watching, "p0", instance, id.publicKey, id.sign("1234", c.instance, c.nonce, "")))
        return link
    }

    /** Runs scheduled computer moves until none are due, advancing the clock as the host thread would. */
    private fun drain(limit: Int = 500) {
        var n = 0
        while (queued.isNotEmpty() && n++ < limit) {
            val next = queued.minBy { it.first }
            queued.remove(next)
            clock = maxOf(clock, next.first)
            next.second()
        }
    }

    private fun hostView() = checkNotNull(BlackjackViewCodec.decode(checkNotNull(host.deal)))

    @Test fun fillInStartsWithComputersAndSendsEachSeatItsOwnView() {
        val r = room(seats = 3)
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true))
        r.handle(guestLink(r, guest), Request.Ready(true))
        assertTrue(host.canStart)
        r.start()
        assertEquals(RoomPhase.PLAYING, host.phase)
        assertEquals(setOf(2), host.computers)
        val first = guest.views().last()
        val guestView = checkNotNull(BlackjackViewCodec.decode(first.view))
        assertEquals(1, guestView.viewer)
        assertEquals(BlackjackPhase.BETTING, guestView.phase)
        // Host and guest bet; the computer seat bets on its own.
        r.handle(null, Request.Act(host.matchId, host.dealRevision, BlackjackMove.Bet(20).encode()))
        r.handle(guestLink(r, guest), Request.Act(host.matchId, guest.views().last().revision, BlackjackMove.Bet(10).encode()))
        drain()
        val dealt = checkNotNull(BlackjackViewCodec.decode(guest.views().last().view))
        assertTrue("cards should have been dealt", dealt.phase != BlackjackPhase.BETTING)
        if (dealt.phase == BlackjackPhase.PLAYING || dealt.phase == BlackjackPhase.INSURANCE)
            assertNull("hole card must stay hidden from players", dealt.dealer[1])
        val spectatorSafe = checkNotNull(BlackjackViewCodec.decode(guest.views().last().view))
        assertEquals(2, spectatorSafe.dealer.size)
    }

    @Test fun staleRevisionIsRejectedWithFreshView() {
        val r = room(seats = 2)
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true)); r.handle(guestLink(r, guest), Request.Ready(true))
        r.start()
        val before = guest.views().size
        r.handle(guestLink(r, guest), Request.Act(host.matchId, 999, BlackjackMove.Bet(10).encode()))
        assertTrue(guest.sent.filterIsInstance<Update.Error>().any { it.reason.contains("牌面已更新") })
        assertTrue(guest.views().size > before)
    }

    @Test fun handsSettleIntoScoresAndHostTopUpMovesChips() {
        val r = room(seats = 2, rules = BlackjackRules(insurance = false, lateSurrender = false))
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true)); r.handle(guestLink(r, guest), Request.Ready(true))
        r.start()
        fun step() {
            val v = hostView()
            val move = when {
                BlackjackMove.Bet(10) in v.actions || v.actions.any { it is BlackjackMove.Bet } -> BlackjackMove.Bet(10)
                BlackjackMove.Stand in v.actions -> BlackjackMove.Stand
                BlackjackMove.Next in v.actions -> BlackjackMove.Next
                else -> null
            }
            if (move != null) r.handle(null, Request.Act(host.matchId, host.dealRevision, move.encode()))
            val g = checkNotNull(BlackjackViewCodec.decode(guest.views().last().view))
            val gm = when {
                g.actions.any { it is BlackjackMove.Bet } -> BlackjackMove.Bet(10)
                BlackjackMove.Stand in g.actions -> BlackjackMove.Stand
                BlackjackMove.Next in g.actions -> BlackjackMove.Next
                else -> null
            }
            if (gm != null) r.handle(guestLink(r, guest), Request.Act(host.matchId, g.revision, gm.encode()))
            drain()
        }
        repeat(40) { step() }
        // Stop on a settled hand so no stake is still on the felt when balances are compared with the score book.
        var guard = 0
        while (hostView().phase != BlackjackPhase.SETTLED && guard++ < 40) step()
        assertEquals(BlackjackPhase.SETTLED, hostView().phase)
        val book = checkNotNull(host.scores)
        assertTrue("several hands should have been settled", book.rounds >= 3)
        assertEquals(book.totals, checkNotNull(guest.scores()).totals)
        // Totals are chip changes: balance = initial + net.
        assertEquals(1000 + book.totals[1], hostView().seats[1].balance)
        r.handle(null, Request.Adjust(1, 300, "补充筹码"))
        assertEquals(ScoreKind.ADJUST, checkNotNull(host.scores).entries.last().kind)
        assertEquals(1000 + checkNotNull(host.scores).totals[1], hostView().seats[1].balance)
        // Only the moderator may adjust.
        r.handle(guestLink(r, guest), Request.Adjust(0, 100, "作弊"))
        assertTrue(guest.sent.filterIsInstance<Update.Error>().any { it.reason.contains("只有房主") })
    }

    @Test fun offlinePlayerIsStoodInAndActionTimerMovesSlowSeats() {
        val r = room(seats = 2, rules = BlackjackRules(actionSeconds = 15))
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true)); r.handle(guestLink(r, guest), Request.Ready(true))
        r.start()
        val link = guestLink(r, guest)!!
        r.disconnect(link)
        clock += RoomAuthority.STAND_IN_DELAY + 1; r.tick(); drain()
        assertTrue(1 in host.computers)
        // The host never bets: after the timer the minimum bet is placed for it.
        clock += 16_000; r.tick(); drain()
        val v = hostView()
        assertFalse("table should have moved past betting", v.phase == BlackjackPhase.BETTING && v.seats[0].pendingBet == null)
    }

    @Test fun settledTableWaitsForNextHandAndStandInsReadyUpForDroppedSeats() {
        val r = room(seats = 2, rules = BlackjackRules(insurance = false, lateSurrender = false))
        val guest = join(r, "小明")
        r.handle(null, Request.Ready(true)); r.handle(guestLink(r, guest), Request.Ready(true))
        r.start()
        r.disconnect(guestLink(r, guest)!!)
        clock += RoomAuthority.STAND_IN_DELAY + 1; r.tick(); drain()
        assertTrue(1 in host.computers)
        var settled = false
        repeat(40) {
            val v = hostView()
            if (v.phase == BlackjackPhase.SETTLED) settled = true
            if (settled) return@repeat
            val move = when {
                v.actions.any { it is BlackjackMove.Bet } -> BlackjackMove.Bet(10)
                BlackjackMove.Stand in v.actions -> BlackjackMove.Stand
                else -> null
            }
            if (move != null) r.handle(null, Request.Act(host.matchId, host.dealRevision, move.encode()))
            drain()
        }
        // The hand stays on the table with the result until the host presses next hand ...
        drain()
        val done = hostView()
        assertEquals(BlackjackPhase.SETTLED, done.phase)
        assertEquals(listOf(BlackjackMove.Next), done.actions)
        assertTrue(done.dealer.isNotEmpty())
        // ... while the dropped player's seat is readied by the computer standing in for it.
        assertTrue("stand-in should be ready", done.seats[1].ready)
        assertFalse(done.seats[0].ready)
        r.handle(null, Request.Act(host.matchId, host.dealRevision, BlackjackMove.Next.encode()))
        drain()
        val next = hostView()
        assertEquals(BlackjackPhase.BETTING, next.phase)
        assertTrue(next.dealer.isEmpty())
        assertTrue(next.seats.all { it.hands.isEmpty() })
    }

    @Test fun watcherCanTakeOverComputerSeatMidSitting() {
        val r = room(seats = 3)
        r.handle(null, Request.Ready(true))
        r.start()
        assertEquals(setOf(1, 2), host.computers)
        val watcher = join(r, "旁观", watching = true)
        r.handle(guestLink(r, watcher), Request.TakeOver(2))
        assertEquals(setOf(1), host.computers)
        assertEquals(2, checkNotNull(BlackjackViewCodec.decode(watcher.views().last().view)).viewer)
    }

    @Test fun wireRoundTripsDealMessages() {
        for (p in listOf(Request.Act(3, 41, "b25"), Request.Adjust(4, -150, "更正"), Request.ResetScores))
            assertEquals(p, RoomWire.request(RoomWire.encode(p)))
        val scores = ScoreBook(listOf("甲", "乙")).also { it.record(listOf(10, -10), "第 1 手", 1L) }.encode()
        for (u in listOf(Update.Deal(2, 9, "view|text"), Update.Scores(scores)))
            assertEquals(u, RoomWire.update(RoomWire.encode(u)))
        val roster = RoomState(phase = RoomPhase.LOBBY, roomCode = "1234", instance = instance, game = TableGame.BLACKJACK, seats = 5,
            rules = BlackjackRules().encode(), computers = setOf(1, 4), fillComputers = true)
        val decoded = RoomWire.update(RoomWire.encode(Update.Roster(1, "00000000-0000-0000-0000-000000000000", roster))) as Update.Roster
        assertEquals(setOf(1, 4), decoded.state.computers)
        assertEquals(5, decoded.state.seats)
        assertTrue(decoded.state.fillComputers)
        assertNotNull(BlackjackRules.decode(decoded.state.rules))
    }

    /** RoomAuthority identifies members by link; the test keeps one link per guest. */
    private fun guestLink(r: RoomAuthority, link: DealLink): RoomLink? = link.takeIf { r.connected(it) }

    // ---- AI model in the filled seats ----

    @Test fun aiModelPlaysTheFilledSeatAndBuiltInStepsInWhenItFails() {
        val asked = mutableListOf<Pair<Int, (String?) -> Unit>>()
        val r = RoomAuthority("1234", TableGame.BLACKJACK, 2, "房主", now = { clock }, instance = instance,
            rules = BlackjackRules().encode(), fillComputers = true, random = Random(7),
            post = { delay, block -> queued += (clock + delay) to block },
            aiBrain = { seat, view, answer -> assertNotNull(BlackjackViewCodec.decode(view)); asked += seat to answer },
            onHost = { host = it }).also { it.refresh() }
        r.handle(null, Request.Ready(true))
        r.start()
        assertEquals(setOf(1), host.computers)
        drain()
        // The model is asked for seat 1's bet, once, however often the table is looked at meanwhile.
        assertEquals(listOf(1), asked.map { it.first })
        r.handle(null, Request.Act(host.matchId, host.dealRevision, BlackjackMove.Bet(20).encode()))
        drain()
        assertEquals(1, asked.size)
        // Its answer is played as it stands…
        asked.removeAt(0).second(BlackjackMove.Bet(30).encode())
        drain()
        val bets = checkNotNull(BlackjackViewCodec.decode(checkNotNull(host.deal))).seats.first { it.seat == 1 }
        assertTrue("the model's bet of 30 should stand", bets.pendingBet == 30 || bets.hands.any { it.bet == 30 })
        // …and a failed answer hands the step to the built-in computer, so the game never stalls.
        while (asked.isNotEmpty()) { asked.removeAt(0).second(null); drain() }
        assertTrue(host.deal != null)
    }
}
