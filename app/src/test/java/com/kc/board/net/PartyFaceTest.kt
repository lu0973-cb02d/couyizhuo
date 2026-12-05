package com.kc.board.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartyFaceTest {
    private val ok: (String) -> Boolean = { it.startsWith("p") || it.startsWith("j") }

    @Test fun hostTakesEachPortraitOnceAndNotTooOften() {
        assertTrue(acceptFace(null, null, "p3", 1_000, ok))
        assertFalse("same portrait again", acceptFace("p3", 1_000, "p3", 90_000, ok))
        assertFalse("too soon", acceptFace("p3", 1_000, "p4", 1_000 + FACE_GAP_MS - 1, ok))
        assertTrue(acceptFace("p3", 1_000, "p4", 1_000 + FACE_GAP_MS, ok))
        assertFalse("not a portrait", acceptFace(null, null, "x", 1_000, ok))
    }
}
