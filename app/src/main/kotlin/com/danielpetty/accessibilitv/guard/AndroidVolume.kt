package com.danielpetty.accessibilitv.guard

import android.content.res.Resources
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.danielpetty.accessibilitv.core.guard.MediaVolume

class AndroidVolume(private val audio: AudioManager, private val outputs: Outputs) : MediaVolume {
    private val highest = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val levels = mutableMapOf<Pair<Int, Int>, Double>()

    /** When this class last muted the sound, in milliseconds since the TV was started. */
    var mutedAtMs = Long.MIN_VALUE / 2
        private set

    override val output: String get() = outputs.inUse().device
    override val isMoving: Boolean get() = outputs.isMoving()
    override val step: Int get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    override fun dbOf(step: Int): Double {
        val type = outputs.last.type
        val known = step.coerceIn(0, highest)
        levels[type to known]?.let { return it }
        // Android refuses this for some kinds of outputs, and always will.
        val db = orNull("Asking for the level of a volume step") { audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, known, type).toDouble() } ?: 0.0
        // When its sound system has just crashed, there is no number. There is one the next time.
        return if (db.isNaN()) 0.0 else db.also { levels[type to known] = it }
    }

    /** AudioService.getAbsoluteVolumeIndex picks the level of a higher step for the three lowest ones. */
    override fun dbAnyway(step: Int): Double {
        val share = SHARES.getOrNull(step - 1) ?: return 0.0
        return if (outputs.last.type in HELPED) dbOf((highest * 10 * share).toInt() / 10) else 0.0
    }

    /** On a TV, they all follow the step of media, each on a scale of its own. */
    override fun othersDb(): Double {
        val type = outputs.last.type
        return OTHERS.maxOf { stream ->
            // Android shows 0 for what is muted, and does not know a level for that where some sound always has to be left.
            val step = maxOf(audio.getStreamVolume(stream), audio.getStreamMinVolume(stream))
            orNull("Asking for the level of other sounds") { audio.getStreamVolumeDb(stream, step, type).toDouble() }?.takeUnless { it.isNaN() } ?: 0.0
        }
    }

    override fun set(step: Int) {
        if (step == 0) mutedAtMs = SystemClock.elapsedRealtime()
        orNull("Setting the volume") { audio.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0) }
    }

    private companion object {
        val OTHERS = listOf(
            AudioManager.STREAM_ACCESSIBILITY, AudioManager.STREAM_ALARM, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_RING,
            AudioManager.STREAM_SYSTEM, AudioManager.STREAM_VOICE_CALL,
        )

        /** The devices that can set the volume themselves and get such help. From Android 15 on, they are given a lower volume instead. */
        val HELPED = when (Build.VERSION.SDK_INT) {
            in 0..Build.VERSION_CODES.S_V2 -> setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            Build.VERSION_CODES.TIRAMISU -> Outputs.HDMI + AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> Outputs.HDMI + Outputs.BLUETOOTH
            else -> emptySet()
        }

        /** The share of all steps that Android plays at when the step is 1, 2 or 3. The maker of the TV can choose others. */
        val SHARES = (if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) listOf(0.5f, 0.7f, 0.85f) else listOf(0.6f, 0.8f, 0.9f)).mapIndexed { index, usual ->
            val resources = Resources.getSystem()
            val id = resources.getIdentifier("config_prescaleAbsoluteVolume_index${index + 1}", "fraction", "android")
            if (id == 0) usual else orNull("Looking up what Android does at low volume") { resources.getFraction(id, 1, 1) } ?: usual
        }
    }
}
