package com.kc.board.shared.profile

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerNicknameTest {
    @Test fun retainsCompleteLegacyNamesAndStopsBeforeASplitPair() {
        for (name in listOf("棋".repeat(24), "🀄".repeat(12), "客".repeat(22) + "🎲")) {
            assertEquals(name, PlayerNickname.input(name))
            assertEquals(name, PlayerNickname.saved(name))
        }
        val prefix = "竹".repeat(23)
        assertEquals(prefix, PlayerNickname.input(prefix + "🎲尾"))
        assertEquals(prefix, PlayerNickname.saved(prefix + "🎲尾"))
    }

    @Test fun editingAndSavingHandleWhitespaceControlsAndUnpairedSurrogates() {
        assertEquals("", PlayerNickname.input(""))
        assertEquals(" 棋 友 ", PlayerNickname.input(" \t棋 \uD800友\uDC00 "))
        assertEquals("棋 友", PlayerNickname.saved(" \t棋 \uD800友\uDC00 "))
        assertEquals("棋友", PlayerNickname.saved(" \n "))
        assertEquals("棋友", PlayerNickname.saved(null))
    }
}
