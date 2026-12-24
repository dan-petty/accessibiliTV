package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.Biquad
import com.danielpetty.accessibilitv.core.audio.BiquadCoefficients
import com.danielpetty.accessibilitv.core.audio.LoudnessMeter
import com.danielpetty.accessibilitv.core.audio.dbToAmplitude
import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

const val RATE = 48_000

/** Stereo sound for tests. */
class Sound(val left: DoubleArray, val right: DoubleArray) {
    val frames get() = left.size
    val seconds get() = frames / RATE.toDouble()

    operator fun plus(other: Sound) = Sound(left + other.left, right + other.right)

    fun mix(other: Sound, atSecond: Double): Sound {
        val offset = (atSecond * RATE).toInt()
        fun sum(a: DoubleArray, b: DoubleArray) = DoubleArray(a.size) { a[it] + if (it - offset in b.indices) b[it - offset] else 0.0 }
        return Sound(sum(left, other.left), sum(right, other.right))
    }

    fun gain(db: Double) = dbToAmplitude(db).let { g -> Sound(DoubleArray(frames) { left[it] * g }, DoubleArray(frames) { right[it] * g }) }

    fun part(from: Double, to: Double) = Sound(
        left.copyOfRange((from * RATE).toInt(), min(frames, (to * RATE).toInt())), right.copyOfRange((from * RATE).toInt(), min(frames, (to * RATE).toInt())),
    )

    /** Loops to fill [seconds]. */
    fun lasting(seconds: Double): Sound = (seconds * RATE).toInt().let { n -> Sound(DoubleArray(n) { left[it % frames] }, DoubleArray(n) { right[it % frames] }) }

    fun track() = LoudnessTrack.of(left, right)

    /** Brings the whole sound to a loudness in LUFS, leaving out pauses as the standard says. */
    fun atLoudness(lufs: Double) = gain(lufs - track().integrated())

    fun atMomentaryPeak(lufs: Double) = gain(lufs - track().maxMomentary(0.0, seconds))
}

/** The loudness of a sound over time, in steps of 10 ms. */
class LoudnessTrack(private val steps: DoubleArray, private val momentary: DoubleArray) {
    fun maxStep(from: Double, to: Double) = range(from, to).maxOf { steps[it] }
    fun maxMomentary(from: Double, to: Double) = range(from, to).maxOf { momentary[it] }
    fun step(index: Int) = steps[index]
    val size get() = steps.size

    fun average(from: Double, to: Double): Double = powerToDb(range(from, to).map { dbToPower(steps[it]) }.average())

    fun integrated(): Double {
        val blocks = (39 until momentary.size step 10).map { momentary[it] }.filter { it > -70 }.ifEmpty { return -70.0 }
        val gate = powerToDb(blocks.map(::dbToPower).average()) - 10
        return powerToDb(blocks.filter { it > gate }.map(::dbToPower).average())
    }

    private fun range(from: Double, to: Double) = (from * 100).toInt() until min(steps.size, (to * 100).toInt())

    companion object {
        fun of(left: DoubleArray, right: DoubleArray): LoudnessTrack {
            val steps = ArrayList<Double>(left.size / 480 + 1)
            val momentary = ArrayList<Double>(left.size / 480 + 1)
            LoudnessMeter(RATE, 2).add(FloatArray(left.size * 2) { (if (it % 2 == 0) left[it / 2] else right[it / 2]).toFloat() }) {
                steps += it.step
                momentary += it.momentary
            }
            return LoudnessTrack(steps.toDoubleArray(), momentary.toDoubleArray())
        }
    }
}

object TestSounds {
    fun silence(seconds: Double) = (seconds * RATE).toInt().let { Sound(DoubleArray(it), DoubleArray(it)) }

    fun pink(seconds: Double, lufs: Double, seed: Int) = stereo(seconds, seed, ::pinkNoise).atLoudness(lufs)

    fun rumble(seconds: Double, lufs: Double, seed: Int) = stereo(seconds, seed) { n, r -> filtered(pinkNoise(n, r), lowPass(150.0)) }.atLoudness(lufs)

    fun hiss(seconds: Double, lufs: Double, seed: Int) = stereo(seconds, seed, ::harshNoise).atLoudness(lufs)

    /** A steady tone that starts within 10 ms. */
    fun tone(seconds: Double, hz: Double, lufs: Double): Sound = mono(seconds) { sin(2 * PI * hz * it / RATE) }.atLoudness(lufs)

    /** An alarm with sharp overtones, sweeping up and down. */
    fun siren(seconds: Double, lufs: Double): Sound {
        var phase = 0.0
        return mono(seconds) { i ->
            phase += (900 + 500 * sin(2 * PI * 0.8 * i / RATE)) / RATE
            if (phase >= 1) phase -= 1.0
            1 - 2 * phase
        }.atLoudness(lufs)
    }

    /** A blast that starts within 5 ms and rings out. [peak] is the loudest 400 ms, in LUFS. */
    fun explosion(seconds: Double, peak: Double, seed: Int): Sound = stereo(seconds, seed) { n, r ->
        val low = filtered(pinkNoise(n, r), lowPass(150.0))
        val wide = pinkNoise(n, r)
        DoubleArray(n) { i -> (3 * low[i] + 0.7 * wide[i]) * min(1.0, i / (0.005 * RATE)) * exp(-i / (1.2 * RATE)) }
    }.atMomentaryPeak(peak)

    /** Rough noise between 2 and 6 kHz, the range in which screams hurt most. */
    fun scream(seconds: Double, lufs: Double, seed: Int): Sound = stereo(seconds, seed) { n, r ->
        val noise = harshNoise(n, r)
        DoubleArray(n) { i -> noise[i] * (0.55 + 0.45 * sin(2 * PI * 70 * i / RATE)) * min(1.0, i / (0.01 * RATE)) }
    }.atLoudness(lufs)

