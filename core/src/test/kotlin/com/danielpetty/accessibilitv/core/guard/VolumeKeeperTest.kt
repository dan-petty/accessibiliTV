package com.danielpetty.accessibilitv.core.guard

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VolumeKeeperTest {
    private val twoPerStep = { step: Int -> (step - 30) * 2.0 }

    @Test
    fun `it lowers by the asked amount and goes back to where it was`() {
        val keeper = VolumeKeeper()
        assertEquals(12, keeper.lower(15, byDb = 6.0, twoPerStep))
        assertTrue(keeper.isLowered)
        assertEquals(15, keeper.goBackTo(12))
        assertTrue(keeper.isLowered, "it is not back yet")
        keeper.forget()
        assertFalse(keeper.isLowered)
        assertNull(keeper.goBackTo(15), "never past the level the person chose")
    }

    @Test
    fun `the person's own change stands`() {
        val keeper = VolumeKeeper()
        keeper.lower(15, byDb = 6.0, twoPerStep)
        assertTrue(keeper.changedByPerson(8))
        assertNull(keeper.goBackTo(8))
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
    fun `mute is no choice of a step`() {
        val keeper = VolumeKeeper()
        keeper.lower(15, byDb = 6.0, twoPerStep)
        assertFalse(keeper.changedByPerson(0))
        assertNull(keeper.lower(0, byDb = 6.0, twoPerStep))
        assertNull(keeper.goBackTo(0))
        assertEquals(LoweredVolume(15, 12), keeper.lowered)
        assertEquals(15, keeper.goBackTo(12))
    }

    @Test
    fun `next to step 1, silence may just as well be a choice`() {
        val keeper = VolumeKeeper()
        assertEquals(1, keeper.lower(3, byDb = 6.0, twoPerStep))
        assertTrue(keeper.changedByPerson(0))
        assertNull(keeper.goBackTo(1), "whoever then goes up to 1 wants 1")
    }

    @Test
    fun `it stops above silence`() {
        assertEquals(1, VolumeKeeper().lower(3, byDb = 60.0, twoPerStep))
        assertNull(VolumeKeeper().lower(1, byDb = 60.0, twoPerStep))
        assertNull(VolumeKeeper().lower(0, byDb = 60.0, twoPerStep))
        // On some TVs, the lowest steps are silent as well.
        val fromStepFour = { step: Int -> if (step < 4) Double.NEGATIVE_INFINITY else twoPerStep(step) }
        assertEquals(5, VolumeKeeper().lower(8, byDb = 6.0, fromStepFour))
        assertEquals(4, VolumeKeeper().lower(6, byDb = 6.0, fromStepFour))
        for (step in 1..4) assertNull(VolumeKeeper().lower(step, byDb = 6.0, fromStepFour), "$step")
    }

    @Test
    fun `where people mute the TV often, it stops above the step that could be meant as well`() {
        for (step in 3..6) {
            val keeper = VolumeKeeper()
            assertEquals(maxOf(2, step - 3), keeper.lower(step, byDb = 6.0, twoPerStep, lowest = 2))
            assertFalse(keeper.changedByPerson(0))
            assertEquals(step, keeper.goBackTo(maxOf(2, step - 3)))
        }
        for (step in 0..2) assertNull(VolumeKeeper().lower(step, byDb = 6.0, twoPerStep, lowest = 2), "$step")
    }

    @Test
    fun `when it was further down than that for a film, it comes back up to there`() {
        for (step in 2..4) {
            val keeper = VolumeKeeper()
            assertEquals(1, keeper.lower(step, byDb = 6.0, twoPerStep))
            assertEquals(2, keeper.lower(1, byDb = 6.0, twoPerStep, lowest = 2))
            assertFalse(keeper.changedByPerson(0))
            assertEquals(LoweredVolume(step, 2).takeIf { step > 2 }, keeper.lowered)
            assertNull(keeper.lower(2, byDb = 6.0, twoPerStep, lowest = 2))
        }
    }

    @Test
    fun `asking twice does not lower twice`() {
        val keeper = VolumeKeeper()
        assertEquals(12, keeper.lower(15, byDb = 6.0, twoPerStep))
        assertNull(keeper.lower(12, byDb = 6.0, twoPerStep))
        assertEquals(10, keeper.lower(12, byDb = 10.0, twoPerStep))
    }

    @Test
    fun `whatever happens, it never sets a step above the person's last choice, nor the one that is set already`() {
        val random = Random(5)
        repeat(500) {
            var choice = random.nextInt(0, 31)
            // An earlier guard may have left a note, and that can also say that there is nothing to bring back.
            val note = if (choice > 0 && random.nextBoolean()) LoweredVolume(choice, random.nextInt(1, choice + 1)) else null
            val keeper = VolumeKeeper(note)
            var volume = note?.to ?: choice
            repeat(200) {
                val asked = when (random.nextInt(3)) {
                    0 -> keeper.lower(volume, random.nextDouble(0.0, 20.0), twoPerStep, lowest = random.nextInt(1, 3)).also { assertNotEquals(volume, it) }
                    1 -> keeper.goBackTo(volume)?.also { keeper.forget() }
                    else -> {
                        // Android only reports a change when the step really is another one, and 0 can also mean "mute".
                        val pressed = random.nextInt(1, 31)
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
}
