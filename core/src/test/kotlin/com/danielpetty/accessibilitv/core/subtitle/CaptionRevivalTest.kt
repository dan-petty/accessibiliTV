package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival.Step
import kotlin.test.Test
import kotlin.test.assertEquals

class CaptionRevivalTest {
    private val revival = CaptionRevival()
    private var nowMs = 0L

    /** What happens in this time, without the moments in which nothing does. */
    private fun live(
        seconds: Int, missing: Boolean = true, allowed: Boolean = true, home: Boolean = false, justStarted: Boolean = false, playing: Boolean = false,
    ): List<Step> =
        List(seconds * 4) { revival.next(nowMs, missing, allowed, home, justStarted, playing).also { nowMs += 250 } }.filter { it != Step.NONE }

    @Test
    fun `it asks on a silent home screen, and not too often`() {
        assertEquals(emptyList(), live(60, home = true, playing = true, missing = false))
        assertEquals(emptyList(), live(3, home = true))
        assertEquals(listOf(Step.ASK), live(30, home = true))
        assertEquals(listOf(Step.ASK, Step.ASK), live(600, home = true))
    }

    @Test
    fun `it never asks while something plays or another app is open`() {
        assertEquals(emptyList(), live(600))
        assertEquals(listOf(Step.REMIND), live(600, playing = true), "a reminder has to do")
        assertEquals(listOf(Step.ASK), live(10, home = true))
    }

    @Test
    fun `right after the TV has started, any silence will do until something plays`() {
        assertEquals(listOf(Step.ASK), live(30, justStarted = true))
        live(1, missing = false, playing = true)
        assertEquals(emptyList(), live(30, justStarted = true))
    }

    @Test
    fun `without permission for good it reminds once`() {
        assertEquals(emptyList(), live(600, allowed = false, home = true))
        assertEquals(listOf(Step.REMIND), live(60, allowed = false, playing = true))
        live(10, missing = false)
        assertEquals(emptyList(), live(600, allowed = false, playing = true))
    }

    @Test
    fun `it can start over once it has worked`() {
        live(600, home = true)
        live(10, missing = false)
        assertEquals(listOf(Step.ASK), live(10, home = true))
    }
}
