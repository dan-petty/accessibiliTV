package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathFinderTest {
    /** Answers at once, unless [silent]. */
    private class Report : PathReport {
        var says: SoundPath? = SoundPath.GUARDED
        var isHalved = false
        var silent = false
        var asked = 0
        private var late: ((SoundPaths?) -> Unit)? = null

        /** The report that leads to [says]. */
        private fun paths() = when (says) {
            SoundPath.GUARDED -> listOf(SoundPaths.Way("MIXER", true, 1, volumeDb = -28.0, isHalved = isHalved))
            SoundPath.OTHER_MIXER -> listOf(SoundPaths.Way("MIXER", true, 0), SoundPaths.Way("MIXER", false, 1, volumeDb = -28.0))
            SoundPath.PAST -> listOf(SoundPaths.Way("DIRECT", false, 1))
            null -> null
        }?.let(::SoundPaths)

        override fun ask(answer: (SoundPaths?) -> Unit) {
            asked++
            if (silent) late = answer else answer(paths())
        }

        fun answerNow() = late!!(paths())
    }

    private val report = Report()
    private val volumes = mutableListOf<Pair<Double, Long>>()
    private val finder = PathFinder(report) { volumeDb, askedMs -> volumes += volumeDb to askedMs }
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
    fun `passes on what Android says about the volume ahead of the effect`() {
        run(1.0)
        assertEquals(listOf(-28.0 to 750L), volumes)
        report.says = SoundPath.OTHER_MIXER
        finder.askAgain(nowMs)
        run(1.0)
        assertEquals(2, report.asked)
        assertEquals(1, volumes.size, "that volume is about another mixer")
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

    /** There, another player may well mean another loudness. */
    @Test
    fun `where Android halves surround sound, the next question never has to wait long`() {
        fun longestWait(): Double {
            var longest = 0.0
            repeat(30) {
                run(3.0)
                finder.playersChanged(nowMs)
                val before = report.asked
                val from = nowMs
                while (report.asked == before) run(0.05)
                longest = maxOf(longest, (nowMs - from) / 1000.0)
            }
            return longest
        }
        assertTrue(longestWait() > 50)
        report.isHalved = true
        assertTrue(longestWait() > 50, "that has to be found out first")
        report.isHalved = false
        assertTrue(longestWait() <= 10.7, "${longestWait()}")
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
        assertTrue(volumes.isEmpty())
    }

    @Test
    fun `a meter that cannot tell casts no doubt`() {
        run(1.0)
        run(60.0, heard = null)
        assertEquals(1, report.asked)
        assertEquals(SoundPath.GUARDED, found)
    }
}
