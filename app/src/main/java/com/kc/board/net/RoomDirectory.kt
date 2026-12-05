package com.kc.board.net

/** DNS-SD instance names / BLE addresses identify observations; four digits alone never identify a peer. */
internal class RoomDirectory<T>(private val events: NearbyEvents) {
    private data class Seen<T>(val room: NearbyRoom, val endpoint: T, val at: Long)
    private val observations = linkedMapOf<String, Seen<T>>()
    private val published = mutableMapOf<String, NearbyRoom>()

    fun seen(source: String, room: NearbyRoom, endpoint: T, time: Long = 0L) {
        if (source !in observations && observations.size >= 192) return
        val previous = observations.put(source, Seen(room, endpoint, time))
        if (previous?.room == room) return
        if (previous != null && previous.room.id != room.id) refresh(previous.room.id)
        refresh(room.id)
    }
    fun lost(source: String) { observations.remove(source)?.let { refresh(it.room.id) } }
    fun expire(cutoff: Long) {
        val expired = observations.filterValues { it.at < cutoff }
        expired.keys.forEach(observations::remove)
        expired.values.map { it.room.id }.distinct().forEach(::refresh)
    }
    fun endpoint(code: String, instance: String): T? {
        val room = published[code] ?: return null
        if (room.ambiguous || room.instance != instance || instance.isEmpty()) return null
        return preferred(observations.values.filter { it.room.id == code && it.room.instance == instance })?.endpoint
    }
    // Equivalent addresses can advertise the same instance. Keep the last address on equal signal.
    private fun preferred(items: List<Seen<T>>) = items.asReversed().maxByOrNull { it.room.signal?.bars ?: 0 }

    private fun refresh(code: String) {
        val matching = observations.values.filter { it.room.id == code }
        if (matching.isEmpty()) {
            if (published.remove(code) != null) events.lost(code)
            return
        }
        val first = matching.first().room
        val view = if (matching.any { it.room.instance != first.instance })
            first.copy(instance = "", ambiguous = true, title = "房间码冲突", signal = null)
        else first.copy(signal = preferred(matching)?.room?.signal)
        if (published.put(code, view) != view) events.found(view)
    }
}
