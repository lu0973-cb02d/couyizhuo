package com.kc.board.server

/** In-memory token buckets keyed by string. Thread safe. */
class RateLimiter(private val clock: () -> Long = System::currentTimeMillis) {
    private class Bucket(var tokens: Double, var last: Long, val capacity: Int, val refillPerMs: Double)

    private val buckets = HashMap<String, Bucket>()
    private var lastPurge = clock()

    /** Takes one token from bucket [key]; false when the bucket is empty. */
    @Synchronized
    fun tryAcquire(key: String, capacity: Int, refillPerSecond: Double): Boolean {
        val now = clock()
        purgeIfNeeded(now)
        val b = buckets.getOrPut(key) { Bucket(capacity.toDouble(), now, capacity, refillPerSecond / 1000.0) }
        b.tokens = minOf(b.capacity.toDouble(), b.tokens + (now - b.last) * b.refillPerMs)
        b.last = now
        if (b.tokens < 1.0) return false
        b.tokens -= 1.0
        return true
    }

    private fun purgeIfNeeded(now: Long) {
        if (buckets.size < 1000 || now - lastPurge < 60_000) return
        lastPurge = now
        buckets.values.removeIf { it.tokens + (now - it.last) * it.refillPerMs >= it.capacity }
        // Hard cap against floods from many addresses: forget everything rather than grow forever.
        if (buckets.size > 100_000) buckets.clear()
    }
}
