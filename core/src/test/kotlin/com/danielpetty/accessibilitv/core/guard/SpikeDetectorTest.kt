package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpikeDetectorTest {
    private val speechLevel = GuardController.SPEECH_LUFS

    /** Shows the detector what Android's meter would show: the last half second, twenty times a second. */
    private fun eventsIn(sound: Sound): List<LoudEvent> {
        val track = sound.track()
        val detector = SpikeDetector()
        val found = (1 until track.size / 5).mapNotNull { detector.add(it * 50L, track.average(maxOf(0.0, it * 0.05 - 0.5), it * 0.05) - speechLevel) }
        return found + listOfNotNull(detector.current)
    }

    @Test
    fun `an explosion after speech is one event with the right numbers`() {
        val event = eventsIn(TestSounds.speech(8.0, speechLevel, 1) + TestSounds.explosion(4.0, speechLevel + 20, 6) + TestSounds.speech(4.0, speechLevel, 2)).single()
        assertEquals(8_050.0, event.atMs.toDouble(), 60.0)
        assertEquals(20.0, event.peakDb, 3.0)
        assertTrue(event.durationMs in 300..3_000, "$event")
    }

    @Test
    fun `speech alone is no event`() {
        for (seed in 1..4) assertEquals(emptyList(), eventsIn(TestSounds.speech(20.0, speechLevel, seed)), "seed $seed")
    }

    @Test
    fun `speech after a long silence is no event`() {
        assertEquals(emptyList(), eventsIn(TestSounds.speech(5.0, speechLevel, 1) + TestSounds.silence(6.0) + TestSounds.speech(5.0, speechLevel, 2)))
    }

    @Test
    fun `a short bang in a quiet scene is found`() {
        val sound = TestSounds.pink(6.0, speechLevel - 20, 3).mix(TestSounds.pink(3.0, speechLevel + 20, 4).part(1.0, 1.1), 4.0)
        val event = eventsIn(sound).single()
        assertEquals(4_050.0, event.atMs.toDouble(), 60.0)
        assertEquals(100, event.durationMs)
    }

    @Test
    fun `sound that stays loud becomes the new normal`() {
        val events = eventsIn(TestSounds.pink(5.0, speechLevel - 5, 3) + TestSounds.pink(40.0, speechLevel + 14, 4))
        assertEquals(1, events.size)
        assertTrue(events.single().durationMs < 10_000, "${events.single()}")
    }

    @Test
    fun `sound that was loud for long can still be topped`() {
        val sound = TestSounds.pink(5.0, speechLevel - 5, 3) + TestSounds.pink(30.0, speechLevel + 11, 4) + TestSounds.pink(1.0, speechLevel + 25, 5) + TestSounds.pink(5.0, speechLevel, 6)
        assertEquals(2, eventsIn(sound).size)
    }
}
