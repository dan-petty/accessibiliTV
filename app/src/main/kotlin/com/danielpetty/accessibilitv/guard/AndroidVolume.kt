package com.danielpetty.accessibilitv.guard

import android.media.AudioManager
import android.os.SystemClock
import com.danielpetty.accessibilitv.core.guard.MediaVolume

class AndroidVolume(private val audio: AudioManager, private val outputs: Outputs) : MediaVolume {
    private val highest = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val levels = mutableMapOf<Pair<Int, Int>, Double>()

    /** When this class last muted the sound, in milliseconds since the TV was started. */
    var mutedAtMs = Long.MIN_VALUE / 2
        private set

    override val output: String get() = outputs.inUse().device
    override val step: Int get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    override fun dbOf(step: Int): Double {
        val type = outputs.last.type
        val known = step.coerceIn(0, highest)
        return levels.getOrPut(type to known) {
            orNull("Asking for the level of a volume step") { audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, known, type).toDouble() } ?: 0.0
        }
    }

    override fun set(step: Int) {
        if (step == 0) mutedAtMs = SystemClock.elapsedRealtime()
        orNull("Setting the volume") { audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }
}
