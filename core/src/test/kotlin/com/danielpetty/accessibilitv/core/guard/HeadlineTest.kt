package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadlineTest {
    private val playing = GuardStatus(coverage = Coverage.PROTECTED, playing = true, app = "film", output = "HDMI ARC", loudnessDb = 6.3, gainDb = -5.2)

    @Test
    fun `good news only comes from the guard itself`() {
        for (coverage in Coverage.entries) {
            for (isPlaying in listOf(true, false)) {
                val status = playing.copy(coverage = coverage, playing = isPlaying)
                val works = coverage in setOf(Coverage.PROTECTED, Coverage.READY)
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
    fun `it does not claim that a soundbar is turned down when nobody can tell`() {
        val past = playing.copy(coverage = Coverage.BYPASSED, volumeLowered = true, isLoweringDoubtful = true)
        val ready = GuardStatus(coverage = Coverage.READY, volumeLowered = true, isLoweringDoubtful = true)
        val texts = listOf(
            headline(past, switchedOn = true, app = "Films").detail,
            past.warning("Films"),
            troubleWithProtection(ready, past, GuardMemory(), switchedOn = true, app = "Films").orEmpty(),
        )
        for (text in texts) {
            assertContains(text, "it may not do that. If it stays loud, turn it down yourself.")
            assertFalse("is turned down" in text)
        }
        assertFalse("soundbar" in past.copy(volumeLowered = false).warning("Films"))
    }

    @Test
    fun `a channel or an HDMI input is not called by the name of a part of the TV`() {
        val app = { name: String? -> "com.example.$name" }
        assertEquals("com.example.film", playing.source(app))
        assertEquals("com.example.null", (null as GuardStatus?).source(app))
        val input = playing.copy(isInput = true, isLoweringDoubtful = true)
        assertEquals("A channel or HDMI input on HDMI ARC.", headline(input, switchedOn = true, app = input.source(app)).detail, "a few TVs send them through the guard")

        val past = input.copy(coverage = Coverage.BYPASSED)
        for (status in listOf(past, past.copy(volumeLowered = true))) {
            val headline = headline(status, switchedOn = true, app = status.source(app))
            assertEquals(Mood.CARE, headline.mood)
            assertContains(headline.title, "Channels and HDMI inputs go past the protection")
            assertContains(headline.detail, "automatic volume")
            for (text in listOf(headline.detail, status.warning(status.source(app)))) {
                assertContains(text, "channels and HDMI inputs")
                assertFalse("com.example" in text)
                assertEquals(status.volumeLowered, "was asked to turn down, but it may not do that" in text)
            }
        }
        assertContains(past.warning(past.source(app)), "Sudden loud sounds are not held down.")

        // Whoever looks at the page has just left the input.
        val quiet = GuardStatus(coverage = Coverage.READY, app = "home", output = "HDMI ARC")
        fun trouble(last: GuardStatus, memory: GuardMemory = GuardMemory()) = troubleWithProtection(quiet, last, memory, switchedOn = true, last.source(app))
        assertContains(trouble(past).orEmpty(), "Channels and HDMI inputs go past the protection.")
        assertNull(trouble(input, GuardMemory(paths = mapOf("film@HDMI ARC" to false))), "that was about what the same app plays from the internet")
        assertContains(past.copy(coverage = Coverage.NOT_WORKING).warning(past.source(app)), "not working right now")
    }

    @Test
    fun `a change that the guard does not know about yet comes before any good news`() {
        for (status in listOf(playing, playing.copy(enabled = false), playing.copy(coverage = Coverage.BYPASSED))) {
            val headline = headline(status, switchedOn = true, app = "Films", isSaved = false)
            assertEquals(Mood.CARE, headline.mood)
            assertContains(headline.title, "does not count yet")
        }
        assertEquals(Mood.BAD, headline(playing.copy(coverage = Coverage.NOT_WORKING), switchedOn = true, app = "Films", isSaved = false).mood)
        assertEquals(Mood.BAD, headline(playing, switchedOn = false, app = "Films", isSaved = false).mood)
    }

    @Test
    fun `without a meter it takes Android or a sound check to confirm that it works`() {
        val deaf = playing.copy(coverage = Coverage.LIMITER_ONLY, loudnessDb = null)
        assertEquals(Mood.CARE, headline(deaf, switchedOn = true, app = "Films").mood)
        assertContains(headline(deaf, switchedOn = true, app = "Films").detail, "may miss that an app goes past it")
        val confirmed = headline(deaf.copy(isConfirmed = true), switchedOn = true, app = "Films")
        assertEquals(Mood.GOOD, confirmed.mood)
        assertContains(confirmed.detail, "stays loud")
    }

    @Test
    fun `a warning says what is known, and no more`() {
        assertFalse(playing.isUnprotected)
        val past = playing.copy(coverage = Coverage.BYPASSED)
        assertTrue(past.isUnprotected)
        for (fine in listOf(past.copy(enabled = false), past.copy(playing = false), past.copy(check = CheckStep.SILENT))) assertFalse(fine.isUnprotected)
        assertEquals("Films sends its sound past the protection. Sudden loud sounds are not held down.", past.warning("Films"))
        assertEquals("Films sends its sound past the protection. The TV is turned down for now.", past.copy(volumeLowered = true).warning("Films"))
        assertContains(past.copy(isDoubtful = true).warning("Films"), "Perhaps")
        assertContains(playing.copy(coverage = Coverage.NOT_WORKING).also { assertTrue(it.isUnprotected) }.warning("Films"), "not working right now")
    }

    @Test
    fun `whoever has just left an app hears what is wrong there`() {
        val quiet = GuardStatus(coverage = Coverage.READY, app = "film", output = "HDMI ARC")
        fun trouble(now: GuardStatus?, last: GuardStatus?, memory: GuardMemory = GuardMemory(), switchedOn: Boolean = true) =
            troubleWithProtection(now, last, memory, switchedOn, app = "Films")

        assertNull(trouble(quiet, playing))
        assertNull(trouble(quiet, last = null), "nothing has played yet")
        assertContains(trouble(quiet, playing.copy(coverage = Coverage.BYPASSED)).orEmpty(), "Films sends its sound past the protection.")
        assertContains(trouble(quiet.copy(volumeLowered = true), playing.copy(coverage = Coverage.BYPASSED)).orEmpty(), "The TV is turned down for now.")
        val previews = GuardMemory(paths = mapOf("film@HDMI ARC" to false))
        assertContains(trouble(quiet, playing, previews).orEmpty(), "Films sends its sound past the protection.", message = "the last thing it played was a preview")
        assertNull(trouble(quiet, playing, GuardMemory(paths = mapOf("film@HDMI" to false))), "that was on another output")
        assertContains(trouble(quiet.copy(coverage = Coverage.NOT_WORKING), playing).orEmpty(), "not working right now")
        assertContains(trouble(now = null, playing).orEmpty(), "The protection is starting.")
        assertContains(trouble(quiet, playing, switchedOn = false).orEmpty(), "not switched on")
        assertNull(trouble(quiet.copy(enabled = false), playing.copy(coverage = Coverage.BYPASSED)), "the settings already say that it is off")
    }

    @Test
    fun `what the guard has learned is told without a promise that it does not keep`() {
        assertEquals("Right now it cannot learn any.", (null as Learned?).inWords())
        assertEquals("It knows none so far.", Learned(expected = 3, came = 1).inWords())
        for (watching in listOf(Learned(sounds = 4), Learned(sounds = 4, expected = 3, came = 2))) assertContains(watching.inWords(), "It knows 4 so far, and")
        assertContains(Learned(sounds = 4, expected = 3, came = 2).inWords(), "right 2 of 3 times. It does nothing before")
        assertEquals("It knows 12 so far, and was right 18 of the last 20 times.", Learned(sounds = 12, expected = 20, came = 18, trusted = 12).inWords())
        assertEquals(
            "It knows 12 so far, and was right 9 of the last 20 times. For now it only acts on 2 of them, where it was right three times in a row.",
            Learned(sounds = 12, expected = 20, came = 9, trusted = 2).inWords(),
        )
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
