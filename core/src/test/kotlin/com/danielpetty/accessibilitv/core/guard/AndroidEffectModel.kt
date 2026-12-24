package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.Fft
import com.danielpetty.accessibilitv.core.audio.dbToAmplitude
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What Android's own DynamicsProcessing effect does to sound, block by block. It follows the open source engine,
 * media/libeffects/dynamicsproc/dsp/DPFrequency.cpp, which is the same from Android 12 to 17: blocks of 512 samples
 * that overlap by half, a compressor for each band, then one limiter for all channels.
 */
class AndroidEffectModel(private val sampleRate: Int, private val channels: Int, frameMs: Double = 10.0) {
    private val block = (frameMs * sampleRate / 1000).toInt().let { if (it.countOneBits() == 1) it else it.takeHighestOneBit() * 2 }
    val hop = block / 2
    private val bins = block / 2
    private val blocksPerSecond = sampleRate.toDouble() / hop
    private val fft = Fft(block)
    private val window = DoubleArray(block) { i ->
        val rise = if (i < hop) i else i - (block - 2 * hop)
        sqrt(0.5 * (1 - cos(2 * PI * rise / (2 * hop - 1))))
    }
    private val windowRms = sqrt(window.sumOf { it * it } / block)

    private val input = Array(channels) { DoubleArray(block) }
    private val tail = Array(channels) { DoubleArray(hop) }
    private var bandEnvelopes = Array(channels) { DoubleArray(0) }
    private val limiterEnvelope = DoubleArray(channels)

    lateinit var setting: EffectSetting

    /** Takes [hop] new samples for each channel and gives back the [hop] samples that are finished. */
    fun process(fresh: Array<DoubleArray>): Array<DoubleArray> {
        val spectra = Array(channels) { ch ->
            input[ch].copyInto(input[ch], 0, hop, block)
            fresh[ch].copyInto(input[ch], hop)
            val re = DoubleArray(block) { input[ch][it] * window[it] }
            val im = DoubleArray(block)
            fft.forward(re, im)
            val gain = dbToAmplitude(setting.inputGainDb)
            for (k in 0 until bins) {
                re[k] *= gain
                im[k] *= gain
            }
            compress(ch, re, im)
            re to im
        }
        val limiterGain = (0 until channels).minOf { ch -> limiterGain(ch, spectra[ch].first, spectra[ch].second) }
        val gain = limiterGain * dbToAmplitude(setting.trimDb)
        return Array(channels) { ch ->
            val (re, im) = spectra[ch]
            for (k in 0 until bins) {
                re[k] *= gain
                im[k] *= gain
            }
            // The transform back to samples only looks at the lower half and assumes the rest is its mirror image. As in
            // Android, no gain is applied to the single bin at half the sample rate, which real sound leaves empty.
            for (k in 1 until bins) {
                re[block - k] = re[k]
                im[block - k] = -im[k]
            }
            im[0] = 0.0
            im[bins] = 0.0
            fft.inverse(re, im)
            DoubleArray(hop) { i -> re[i] * window[i] + tail[ch][i] }.also {
                for (i in 0 until hop) tail[ch][i] = re[hop + i] * window[hop + i]
            }
        }
    }

    private fun compress(ch: Int, re: DoubleArray, im: DoubleArray) {
        val bands = setting.bands
        if (bandEnvelopes[ch].size != bands.size) bandEnvelopes[ch] = DoubleArray(bands.size)
        var start = 0
        bands.forEachIndexed { b, band ->
            val stop = min(bins - 1, (0.5 + band.upToHz * block / sampleRate).toInt())
            val envelope = follow(level(re, im, start, stop), bandEnvelopes[ch][b], band.attackMs, band.releaseMs)
            bandEnvelopes[ch][b] = envelope
            val level = 20 * log10(maxOf(envelope, 1e-6))
            val halfKnee = band.kneeDb / 2
            val over = level - band.thresholdDb
            val change = when {
                over > halfKnee -> (1 / band.ratio - 1) * over
                over > -halfKnee -> (1 / band.ratio - 1) * (over + halfKnee) * (over + halfKnee) / (halfKnee * 4)
                else -> 0.0
            }
            val gain = dbToAmplitude(change)
            for (k in start..stop) {
                re[k] *= gain
                im[k] *= gain
            }
            start = stop + 1
        }
    }

    private fun limiterGain(ch: Int, re: DoubleArray, im: DoubleArray): Double {
        val envelope = follow(level(re, im, 0, bins - 1), limiterEnvelope[ch], SoundProfile.LIMITER_ATTACK_MS, SoundProfile.LIMITER_RELEASE_MS)
        limiterEnvelope[ch] = envelope
        val over = 20 * log10(maxOf(envelope, 1e-12)) - setting.limiterThresholdDb
        return if (over > 0) dbToAmplitude((1 / SoundProfile.LIMITER_RATIO - 1) * over) else 1.0
    }

    private fun level(re: DoubleArray, im: DoubleArray, first: Int, last: Int): Double {
        var energy = 0.0
        for (k in first..last) energy += re[k] * re[k] + im[k] * im[k]
        return sqrt(energy * 2) / (block * windowRms)
    }

    private fun follow(level: Double, before: Double, attackMs: Double, releaseMs: Double): Double {
        val time = if (level > before) attackMs else releaseMs
        val keep = exp(-1.0 / (time / 1000 * blocksPerSecond))
        return (1 - keep) * level + keep * before
    }
}
