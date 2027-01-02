package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class WarningsTest {
    private val warnings = Warnings()
    private val past = GuardStatus(coverage = Coverage.BYPASSED, playing = true, app = "film", output = "HDMI")

    /** The guard says [status] at each of its steps, until [untilS]. Returns the seconds at which there was a warning. */
    private fun warned(fromS: Int, untilS: Int, status: (Int) -> GuardStatus): List<Double> =
        (fromS * 1_000 until untilS * 1_000 step 50).filter { warnings.isDue(status(it), it.toLong()) }.map { it / 1000.0 }

    @Test
    fun `an app that goes past is reported after a moment, and again half a day later`() {
        assertEquals(listOf(3.0), warned(0, 3_600) { past })
        assertEquals(emptyList(), warned(3_600, 3_700) { past.copy(playing = it % 10_000 > 2_000) }, "not after each pause")
        assertEquals(listOf(3_704.0), warned(3_700, 3_800) { if (it < 3_701_000) past else past.copy(output = "Bluetooth") }, "another output")
        assertEquals(listOf(12 * 3_600.0 + 3), warned(12 * 3_600 - 10, 12 * 3_600 + 100) { past })
    }

    @Test
    fun `all channels and inputs of the TV are reported together, and apart from what the same app plays itself`() {
        assertEquals(listOf(3.0), warned(0, 60) { past.copy(app = "tv") })
        assertEquals(listOf(63.0), warned(60, 120) { past.copy(app = "tv", isInput = true) })
        assertEquals(emptyList(), warned(120, 180) { past.copy(app = "box", isInput = true) })
    }

    @Test
    fun `whatever does not last is not reported`() {
        assertEquals(emptyList(), warned(0, 60) { if (it % 3_000 < 2_900) past else past.copy(coverage = Coverage.PROTECTED) })
        assertEquals(emptyList(), warned(60, 120) { past.copy(enabled = false) })
    }

    @Test
    fun `an app that may just be silent has to be silent for long`() {
        val silent = past.copy(isDoubtful = true, loudnessDb = -70.0)
        assertEquals(listOf(30.0), warned(0, 120) { silent })
        val game = silent.copy(app = "game")
        assertEquals(emptyList(), warned(200, 2_000) { if (it % 29_000 < 1_000) game.copy(loudnessDb = -10.0) else game }, "it can be heard now and then")
        assertEquals(listOf(2_030.0), warned(2_000, 2_100) { game.copy(app = "music", loudnessDb = null) }, "without a meter nothing speaks for it")
        assertEquals(listOf(2_203.0), warned(2_200, 2_300) { past.copy(app = "clips", loudnessDb = -10.0) }, "there is no doubt here, so sounds of the controls change nothing")
    }
}
