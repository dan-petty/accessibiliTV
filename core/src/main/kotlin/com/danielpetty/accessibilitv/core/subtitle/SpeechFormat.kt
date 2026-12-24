package com.danielpetty.accessibilitv.core.subtitle

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Turns the sound of the TV, 48 000 samples a second in two channels, into what recognisers of speech work with: 16 000 a
 * second in one channel. Android could do that too, but not every version of it gets one channel right.
 *
 * Everything above 8 000 Hz has to go first, because it would come back as a different tone.
 */
class SpeechFormat {
    /** The last sound of the piece before, which the filter still needs. */
    private val mono = FloatArray(FILTER.size - 1 + MOST_AT_ONCE)

    /** [stereo] holds left and right in turns, for a multiple of three moments and at most a tenth of a second. */
    fun convert(stereo: ShortArray): ShortArray {
        val moments = stereo.size / 2
        require(moments <= MOST_AT_ONCE && stereo.size % (2 * EVERY) == 0) { "${stereo.size} samples do not fit" }
        val before = FILTER.size - 1
        for (i in 0 until moments) mono[before + i] = (stereo[2 * i] + stereo[2 * i + 1]) / 2f
        val converted = ShortArray(moments / EVERY) { n ->
            var sum = 0f
            val start = n * EVERY
            for (i in FILTER.indices) sum += FILTER[i] * mono[start + i]
            sum.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        mono.copyInto(mono, 0, moments, moments + before)
        return converted
    }

    companion object {
        /** Samples a second in each channel of the sound that goes in. */
        const val TV_RATE = 48_000
        private const val EVERY = 3
        private const val MOST_AT_ONCE = TV_RATE / 10
        private const val CUT_OFF_HZ = 7_400.0

        /** A low-pass filter with a Hamming window. It takes away 40 dB and more from about 8 200 Hz on. */
        private val FILTER = FloatArray(97).also { filter ->
            val middle = (filter.size - 1) / 2
            for (i in filter.indices) {
                val angle = 2 * PI * CUT_OFF_HZ / TV_RATE * (i - middle)
                val ideal = if (i == middle) 1.0 else sin(angle) / angle
                filter[i] = (ideal * (0.54 - 0.46 * cos(2 * PI * i / (filter.size - 1)))).toFloat()
            }
            val sum = filter.sum()
            for (i in filter.indices) filter[i] /= sum
        }
    }
}