    /**
     * The held cry of a baby, a cat or a rooster, of the kind that is hardest to hold down: most of its sound lies in one or
     * two overtones between 1 and 2 kHz.
     */
    fun cry(seconds: Double, lufs: Double): Sound {
        var phase = 0.0
        val buzz = DoubleArray((seconds * RATE).toInt()) { i ->
            phase += (560 + 30 * sin(2 * PI * 6 * i / RATE)) / RATE
            if (phase >= 1) phase -= 1.0
            1 - 2 * phase
        }
        val voice = filtered(buzz, bandPass(1_700.0, 3.0))
        return mono(seconds) { voice[it] }.atLoudness(lufs)
    }

    /**
     * Something that behaves like speech to a compressor: a buzzing voice of changing pitch, shaped by vowel resonances,
     * in syllables with hissing consonants and short pauses.
     */
    fun speech(seconds: Double, lufs: Double, seed: Int, pitch: Double = 120.0): Sound {
        val random = Random(seed)
        val n = (seconds * RATE).toInt()
        val out = DoubleArray(n)
        var at = 0
        var phase = 0.0
        while (at < n) {
            if (random.nextInt(7) == 0) at += (random.nextDouble(0.15, 0.6) * RATE).toInt()
            if (random.nextInt(3) == 0) {
                val length = (random.nextDouble(0.04, 0.11) * RATE).toInt()
                val hiss = filtered(DoubleArray(length) { gaussian(random) }, highPass(3_000.0), lowPass(10_000.0))
                for (i in 0 until min(length, n - at).coerceAtLeast(0)) out[at + i] += 0.05 * hiss[i] * sin(PI * i / length)
                at += length
            }
            val length = (random.nextDouble(0.09, 0.26) * RATE).toInt()
            val vowel = VOWELS.random(random)
            val tune = pitch * random.nextDouble(0.85, 1.25)
            val loud = dbToAmplitude(random.nextDouble(-8.0, 0.0))
            val buzz = DoubleArray(length) { i ->
                phase += tune * (1 + 0.1 * sin(2 * PI * i / length)) / RATE
                if (phase >= 1) phase -= 1.0
                (1 - 2 * phase) * loud * min(1.0, i / (0.015 * RATE)) * min(1.0, (length - i) / (0.04 * RATE))
            }
            val voice = vowel.foldIndexed(DoubleArray(length)) { f, sum, hz ->
                val resonance = filtered(buzz, bandPass(hz, 6.0 + 2 * f))
                DoubleArray(length) { sum[it] + resonance[it] / (1 + f) }
            }
            for (i in 0 until min(length, n - at).coerceAtLeast(0)) out[at + i] += voice[i]
            at += length
        }
        return Sound(out, out.copyOf()).atLoudness(lufs)
    }

    private val VOWELS = listOf(listOf(730.0, 1090.0, 2440.0), listOf(270.0, 2290.0, 3010.0), listOf(530.0, 1840.0, 2480.0), listOf(570.0, 840.0, 2410.0), listOf(300.0, 870.0, 2240.0))

    private fun mono(seconds: Double, make: (Int) -> Double): Sound =
        DoubleArray((seconds * RATE).toInt()) { make(it) * min(1.0, it / (0.01 * RATE)) }.let { Sound(it, it.copyOf()) }

    private fun stereo(seconds: Double, seed: Int, make: (Int, Random) -> DoubleArray): Sound {
        val n = (seconds * RATE).toInt()
        return Sound(make(n, Random(seed)), make(n, Random(seed + 1000)))
    }

    private fun gaussian(r: Random): Double = (0 until 6).sumOf { r.nextDouble() - 0.5 } * 1.414

    private fun harshNoise(n: Int, r: Random): DoubleArray =
        filtered(DoubleArray(n) { gaussian(r) }, highPass(2_000.0), highPass(2_000.0), lowPass(6_000.0), lowPass(6_000.0))

    private fun pinkNoise(n: Int, r: Random): DoubleArray {
        val b = DoubleArray(6)
        return DoubleArray(n) {
            val w = gaussian(r)
            b[0] = 0.99886 * b[0] + w * 0.0555179
            b[1] = 0.99332 * b[1] + w * 0.0750759
            b[2] = 0.96900 * b[2] + w * 0.1538520
            b[3] = 0.86650 * b[3] + w * 0.3104856
            b[4] = 0.55000 * b[4] + w * 0.5329522
            b.sum() + w * 0.5362
        }
    }

    private fun filtered(x: DoubleArray, vararg filters: BiquadCoefficients): DoubleArray =
        filters.fold(x) { y, c -> Biquad(c).let { filter -> DoubleArray(y.size) { filter.process(y[it]) } } }

    private fun lowPass(hz: Double) = secondOrder(hz, 0.7071) { c, _ -> Triple((1 - c) / 2, 1 - c, (1 - c) / 2) }
    private fun highPass(hz: Double) = secondOrder(hz, 0.7071) { c, _ -> Triple((1 + c) / 2, -(1 + c), (1 + c) / 2) }
    private fun bandPass(hz: Double, q: Double) = secondOrder(hz, q) { _, alpha -> Triple(alpha, 0.0, -alpha) }

    private fun secondOrder(hz: Double, q: Double, top: (Double, Double) -> Triple<Double, Double, Double>): BiquadCoefficients {
        val w = 2 * PI * hz / RATE
        val alpha = sin(w) / (2 * q)
        val a0 = 1 + alpha
        val (b0, b1, b2) = top(cos(w), alpha)
        return BiquadCoefficients(b0 / a0, b1 / a0, b2 / a0, -2 * cos(w) / a0, (1 - alpha) / a0)
    }
}
