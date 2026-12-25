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
    /** How often the last check has turned the volume down as well. */
    private var timesLowered = 0

    /**
     * Plays the tone on a pretend TV whose meter looks at half a second. A tenth of a second of a click is [clickDb] loud, and
     * starts with a peak. The TV itself makes the tone louder by [offDb].
     */
    private fun check(
        volumeBefore: Boolean = true,
        meterAfter: Boolean = false,
        volumeDb: Double = -20.0,
        anywayDb: Double = 0.0,
        dropDb: Double? = null,
        heard: Boolean = true,
        isLetThrough: Boolean = true,
        offDb: Double = 0.0,
        clicksMs: List<Long> = emptyList(),
        clickDb: Double = OutputCheck.TONE_DB,
    ): OutputCheck {
        val toneDb = OutputCheck.toneFor(volumeDb)
        val check = OutputCheck(toneDb, volumeDb, anywayDb, isLetThrough, dropDb)
        val powers = ArrayDeque<Double>()
        val peaks = ArrayDeque<Double>()
        timesLowered = 0
        for (ms in 0 until LONGEST_MS step 50) {
            val step = check.step(ms) ?: break
            var level = toneDb + offDb + if (volumeBefore) volumeDb else anywayDb
            if (meterAfter) level += step.trimDb
            if (step == OutputCheck.Step.VOLUME_LOWERED) {
                timesLowered++
                if (volumeBefore) level -= dropDb!!
            }
            if (!heard) level = Double.NEGATIVE_INFINITY
            powers += dbToPower(level) + clicksMs.count { ms - it in 0 until 100 } * dbToPower(clickDb)
            peaks += shownPeakDb(if (clicksMs.any { ms - it in 0 until 50 }) maxOf(level + 3, clickDb + 21) else level + 3)
            if (powers.size > 10) {
                powers.removeFirst()
                peaks.removeFirst()
            }
            check.add(ms, shownDb(powers.average()), peaks.max())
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

    /** Some TVs make quiet sound louder themselves, or take away the bass. */
    @Test
    fun `a lower volume tells even where the TV changes the tone itself`() {
        for (volumeDb in listOf(0.0, -3.0, -10.0, -25.0, -40.0)) for (offDb in listOf(-10.0, -6.0, 0.0, 9.0, 15.0, 20.0)) for (dropDb in listOf(4.0, 6.5, 12.0)) {
            for (volumeBefore in listOf(true, false)) for (meterAfter in listOf(true, false)) {
                if (OutputCheck.toneFor(volumeDb) + volumeDb + offDb - 12 <= -94) continue
                val shown = check(volumeBefore, meterAfter, volumeDb, offDb = offDb, dropDb = dropDb).result()
                assertEquals(Shown(place(volumeBefore), meterAfter), shown, "$volumeDb dB, then $dropDb dB less, off by $offDb dB")
            }
        }
    }

    @Test
    fun `the volume only goes down when that can tell something`() {
        check(dropDb = 6.0)
        assertEquals((OutputCheck.STEP_MS / 50).toInt(), timesLowered)
        check()
        assertEquals(0, timesLowered)
        check(heard = false, dropDb = 6.0)
        assertEquals(0, timesLowered, "nothing arrives")
        check(meterAfter = true, isLetThrough = false, dropDb = 6.0)
        assertEquals(0, timesLowered, "the limits hide the tone")
        check(clicksMs = List(20) { it * 200L }, clickDb = -40.0, dropDb = 6.0)
        assertEquals(0, timesLowered, "somebody walks through the menus")
    }

    @Test
    fun `the tone is hardly there in the room`() {
        for (volumeDb in 0 downTo -80) {
            val inRoomDb = OutputCheck.toneFor(volumeDb.toDouble()) + volumeDb
            assertTrue(inRoomDb <= OutputCheck.TONE_DB + maxOf(volumeDb, -18), "$inRoomDb dB at $volumeDb dB")
            assertTrue(OutputCheck.toneFor(volumeDb.toDouble(), louder = true) + volumeDb <= -40 + maxOf(volumeDb, -18))
        }
        assertEquals(-12.0, OutputCheck.toneFor(Double.NEGATIVE_INFINITY, louder = true))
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
        val faint = check(meterAfter = true, offDb = -10.0)
        assertNull(faint.result())
        assertTrue(faint.isFaint)
        // Here and there, the average shows more than the peak.
        for (offDb in listOf(-15.0, -20.0, -25.0, -40.0)) assertTrue(check(offDb = offDb).isFaint, "$offDb dB")
    }

    @Test
    fun `a click of a menu does not pass for the tone`() {
        for (step in OutputCheck.Step.entries) for (into in 0L until OutputCheck.STEP_MS step 50) for (clickDb in -84..-40 step 4) {
            for (volumeBefore in listOf(false, true)) for (meterAfter in listOf(false, true)) for (dropDb in listOf(null, 5.0)) {
                val found = check(volumeBefore, meterAfter, dropDb = dropDb, clicksMs = listOf(step.ordinal * OutputCheck.STEP_MS + into), clickDb = clickDb.toDouble()).result()
                assertTrue(found == null || found == Shown(place(volumeBefore), meterAfter), "$clickDb dB $into ms into $step: $found")
            }
        }
    }

    @Test
    fun `neither does one click after the other`() {
        val random = Random(3)
        repeat(4_000) {
            val clicks = generateSequence(random.nextLong(1_000)) { it + random.nextLong(200, 1_500) }.takeWhile { it < LONGEST_MS }.toList()
            val volumeBefore = random.nextBoolean()
            val found = check(volumeBefore, dropDb = listOf(null, 5.0).random(random), clicksMs = clicks, clickDb = random.nextDouble(-90.0, -40.0)).result()
            assertTrue(found == null || found == Shown(place(volumeBefore), meterAfterEffect = false), "$found with clicks at $clicks")
        }
    }

    @Test
    fun `a steady hum leaves it open`() {
        for (dropDb in listOf(null, 5.0)) for (trimmed in listOf(true, false)) {
            val check = OutputCheck(toneDb = -40.0, volumeDb = -20.0, isLetThrough = true, dropDb = dropDb)
            for (ms in 0 until LONGEST_MS step 50) {
                val step = check.step(ms) ?: break
                val lower = if (step == OutputCheck.Step.VOLUME_LOWERED) 5.0 else 0.0
                val level = powerToDb(dbToPower(-60.0 - lower + if (trimmed) step.trimDb else 0.0) + dbToPower(-62.0))
                check.add(ms, level, level + 4)
            }
            val found = check.result()
            assertTrue(found == null || dropDb == null && found == Shown(VolumePlace.BEFORE_EFFECT, meterAfterEffect = false), "$found")
        }
    }

    private companion object {
        val LONGEST_MS = OutputCheck.STEP_MS * OutputCheck.Step.entries.size
    }
}
