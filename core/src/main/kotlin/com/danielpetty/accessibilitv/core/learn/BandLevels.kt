package com.danielpetty.accessibilitv.core.learn

import com.danielpetty.accessibilitv.core.audio.Fft
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import com.danielpetty.accessibilitv.core.guard.Meter
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** How many frequency bands describe a moment of sound. */
internal const val BANDS = 17

/**
 * Measures how strong a snapshot of sound is in each of [BANDS] bands, in dB.
 *
 * The bands lie evenly spaced in pitch between 300 and 6 000 Hz. A snapshot is too short to tell lower ones apart, and
 * what lies above is the first thing that a broadcaster leaves out.
 */
internal class BandLevels(val sampleRate: Double) {
    private val fft = Fft(Meter.SNAPSHOT)
    private val window = DoubleArray(Meter.SNAPSHOT) { 0.5 - 0.5 * cos(2 * PI * it / Meter.SNAPSHOT) }
    private val windowPower = window.sumOf { it * it }
    private val weights = Array(BANDS) { band ->
        val centre = edge(band + 1)
        // At high sample rates a band could otherwise fall between two lines of the spectrum.
        val half = max(edge(band + 2) - edge(band), NARROWEST_LINES * sampleRate / Meter.SNAPSHOT) / 2
        val low = min(edge(band), centre - half)
        val high = max(edge(band + 2), centre + half)
        val triangle = DoubleArray(Meter.SNAPSHOT / 2) {
            val hz = it * sampleRate / Meter.SNAPSHOT
            max(0.0, min((hz - low) / (centre - low), (high - hz) / (high - centre)))
        }
        val sum = triangle.sum()
        DoubleArray(triangle.size) { triangle[it] / sum }
    }
    private val re = DoubleArray(Meter.SNAPSHOT)
    private val im = DoubleArray(Meter.SNAPSHOT)

    /** [samples] are unsigned bytes with 128 as zero. */
    fun of(samples: ByteArray): DoubleArray {
        for (i in re.indices) re[i] = ((samples[i].toInt() and 0xFF) - 128) / 128.0 * window[i]
        im.fill(0.0)
        fft.forward(re, im)
        val powers = DoubleArray(BANDS) { band ->
            var sum = 0.0
            weights[band].forEachIndexed { line, weight -> if (weight > 0) sum += weight * (re[line] * re[line] + im[line] * im[line]) }
            sum / windowPower
        }
        // Eight bits have a floor of noise, and what a codec does with bands this far below the loudest is of no use either.
        val floor = max(dbToPower(FLOOR_DB), powers.max() * dbToPower(-DEPTH_DB))
        return DoubleArray(BANDS) { powerToDb(max(powers[it], floor)) }
    }

    private fun edge(i: Int) = LOWEST_HZ * (HIGHEST_HZ / LOWEST_HZ).pow(i / (BANDS + 1.0))

    private companion object {
        const val LOWEST_HZ = 260.0
        const val HIGHEST_HZ = 7_200.0
        const val NARROWEST_LINES = 2.2
        const val FLOOR_DB = -78.0
        const val DEPTH_DB = 48.0
    }
}
