package com.danielpetty.accessibilitv.core.learn

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SoundTraceTest {
    /** Any sound of more than four minutes: how strong it is in each band, and how loud, twenty times a second. */
    private val sound = Random(1).let { random ->
        List(5_200) { DoubleArray(BANDS) { random.nextDouble(-60.0, 0.0) } to random.nextDouble(-20.0, 20.0) }
    }

    private fun traceOf(part: List<Pair<DoubleArray, Double>>) = SoundTrace().apply {
        part.forEachIndexed { i, (bands, loudDb) -> add(i * 50L, bands, loudDb) {} }
    }

    /** Everything that is known of the last twenty seconds. */
    private fun SoundTrace.last(): List<List<Number>> {
        val from = steps - 800
        val signs = signs.cut(from, 800)
        return listOf(signs.grown.toList(), signs.shrunk.toList(), levels.slice(from * BANDS until steps * BANDS), loudness.slice(from until steps))
    }

    @Test
    fun `what was heard last is the same, however long it has gone on before`() {
        val long = traceOf(sound)
        assertTrue(traceOf(sound.takeLast(600)).last() == long.last())
        assertEquals(5_199 * 50L, long.timeOf(long.steps - 1))
    }
}
