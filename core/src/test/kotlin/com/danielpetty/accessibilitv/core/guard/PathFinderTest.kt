package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathFinderTest {
    /** Answers at once, unless [silent]. */
    private class Report : PathReport {
        var says: SoundPath? = SoundPath.GUARDED
        var silent = false
        var asked = 0
        private var late: ((SoundPath?) -> Unit)? = null

        override fun ask(answer: (SoundPath?) -> Unit) {
            asked++
            if (silent) late = answer else answer(says)
        }

        fun answerNow() = late!!(says)
    }

    private val report = Report()
    private val finder = PathFinder(report)
    private var nowMs = 0L
    private var found: SoundPath? = null

    private fun run(seconds: Double, heard: Boolean? = true) = repeat((seconds * 20).toInt()) {
        nowMs += 50
        found = finder.find(nowMs, heard)
    }

    @Test
    fun `asks once a player has settled and then leaves Android in peace`() {
        run(0.6)
        assertEquals(0, report.asked)
        run(0.2)
        assertEquals(SoundPath.GUARDED, found)
        run(3600.0)
        assertEquals(1, report.asked)
    }

    @Test
    fun `asks again when another player starts`() {
        run(60.0)
        report.says = SoundPath.PAST
        finder.playersChanged(nowMs)
        run(0.6, heard = false)
        assertEquals(1, report.asked)
        run(0.2, heard = false)
        assertEquals(SoundPath.PAST, found)
    }

    @Test
    fun `a game that starts sounds all the time does not keep Android busy`() {
        repeat(1200) {
            finder.playersChanged(nowMs)
            run(0.5)
        }
        assertTrue(report.asked in 10..16, "asked ${report.asked} times in ten minutes")
    }

    @Test
    fun `silence casts doubt on what was said before`() {
        run(60.0)
        run(0.1, heard = false)
        assertNull(found)
        run(0.8, heard = false)
        assertEquals(SoundPath.GUARDED, found, "it is just a silent moment")
        assertEquals(2, report.asked)
        report.says = SoundPath.OTHER_MIXER
        run(5.0, heard = false)
        assertEquals(SoundPath.OTHER_MIXER, found, "sound has moved during the silence")
    }

    @Test
    fun `a player that starts in a long silence is asked about soon`() {
        run(10.0)
        run(600.0, heard = false)
        report.says = SoundPath.PAST
        finder.playersChanged(nowMs)
        run(0.8, heard = false)
        assertEquals(SoundPath.PAST, found)
    }

    @Test
    fun `sound that should not be heard casts doubt as well`() {
        report.says = SoundPath.PAST
        run(60.0, heard = false)
        assertEquals(1, report.asked)
        report.says = SoundPath.GUARDED
        run(1.0)
        assertEquals(SoundPath.GUARDED, found)
    }

    @Test
    fun `without answers it asks less and less often`() {
        report.says = null
        run(600.0)
        assertNull(found)
        assertTrue(report.asked in 10..16, "asked ${report.asked} times in ten minutes")
    }

    @Test
    fun `an answer on its way is waited for, but not forever`() {
        report.silent = true
        run(3.0)
        assertEquals(1, report.asked)
        run(6.0)
        assertEquals(2, report.asked)
    }

    @Test
    fun `an answer that comes too late is about something else`() {
        report.silent = true
        run(1.0)
        finder.startOver()
        report.answerNow()
        run(0.1)
        assertNull(found)
    }

    @Test
    fun `a meter that cannot tell casts no doubt`() {
        run(1.0)
        run(60.0, heard = null)
        assertEquals(1, report.asked)
        assertEquals(SoundPath.GUARDED, found)
    }
}
