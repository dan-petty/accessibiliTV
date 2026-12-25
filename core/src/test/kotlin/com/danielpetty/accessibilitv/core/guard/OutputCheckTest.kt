package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutputCheckTest {
    /** Plays the tone on a pretend TV whose meter looks at half a second. A tenth of a second of a click is [clickDb] loud, and starts with a peak. */
    private fun check(
        accepted: Boolean = true,
        volumeBefore: Boolean = true,
        meterAfter: Boolean = false,
        heard: Boolean = true,
        clicksMs: List<Long> = emptyList(),
        clickDb: Double = OutputCheck.TONE_DB,
    ): OutputTraits? {
        val drop = OutputCheck.CLEAR_DROP_DB
        val check = OutputCheck(accepted, drop)
        val powers = ArrayDeque<Double>()
        val peaks = ArrayDeque<Double>()
        for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
            val step = check.step(ms)!!
            var level = OutputCheck.TONE_DB
            if (step.volumeLowered && accepted && volumeBefore) level -= drop
            if (meterAfter) level += step.trimDb
            if (!heard) level = -96.0
            powers += dbToPower(level) + clicksMs.count { ms - it in 0 until 100 } * dbToPower(clickDb)
            peaks += maxOf(level + 3, if (clicksMs.any { ms - it in 0 until 50 }) clickDb + 21 else -96.0)
            if (powers.size > 10) {
                powers.removeFirst()
                peaks.removeFirst()
            }
            check.add(ms, powerToDb(powers.average()), peaks.max())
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

    /** At a low step, Android may turn the tone down for headphones that set the volume themselves by as much as for all others. */
    @Test
    fun `when it drops either way, its level tells`() {
        for ((plainDb, place) in listOf(-60.0 to VolumePlace.BEFORE_EFFECT, -44.0 to VolumePlace.AFTER_EFFECT)) {
            val check = OutputCheck(volumeAccepted = true, volumeDropDb = 5.0, dropAnywayDb = 6.0, middleDb = -52.0)
            for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
                val level = plainDb - if (check.step(ms)!!.volumeLowered) 5.5 else 0.0
                check.add(ms, level, level + 3)
            }
            assertEquals(OutputTraits(place, heard = true), check.result())
        }
    }

    @Test
    fun `without a reading it says so and keeps to the safe assumption`() {
        assertNull(check(heard = false))
        assertEquals(OutputTraits(VolumePlace.BEFORE_EFFECT, meterAfterEffect = false, heard = false), OutputCheck(volumeAccepted = true, 4.0).guess)
        assertEquals(OutputTraits(VolumePlace.ELSEWHERE, meterAfterEffect = false, heard = false), OutputCheck(volumeAccepted = false, 4.0).guess)
    }

    @Test
    fun `a click of a menu does not pass for the tone`() {
        for (step in OutputCheck.Step.entries) for (into in 0L until OutputCheck.STEP_MS step 50) for (clickDb in -66..-40 step 2) {
            for (volumeBefore in listOf(false, true)) for (meterAfter in listOf(false, true)) {
                val right = check(volumeBefore = volumeBefore, meterAfter = meterAfter)
                val found = check(volumeBefore = volumeBefore, meterAfter = meterAfter, clicksMs = listOf(step.ordinal * OutputCheck.STEP_MS + into), clickDb = clickDb.toDouble())
                assertTrue(found == null || found == right, "$clickDb dB $into ms into $step: $found instead of $right")
            }
        }
    }

    @Test
    fun `neither does one click after the other`() {
        val random = Random(3)
        repeat(4_000) {
            val clicks = generateSequence(random.nextLong(1_000)) { it + random.nextLong(200, 1_500) }.takeWhile { it < OutputCheck.LENGTH_MS }.toList()
            val found = check(clicksMs = clicks, clickDb = random.nextDouble(-75.0, -40.0))
            assertTrue(found == null || found == check(), "$found with clicks at $clicks")
        }
    }

    @Test
    fun `a steady hum leaves it open`() {
        val check = OutputCheck(volumeAccepted = true, OutputCheck.CLEAR_DROP_DB)
        for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
            val step = check.step(ms)!!
            val tone = OutputCheck.TONE_DB + step.trimDb - if (step.volumeLowered) OutputCheck.CLEAR_DROP_DB else 0.0
            val level = powerToDb(dbToPower(tone) + dbToPower(OutputCheck.TONE_DB - 2))
            check.add(ms, level, level + 4)
        }
        assertNull(check.result())
    }
}
