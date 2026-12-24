package com.danielpetty.accessibilitv.core.audio

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.tan

/** Coefficients of a second-order filter with a0 normalised to 1. */
data class BiquadCoefficients(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

/** One second-order filter with its own memory (transposed direct form II). */
class Biquad(private val c: BiquadCoefficients) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Double): Double {
        val y = c.b0 * x + z1
        z1 = c.b1 * x - c.a1 * y + z2
        z2 = c.b2 * x - c.a2 * y
        return y
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }
}

/**
 * The K-weighting filter of ITU-R BS.1770: a high shelf for the effect of the head, then a high-pass.
 *
 * The standard gives coefficients for 48 kHz only. The constants below are the analogue prototype behind those
 * coefficients, so the filter can be designed for any sample rate. At 48 kHz it reproduces the published table.
 */
class KWeighting(sampleRate: Int) {
    private val shelf = Biquad(shelfCoefficients(sampleRate))
    private val highPass = Biquad(highPassCoefficients(sampleRate))

    fun process(x: Double): Double = highPass.process(shelf.process(x))

    fun reset() {
        shelf.reset()
        highPass.reset()
    }

    companion object {
        fun shelfCoefficients(sampleRate: Int): BiquadCoefficients {
            val k = tan(PI * 1681.974450955533 / sampleRate)
            val q = 0.7071752369554196
            val vh = 10.0.pow(3.999843853973347 / 20.0)
            val vb = vh.pow(0.4996667741545416)
            val a0 = 1.0 + k / q + k * k
            return BiquadCoefficients(
                b0 = (vh + vb * k / q + k * k) / a0,
                b1 = 2.0 * (k * k - vh) / a0,
                b2 = (vh - vb * k / q + k * k) / a0,
                a1 = 2.0 * (k * k - 1.0) / a0,
                a2 = (1.0 - k / q + k * k) / a0,
            )
        }

        fun highPassCoefficients(sampleRate: Int): BiquadCoefficients {
            val k = tan(PI * 38.13547087602444 / sampleRate)
            val q = 0.5003270373238773
            val a0 = 1.0 + k / q + k * k
            return BiquadCoefficients(
                b0 = 1.0,
                b1 = -2.0,
                b2 = 1.0,
                a1 = 2.0 * (k * k - 1.0) / a0,
                a2 = (1.0 - k / q + k * k) / a0,
            )
        }
    }
}
