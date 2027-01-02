package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PathWatchTest {
    private val fine = PathSigns(effectWorks = true, playing = true, meterWorks = true, levelDb = -30.0)
    private val nothing = fine.copy(levelDb = -96.0)

    @Test
    fun `sound at the meter means protected`() {
        assertEquals(Coverage.PROTECTED, PathWatch().update(fine, 0))
    }

    @Test
    fun `an app that plays while the meter stays at nothing is reported as bypassed after a moment`() {
        val watch = PathWatch()
        assertEquals(Coverage.READY, watch.update(nothing, 0))
        assertEquals(Coverage.READY, watch.update(nothing, PathWatch.MISSING_MS - 1))
        assertEquals(Coverage.BYPASSED, watch.update(nothing, PathWatch.MISSING_MS))
    }

    @Test
    fun `at a very low volume, quiet scenes are no silence, and silence takes longer to count`() {
        fun firstBypassed(signs: PathSigns) = PathWatch().let { watch -> (0L..600_000L step 50).firstOrNull { watch.update(signs, it) == Coverage.BYPASSED } }
        assertNull(firstBypassed(fine.copy(levelDb = -103.0, faint = true)), "there is sound, although nobody can hear it")
        assertNull(firstBypassed(fine.copy(levelDb = -103.0)))
        assertNull(firstBypassed(fine.copy(levelDb = -70.0, faint = true, onlyClicks = true)), "it may be too quiet for everything else")
        assertEquals(PathWatch.MOST_PATIENCE_MS, firstBypassed(nothing.copy(faint = true)))
        assertNull(firstBypassed(nothing.copy(faint = true, muted = true)))
    }

    /** After an app has sent its sound past the guard, until 10 seconds. */
    private fun past() = PathWatch().apply {
        for (ms in 0L..10_000L step 50) update(nothing, ms)
    }

    @Test
    fun `a click in a menu does not make up for a film that goes past`() {
        val watch = past()
        for (ms in 10_050L..60_000L step 50) {
            val click = fine.copy(onlyClicks = true).takeIf { ms % 1_000 < 550 }
            assertEquals(Coverage.BYPASSED, watch.update(click ?: nothing, ms))
        }
    }

    @Test
    fun `neither does a chime now and then`() {
        val watch = past()
        for (ms in 10_050L..7_200_000L step 50) assertEquals(Coverage.BYPASSED, watch.update(if (ms % 60_000 < 1_500) fine else nothing, ms))
    }

    /** The meter goes on for half a second after each of these sounds. */
    @Test
    fun `neither do the short sounds of its controls`() {
        for (soundMs in listOf(600, 750)) for (everyMs in listOf(1_000, 2_000, 5_000)) {
            val watch = past()
            for (ms in 10_050L..600_000L step 50) assertEquals(Coverage.BYPASSED, watch.update(if (ms % everyMs < soundMs) fine else nothing, ms), "$soundMs of $everyMs ms")
        }
    }

    @Test
    fun `sounds with long silences between them show in the end that a game comes through`() {
        for (soundMs in listOf(1_200, 1_800, 3_000)) {
            val watch = PathWatch()
            fun play(untilMs: Long, from: Long) = (from..untilMs step 50).count { watch.update(if (it % 7_500 < soundMs) fine else nothing, it) == Coverage.BYPASSED }
            assertTrue(play(120_000, 0) > 0, "at first it looks like an app that goes past")
            assertEquals(0, play(3_600_000, 120_050), "after that, silences of this length are nothing new")
            watch.newSound()
            assertTrue(play(3_610_000, 3_600_050) > 0, "something else may well go past")
        }
    }

    @Test
    fun `neither do the clicks of someone who holds an arrow key`() {
        val watch = past()
        for (ms in 10_050L..60_000L step 50) assertEquals(Coverage.BYPASSED, watch.update(fine.copy(onlyClicks = true), ms))
    }

    @Test
    fun `clicks do not make up for a film that has not been heard yet`() {
        val clicks = fine.copy(onlyClicks = true)
        val watch = PathWatch()
        assertEquals(Coverage.READY, watch.update(clicks, 0))
        assertEquals(Coverage.BYPASSED, watch.update(clicks, PathWatch.MISSING_MS))
        val heard = PathWatch()
        heard.update(fine, 0)
        for (ms in 50L..60_000L step 50) assertEquals(Coverage.PROTECTED, heard.update(clicks, ms), "quiet scenes are nothing new for a film that comes through")
    }

    @Test
    fun `for an input it takes longer, because its menus click as well`() {
        val input = fine.copy(isInput = true)
        val heard = past()
        assertEquals(10_000 + PathWatch.SHORT_MS + PathWatch.INPUT_PROOF_MS, (10_050L..60_000L step 50).first { heard.update(input, it) == Coverage.PROTECTED })
        // As long as an arrow key is held, there is one click after another.
        val menu = past()
        for (ms in 10_050L..3_600_000L step 50) {
            assertEquals(Coverage.BYPASSED, menu.update(if (ms % 20_000 < 10_000) input else nothing.copy(isInput = true), ms))
        }
    }

    @Test
    fun `sound that goes on, and the word of Android, show that an app comes through again`() {
        val byEar = past()
        assertEquals(10_000 + PathWatch.SHORT_MS + PathWatch.PROOF_MS, (10_050L..60_000L step 50).first { byEar.update(fine, it) == Coverage.PROTECTED })
        assertEquals(Coverage.PROTECTED, past().update(fine.copy(path = SoundPath.GUARDED), 10_050))
        assertEquals(Coverage.PROTECTED, past().apply { startOver() }.update(fine, 10_050), "another app has done nothing yet")
    }

    @Test
    fun `neither a pause nor a lost meter shows that an app comes through again`() {
        val watch = past()
        assertEquals(Coverage.READY, watch.update(nothing.copy(playing = false), 10_050))
        assertEquals(Coverage.BYPASSED, watch.update(nothing, 10_100))
        val deaf = fine.copy(meterWorks = false, levelDb = null)
        assertEquals(Coverage.BYPASSED, watch.update(deaf, 10_150))
        assertEquals(Coverage.BYPASSED, watch.update(deaf, 600_000))
        assertEquals(Coverage.LIMITER_ONLY, watch.apply { startOver() }.update(deaf, 600_050))
    }

    @Test
    fun `a pause does not count as missing sound`() {
        val watch = PathWatch()
        watch.update(nothing, 0)
        assertEquals(Coverage.READY, watch.update(nothing.copy(playing = false), 60_000))
        assertEquals(Coverage.READY, watch.update(nothing, 60_050))
    }

    @Test
    fun `what Android says and a failed sound check count at once`() {
        assertEquals(Coverage.BYPASSED, PathWatch().update(fine.copy(path = SoundPath.PAST), 0))
        assertEquals(Coverage.BYPASSED, PathWatch().update(fine.copy(path = SoundPath.OTHER_MIXER), 0))
        assertEquals(Coverage.BYPASSED, PathWatch().update(fine.copy(path = SoundPath.GUARDED, failedSoundCheck = true), 0))
    }

    @Test
    fun `silence is just silence when Android says that the sound goes through the guard`() {
        val watch = PathWatch()
        val silent = nothing.copy(path = SoundPath.GUARDED)
        watch.update(silent, 0)
        assertEquals(Coverage.READY, watch.update(silent, 600_000))
    }

    /** What Android has said is over with the next sound, but until then all was well. */
    @Test
    fun `only the silence after Android's word counts`() {
        val watch = PathWatch()
        for (ms in 0L..10_000L step 50) assertEquals(Coverage.READY, watch.update(nothing.copy(path = SoundPath.GUARDED), ms))
        assertEquals(Coverage.READY, watch.update(nothing, 10_000 + PathWatch.MISSING_MS - 1))
        assertEquals(Coverage.BYPASSED, watch.update(nothing, 10_000 + PathWatch.MISSING_MS))
    }

    @Test
    fun `replacing effect and meter does not change anything by itself`() {
        val fresh = fine.copy(levelDb = null)
        val watch = PathWatch()
        assertEquals(Coverage.READY, watch.update(fresh, 0))
        watch.update(fine, 50)
        assertEquals(Coverage.PROTECTED, watch.update(fresh, 100))
        watch.update(nothing, 150)
        watch.update(nothing, 5_000)
        assertEquals(Coverage.BYPASSED, watch.update(fresh, 60_000))
        assertEquals(Coverage.BYPASSED, watch.update(nothing, 60_050))
        assertEquals(Coverage.NOT_WORKING, watch.update(fine.copy(effectWorks = false), 60_100))
        assertEquals(Coverage.BYPASSED, watch.update(fresh, 60_150))
    }

    @Test
    fun `a missing effect is worse than anything the meter says`() {
        assertEquals(Coverage.NOT_WORKING, PathWatch().update(fine.copy(effectWorks = false), 0))
        assertEquals(Coverage.LIMITER_ONLY, PathWatch().update(fine.copy(meterWorks = false, levelDb = null), 0))
    }
}
