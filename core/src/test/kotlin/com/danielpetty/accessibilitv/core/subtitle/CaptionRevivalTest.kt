package com.danielpetty.accessibilitv.core.subtitle

import com.danielpetty.accessibilitv.core.subtitle.CaptionRevival.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CaptionRevivalTest {
    private var revival = CaptionRevival()
    private var nowMs = 0L

    /** What happens in this time, without the moments in which nothing does. */
    private fun live(
        seconds: Int, missing: Boolean = true, allowed: Boolean = true, home: Boolean = false, justStarted: Boolean = false, playing: Boolean = false,
        input: Boolean = false,
    ): List<Step> =
        List(seconds * 4) { revival.next(nowMs, missing, allowed, home, justStarted, playing, input).also { nowMs += 250 } }.filter { it != Step.NONE }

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
    fun `it lets somebody watch a channel or an HDMI input in peace`() {
        for (playing in listOf(false, true)) for (allowed in listOf(false, true)) {
            assertEquals(emptyList(), live(600, allowed = allowed, home = true, playing = playing, input = true))
            assertEquals(emptyList(), live(600, allowed = allowed, justStarted = true, playing = playing, input = true), "many TVs start with the input that was shown last")
        }
        assertEquals(listOf(Step.REMIND), live(60, playing = true), "the reminder is for what comes after that")
        assertEquals(listOf(Step.ASK), live(10, home = true))
    }

    @Test
    fun `without permission for good it reminds once`() {
        assertEquals(emptyList(), live(600, allowed = false, home = true))
        assertEquals(listOf(Step.REMIND), live(60, allowed = false, playing = true))
        live(10, missing = false)
        assertEquals(emptyList(), live(600, allowed = false, playing = true))
        live(610, missing = false)
        assertEquals(listOf(Step.REMIND), live(600, allowed = false, playing = true), "it had worked for a while in between")
    }

    @Test
    fun `it does not ask for ever either when the whole app ends each time`() {
        val asked = List(20) {
            live(100, home = true).size.also { revival = CaptionRevival(revival.asked) }
        }
        assertEquals(3, asked.sum())
        nowMs += 6 * 3_600_000
        assertEquals(listOf(Step.ASK), live(10, home = true))
        // The TV is started again, and its clock begins at 0.
        nowMs = 0
        revival = CaptionRevival(revival.asked)
        assertEquals(listOf(Step.ASK), live(10, home = true))
    }

    @Test
    fun `it can start over once it has worked for a while`() {
        live(600, home = true)
        live(10, missing = false)
        assertEquals(emptyList(), live(10, home = true))
        live(610, missing = false)
        assertEquals(listOf(Step.ASK), live(10, home = true))
    }

    @Test
    fun `where the sound goes away again after seconds, it does not ask for ever`() {
        for (lasts in listOf(1, 5, 9, 70, 300)) {
            val asked = List(4) { // Four times six hours.
                var count = 0
                val end = nowMs + 6 * 3_600_000
                while (nowMs < end) if (live(1, home = true).isNotEmpty()) {
                    count++
                    live(lasts, missing = false)
                }
                count
            }
            assertTrue(asked.sum() in 6..14 && asked.max() <= 4, "after $lasts seconds each time: $asked")
        }
    }
}
