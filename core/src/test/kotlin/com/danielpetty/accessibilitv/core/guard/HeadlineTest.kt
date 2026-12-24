package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class HeadlineTest {
    private val playing = GuardStatus(coverage = Coverage.PROTECTED, playing = true, app = "film", output = "HDMI ARC", loudnessDb = 6.3, gainDb = -5.2)

    @Test
    fun `good news only comes from the guard itself`() {
        for (coverage in Coverage.entries) {
            for (isPlaying in listOf(true, false)) {
                val status = playing.copy(coverage = coverage, playing = isPlaying)
                val works = coverage in setOf(Coverage.PROTECTED, Coverage.READY, Coverage.LIMITER_ONLY)
                assertEquals(works, headline(status, switchedOn = true, app = "Films").mood == Mood.GOOD, "$coverage")
                assertEquals(Mood.OFF, headline(status.copy(enabled = false), switchedOn = true, app = "Films").mood)
                assertEquals(Mood.BAD, headline(status, switchedOn = false, app = "Films").mood)
            }
        }
        assertEquals(Mood.CARE, headline(null, switchedOn = true, app = "Films").mood)
    }

    @Test
    fun `it says where the sound goes, and when the TV was turned down`() {
        assertEquals("Films on HDMI ARC.", headline(playing, switchedOn = true, app = "Films").detail)
        val past = headline(playing.copy(coverage = Coverage.BYPASSED, volumeLowered = true), switchedOn = true, app = "Films")
        assertContains(past.title, "Films sends its sound past")
        assertContains(past.detail, "The TV is turned down for now.")
        assertFalse("turned down" in headline(playing.copy(coverage = Coverage.BYPASSED), switchedOn = true, app = "Films").detail)
    }

    @Test
    fun `loudness is told in words`() {
        assertEquals("6 dB louder than normal speech, turned down by 5 dB", playing.loudnessInWords())
        assertEquals("As loud as normal speech", playing.copy(loudnessDb = 0.4, gainDb = -0.4).loudnessInWords())
        assertEquals("8 dB quieter than normal speech, turned up by 3 dB", playing.copy(loudnessDb = -8.2, gainDb = 3.1).loudnessInWords())
        assertEquals("Almost silent", playing.copy(loudnessDb = -60.0, gainDb = 0.0).loudnessInWords())
        assertNull(playing.copy(loudnessDb = null).loudnessInWords())
        assertNull(playing.copy(playing = false).loudnessInWords())
        assertNull(playing.copy(coverage = Coverage.BYPASSED).loudnessInWords(), "nothing is turned down there")
    }
}
