package com.danielpetty.accessibilitv.core.guard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SoundCheckTest {
    @Test
    fun `it waits for sound, announces, goes silent and asks`() {
        val check = SoundCheck("app", 0)
        val steps = (0..200).map { check.step(playing = it >= 50, nowMs = it * 100L) }
        assertEquals(listOf(CheckStep.WAIT_FOR_SOUND, CheckStep.ANNOUNCE, CheckStep.SILENT, CheckStep.ASK), steps.distinct())
        assertEquals(30, steps.count { it == CheckStep.SILENT })
    }

    @Test
    fun `it gives up when nothing plays or nobody answers`() {
        assertNull(SoundCheck("app", 0).step(playing = false, nowMs = SoundCheck.PATIENCE_MS + 1))
        val unanswered = SoundCheck("app", 0)
        unanswered.step(playing = true, nowMs = 0)
        assertEquals(CheckStep.ASK, unanswered.step(playing = true, nowMs = 60_000))
        assertNull(unanswered.step(playing = true, nowMs = 60_000 + SoundCheck.PATIENCE_MS))
    }
}
