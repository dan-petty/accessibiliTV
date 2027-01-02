package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.guard.Coverage
import com.danielpetty.accessibilitv.core.guard.GuardStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BlockedSoundTest {
    private val blocked = BlockedSound()
    private var nowMs = 0L
    private val loud = GuardStatus(playing = true, app = "films", loudnessDb = 0.0)

    /** True when something counted as blocked at the end. */
    private fun play(seconds: Double, level: Int, guard: GuardStatus?): Boolean {
        repeat((seconds * 50).toInt()) {
            blocked.sound(ShortArray(320) { i -> (if (i % 2 == 0) level else -level).toShort() }, guard, nowMs)
            nowMs += 20
        }
        return blocked.blocked != null
    }

    @Test
    fun `silence only counts while the guard hears something`() {
        assertFalse(play(60.0, 0, loud.copy(playing = false)))
        assertFalse(play(60.0, 0, loud.copy(loudnessDb = -40.0)))
        assertFalse(play(60.0, 0, null))
        assertFalse(play(7.5, 0, loud))
        assertTrue(play(1.0, 0, loud))
    }

    @Test
    fun `without a reading of the loudness it takes longer`() {
        assertFalse(play(25.0, 0, loud.copy(loudnessDb = null)))
        assertTrue(play(6.0, 0, loud.copy(loudnessDb = null)))
    }

    @Test
    fun `sound that goes past the guard is not taken for a quiet scene`() {
        val past = loud.copy(coverage = Coverage.BYPASSED, loudnessDb = -93.0)
        assertFalse(play(25.0, 0, past))
        assertTrue(play(6.0, 0, past))
    }

    @Test
    fun `quiet sound is not blocked sound`() {
        assertFalse(play(60.0, 50, loud))
    }

    @Test
    fun `it stays blocked in a pause, and starts over with the next app or with the first sound`() {
        play(9.0, 0, loud)
        assertTrue(play(30.0, 0, loud.copy(playing = false)))
        assertFalse(play(0.1, 0, loud.copy(app = "music")))
        assertTrue(play(9.0, 0, loud.copy(app = "music")))
        assertFalse(play(0.02, 2_000, loud.copy(app = "music")))
        assertEquals(false, play(5.0, 0, loud.copy(app = "music")))
    }

    @Test
    fun `that a channel of the TV stays silent here says nothing about the app that shows it, nor the other way round`() {
        val app = loud.copy(app = "tv")
        for (what in listOf(app.copy(isInput = true), app, app.copy(isInput = true))) {
            assertFalse(play(5.0, 0, what))
            assertTrue(play(5.0, 0, what))
            assertEquals(what, blocked.blocked)
        }
        assertFalse(play(0.02, 0, null))
    }
}
