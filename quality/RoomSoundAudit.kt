package com.kc.board.ui

import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomSignal
import com.kc.board.net.RoomState
import com.kc.board.net.SeatInfo
import com.kc.board.net.SWAP_ACCEPTED_TEXT
import com.kc.board.net.SWAP_DECLINED_SUFFIX
import com.kc.board.net.swapSignal
import com.kc.board.shared.audio.StudioCue

fun main() {
    val host = SeatInfo(0, "同名", connected = true, ready = false)
    val guest = host.copy(seat = 1)
    val room = RoomState(phase = RoomPhase.LOBBY, roomCode = "0070", instance = "abca1240000000",
        mySeat = 0, members = listOf(host))
    var changes = RoomSoundChanges(RoomState())
    var total = 0
    fun expect(state: RoomState, vararg expected: StudioCue) {
        val got = mutableListOf<StudioCue>()
        changes.update(state, got::add)
        check(got == expected.toList()) { "Wanted ${expected.toList()}, got $got" }
        total++
    }
    expect(room)
    val both = room.copy(members = listOf(host, guest))
    expect(both, StudioCue.MEMBER_JOINED)
    expect(both.copy(members = listOf(host.copy(avatar = "p2", name = "改名"), guest.copy(ready = true))))
    expect(both.copy(swapFrom = "同名"), StudioCue.SEAT_REQUESTED)
    expect(both.copy(swapFrom = "同名", revision = 2))
    expect(both)
    expect(both.copy(mySeat = 1), StudioCue.ROLE_CHANGED)
    val started = both.copy(mySeat = 1, matchId = 1, phase = RoomPhase.PLAYING)
    expect(started, StudioCue.ROUND_STARTED)
    expect(started.copy(revision = 3))
    val reserved = guest.copy(connected = false, remainingGraceSeconds = 30)
    expect(started.copy(members = listOf(host, reserved)), StudioCue.MEMBER_DROPPED)
    expect(started.copy(members = listOf(host, reserved.copy(remainingGraceSeconds = 7))))
    expect(started.copy(members = listOf(host, reserved.copy(replaceable = true, remainingGraceSeconds = 0))))
    expect(started, StudioCue.MEMBER_JOINED)
    expect(started.copy(members = listOf(host, guest.copy(connected = false, replaceable = true))), StudioCue.MEMBER_LEFT)
    val filled = started.copy(members = listOf(host, reserved), spectatorCount = 1)
    expect(filled, StudioCue.MEMBER_JOINED)
    expect(filled.copy(endedEarly = true), StudioCue.RESULT_OTHER)
    expect(filled.copy(endedEarly = true, revision = 15))
    expect(filled.copy(phase = RoomPhase.DISCONNECTED), StudioCue.MEMBER_DROPPED)
    expect(filled.copy(phase = RoomPhase.JOINING))
    expect(started)
    changes = RoomSoundChanges(started)
    expect(started.copy()) // same visible state after recreation
    expect(room.copy(instance = "deca1234000001"))
    check(swapSignal(SWAP_ACCEPTED_TEXT) == RoomSignal.SWAP_ACCEPTED)
    check(swapSignal("棋友" + SWAP_DECLINED_SUFFIX) == RoomSignal.SWAP_REJECTED)
    check(swapSignal("对方正在处理换席请求") == null)
    println("PASS $total room audio state transitions and 3 swap response compatibility checks")
}
