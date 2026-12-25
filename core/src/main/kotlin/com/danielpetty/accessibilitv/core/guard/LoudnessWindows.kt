package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.SILENCE_DB
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb

/** Loudness ahead of the effect, over windows of different length, in LUFS. */
data class Loudness(val now: Double, val lastSecond: Double, val lastThreeSeconds: Double)

/**
 * Builds [Loudness] from the readings of Android's meter. Each reading already covers the last half second, so the
 * longer windows are averages of readings that lie half a second apart.
 */
class LoudnessWindows(tickMs: Long) {
    private val stride = (READING_MS / tickMs).toInt().coerceAtLeast(1)
    private val powers = DoubleArray(stride * (LONG_READINGS - 1) + 1)
    private var filled = 0
    private var next = 0

    /** Adds one reading: the root mean square level of all channels in dB relative to full scale. */
    fun add(rmsDb: Double, channels: Int = 2): Loudness {
        val loudness = if (rmsDb <= SILENCE_DB) SILENCE_DB else rmsDb + aboveMeterDb(channels)
        powers[next] = if (loudness <= SILENCE_DB) 0.0 else dbToPower(loudness)
        next = (next + 1) % powers.size
        if (filled < powers.size) filled++
        return Loudness(loudness, average(SHORT_READINGS), average(LONG_READINGS))
    }

    fun reset() {
        filled = 0
        next = 0
    }

    private fun average(readings: Int): Double {
        var sum = 0.0
        var count = 0
        var back = 0
        while (count < readings && back < filled) {
            sum += powers[(next - 1 - back).mod(powers.size)]
            count++
            back += stride
        }
        return powerToDb(sum / count)
    }

    companion object {
        private const val READING_MS = 500L
        private const val SHORT_READINGS = 2
        private const val LONG_READINGS = 6
        private const val SPEECH_WEIGHTING_DB = -0.5

        /**
         * How far loudness lies above what the meter shows. Loudness counts the power of all channels, the meter their
         * average. The rest is the usual difference between plain and K-weighted level for speech.
         */
        fun aboveMeterDb(channels: Int): Double = powerToDb(channels.toDouble()) + SPEECH_WEIGHTING_DB
    }
}
