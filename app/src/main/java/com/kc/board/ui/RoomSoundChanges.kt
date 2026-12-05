package com.kc.board.ui

import com.kc.board.net.RoomPhase
import com.kc.board.net.RoomState
import com.kc.board.shared.audio.StudioCue as Cue

/** Immutable, small snapshot. The live table is mutable and can advance between two UI frames. */
internal class RoomSoundChanges(initial: RoomState) {
    private data class Snapshot(
        val instance: String, val phase: RoomPhase, val match: Int, val mySeat: Int,
        val present: Int, val connectedSeats: Set<Int>, val heldSeats: Set<Int>,
        val request: String?, val endedEarly: Boolean,
    ) {
        val joined get() = phase == RoomPhase.LOBBY || phase == RoomPhase.PLAYING
    }

    private fun snapshot(state: RoomState): Snapshot {
        val connected = state.members.filter { it.connected }.map { it.seat }.toSet()
        val held = state.members.filter { !it.connected && it.remainingGraceSeconds > 0 }.map { it.seat }.toSet()
        return Snapshot(state.instance, state.phase, state.matchId, state.mySeat, connected.size + state.spectatorCount,
            connected, held, state.swapFrom, state.endedEarly)
    }

    private var previous = snapshot(initial)

    fun update(state: RoomState, play: (Cue) -> Unit) {
        val old = previous
        val next = snapshot(state)
        if (old == next) return
        previous = next
        if (old.instance.isEmpty() || old.instance != next.instance) return
        if (old.joined && next.phase == RoomPhase.DISCONNECTED) {
            play(Cue.MEMBER_DROPPED)
            return
        }
        // Hydrating an invitation or a reconnect snapshot never announces the pre-existing roster.
        if (!old.joined || !next.joined) return
        val dropped = next.heldSeats.count { it in old.connectedSeats }
        if (dropped > 0) play(Cue.MEMBER_DROPPED)
        val otherArrivals = next.present - old.present + dropped
        if (otherArrivals > 0) play(Cue.MEMBER_JOINED)
        if (otherArrivals < 0) play(Cue.MEMBER_LEFT)
        if (old.mySeat != next.mySeat) play(Cue.ROLE_CHANGED)
        if (next.request != null && next.request != old.request) play(Cue.SEAT_REQUESTED)
        if (next.phase == RoomPhase.PLAYING && next.match != old.match) play(Cue.ROUND_STARTED)
        if (next.match == old.match && next.endedEarly && !old.endedEarly) play(Cue.RESULT_OTHER)
    }
}
