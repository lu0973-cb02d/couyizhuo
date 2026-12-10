package com.kc.board.net

import com.kc.board.shared.deal.blackjack.BlackjackRules
import com.kc.board.shared.table.TableGame
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Computer players in rooms wait a randomised, pace-dependent time before each move. */
class ComputerPaceTest {
    @Test fun delaysStayInsideEachPaceBand() {
        val random = Random(11)
        for (pace in ComputerPace.entries) {
            val (lo, hi) = when (pace) {
                ComputerPace.FAST -> 800L to 1300L
                ComputerPace.STANDARD -> 1500L to 2800L
                ComputerPace.SLOW -> 2800L to 4500L
            }
            val plain = List(400) { pace.delayFor(TableGame.HOLDEM, "c", random) }
            assertTrue("$pace call ${plain.min()}..${plain.max()}", plain.all { it in lo..hi })
            assertTrue("$pace should vary", plain.toSet().size > 20)
            // A raise, all-in or compare takes longer than any plain move.
            for ((game, move) in listOf(TableGame.HOLDEM to "r40", TableGame.HOLDEM to "a", TableGame.ZHAJINHUA to "r20", TableGame.ZHAJINHUA to "p2"))
                assertTrue("$pace $game $move", List(50) { pace.delayFor(game, move, random) }.all { it > lo })
            // Getting ready for the next hand is quicker than any decision.
            assertTrue(List(100) { pace.delayFor(TableGame.DOUDIZHU, "n", random) }.all { it <= lo })
            assertTrue(List(100) { pace.delayFor(TableGame.BLACKJACK, "n", random) }.all { it <= lo })
        }
        assertEquals(ComputerPace.STANDARD, ComputerPace.of(null))
        assertEquals(ComputerPace.SLOW, ComputerPace.of("SLOW"))
    }

    @Test fun localPrefRoundTripsAndDefaultsToStandard() {
        for (pace in ComputerPace.entries) assertEquals(pace, ComputerPace.of(pace.name))
        assertEquals(ComputerPace.STANDARD, ComputerPace.of("garbage"))
        assertEquals("computerPace", ComputerPace.PREF_KEY)
        // The standard pace never feels instant: even a quick next-hand move waits at least 750 ms.
        assertTrue(List(100) { ComputerPace.STANDARD.delayFor(TableGame.HOLDEM, "n", Random(it)) }.all { it >= 750 })
    }

    @Test fun roomComputersWaitTheirPaceBeforeMoving() {
        for (pace in ComputerPace.entries) {
            var clock = 1_000_000L
            val queued = mutableListOf<Pair<Long, () -> Unit>>()
            var host = RoomState()
            val room = RoomAuthority("1234", TableGame.BLACKJACK, 3, "房主", now = { clock }, instance = "0135789abcdef0",
                rules = BlackjackRules().encode(), fillComputers = true, pace = pace, random = Random(3),
                post = { delay, block -> queued += (clock + delay) to block }, onHost = { host = it }).also { it.refresh() }
            room.handle(null, Request.Ready(true))
            room.start()
            assertEquals(RoomPhase.PLAYING, host.phase)
            val revision = host.dealRevision
            // The computers bet one at a time, each after its own pause; none moves early.
            var moves = 0
            while (queued.isNotEmpty() && moves < 2) {
                val next = queued.minBy { it.first }
                queued.remove(next)
                val waited = next.first - clock
                clock = next.first
                val before = host.dealRevision
                next.second()
                if (host.dealRevision != before) {
                    moves++
                    assertTrue("$pace waited $waited", waited >= if (pace == ComputerPace.FAST) 800 else 1500)
                }
            }
            assertEquals(revision + 2, host.dealRevision)
        }
    }
}
