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
        assertEquals(Coverage.PROTECTED, watch.update(fine, PathWatch.MISSING_MS + 50))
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
        watch.update(fine.copy(effectWorks = false), 60_100)
        assertEquals(Coverage.READY, watch.update(fresh, 60_150))
    }

    @Test
    fun `a missing effect is worse than anything the meter says`() {
        assertEquals(Coverage.NOT_WORKING, PathWatch().update(fine.copy(effectWorks = false), 0))
        assertEquals(Coverage.LIMITER_ONLY, PathWatch().update(fine.copy(meterWorks = false, levelDb = null), 0))
    }
}
