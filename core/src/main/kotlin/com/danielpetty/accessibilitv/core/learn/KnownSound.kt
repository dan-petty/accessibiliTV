package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.guard.SpikeDetector
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A sound that has come again, such as an advertisement, a jingle or a theme tune. */
@Serializable
internal class KnownSound(
    /** [BANDS] levels for each of the first [OPENING] steps, by which the sound is recognised. */
    val opening: ByteArray,
    /** The whole sound, to check whether it goes on as expected. */
    val signs: Signs,
    /** For each step the loudness of the last half second, ahead of the guard and in dB relative to normal speech. */
    val loudness: ByteArray,
    /** The day on which it was heard last, counted from 1970. */
    var heardOn: Long,
    /** How often in a row it was loud when that was expected. Below 0, how often in a row it was not. */
    var inARow: Int = 0,
    /** Until when it was listened to for learning it, on the clock of the guard. */
    @Transient val learnedUntilMs: Long = 0,
) {
    /** False for a file that this version of the app cannot use. */
    val isWhole
        get() = opening.size == OPENING * BANDS && signs.steps >= OPENING &&
            signs.shrunk.size == signs.grown.size && loudness.size == signs.steps

    /** It is loud late enough for the guard to be ready. */
    val isWorthKnowing get() = (EARLIEST until loudness.size).any(::isLoudAt)

    fun isLoudAt(step: Int) = loudness[step] >= SpikeDetector.JUMP_DB

    /** How loud it gets from step [from] on, within the time that the guard needs to get ready. Null when it does not get loud. */
    fun expectedDb(from: Int): Double? =
        (max(0, from)..min(from + AHEAD, loudness.lastIndex)).filter(::isLoudAt).maxOfOrNull { loudness[it].toDouble() }

    /**
     * How much the levels in the first [steps] of this sound move like those in [live] from step [from] on: 1 when they
     * are the same, and about 0 when they have nothing to do with each other.
     */
    fun movesLike(live: SoundTrace, from: Int, steps: Int): Double {
        var both = 0.0
        var mine = 0.0
        var theirs = 0.0
        for (band in 0 until BANDS) {
            var x = 0
            var y = 0
            var xx = 0
            var yy = 0
            var xy = 0
            for (step in 0 until steps) {
                val a = opening[step * BANDS + band].toInt()
                val b = live.levels[(from + step) * BANDS + band].toInt()
                x += a
                y += b
                xx += a * a
                yy += b * b
                xy += a * b
            }
            // How strong a band is on average depends on the station as much as on the sound.
            both += xy - x.toDouble() * y / steps
            mine += xx - x.toDouble() * x / steps
            theirs += yy - y.toDouble() * y / steps
        }
        return if (mine > 0 && theirs > 0) both / sqrt(mine * theirs) else 0.0
    }

    companion object {
        /** Three seconds. */
        const val OPENING = 120

        /** What differs by no more than this many dB is about as loud. Another station may play a sound at another level. */
        const val ABOUT_DB = 5

        /** Two seconds. Nothing can be recognised and turned down faster than this. */
        private const val EARLIEST = 80

        /**
         * 0.8 seconds. The meter covers half a second, so it shows late that something is loud. The rest is what the guard
         * and a slow TV take until the sound is turned down.
         */
        private const val AHEAD = 32
    }
}
