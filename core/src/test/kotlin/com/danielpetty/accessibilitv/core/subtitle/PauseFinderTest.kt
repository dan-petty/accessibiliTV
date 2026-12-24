package com.danielpetty.accessibilitv.core.subtitle

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class PauseFinderTest {
    private fun tone(level: Double) = ShortArray(320) { (level * sin(2 * PI * 300 * it / 16_000)).toInt().toShort() }

    /** Plays pieces of 20 ms at these levels, each for so many milliseconds. Returns the times of the pauses. */
    private fun pauses(vararg parts: Pair<Double, Int>, onTick: PauseFinder.(Long) -> Unit = {}): List<Long> {
        val finder = PauseFinder()
        val found = mutableListOf<Long>()
        var now = 0L
        for ((level, ms) in parts) repeat(ms / 20) {
            finder.onTick(now)
            if (finder.sound(tone(level), now)) found += now
            now += 20
        }
        return found
    }

    @Test
    fun `silence after speech ends the phrase once`() {
        assertEquals(listOf(2_600L), pauses(3_000.0 to 2_000, 0.0 to 5_000))
    }

    @Test
    fun `the short breaks within a sentence do not`() {
        assertEquals(emptyList(), pauses(3_000.0 to 1_000, 0.0 to 400, 3_000.0 to 1_000, 0.0 to 400, 3_000.0 to 1_000))
    }

    @Test
    fun `a phrase waits for words that are still on their way`() {
        // Whoever listens is a second behind, and reports twice a second.
        val found = pauses(3_000.0 to 2_000, 0.0 to 4_000) { now -> if (now in 1_000..3_000 && now % 500 == 0L) words(now) }
        assertEquals(listOf(3_800L), found)
    }

    @Test
    fun `soft noise after speech counts as silence`() {
        assertEquals(listOf(2_600L), pauses(6_000.0 to 2_000, 100.0 to 2_000))
    }

    @Test
    fun `quiet speech is no silence`() {
        assertEquals(emptyList(), pauses(200.0 to 10_000))
    }

    @Test
    fun `quiet speech soon counts again after something loud`() {
        val found = pauses(20_000.0 to 1_000, 200.0 to 20_000)
        assertEquals(1, found.size, "$found")
    }

    @Test
    fun `under music the missing words show it`() {
        val found = pauses(3_000.0 to 9_000) { now -> if (now <= 3_000 && now % 200 == 0L) words(now) }
        assertEquals(listOf(5_000L), found)
    }

    @Test
    fun `nothing ends where nothing began`() {
        assertEquals(emptyList(), pauses(0.0 to 10_000))
    }
}
