package com.kc.board.qa

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.kc.board.ui.StudioCue
import com.kc.board.ui.sample
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun verifyStudioSamples(context: Context) {
    verifyTableMoveCues()
    val cues = StudioCue.entries
    check(cues.size == 19 && cues.map { it.sample }.distinct().size == 19)
    val pool = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    try {
        val loaded = ConcurrentHashMap<Int, Int>()
        val latch = CountDownLatch(cues.size)
        pool.setOnLoadCompleteListener { _, id, status ->
            loaded[id] = status
            latch.countDown()
        }
        val ids = cues.associateWith { cue ->
            val bytes = context.resources.openRawResource(cue.sample).use { it.readBytes() }
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            check(bytes.copyOfRange(0, 4).decodeToString() == "RIFF")
            check(bytes.copyOfRange(8, 12).decodeToString() == "WAVE")
            check(header.getShort(20).toInt() == 1 && header.getShort(22).toInt() == 1)
            check(header.getInt(24) == 44100 && header.getShort(34).toInt() == 16)
            val ms = header.getInt(40).toLong() * 1000 / 88200
            check(kotlin.math.abs(ms - cue.durationMs) <= 1) { "${cue.name} duration ${ms}ms" }
            pool.load(context, cue.sample, 1).also { check(it != 0) }
        }
        check(latch.await(35, TimeUnit.SECONDS)) { "Loaded ${loaded.size} of ${cues.size} samples" }
        for ((cue, id) in ids) check(loaded[id] == 0) { "Android failed to decode ${cue.name}" }
    } finally {
        pool.release()
    }
}
