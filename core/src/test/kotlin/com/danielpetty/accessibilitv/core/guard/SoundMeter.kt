package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.amplitudeToDb
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** What Android's meter shows of a [sound] that has been playing for [atMs]. The snapshots can have another [sampleRate]. */
class SoundMeter(private val sound: Sound, private val sampleRate: Int = RATE) : Meter {
    var atMs = 0L
    private val heard get() = (atMs * RATE / 1000).toInt()

    override fun build() = true

    /** The last half second. */
    override fun levelDb(): Double {
        val power = (max(0, heard - RATE / 2) until heard).sumOf { sound.left[it] * sound.left[it] + sound.right[it] * sound.right[it] } / RATE
        return max(FakeTv.NOTHING_DB, powerToDb(power))
    }

    override val peakDb get() = amplitudeToDb((max(0, heard - RATE / 2) until heard).maxOfOrNull { max(abs(sound.left[it]), abs(sound.right[it])) } ?: 0.0)

    override fun snapshot(samples: ByteArray): Double {
        val latest = DoubleArray(samples.size) {
            val i = heard - ((samples.size - it) * RATE.toDouble() / sampleRate).roundToInt()
            if (i < 0) 0.0 else sound.left[i] + sound.right[i]
        }
        val peak = max(1e-6, latest.maxOf(::abs))
        for (i in samples.indices) samples[i] = (128 + 127 * latest[i] / peak).roundToInt().toByte()
        return sampleRate.toDouble()
    }

    override fun release() = Unit
}
