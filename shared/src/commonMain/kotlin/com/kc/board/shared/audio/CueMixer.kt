package com.kc.board.shared.audio

import kotlin.math.pow

enum class StudioCue(val durationMs: Int, val priority: Int, private val levelDb: Int) {
    PLACE_SELF(120, 3, 0),
    PLACE_OPPONENT(120, 3, -2),
    WIN_LINE(900, 3, 0),
    WIN_LINE_REDUCED(300, 3, 0),
    RESULT_FIVE(280, 2, -6),
    RESULT_OTHER(280, 2, -8),
    MEMBER_JOINED(160, 1, -12),
    MEMBER_LEFT(180, 1, -12),
    MEMBER_DROPPED(220, 2, -4),
    ROLE_CHANGED(200, 2, -10),
    ROUND_STARTED(260, 2, -10),
    SEAT_REQUESTED(300, 2, -8),
    SEAT_ACCEPTED(220, 1, -10),
    SEAT_REJECTED(220, 1, -12),
    ROOM_CLOSED(380, 2, -10),
    SCAN_OK(140, 2, -8),
    SCAN_INVALID(200, 2, -4),
    READY_TOGGLED(90, 1, -14),
    ROLL_DICE(220, 3, -2),

    // Xiangqi calls (吃 / 将军 / 绝杀 / 困毙): a slammed piece, a small gong, a big gong, a damped gong. Rendered by scripts/render-cues.py.
    CALL_CAPTURE(420, 3, 0),
    CALL_CHECK(1000, 3, 0),
    CALL_MATE(1100, 3, 0),
    CALL_STALEMATE(1100, 3, 0);

    val gain = 10.0.pow(levelDb / 20.0).toFloat()
    val isWinLine get() = this == WIN_LINE || this == WIN_LINE_REDUCED
}

/** Called on the platform's UI thread. An unavailable sample returns stream ID zero. */
class CueMixer(
    private val start: (StudioCue, Float) -> Int,
    private val stop: (Int) -> Unit,
) {
    private data class Voice(val cue: StudioCue, val id: Int, val endsAt: Long)
    private val voices = mutableListOf<Voice>()

    fun play(cue: StudioCue, nowMs: Long, volume: Float): Boolean {
        if (!volume.isFinite() || volume <= 0f) return false
        voices.removeAll { it.endsAt <= nowMs }
        val repeated = voices.filter { it.cue == cue }
        val limitHit = voices.size >= 6 || (cue.priority < 3 && voices.count { it.cue.priority < 3 } >= 3)
        val victim = when {
            repeated.size >= 3 -> repeated.first()
            limitHit -> voices.filter { it.cue.priority < 3 && it.cue.priority <= cue.priority }
                .minByOrNull { it.cue.priority } ?: return false
            else -> null
        }
        val attenuate = cue.priority == 1 && voices.any { it.cue.isWinLine }
        val level = volume.coerceAtMost(1f) * cue.gain * if (attenuate) 0.39810717f else 1f
        val id = start(cue, level)
        if (id == 0) return false
        if (victim != null) {
            stop(victim.id)
            voices.remove(victim)
        }
        voices += Voice(cue, id, nowMs + cue.durationMs)
        return true
    }

    fun stopAll() {
        voices.forEach { stop(it.id) }
        voices.clear()
    }
}
