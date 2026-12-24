package com.danielpetty.accessibilitv.core.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class LoudnessMeterTest {
    private fun sine(freq: Double, dbfs: Double, seconds: Double, rate: Int, channels: Int): FloatArray {
        val amp = dbToAmplitude(dbfs)
        val frames = (seconds * rate).toInt()
        return FloatArray(frames * channels) { i -> (amp * sin(2.0 * PI * freq * (i / channels) / rate)).toFloat() }
    }

    @Test
    fun `filter design reproduces the 48 kHz table of the standard`() {
        val shelf = KWeighting.shelfCoefficients(48_000)
        assertEquals(1.53512485958697, shelf.b0, 1e-9)
        assertEquals(-2.69169618940638, shelf.b1, 1e-9)
        assertEquals(1.19839281085285, shelf.b2, 1e-9)
        assertEquals(-1.69065929318241, shelf.a1, 1e-9)
        assertEquals(0.73248077421585, shelf.a2, 1e-9)
        val highPass = KWeighting.highPassCoefficients(48_000)
        assertEquals(-1.99004745483398, highPass.a1, 1e-9)
        assertEquals(0.99007225036621, highPass.a2, 1e-9)
    }

    /** EBU Tech 3341 test 1 and 2: a stereo 1 kHz sine at -23 dBFS reads -23 LUFS, and at -33 dBFS reads -33 LUFS. */
    @Test
    fun `stereo reference tones read their level in LUFS`() {
        for (level in listOf(-23.0, -33.0)) {
            val meter = LoudnessMeter(48_000, 2)
            meter.add(sine(1000.0, level, 5.0, 48_000, 2))
            assertEquals(level, meter.momentary, 0.1, "momentary at $level dBFS")
            assertEquals(level, meter.shortTerm, 0.1, "short-term at $level dBFS")
        }
    }

    @Test
    fun `reading does not depend on the sample rate`() {
        for (rate in listOf(16_000, 32_000, 44_100, 48_000)) {
            val meter = LoudnessMeter(rate, 2)
            meter.add(sine(1000.0, -23.0, 4.0, rate, 2))
            assertEquals(-23.0, meter.shortTerm, 0.1, "at $rate Hz")
        }
    }

    @Test
    fun `reading does not depend on how the audio is split into buffers`() {
        val tone = sine(440.0, -20.0, 4.0, 48_000, 2)
        val whole = LoudnessMeter(48_000, 2).apply { add(tone) }
        val pieces = LoudnessMeter(48_000, 2)
        var i = 0
        while (i < tone.size) {
            val n = minOf(386, tone.size - i)
            pieces.add(tone.copyOfRange(i, i + n))
            i += n
        }
        assertEquals(whole.shortTerm, pieces.shortTerm, 1e-9)
    }

    @Test
    fun `silence and the empty meter report the silence floor`() {
        val meter = LoudnessMeter(48_000, 2)
        assertEquals(SILENCE_DB, meter.momentary)
        meter.add(FloatArray(48_000 * 2))
        assertEquals(SILENCE_DB, meter.momentary)
    }

    @Test
    fun `the low-frequency channel of five point one is ignored and surrounds count more`() {
        fun onlyChannel(ch: Int): Double {
            val mono = sine(1000.0, -23.0, 4.0, 48_000, 1)
            val meter = LoudnessMeter(48_000, 6)
            meter.add(FloatArray(mono.size * 6) { if (it % 6 == ch) mono[it / 6] else 0f })
            return meter.shortTerm
        }
        assertEquals(SILENCE_DB, onlyChannel(3))
        assertEquals(1.49, onlyChannel(4) - onlyChannel(0), 0.05)
    }
}
