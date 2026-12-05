package com.kc.board.net

/**
 * Per-link ingress limits shared by the LAN and BLE adapters (pure Kotlin, thread-safe).
 * [rate] caps frames per one-second window; [reserve]/[release] cap frames handed to the main
 * thread but not yet processed, so a flooding peer cannot grow the looper queue without bound.
 */
internal class InboundGuard(
    private val maxPerSecond: Int, private val maxPending: Int,
    private val nanos: () -> Long = System::nanoTime
) {
    private var span = nanos()
    private var count = 0
    private var pending = 0

    @Synchronized fun rate(): Boolean {
        val now = nanos()
        if (now - span > 1_000_000_000L) { span = now; count = 0 }
        return ++count <= maxPerSecond
    }

    @Synchronized fun reserve(): Boolean {
        if (pending >= maxPending) return false
        pending++
        return true
    }

    @Synchronized fun release() { if (pending > 0) pending-- }

    @Synchronized fun pendingCount() = pending

    companion object {
        const val HOST_RATE = 80
        const val CLIENT_RATE = 200
        const val HOST_PENDING = 64
        const val CLIENT_PENDING = 256
        fun forHost() = InboundGuard(HOST_RATE, HOST_PENDING)
        fun forClient() = InboundGuard(CLIENT_RATE, CLIENT_PENDING)
    }
}
