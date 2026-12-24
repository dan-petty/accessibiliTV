package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpikeDetectorTest {
    private val speechLevel = GuardController.SPEECH_LUFS

    private fun eventsIn(sound: Sound): List<LoudEvent> {
        val track = sound.track()
        val detector = SpikeDetector()
        val found = (0 until track.size step 2).mapNotNull { detector.add(it * 10L, maxOf(track.step(it), track.step(minOf(it + 1, track.size - 1))) - speechLevel) }
        return found + listOfNotNull(detector.current)
    }

    @Test
    fun `an explosion after speech is one event with the right numbers`() {
        val events = eventsIn(TestSounds.speech(8.0, speechLevel, 1) + TestSounds.explosion(4.0, speechLevel + 20, 6) + TestSounds.speech(4.0, speechLevel, 2))
        val event = events.single()
        assertEquals(8_000.0, event.atMs.toDouble(), 100.0)
        assertEquals(20.0, event.peakDb, 4.0)
        assertTrue(event.jumpDb > 14, "jump ${event.jumpDb}")
        assertTrue(event.riseMs <= 120 && event.durationMs in 300..3_000, "$event")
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
        val sound = TestSounds.pink(6.0, speechLevel - 20, 3).mix(TestSounds.pink(3.0, speechLevel + 18, 4).part(1.0, 1.08), 4.0)
        assertEquals(4_000.0, eventsIn(sound).single().atMs.toDouble(), 60.0)
    }

    @Test
    fun `sound that stays loud becomes the new normal`() {
        val events = eventsIn(TestSounds.pink(5.0, speechLevel - 5, 3) + TestSounds.pink(40.0, speechLevel + 14, 4))
        assertEquals(1, events.size)
        assertTrue(events.single().durationMs < 10_000, "${events.single()}")
    }
}
