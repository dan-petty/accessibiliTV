package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.AppRule
import com.danielpetty.accessibilitv.core.settings.Protection
import com.danielpetty.accessibilitv.core.settings.QuietHours
import com.danielpetty.accessibilitv.core.settings.Settings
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

    /** Android's meter shows the average of the last half second, and most of that was heard at the volume from before. */
    @Test
    fun `turning the TV down or muting it is no loud moment`() {
        fun moments(happens: FakeTv.() -> Unit): List<LoudMoment> {
            val tv = FakeTv(known).apply { soundDb = speechDb }
            tv.output = "TV speakers"
            tv.choose(2)
            tv.output = "HDMI"
            tv.run(5.0)
            tv.happens()
            tv.run(5.0)
            return tv.loudMoments
        }
        assertEquals(emptyList(), moments { repeat(6) { pressMute().also { run(1.0) } } }, "mute")
        assertEquals(emptyList(), moments { repeat(12) { choose(step - 1).also { run(0.1) } } }, "volume down is held")
        assertEquals(emptyList(), moments { choose(0) }, "straight to 0")
        assertEquals(emptyList(), moments { output = "TV speakers" }, "an output with a much lower volume")
        assertEquals(emptyList(), moments { output = "TV speakers"; mixer = 1 }, "the same, and the meter stays behind")
        val real = moments { soundDb = speechDb + 18; repeat(2) { run(0.4).also { choose(step - 1) } }; run(1.0); soundDb = speechDb }
        assertEquals(18.0, real.single().loudDb, 0.5, "a loud sound during which somebody presses a key")
    }

    /** The limits take minutes to come back up after quiet voices. The numbers in the list should be right at once. */
    @Test
    fun `what counts as loud is judged by the voices of right now`() {
        fun loudDb(before: FakeTv.() -> Unit): Double {
            val tv = FakeTv(known)
            tv.before()
            tv.soundDb = speechDb
            tv.run(40.0)
            tv.soundDb = speechDb + 16
            tv.run(2.0)
            tv.soundDb = speechDb
            tv.run(3.0)
            return tv.loudMoments.single().loudDb
        }
        fun FakeTv.quietVoices() {
            soundDb = speechDb - 9
            run(420.0)
        }
        assertEquals(16.0, loudDb { }, 0.5)
        assertEquals(16.0, loudDb { quietVoices(); app = "news" }, 1.0, "after a film with quiet voices")
        assertEquals(16.0, loudDb { quietVoices() }, 1.0, "after a long quiet scene")
        val tv = FakeTv(known).apply { quietVoices() }
        tv.soundDb = speechDb + 7
        tv.run(2.0)
        tv.soundDb = speechDb - 9
        tv.run(3.0)
        assertEquals(13.0, tv.loudMoments.single().loudDb, 1.0, "in the film itself, whose voices count as 6 dB down at most")
    }

    @Test
    fun `the first voices after a film with quiet ones are no loud moment, and a noise next to them is as loud as anywhere`() {
        for (noiseDb in listOf(null, 14.0)) {
            val tv = FakeTv(known).apply { soundDb = speechDb - 9 }
            tv.run(420.0)
            tv.soundDb = null
            tv.run(2.0)
            tv.app = "news"
            tv.soundDb = speechDb + 3
            tv.run(1.0)
            if (noiseDb != null) tv.soundDb = speechDb + noiseDb
            tv.run(1.0)
            tv.soundDb = speechDb
            tv.run(10.0)
            tv.loudMoments.forEach { assertEquals(14.0, it.loudDb, 1.0) }
            assertEquals(if (noiseDb == null) 0 else 1, tv.loudMoments.size, "$noiseDb")
        }
    }

    @Test
    fun `whoever stops the film because of a loud sound finds it in the list`() {
        val tv = FakeTv(known).apply { soundDb = speechDb }
        tv.run(10.0)
        tv.soundDb = speechDb + 20
        tv.run(0.8)
        tv.soundDb = null
        tv.run(1.0)
        val moment = tv.loudMoments.single()
        assertEquals(20.0, moment.loudDb, 2.0)
        assertEquals(800.0, moment.durationMs.toDouble(), 150.0)
        tv.choose(12)
        tv.run(0.5)
        assertTrue(tv.loudMoments.last().turnedDown, "it was too loud, and turned down before the film goes on")
    }

    @Test
    fun `what turns the voices down as well brings no sound closer to them`() {
        fun leftDb(change: Settings): Double {
            val tv = FakeTv(known).apply { soundDb = speechDb }
            tv.settings = change
            tv.run(5.0)
            tv.soundDb = speechDb + 20
            tv.run(2.0)
            tv.soundDb = speechDb
            tv.run(3.0)
            return tv.loudMoments.single().leftDb
        }
        val usual = leftDb(Settings())
        assertTrue(usual > 1)
        for (db in listOf(4.0, 10.0)) {
            assertEquals(usual, leftDb(Settings(quietHours = QuietHours(enabled = true, startMinute = 0, endMinute = 0, softenDb = db))), 0.1, "quiet hours")
            assertEquals(usual, leftDb(Settings(apps = mapOf("film" to AppRule(softenDb = db)))), 0.1, "an app that is turned down")
        }
    }

    /** Somebody has set these voices by ear, so the guard would turn them down. */
    @Test
    fun `while the protection is switched off, a loud moment is compared with the voices as they are then`() {
        val tv = FakeTv(known.copy(gains = mapOf("film" to -5.0), setByEar = setOf("film"))).apply { soundDb = speechDb }
        tv.run(300.0)
        tv.settings = Settings(Protection(enabled = false))
        tv.run(10.0)
        tv.soundDb = speechDb + 18
        tv.run(2.0)
        tv.soundDb = speechDb
        tv.run(3.0)
        val moment = tv.loudMoments.single()
        assertEquals(18.0, moment.loudDb, 0.5)
        assertEquals(18.0, moment.leftDb, 0.5)
    }

    @Test
    fun `an advertisement is compared with the programme around it`() {
        fun leftDb(softenDb: Double, softenVoicesDb: Double): Double {
            val controller = GuardController()
            val rule = protection(softenDb = softenDb).copy(softenVoicesDb = softenVoicesDb)
            repeat(60) { controller.tick(Moment(it * GuardController.TICK_MS, rule, "app", isAd = true, rmsDb = speechDb + 20)) }
            return controller.leftDb
        }
        assertEquals(leftDb(0.0, 0.0) - 8, leftDb(8.0, 0.0), 0.1)
        assertEquals(leftDb(0.0, 0.0) - 8, leftDb(12.0, 4.0), 0.1, "in quiet hours")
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
