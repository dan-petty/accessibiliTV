package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class PathWatchTest {
    private val fine = PathSigns(effectWorks = true, playing = true, meterWorks = true, levelDb = -30.0)

    @Test
    fun `sound at the meter means protected`() {
        assertEquals(Coverage.PROTECTED, PathWatch().update(fine, 0))
    }

    @Test
    fun `an app that plays while the meter stays at nothing is reported as bypassed after a moment`() {
        val watch = PathWatch()
        val nothing = fine.copy(levelDb = -96.0)
        assertEquals(Coverage.READY, watch.update(nothing, 0))
        assertEquals(Coverage.READY, watch.update(nothing, PathWatch.MISSING_MS - 1))
        assertEquals(Coverage.BYPASSED, watch.update(nothing, PathWatch.MISSING_MS))
    }

    /** After an app has sent its sound past the guard, until 10 seconds. */
    private fun past() = PathWatch().apply {
        for (ms in 0L..10_000L step 50) update(fine.copy(levelDb = -96.0), ms)
    }

    @Test
    fun `a click in a menu does not make up for a film that goes past`() {
        val watch = past()
        for (ms in 10_050L..60_000L step 50) {
            val click = ms % 1_000 < 550
            assertEquals(Coverage.BYPASSED, watch.update(if (click) fine else fine.copy(levelDb = -96.0), ms))
        }
    }

    @Test
    fun `neither do the clicks of someone who holds an arrow key`() {
        val watch = past()
        for (ms in 10_050L..60_000L step 50) assertEquals(Coverage.BYPASSED, watch.update(fine.copy(onlyClicks = true), ms))
        assertEquals(Coverage.PROTECTED, PathWatch().update(fine.copy(onlyClicks = true), 0), "for an app that has done nothing yet, any sound is good news")
    }

    @Test
    fun `sound that goes on, and the word of Android, show that an app comes through again`() {
        val byEar = past()
        assertEquals(Coverage.BYPASSED, byEar.update(fine, 10_050))
        assertEquals(Coverage.BYPASSED, byEar.update(fine, 10_000 + PathWatch.PROOF_MS))
        assertEquals(Coverage.PROTECTED, byEar.update(fine, 10_050 + PathWatch.PROOF_MS))
        assertEquals(Coverage.PROTECTED, past().update(fine.copy(path = SoundPath.GUARDED), 10_050))
        assertEquals(Coverage.PROTECTED, past().apply { startOver() }.update(fine, 10_050), "another app has done nothing yet")
    }

    @Test
    fun `neither a pause nor a lost meter shows that an app comes through again`() {
        val watch = past()
        assertEquals(Coverage.READY, watch.update(fine.copy(levelDb = -96.0, playing = false), 10_050))
        assertEquals(Coverage.BYPASSED, watch.update(fine.copy(levelDb = -96.0), 10_100))
        val deaf = fine.copy(meterWorks = false, levelDb = null)
        assertEquals(Coverage.BYPASSED, watch.update(deaf, 10_150))
        assertEquals(Coverage.BYPASSED, watch.update(deaf, 600_000))
        assertEquals(Coverage.LIMITER_ONLY, watch.apply { startOver() }.update(deaf, 600_050))
    }

    @Test
    fun `a pause does not count as missing sound`() {
        val watch = PathWatch()
        watch.update(fine.copy(levelDb = -96.0), 0)
        assertEquals(Coverage.READY, watch.update(fine.copy(levelDb = -96.0, playing = false), 60_000))
        assertEquals(Coverage.READY, watch.update(fine.copy(levelDb = -96.0), 60_050))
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
        val silent = fine.copy(levelDb = -96.0, path = SoundPath.GUARDED)
        watch.update(silent, 0)
        assertEquals(Coverage.READY, watch.update(silent, 600_000))
    }

    @Test
    fun `replacing effect and meter does not change anything by itself`() {
        val fresh = fine.copy(levelDb = null)
        val nothing = fine.copy(levelDb = -96.0)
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
