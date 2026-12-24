package com.danielpetty.accessibilitv.core.subtitle

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeechFormatTest {
    /** A second of a tone, in both channels, and what becomes of it in pieces of 20 milliseconds. */
    private fun convert(hz: Double, left: Double = 10_000.0, right: Double = left): ShortArray {
        val stereo = ShortArray(96_000) { i -> (sin(2 * PI * hz * (i / 2) / 48_000) * if (i % 2 == 0) left else right).roundToInt().toShort() }
        val format = SpeechFormat()
        return stereo.toList().chunked(1_920).map { format.convert(it.toShortArray()) }.reduce(ShortArray::plus)
    }

    private fun changeDb(hz: Double): Double {
        // The filter needs a moment to fill up.
        val out = convert(hz).drop(400).toShortArray()
        return 20 * log10((PauseFinder.rms(out) + 1e-9) / (10_000 / 1.41421356))
    }

    @Test
    fun `speech passes unchanged, and what is too high for it goes`() {
        assertEquals(16_000, convert(440.0).size)
        for (hz in listOf(80.0, 300.0, 1_000.0, 3_000.0, 5_000.0, 6_500.0)) assertTrue(abs(changeDb(hz)) < 0.5, "$hz Hz changes by ${changeDb(hz)} dB")
        for (hz in listOf(8_300.0, 9_000.0, 12_000.0, 16_000.0, 20_000.0)) assertTrue(changeDb(hz) < -40, "$hz Hz changes by only ${changeDb(hz)} dB")
    }

    @Test
    fun `a tone keeps its pitch`() {
        val out = convert(1_000.0).drop(400)
        val rises = (1 until out.size).count { out[it - 1] < 0 && out[it] >= 0 }
        assertTrue(rises in 974..976, "$rises in 0.975 seconds")
    }

    @Test
    fun `both channels count the same`() {
        assertContentEquals(convert(500.0, 8_000.0, 0.0), convert(500.0, 0.0, 8_000.0))
        assertEquals(PauseFinder.rms(convert(500.0, 4_000.0)), PauseFinder.rms(convert(500.0, 8_000.0, 0.0)), 5.0)
    }

    @Test
    fun `the loudest sound does not wrap around`() {
        val square = ShortArray(9_600) { if (it / 2 % 100 < 50) Short.MAX_VALUE else Short.MIN_VALUE }
        val out = SpeechFormat().convert(square).drop(40)
        assertTrue(out.max() == Short.MAX_VALUE && out.min() == Short.MIN_VALUE)
        assertTrue((1 until out.size).count { out[it] > 0 != out[it - 1] > 0 } <= 2 * 4_800 / 100 + 1, "the sign changes only with the sound")
    }
}
