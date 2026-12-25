package com.danielpetty.accessibilitv.core.learn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HeardSoundTest {
    private fun name(vararg sounds: Pair<String, Double>) = sounds.map { HeardSound(it.first, it.second) }.inAWord()

    @Test
    fun `the special sound says more than speech and music`() {
        assertEquals("siren", name("Speech" to 0.9, "Music" to 0.7, "Siren" to 0.35, "Vehicle" to 0.1))
        assertEquals("gunshot", name("Gunshot, gunfire" to 0.6))
        assertEquals("applause", name("Television" to 0.8, "Applause" to 0.5))
    }

    @Test
    fun `without one it was speech or music`() {
        assertEquals("music", name("Music" to 0.7, "Speech" to 0.5, "Siren" to 0.05))
        assertEquals(VOICE, name("Male speech, man speaking" to 0.6))
        assertEquals(VOICE, name("Speech" to 0.7, "Narration, monologue" to 0.4, "Music" to 0.2))
    }

    @Test
    fun `a wide word is only good for a sound without a name of its own`() {
        assertEquals("aircraft", name("Vehicle" to 0.8, "Aircraft" to 0.7, "Fixed-wing aircraft, airplane" to 0.6))
        assertEquals("dog", name("Animal" to 0.9, "Domestic animals, pets" to 0.8, "Dog" to 0.3, "Bark" to 0.2, "Speech" to 0.9))
        assertEquals("vehicle", name("Engine" to 0.3, "Vehicle" to 0.7, "Truck" to 0.1))
        assertEquals("siren", name("Emergency vehicle" to 0.8, "Police car (siren)" to 0.6, "Siren" to 0.5))
    }

    @Test
    fun `a guess is no name`() {
        assertNull(name("Speech" to 0.3, "Siren" to 0.1))
        assertNull(name("Silence" to 0.99, "Inside, small room" to 0.8))
        assertNull(name())
    }
}
