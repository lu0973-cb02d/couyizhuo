package com.kc.board.shared.deal

import kotlin.test.*

class ComputerLineupTest {
    private val gpt = ComputerSeat(2, "s:gpt", "GPT|5,mini")
    private val claude = ComputerSeat(1, "l:claude", "Claude")

    @Test fun lineupsRoundTripWithAwkwardModelNames() {
        val seats = listOf(ComputerSeat(0), gpt, claude, ComputerSeat(2))
        assertEquals(seats, ComputerLineup.decode(ComputerLineup.encode(seats)))
        assertEquals(emptyList(), ComputerLineup.decode(ComputerLineup.encode(emptyList())))
        for (bad in listOf(null, "", "2|1||", "1|3||", "x", "1|1||" + "|extra"))
            assertNull(ComputerLineup.decode(bad), bad)
    }

    @Test fun oldSettingsBecomeOneSeatEach() {
        assertEquals(listOf(gpt, ComputerSeat(2), ComputerSeat(2)), ComputerLineup.legacy(3, 2, "s:gpt", "GPT|5,mini", 1))
        assertEquals(List(3) { gpt }, ComputerLineup.legacy(3, 2, "s:gpt", "GPT|5,mini", 3))
        assertEquals(List(2) { ComputerSeat(0) }, ComputerLineup.legacy(2, 0, "", "", 5))
    }

    @Test fun resizingKeepsChoicesAndCopiesTheLastSeat() {
        val two = listOf(ComputerSeat(0), gpt)
        assertEquals(listOf(ComputerSeat(0), gpt, gpt), ComputerLineup.fit(two, 3))
        assertEquals(listOf(ComputerSeat(0)), ComputerLineup.fit(two, 1))
        assertEquals(listOf(ComputerSeat()), ComputerLineup.fit(emptyList(), 1))
        assertEquals(emptyList(), ComputerLineup.fit(two, 0))
    }

    @Test fun aMissingModelFallsBackToItsOwnLevel() {
        assertEquals(listOf(ComputerSeat(2), claude), ComputerLineup.available(listOf(gpt, claude), setOf("l:claude")))
    }

    @Test fun summaryAndNamesTellTheSeatsApart() {
        assertEquals("人机 · 标准", ComputerLineup.summary(List(3) { ComputerSeat(1) }))
        assertEquals("人机 · AI Claude", ComputerLineup.summary(listOf(claude, claude)))
        assertEquals("人机 · 混合难度", ComputerLineup.summary(listOf(ComputerSeat(0), ComputerSeat(2))))
        assertEquals("人机 · 2 个 AI", ComputerLineup.summary(listOf(gpt, claude)))
        assertEquals("人机 · 1 个 AI + 2 个电脑", ComputerLineup.summary(listOf(ComputerSeat(0), gpt, ComputerSeat(1))))
        val names = ComputerLineup.names(listOf(ComputerSeat(0), claude, gpt, claude)) { "电脑$it" }
        assertEquals(listOf("电脑0", "AI · Claude 2", "AI · GPT|5,mini", "AI · Claude 4"), names)
    }
}
