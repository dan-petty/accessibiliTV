package com.danielpetty.accessibilitv.core.learn

import kotlin.test.Test
import kotlin.test.assertEquals

class RecentSoundTest {
    /** Each sample is the millisecond it belongs to. */
    private fun play(sound: RecentSound, fromMs: Int, toMs: Int) {
        for (start in fromMs until toMs step 20) sound.add(ShortArray(320) { (start + it / 16).toShort() }, start + 20L)
    }

    @Test
    fun `it gives back what was played at that time`() {
        val sound = RecentSound(seconds = 3)
        play(sound, 0, 10_000)
        val piece = sound.between(8_000, 9_000)
        assertEquals(16_000, piece.size)
        assertEquals(8_000 to 8_999, piece.first() to piece.last())
    }

    private infix fun Int.to(other: Int) = Pair(this.toShort(), other.toShort())

    @Test
    fun `what is too old or not yet there is left out`() {
        val sound = RecentSound(seconds = 3)
        play(sound, 0, 10_000)
        assertEquals(7_000 to 7_499, sound.between(5_000, 7_500).let { it.first() to it.last() })
        assertEquals(9_500 to 9_999, sound.between(9_500, 12_000).let { it.first() to it.last() })
        assertEquals(0, sound.between(1_000, 2_000).size)
        assertEquals(0, RecentSound().between(0, 1_000).size)
    }

    @Test
    fun `nothing is left of what was heard before the TV slept`() {
        val sound = RecentSound()
        play(sound, 0, 5_000)
        assertEquals(1_000, sound.between(4_000, 5_000).size / 16)
        // It sleeps for a few seconds, and the recording runs again.
        play(sound, 9_000, 9_500)
        assertEquals(9_000 to 9_499, sound.between(8_000, 9_500).let { it.first() to it.last() })
    }

    private infix fun Short.to(other: Short) = Pair(this, other)
}
