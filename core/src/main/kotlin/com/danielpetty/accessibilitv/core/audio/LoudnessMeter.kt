package com.danielpetty.accessibilitv.core.audio

/**
 * Measures loudness in LUFS from PCM samples, following ITU-R BS.1770 with the time windows of EBU Tech 3341.
 *
 * Feed it interleaved samples as they arrive. It works in 10 ms steps, so that no short peak falls between two of them.
 * It holds no audio, only the energy of recent steps.
 */
class LoudnessMeter(private val sampleRate: Int, private val channels: Int) {
    init {
        require(sampleRate >= 8000) { "sample rate $sampleRate is too low to measure loudness" }
        require(channels in 1..8) { "unsupported channel count $channels" }
    }

    private val filters = Array(channels) { KWeighting(sampleRate) }
    private val stepFrames = sampleRate / 100
    private val stepEnergy = DoubleArray(SHORT_TERM_STEPS)
    private var stepsFilled = 0
    private var stepIndex = 0
    private var energySum = 0.0
    private var framesInStep = 0

    /** Level of the last 10 ms, with the same frequency weighting. */
    val step: Double get() = loudnessOfLast(1)

    /** Loudness of the last 400 ms. */
    val momentary: Double get() = loudnessOfLast(MOMENTARY_STEPS)

    /** Loudness of the last 3 s. */
    val shortTerm: Double get() = loudnessOfLast(SHORT_TERM_STEPS)

    /** Adds interleaved samples in the range -1..1. [onStep] runs after each completed 10 ms step. */
    fun add(samples: FloatArray, count: Int = samples.size, onStep: (LoudnessMeter) -> Unit = {}) {
        require(count % channels == 0) { "$count samples do not divide into $channels channels" }
        var i = 0
        while (i < count) {
            for (ch in 0 until channels) {
                val y = filters[ch].process(samples[i + ch].toDouble())
                energySum += channelWeight(ch) * y * y
            }
            i += channels
            if (++framesInStep == stepFrames) {
                stepEnergy[stepIndex] = energySum / stepFrames
                stepIndex = (stepIndex + 1) % SHORT_TERM_STEPS
                if (stepsFilled < SHORT_TERM_STEPS) stepsFilled++
                energySum = 0.0
                framesInStep = 0
                onStep(this)
            }
        }
    }

    fun reset() {
        filters.forEach { it.reset() }
        stepsFilled = 0
        stepIndex = 0
        energySum = 0.0
        framesInStep = 0
    }

    private fun loudnessOfLast(steps: Int): Double {
        val n = minOf(steps, stepsFilled)
        if (n == 0) return SILENCE_DB
        var sum = 0.0
        for (k in 1..n) sum += stepEnergy[(stepIndex - k + SHORT_TERM_STEPS) % SHORT_TERM_STEPS]
        val mean = sum / n
        return if (mean <= 0.0) SILENCE_DB else (LUFS_OFFSET + powerToDb(mean)).coerceAtLeast(SILENCE_DB)
    }

    /** Android channel order for 5.1 is L, R, C, LFE, Ls, Rs. The standard skips the LFE and lifts the surrounds. */
    private fun channelWeight(channel: Int): Double = when {
        channels < 6 -> 1.0
        channel == 3 -> 0.0
        channel >= 4 -> 1.41
        else -> 1.0
    }

    companion object {
        private const val MOMENTARY_STEPS = 40
        private const val SHORT_TERM_STEPS = 300
        private const val LUFS_OFFSET = -0.691
    }
}
