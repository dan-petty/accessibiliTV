package com.danielpetty.accessibilitv.core.guard

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VolumeKeeperTest {
    private val twoPerStep = { step: Int -> (step - 30) * 2.0 }

    @Test
    fun `it lowers by the asked amount and comes back step by step`() {
        val keeper = VolumeKeeper()
        assertEquals(12, keeper.lower(15, byDb = 6.0, twoPerStep))
        assertTrue(keeper.isLowered)
        assertEquals(13, keeper.raise(12, 10_000))
        assertNull(keeper.raise(13, 10_100), "not all at once")
        assertEquals(14, keeper.raise(13, 10_400))
        assertEquals(15, keeper.raise(14, 10_800))
        assertFalse(keeper.isLowered)
        assertNull(keeper.raise(15, 20_000), "never past the level the person chose")
    }

    @Test
    fun `the person's own change stands`() {
        val keeper = VolumeKeeper()
        keeper.lower(15, byDb = 6.0, twoPerStep)
        assertTrue(keeper.changedByPerson(8))
        assertNull(keeper.raise(8, 10_000))
        assertFalse(keeper.isLowered)
    }

    @Test
    fun `its own change is not taken for the person's`() {
        val keeper = VolumeKeeper()
        val step = keeper.lower(15, byDb = 6.0, twoPerStep)!!
        assertFalse(keeper.changedByPerson(step))
        assertTrue(keeper.isLowered)
    }

    @Test
    fun `it stops above silence`() {
        assertEquals(1, VolumeKeeper().lower(3, byDb = 60.0, twoPerStep))
        assertNull(VolumeKeeper().lower(1, byDb = 60.0, twoPerStep))
        assertNull(VolumeKeeper().lower(0, byDb = 60.0, twoPerStep))
    }

    @Test
    fun `asking twice does not lower twice`() {
        val keeper = VolumeKeeper()
        assertEquals(12, keeper.lower(15, byDb = 6.0, twoPerStep))
        assertNull(keeper.lower(12, byDb = 6.0, twoPerStep))
        assertEquals(10, keeper.lower(12, byDb = 10.0, twoPerStep))
    }

    @Test
    fun `whatever happens, it never sets a step above the person's last choice`() {
        val random = Random(5)
        repeat(500) {
            val keeper = VolumeKeeper()
            var volume = random.nextInt(0, 31)
            var choice = volume
            var now = 0L
            repeat(200) {
                now += random.nextLong(0, 600)
                val asked = when (random.nextInt(3)) {
                    0 -> keeper.lower(volume, random.nextDouble(0.0, 20.0), twoPerStep)
                    1 -> keeper.raise(volume, now)
                    else -> {
                        // Android only reports a change when the step really is another one.
                        val pressed = random.nextInt(0, 31)
                        if (pressed != volume) {
                            volume = pressed
                            choice = pressed
                            keeper.changedByPerson(pressed)
                        }
                        null
                    }
                }
                if (asked != null) {
                    assertTrue(asked <= choice, "set $asked although the person chose $choice")
                    volume = asked
                }
            }
        }
    }

    @Test
    fun `the volume experiment errs towards quiet`() {
        assertEquals(VolumePlace.FIXED, judgeVolume(accepted = false, meterDropDb = 0.0, expectedDropDb = 3.0))
        assertEquals(VolumePlace.BEFORE_EFFECT, judgeVolume(accepted = true, meterDropDb = 2.9, expectedDropDb = 3.0))
        assertEquals(VolumePlace.AFTER_EFFECT, judgeVolume(accepted = true, meterDropDb = 0.1, expectedDropDb = 3.0))
        assertEquals(VolumePlace.BEFORE_EFFECT, judgeVolume(accepted = true, meterDropDb = 0.1, expectedDropDb = 0.3))
    }
}
