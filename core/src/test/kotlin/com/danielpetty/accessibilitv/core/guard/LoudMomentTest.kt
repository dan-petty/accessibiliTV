package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoudMomentTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val known = GuardMemory(outputs = mapOf("HDMI" to OutputTraits(heard = true)))

    @Test
    fun `a loud moment is noted with what was left of it`() {
        val tv = FakeTv(known).apply { soundDb = speechDb }
        tv.run(5.0)
        tv.soundDb = speechDb + 18
        tv.run(2.0)
        tv.soundDb = speechDb
        tv.run(3.0)
        val moment = tv.loudMoments.single()
        assertEquals("film", moment.app)
        assertEquals(18.0, moment.loudDb, 0.5)
        assertTrue(moment.leftDb in 1.0..6.0, "$moment")
        assertEquals(5_050.0, moment.at.toDouble(), 60.0)
        assertTrue(moment.inWords().startsWith("18 dB louder than speech, about "), moment.inWords())
    }

    @Test
    fun `the volume of the TV does not change what counts as loud`() {
        val tv = FakeTv(known).apply { soundDb = speechDb }
        tv.run(3.0)
        repeat(6) {
            tv.choose(if (it % 2 == 0) 5 else 20)
            tv.run(3.0)
        }
        assertEquals(emptyList(), tv.loudMoments)
    }

    @Test
    fun `turning the TV down during a loud moment or right after it is noted with it`() {
        fun reports(pauseBeforeKey: Double, steps: Int): List<LoudMoment> {
            val tv = FakeTv(known).apply { soundDb = speechDb }
            tv.run(5.0)
            tv.soundDb = speechDb + 18
            tv.run(minOf(pauseBeforeKey, 2.0))
            if (pauseBeforeKey > 2) {
                tv.soundDb = speechDb
                tv.run(pauseBeforeKey - 2)
            }
            tv.choose(tv.step + steps)
            tv.run(2.0)
            tv.soundDb = speechDb
            tv.run(20.0)
            return tv.loudMoments
        }
        assertEquals(listOf(true), reports(pauseBeforeKey = 1.0, steps = -3).map { it.turnedDown }, "during it")
        val after = reports(pauseBeforeKey = 6.0, steps = -3)
        assertEquals(listOf(false, true), after.map { it.turnedDown }, "after it, in a second report")
        assertEquals(after[0].copy(turnedDown = true), after[1])
        assertEquals(listOf(false, true), reports(pauseBeforeKey = 6.0, steps = -15).map { it.turnedDown }, "muted")
        assertEquals(listOf(false), reports(pauseBeforeKey = 6.0, steps = 3).map { it.turnedDown }, "turned up")
        assertEquals(listOf(false), reports(pauseBeforeKey = 16.0, steps = -3).map { it.turnedDown }, "much later")
    }

    @Test
    fun `what the guard does to the volume by itself is nobody's reaction`() {
        val tv = FakeTv(known).apply { soundDb = speechDb }
        tv.run(5.0)
        tv.soundDb = speechDb + 18
        tv.run(2.0)
        tv.soundDb = speechDb
        tv.run(1.5)
        tv.tunnelled = true
        tv.run(30.0)
        assertTrue(tv.status.volumeLowered, "the guard has turned the TV down")
        assertEquals(listOf(false), tv.loudMoments.map { it.turnedDown })
    }

    @Test
    fun `the checks of the guard are no loud moments`() {
        val tv = FakeTv()
        tv.run(40.0)
        tv.soundDb = speechDb
        tv.run(3.0)
        tv.engine.startSoundCheck("film", tv.nowMs)
        tv.run(20.0)
        tv.engine.answerSoundCheck(wentQuiet = true)
        tv.run(5.0)
        assertEquals(emptyList(), tv.loudMoments)
    }

    /** The estimate has to be good enough to be worth showing. The sound itself says what is true. */
    @Test
    fun `what is left is estimated to within a few decibels`() {
        val speech = TestSounds.speech(4.0, GuardController.SPEECH_LUFS, seed = 1)
        for (strength in Strength.entries) for (louder in listOf(8.0, 14.0, 20.0)) {
            val roar = TestSounds.pink(3.0, GuardController.SPEECH_LUFS + louder, seed = 3)
            var estimate = Double.NEGATIVE_INFINITY
            val run = runGuard(speech + roar, fixed = protection(strength), onTick = { controller, ms -> if (ms > 4_500) estimate = maxOf(estimate, controller.leftDb) })
            val heard = run.after.maxMomentary(4.5, 7.0) - GuardController.SPEECH_LUFS
            assertEquals(heard, estimate, 3.5, "$strength, $louder dB louder")
        }
    }

    @Test
    fun `the words say what happened`() {
        fun words(left: Double) = LoudMoment(0, "film", loudDb = 14.0, leftDb = left, durationMs = 100, what = "siren").inWords()
        assertEquals("14 dB louder than speech, about 3 dB left, siren", words(3.2))
        assertEquals("14 dB louder than speech, held down to the level of speech, siren", words(-1.0))
        assertEquals("14 dB louder than speech, not held down, siren", words(14.0))
        val reaction = LoudMoment(0, "film", loudDb = 14.0, leftDb = 3.0, durationMs = 100, turnedDown = true).inWords()
        assertEquals("14 dB louder than speech, about 3 dB left, then somebody turned the TV down", reaction)
        val expected = LoudMoment(0, "film", loudDb = 14.0, leftDb = 0.0, durationMs = 100, what = "siren", expected = true)
        assertEquals("14 dB louder than speech, held down to the level of speech, turned down ahead of time, siren", expected.inWords())
    }

    @Test
    fun `the log forgets what is old and does not grow without end`() {
        val day = 86_400_000L
        fun moment(at: Long) = LoudMoment(at, "film", loudDb = 15.0, leftDb = 2.0, durationMs = 100)
        val log = LoudLog(listOf(moment(0), moment(5 * day))).plus(moment(12 * day), keepDays = 10)
        assertEquals(listOf(5 * day, 12 * day), log.moments.map { it.at })
        assertEquals(300, (0L..400L).fold(LoudLog()) { all, i -> all.plus(moment(i * 1_000), 60) }.moments.size)
        assertEquals("siren", log.named(12 * day, "siren").moments.last().what)
    }

    @Test
    fun `a second report takes the place of the first and keeps its time and its name`() {
        val first = LoudMoment(1_000, "film", loudDb = 15.0, leftDb = 2.0, durationMs = 100)
        val log = LoudLog().plus(first, 60).copy(reviewedAt = 7)
        val second = first.copy(at = 1_002, turnedDown = true)
        val expected = LoudLog(listOf(first.copy(what = "siren", turnedDown = true)), 7)
        assertEquals(expected, log.named(1_000, "siren").plus(second, 60))
        assertEquals(expected, log.plus(second, 60).named(1_000, "siren"), "the name may arrive after the second report")
    }
}
