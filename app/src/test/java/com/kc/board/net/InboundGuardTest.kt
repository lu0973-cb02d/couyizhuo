package com.kc.board.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundGuardTest {
    private var clock = 0L

    @Test fun clientRateIsCappedPerSecondAndResetsAfterWindow() {
        val guard = InboundGuard(10, 100) { clock }
        repeat(10) { assertTrue(guard.rate()) }
        assertFalse("11th frame in one second must be refused", guard.rate())
        clock += 1_000_000_001L
        assertTrue(guard.rate())
    }

    @Test fun unprocessedFramesAreCapped() {
        val guard = InboundGuard(1000, 5) { clock }
        repeat(5) { assertTrue(guard.reserve()) }
        assertFalse("frames not yet handled by the main thread are bounded", guard.reserve())
        assertEquals(5, guard.pendingCount())
        guard.release()
        assertTrue(guard.reserve())
    }

    @Test fun releaseNeverGoesNegative() {
        val guard = InboundGuard(10, 2) { clock }
        guard.release(); guard.release()
        assertEquals(0, guard.pendingCount())
        assertTrue(guard.reserve()); assertTrue(guard.reserve()); assertFalse(guard.reserve())
    }

    @Test fun clientAndHostProfilesHaveFiniteLimits() {
        assertTrue(InboundGuard.CLIENT_RATE in 1..1000 && InboundGuard.CLIENT_PENDING in 1..1024)
        assertTrue(InboundGuard.HOST_RATE <= InboundGuard.CLIENT_RATE)
        // The client must still absorb a 256-step replay burst.
        assertTrue(InboundGuard.CLIENT_PENDING >= 256)
    }
}
