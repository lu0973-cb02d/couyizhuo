package com.kc.board.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closing the keyboard never closes a sheet; a swipe down always does. */
class SheetCloseWatchTest {
    private var now = 10_000L
    private val watch = SheetCloseWatch { now }

    @Test fun backWithNoKeyboardAboutCloses() {
        assertTrue(watch.mayClose(keepOpen = false))
    }

    @Test fun backWhileTheKeyboardIsUpOnlyDropsIt() {
        watch.keyboard(true)
        assertFalse(watch.mayClose(keepOpen = false))
    }

    @Test fun backRightAfterTheKeyboardWentDownIsIgnoredThenAllowed() {
        watch.keyboard(true)
        now += 2_000
        watch.keyboard(false)
        now += 100
        assertFalse("a keyboard's hide key passing Back on", watch.mayClose(keepOpen = false))
        now += SheetCloseWatch.KEYBOARD_MS
        assertTrue("a deliberate Back later", watch.mayClose(keepOpen = false))
    }

    @Test fun theHideKeyStartsTheGraceEvenBeforeTheInsetsCatchUp() {
        watch.keyboardClosed()
        now += 300
        assertFalse(watch.mayClose(keepOpen = false))
    }

    @Test fun aSwipeClosesEvenAKeptOpenFormAndWithTheKeyboardUp() {
        watch.keyboard(true)
        watch.swiped()
        now += 400
        assertTrue(watch.mayClose(keepOpen = true))
        now += SheetCloseWatch.SWIPE_MS
        assertFalse("the swipe is long over", watch.mayClose(keepOpen = true))
    }

    @Test fun aKeptOpenFormIgnoresBackAtAnyTime() {
        now += 60_000
        assertFalse(watch.mayClose(keepOpen = true))
    }
}
