package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class OutputCheckTest {
    /** Plays the tone on a pretend TV whose meter averages over half a second. */
    private fun check(accepted: Boolean = true, volumeBefore: Boolean = true, meterAfter: Boolean = false, heard: Boolean = true): OutputTraits {
        val drop = 4.0
        val check = OutputCheck(accepted, drop)
        val levels = ArrayDeque<Double>()
        for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
            val step = check.step(ms)!!
            var level = OutputCheck.TONE_DB
            if (step.volumeLowered && accepted && volumeBefore) level -= drop
            if (meterAfter) level += step.trimDb
            levels += if (heard) level else -96.0
            if (levels.size > 10) levels.removeFirst()
            check.add(ms, levels.average())
        }
        return check.result()
    }

    @Test
    fun `it tells where volume and meter sit`() {
        assertEquals(OutputTraits(VolumePlace.BEFORE_EFFECT, meterAfterEffect = false, heard = true), check())
        assertEquals(OutputTraits(VolumePlace.AFTER_EFFECT, meterAfterEffect = false, heard = true), check(volumeBefore = false))
        assertEquals(OutputTraits(VolumePlace.BEFORE_EFFECT, meterAfterEffect = true, heard = true), check(meterAfter = true))
        assertEquals(OutputTraits(VolumePlace.ELSEWHERE, meterAfterEffect = true, heard = true), check(accepted = false, meterAfter = true))
    }

    @Test
    fun `without a reading it says so and keeps to the safe assumption`() {
        assertEquals(OutputTraits(VolumePlace.BEFORE_EFFECT, meterAfterEffect = false, heard = false), check(heard = false))
        assertEquals(VolumePlace.ELSEWHERE, check(accepted = false, heard = false).volumePlace)
    }
}
