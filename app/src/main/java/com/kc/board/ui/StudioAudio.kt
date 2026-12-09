package com.kc.board.ui

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import androidx.annotation.RawRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kc.board.R
import com.kc.board.shared.audio.CueMixer

internal typealias StudioCue = com.kc.board.shared.audio.StudioCue

internal fun interface StudioSound {
    fun play(cue: StudioCue)
}

internal val LocalStudioAudio = staticCompositionLocalOf<StudioSound> { StudioSound {} }

@get:RawRes
internal val StudioCue.sample: Int get() = when (this) {
    StudioCue.PLACE_SELF -> R.raw.stone_tap
    StudioCue.PLACE_OPPONENT -> R.raw.stone_opponent
    StudioCue.WIN_LINE -> R.raw.win_line
    StudioCue.WIN_LINE_REDUCED -> R.raw.win_line_reduced
    StudioCue.RESULT_FIVE -> R.raw.table_finish
    StudioCue.RESULT_OTHER -> R.raw.result_other
    StudioCue.MEMBER_JOINED -> R.raw.member_joined
    StudioCue.MEMBER_LEFT -> R.raw.member_left
    StudioCue.MEMBER_DROPPED -> R.raw.member_dropped
    StudioCue.ROLE_CHANGED -> R.raw.role_changed
    StudioCue.ROUND_STARTED -> R.raw.round_started
    StudioCue.SEAT_REQUESTED -> R.raw.seat_requested
    StudioCue.SEAT_ACCEPTED -> R.raw.seat_accepted
    StudioCue.SEAT_REJECTED -> R.raw.seat_rejected
    StudioCue.ROOM_CLOSED -> R.raw.room_closed
    StudioCue.SCAN_OK -> R.raw.scan_ok
    StudioCue.SCAN_INVALID -> R.raw.scan_invalid
    StudioCue.READY_TOGGLED -> R.raw.ready_toggled
    StudioCue.ROLL_DICE -> R.raw.dice_tap
    StudioCue.CALL_CAPTURE -> R.raw.call_capture
    StudioCue.CALL_CHECK -> R.raw.call_check
    StudioCue.CALL_MATE -> R.raw.call_mate
    StudioCue.CALL_STALEMATE -> R.raw.call_stalemate
}

private class AndroidStudioSound(
    private val context: Context,
    private val settings: SharedPreferences,
) : StudioSound {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var resumed = false
    private val loaded = mutableSetOf<Int>()
    private data class Pending(val cue: StudioCue, val expiresAt: Long)
    private val firstTouches = mutableMapOf<Int, Pending>()
    private val pool = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val samples = mutableMapOf<StudioCue, Int>()
    private val mixer = CueMixer({ cue, gain ->
        val id = samples.getValue(cue)
        if (id in loaded) pool.play(id, gain, gain, cue.priority, 0, 1f) else 0
    }, pool::stop)
    private val preferenceChange = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if ((key == "sound" || key == "volume") &&
            (!settings.getBoolean("sound", true) || soundVolume(context) <= 0f)) silence()
    }

    init {
        pool.setOnLoadCompleteListener { _, id, status ->
            val pending = firstTouches.remove(id)
            if (status == 0) {
                loaded += id
                val now = SystemClock.uptimeMillis()
                if (pending != null && now <= pending.expiresAt)
                    mixer.play(pending.cue, now, audibleVolume())
            }
        }
        StudioCue.entries.forEach { samples[it] = pool.load(context, it.sample, 1) }
        settings.registerOnSharedPreferenceChangeListener(preferenceChange)
    }

    private fun audibleVolume(): Float {
        if (!resumed || !settings.getBoolean("sound", true)) return 0f
        val volume = soundVolume(context)
        if (volume <= 0f) return 0f
        // Game sounds follow the app's switch and the media volume, like other games; a phone set to
        // vibrate or silent still hears the table (players turn sound off in the app or with the volume keys).
        if (manager != null && manager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return 0f
        return volume
    }

    override fun play(cue: StudioCue) {
        val volume = audibleVolume()
        if (volume <= 0f) return
        val now = SystemClock.uptimeMillis()
        val id = samples.getValue(cue)
        if (id in loaded) mixer.play(cue, now, volume)
        else if (id != 0 && cue.priority == 3) firstTouches[id] = Pending(cue, now + 80)
    }

    private fun silence() {
        firstTouches.clear()
        mixer.stopAll()
    }

    fun foreground(value: Boolean) {
        resumed = value
        if (!value) silence()
    }

    fun close() {
        foreground(false)
        settings.unregisterOnSharedPreferenceChangeListener(preferenceChange)
        pool.setOnLoadCompleteListener(null)
        pool.release()
    }
}

@Composable
internal fun StudioAudio(prefs: SharedPreferences, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sound = remember(context, prefs) { AndroidStudioSound(context, prefs) }
    DisposableEffect(sound, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            sound.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        }
        sound.foreground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            sound.foreground(false)
        }
    }
    DisposableEffect(sound) { onDispose { sound.close() } }
    CompositionLocalProvider(LocalStudioAudio provides sound, content = content)
}
