package com.kc.board.ui

import com.kc.board.shared.table.TableGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLogicTest {
    @Test fun greetingFollowsTheHour() {
        assertEquals("晚上好", greetingFor(0))
        assertEquals("晚上好", greetingFor(4))
        assertEquals("早上好", greetingFor(5))
        assertEquals("早上好", greetingFor(10))
        assertEquals("中午好", greetingFor(11))
        assertEquals("中午好", greetingFor(12))
        assertEquals("下午好", greetingFor(13))
        assertEquals("下午好", greetingFor(17))
        assertEquals("晚上好", greetingFor(18))
        assertEquals("晚上好", greetingFor(23))
    }

    @Test fun continueCardOnlyForAnUnfinishedLastGame() {
        val returns = mapOf(
            TableGame.XIANGQI to "继续对局",
            TableGame.GOMOKU to "查看棋局",
            TableGame.DOUDIZHU to "继续牌局",
        )
        assertEquals(TableGame.XIANGQI, continueGame(TableGame.XIANGQI, returns))
        assertEquals(TableGame.DOUDIZHU, continueGame(TableGame.DOUDIZHU, returns))
        assertNull(continueGame(TableGame.GOMOKU, returns)) // finished: nothing to continue
        assertNull(continueGame(TableGame.LUDO, returns)) // never saved
        assertNull(continueGame(null, returns))
    }

    @Test fun retiredThemesMapToTheirSuccessors() {
        assertEquals(BoardTheme.INK, BoardTheme.fromStored(null))
        assertEquals(BoardTheme.INK, BoardTheme.fromStored("INK"))
        assertEquals(BoardTheme.PAPER, BoardTheme.fromStored("PAPER"))
        assertEquals(BoardTheme.BRIGHT, BoardTheme.fromStored("MIST"))
        assertEquals(BoardTheme.INK, BoardTheme.fromStored("PINE"))
        assertEquals(BoardTheme.GAME, BoardTheme.fromStored("GAME"))
        assertEquals(BoardTheme.INK, BoardTheme.fromStored("nonsense"))
    }

    @Test fun fourThemesTwoDarkTwoLight() {
        assertEquals(listOf("墨玉", "宣纸", "晴空", "游园"), BoardTheme.entries.map { it.title })
        assertEquals(2, BoardTheme.entries.count { it.dark })
        assertTrue(BoardTheme.entries.all { it.mood.isNotBlank() })
    }
}
