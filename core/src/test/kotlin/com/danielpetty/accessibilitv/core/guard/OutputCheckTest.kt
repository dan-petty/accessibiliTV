package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.audio.dbToPower
import com.danielpetty.accessibilitv.core.audio.powerToDb
import com.danielpetty.accessibilitv.core.guard.OutputCheck.Shown
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OutputCheckTest {
    /**
     * Plays the tone on a pretend TV whose meter looks at half a second. A tenth of a second of a click is [clickDb] loud, and
     * starts with a peak.
     */
    private fun check(
        volumeBefore: Boolean = true,
        meterAfter: Boolean = false,
        volumeDb: Double = -20.0,
        anywayDb: Double = 0.0,
        heard: Boolean = true,
        isLetThrough: Boolean = true,
        offDb: Double = 0.0,
        clicksMs: List<Long> = emptyList(),
        clickDb: Double = OutputCheck.TONE_DB,
    ): OutputCheck {
        val toneDb = OutputCheck.TONE_DB - volumeDb
        val check = OutputCheck(toneDb, volumeDb, anywayDb, isLetThrough)
        val powers = ArrayDeque<Double>()
        val peaks = ArrayDeque<Double>()
        for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
            var level = toneDb + offDb + if (volumeBefore) volumeDb else anywayDb
            if (meterAfter) level += check.step(ms)!!.trimDb
            if (!heard) level = -96.0
            powers += dbToPower(level) + clicksMs.count { ms - it in 0 until 100 } * dbToPower(clickDb)
            peaks += maxOf(level + 3, if (clicksMs.any { ms - it in 0 until 50 }) clickDb + 21 else -96.0)
            if (powers.size > 10) {
                powers.removeFirst()
                peaks.removeFirst()
            }
            check.add(ms, powerToDb(powers.average()), peaks.max())
        }
        return check
    }

    private fun place(volumeBefore: Boolean) = if (volumeBefore) VolumePlace.BEFORE_EFFECT else VolumePlace.AFTER_EFFECT

    @Test
    fun `the level of the tone tells where the volume sits`() {
        for (volumeDb in listOf(-4.0, -7.0, -12.0, -25.0, -40.0, -58.0)) for (offDb in listOf(-1.4, 0.0, 1.4)) {
            for (volumeBefore in listOf(true, false)) for (meterAfter in listOf(true, false)) {
                val shown = check(volumeBefore, meterAfter, volumeDb, offDb = offDb).result()
                assertEquals(Shown(place(volumeBefore), meterAfter), shown, "$volumeDb dB, off by $offDb dB")
            }
        }
    }

    @Test
    fun `it knows what Android turns down for headphones anyway`() {
        for ((volumeDb, anywayDb) in listOf(-54.2 to -17.0, -50.4 to -8.5, -46.6 to -5.9)) for (volumeBefore in listOf(true, false)) {
            assertEquals(Shown(place(volumeBefore), false), check(volumeBefore, volumeDb = volumeDb, anywayDb = anywayDb).result())
            // On Android versions that no longer do that, the tone arrives as it was.
            if (!volumeBefore) assertEquals(Shown(VolumePlace.AFTER_EFFECT, false), check(false, volumeDb = volumeDb, anywayDb = anywayDb, offDb = -anywayDb).result())
        }
    }

    @Test
    fun `close to full volume only the place of the meter shows`() {
        for (volumeBefore in listOf(true, false)) for (meterAfter in listOf(true, false)) {
            assertEquals(Shown(null, meterAfter), check(volumeBefore, meterAfter, volumeDb = -3.5).result())
        }
    }

    @Test
    fun `behind limits that hold the tone down, its level says nothing`() {
        assertEquals(Shown(null, meterAfterEffect = true), check(volumeBefore = false, meterAfter = true, isLetThrough = false).result())
        assertEquals(Shown(VolumePlace.AFTER_EFFECT, meterAfterEffect = false), check(volumeBefore = false, isLetThrough = false).result())
    }

    @Test
    fun `a level that fits neither place is no answer`() {
        for (offDb in listOf(-10.0, 6.0, 10.0, 14.0)) assertNull(check(offDb = offDb).result(), "off by $offDb dB")
    }

    @Test
    fun `without a reading it says so`() {
        val silent = check(heard = false)
        assertNull(silent.result())
        assertTrue(silent.isFaint)
        assertFalse(check().isFaint)
        assertFalse(check(heard = false, clicksMs = listOf(1_400)).isFaint)
        // The meter still hears this tone, but not what the effect leaves of it.
        val faint = check(meterAfter = true, offDb = -28.0)
        assertNull(faint.result())
        assertTrue(faint.isFaint)
    }

    @Test
    fun `a click of a menu does not pass for the tone`() {
        for (step in OutputCheck.Step.entries) for (into in 0L until OutputCheck.STEP_MS step 50) for (clickDb in -66..-40 step 2) {
            for (volumeBefore in listOf(false, true)) for (meterAfter in listOf(false, true)) {
                val found = check(volumeBefore, meterAfter, clicksMs = listOf(step.ordinal * OutputCheck.STEP_MS + into), clickDb = clickDb.toDouble()).result()
                assertTrue(found == null || found == Shown(place(volumeBefore), meterAfter), "$clickDb dB $into ms into $step: $found")
            }
        }
    }

    @Test
    fun `neither does one click after the other`() {
        val random = Random(3)
        repeat(4_000) {
            val clicks = generateSequence(random.nextLong(1_000)) { it + random.nextLong(200, 1_500) }.takeWhile { it < OutputCheck.LENGTH_MS }.toList()
            val found = check(clicksMs = clicks, clickDb = random.nextDouble(-75.0, -40.0)).result()
            assertTrue(found == null || found == check().result(), "$found with clicks at $clicks")
        }
    }

    @Test
    fun `a steady hum leaves it open`() {
        val check = OutputCheck(toneDb = -40.0, volumeDb = -20.0)
        for (ms in 0 until OutputCheck.LENGTH_MS step 50) {
            val level = powerToDb(dbToPower(-60.0 + check.step(ms)!!.trimDb) + dbToPower(-62.0))
            check.add(ms, level, level + 4)
        }
        assertNull(check.result())
    }
}
