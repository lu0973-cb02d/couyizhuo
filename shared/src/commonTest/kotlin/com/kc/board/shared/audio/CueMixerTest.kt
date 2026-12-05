package com.kc.board.shared.audio

import kotlin.test.*

class CueMixerTest {
    private class Output {
        val played = mutableListOf<Pair<StudioCue, Float>>()
        val stopped = mutableListOf<Int>()
        var accept = true
        val mixer = CueMixer({ cue, level ->
            if (accept) {
                played += cue to level
                played.size
            } else 0
        }, stopped::add)
        fun play(cue: StudioCue, time: Long = 0) = mixer.play(cue, time, 1f)
    }

    @Test fun zeroOrInvalidVolumeNeverTouchesTheOutput() {
        val o = Output()
        for (v in listOf(0f, -.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertFalse(o.mixer.play(StudioCue.PLACE_SELF, 0, v))
        }
        assertTrue(o.played.isEmpty())
        assertTrue(o.mixer.play(StudioCue.PLACE_SELF, 5, 3f))
        assertEquals(1f, o.played.last().second)
    }

    @Test fun notificationsLeaveThreeStreamsForTheBoard() {
        val o = Output()
        for (cue in listOf(StudioCue.SCAN_OK, StudioCue.ROLE_CHANGED, StudioCue.SCAN_INVALID))
            assertTrue(o.play(cue))
        assertFalse(o.play(StudioCue.MEMBER_LEFT))
        for (cue in listOf(StudioCue.PLACE_SELF, StudioCue.PLACE_OPPONENT, StudioCue.WIN_LINE))
            assertTrue(o.play(cue))
        assertTrue(o.stopped.isEmpty())
    }

    @Test fun preferTheOldestLowestPriorityWithoutInterruptingTheBoard() {
        val o = Output()
        listOf(StudioCue.PLACE_SELF, StudioCue.SCAN_INVALID, StudioCue.MEMBER_JOINED,
            StudioCue.MEMBER_LEFT).forEach { assertTrue(o.play(it)) }
        assertTrue(o.play(StudioCue.SCAN_OK))
        assertEquals(listOf(3), o.stopped)
    }

    @Test fun retriggerAtMostThreeVoicesAndPreserveThemOnLoadFailure() {
        val o = Output()
        repeat(3) { assertTrue(o.play(StudioCue.PLACE_SELF, it.toLong())) }
        o.accept = false
        assertFalse(o.play(StudioCue.PLACE_SELF, 9))
        assertTrue(o.stopped.isEmpty())
        o.accept = true
        assertTrue(o.play(StudioCue.PLACE_SELF, 10))
        assertEquals(listOf(1), o.stopped)
        o.mixer.stopAll()
        assertEquals(listOf(1, 2, 3, 4), o.stopped)
    }

    @Test fun winLineSoftensOnlyLowPriorityCuesAndExpires() {
        val o = Output()
        o.play(StudioCue.WIN_LINE_REDUCED)
        assertTrue(o.play(StudioCue.MEMBER_JOINED, 10))
        assertEquals(StudioCue.MEMBER_JOINED.gain * 0.39810717f, o.played.last().second, .00001f)
        o.play(StudioCue.RESULT_FIVE, 12)
        assertEquals(StudioCue.RESULT_FIVE.gain, o.played.last().second, .00001f)
        o.play(StudioCue.MEMBER_JOINED, 300)
        assertEquals(StudioCue.MEMBER_JOINED.gain, o.played.last().second, .00001f)
    }
}
