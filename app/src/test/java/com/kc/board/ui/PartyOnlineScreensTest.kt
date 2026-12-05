package com.kc.board.ui

import com.kc.board.net.PartyLink
import com.kc.board.net.PartyNearby
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartyOnlineScreensTest {
    private val found = listOf(
        PartyNearby("1234", "周五局", PartyLink.LAN, "a"),
        PartyNearby("1234", "蓝牙局", PartyLink.BLE, "b"),
    )

    @Test
    fun infoLine() {
        assertEquals("房间码 1234 · Wi-Fi 热点 · 3 人在线", partyInfoLine("1234", PartyLink.LAN, 3))
        assertEquals("房间码 0007 · 互联网 · 1 人在线", partyInfoLine("0007", PartyLink.INTERNET, 1))
    }

    @Test
    fun typedCodeMatchesOnlyTheChosenLink() {
        assertEquals("a", matchNearby(found, PartyLink.LAN, " 1234")?.instance)
        assertEquals("b", matchNearby(found, PartyLink.BLE, "1234")?.instance)
        assertNull(matchNearby(found, PartyLink.LAN, "9999"))
    }
}
