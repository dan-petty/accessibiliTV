package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.assistant.Trouble
import com.danielpetty.accessibilitv.core.guard.Mood
import com.danielpetty.accessibilitv.core.settings.Subtitles
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CaptionStatusTest {
    private val on = Subtitles(enabled = true)
    private val listening = CaptionStatus(isRunning = true, speech = SpeechState.LISTENING)
    private fun headline(status: CaptionStatus, subtitles: Subtitles = on, guardRuns: Boolean = true) = captionHeadline(status, subtitles, guardRuns) { "Films" }

    @Test
    fun `good news only comes when somebody listens and the words can be seen`() {
        for (speech in SpeechState.entries) for (listener in Listener.entries) for (runs in listOf(true, false)) for (guard in listOf(true, false)) {
            val status = CaptionStatus(isRunning = runs, listener = listener, speech = speech)
            assertEquals(runs && guard && speech == SpeechState.LISTENING, headline(status, guardRuns = guard).mood == Mood.GOOD, "$status, guard $guard")
            assertEquals(Mood.OFF, headline(status, Subtitles()).mood)
        }
        assertEquals(Mood.CARE, headline(listening.copy(blockedApp = "films")).mood)
        assertEquals(Mood.CARE, headline(listening.copy(homeTrouble = SpeechState.NOT_REACHABLE)).mood)
    }

    @Test
    fun `it says what is in the way`() {
        assertContains(headline(listening.copy(blockedApp = "films")).title, "Films keeps its sound to itself")
        assertContains(headline(listening.copy(homeTrouble = SpeechState.KEY_REFUSED)).detail, "did not accept the password")
        assertContains(headline(CaptionStatus()).title, "permission")
        assertContains(headline(CaptionStatus(wasRefused = true), Subtitles()).title, "did not allow")
        assertContains(headline(CaptionStatus(isWithoutSound = true)).title, "does not hand out any sound")
        val unusable = listening.copy(speech = SpeechState.NOT_USABLE)
        assertContains(headline(unusable).detail, "too slow")
        assertContains(headline(unusable, on.copy(speechLanguage = "de-DE")).title, "only understands English")
        assertContains(headline(unusable.copy(listener = Listener.HOME)).detail, "the way it is set up")
    }

    @Test
    fun `it says why lines are not repaired or translated`() {
        val spanish = on.copy(translateTo = "es")
        assertNull(careInWords(listening, on, hasAssistant = true))
        assertNull(careInWords(listening, on, hasAssistant = false))
        assertContains(assertNotNull(careInWords(listening, spanish, hasAssistant = false)), "none is set up")
        for (trouble in Trouble.entries) {
            assertContains(assertNotNull(careInWords(listening.copy(careTrouble = trouble), spanish, hasAssistant = true)), "not translated")
            assertContains(assertNotNull(careInWords(listening.copy(careTrouble = trouble), on, hasAssistant = true)), "not repaired")
        }
    }
}
