package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Settings
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuardEngineTest {
    /** Speech at its usual level, as the meter shows it. */
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val known = mapOf("HDMI" to OutputTraits(heard = true))

    /** When sound moves to another output, its name and its volume do not always change at the same moment. */
    private val late = listOf(0L to 0L, 50L to 0L, 100L to 0L, 200L to 0L, 900L to 0L, 0L to 50L, 0L to 100L)

    private fun playing(memory: GuardMemory = GuardMemory(outputs = known), change: FakeTv.() -> Unit = {}) = FakeTv(memory).apply {
        soundDb = speechDb
        change()
    }

    /** [FakeTv] makes sure of that. */
    @Test
    fun `the effect is only replaced in silence, also when the volume is so low that the meter hears next to nothing`() {
        val tv = playing { dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else -70.0 } }
        tv.run(5.0)
        tv.output += FakeTv.SURROUND
        tv.run(5.0)
        assertEquals(2, tv.builds)
        assertEquals(1, tv.timesMuted)
    }

    @Test
    fun `sound is guarded from the first moment`() {
        val tv = playing()
        tv.run(0.05)
        assertTrue(tv.effectInPlace)
        assertEquals(Coverage.PROTECTED, tv.apply { run(0.05) }.status.coverage)
        assertEquals(1, tv.builds)
        assertEquals(0, tv.timesMuted, "nothing was lost, so there is no reason for silence")
    }

    @Test
    fun `a lost effect is replaced behind a short silence`() {
        for (quietly in listOf(false, true)) {
            val tv = playing { diesQuietly = quietly }
            tv.run(3.0)
            tv.killEffect()
            tv.run(1.2)
            assertTrue(tv.effectInPlace, "replaced")
            assertEquals(1, tv.timesMuted)
            assertEquals(Coverage.PROTECTED, tv.apply { run(0.1) }.status.coverage)
        }
    }

    @Test
    fun `a lost effect is replaced at once, also while somebody changes the volume`() {
        val tv = playing()
        tv.run(3.0)
        tv.choose(12)
        tv.killEffect()
        tv.run(0.05)
        assertTrue(tv.effectInPlace)
        assertEquals(12, tv.step)
    }

    @Test
    fun `a TV that refuses the effect is asked less and less often and stays audible`() {
        val tv = playing { refusesEffect = true }
        tv.run(60.0)
        assertEquals(Coverage.NOT_WORKING, tv.status.coverage)
        assertEquals(0, tv.timesMuted)
        assertTrue(tv.builds in 5..7, "${tv.builds} attempts in a minute")
        tv.refusesEffect = false
        tv.run(31.0)
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
    }

    @Test
    fun `an effect that stayed behind on another output is replaced`() {
        val tv = playing()
        tv.run(3.0)
        tv.mixer = 1
        tv.run(2.0)
        assertTrue(tv.effectInPlace)
        assertEquals(Coverage.PROTECTED, tv.apply { run(0.1) }.status.coverage)
        assertEquals(tv.chosen, tv.step)
    }

    @Test
    fun `another output gets a fresh effect once things have settled`() {
        val tv = playing()
        tv.run(3.0)
        tv.output = "Bluetooth"
        tv.mixer = 1
        tv.run(0.5)
        assertEquals(1, tv.builds)
        tv.run(0.5)
        assertEquals(2, tv.builds)
        assertTrue(tv.effectInPlace)
    }

    @Test
    fun `an app that sends its sound past the guard is noticed, and the TV is turned down for it`() {
        for (past in listOf<FakeTv.() -> Unit>({ bypasses = true }, { tunnelled = true })) {
            val tv = playing(change = past)
            tv.run(10.0)
            assertEquals(Coverage.BYPASSED, tv.status.coverage)
            assertTrue(tv.builds <= 2, "${tv.builds} attempts to find the sound")
            assertEquals(-6.0, tv.dbOfStep(tv.step) - tv.dbOfStep(tv.chosen), 0.1)
            assertTrue(tv.status.volumeLowered)
            // The next app can be guarded, so its volume is the one that the person chose.
            tv.bypasses = false
            tv.tunnelled = false
            tv.app = "other"
            tv.run(5.0)
            assertEquals(Coverage.PROTECTED, tv.status.coverage)
            assertEquals(tv.chosen, tv.step)
        }
    }

    @Test
    fun `Android says within a second that an app goes past the guard`() {
        for (past in listOf<FakeTv.() -> Unit>({ bypasses = true }, { tunnelled = true })) {
            val tv = playing(change = past).apply { reports = true }
            tv.run(1.0)
            assertEquals(Coverage.BYPASSED, tv.status.coverage)
            assertEquals(1, tv.builds, "there is no point in looking for the sound")
            assertEquals(-6.0, tv.dbOfStep(tv.step) - tv.dbOfStep(tv.chosen), 0.1)
            assertEquals(false, tv.saved.goesThrough("film", "HDMI"))
        }
    }

    @Test
    fun `a silent film is just silent when Android says that it goes through the guard`() {
        val tv = playing { reports = true }
        tv.soundDb = FakeTv.NOTHING_DB
        tv.run(1.0)
        tv.run(600.0) { assertEquals(Coverage.READY, tv.status.coverage) }
        assertEquals(1, tv.builds)
        assertEquals(tv.chosen, tv.step)
        assertTrue(tv.questions in 10..16, "asked ${tv.questions} times in ten minutes")
    }

    @Test
    fun `an effect that Android left behind is replaced without a detour`() {
        val tv = playing { reports = true }
        tv.run(3.0)
        tv.mixer = 1
        tv.run(1.2) { assertEquals(tv.chosen, tv.step) }
        assertTrue(tv.effectInPlace)
        assertEquals(2, tv.builds)
        tv.run(1.0) { assertEquals(Coverage.PROTECTED, tv.status.coverage) }
        assertNull(tv.saved.goesThrough("film", "HDMI"), "it was the effect that was in the wrong place")
    }

    @Test
    fun `sound on a mixer that the effect never reaches is not looked for again and again`() {
        val tv = playing {
            reports = true
            keepsEffectOnFirstMixer = true
            mixer = 1
        }
        tv.run(3.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        assertEquals(false, tv.saved.goesThrough("film", "HDMI"))
        tv.run(300.0) { assertEquals(Coverage.BYPASSED, tv.status.coverage) }
        assertTrue(tv.builds <= 7, "built ${tv.builds} times in five minutes")
    }

    @Test
    fun `an app that asks for sound tied to the picture and does not get it is protected`() {
        val tv = playing { wantsTunnel = true }
        tv.run(5.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage, "nobody says otherwise")
        tv.reports = true
        tv.run(70.0)
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
        assertEquals(tv.chosen, tv.step)
    }

    @Test
    fun `what Android says is kept for the list of apps`() {
        val tv = playing { reports = true }
        fun goesThrough() = tv.saved.goesThrough("film", "HDMI")
        tv.run(60.0)
        assertNull(goesThrough(), "the previews in a menu prove nothing")
        tv.run(70.0)
        assertEquals(true, goesThrough())
        tv.bypasses = true
        tv.engine.playersChanged(tv.nowMs)
        tv.run(4.0)
        assertEquals(false, goesThrough())
        tv.bypasses = false
        tv.engine.playersChanged(tv.nowMs)
        tv.run(60.0)
        assertEquals(false, goesThrough(), "that was one bad finding, and it holds for a while")
        tv.run(130.0)
        assertEquals(true, goesThrough())

        // What the person has heard counts more than what Android says.
        tv.engine.startSoundCheck("film", tv.nowMs)
        tv.run(12.0)
        tv.engine.answerSoundCheck(wentQuiet = false)
        tv.run(1.0)
        assertEquals(false, goesThrough())
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        tv.engine.forgetApp("film")
        assertNull(goesThrough())
    }

    @Test
    fun `quiet scenes at a very low volume are not taken for an app that goes its own way`() {
        val tv = playing { dbOfStep = { 4.0 * (it - 20) } }
        tv.choose(8)
        tv.soundDb = -60.0
        tv.run(20.0)
        assertEquals(Coverage.READY, tv.status.coverage)
        assertEquals(8, tv.step)
    }

    /** A film on a TV that has 100 steps and turns the sound down the way Android does. */
    private fun atStep(step: Int, change: FakeTv.() -> Unit = {}) = FakeTv(GuardMemory(outputs = known), chosenStep = step, loudestStep = 100).apply {
        soundDb = speechDb
        dbOfStep = { mediaDb(it.toDouble()) }
        change()
    }

    @Test
    fun `an app that goes its own way is found at a low volume too, and keeps its sound`() {
        for (step in listOf(5, 8, 14, 20, 25, 31, 40)) {
            val tv = atStep(step) { bypasses = true }
            tv.run(PathWatch.MOST_PATIENCE_MS / 1000.0 + 1)
            assertEquals(Coverage.BYPASSED, tv.status.coverage, "at step $step")
            tv.run(1_800.0)
            assertEquals(Coverage.BYPASSED, tv.status.coverage, "at step $step")
            assertEquals(0, tv.timesMuted, "at step $step")
        }
    }

    @Test
    fun `quiet scenes at a low volume cost no sound and raise no alarm`() {
        for (step in listOf(2, 5, 8, 14, 20, 25, 40)) for (quietDb in listOf(-45.0, -60.0, -85.0)) {
            val tv = atStep(step) { soundDb = quietDb }
            tv.run(1.0)
            tv.run(900.0) {
                tv.soundDb = if (tv.nowMs / 60_000 % 3 == 1L) speechDb else quietDb
                assertNotEquals(Coverage.BYPASSED, tv.status.coverage, "at step $step after ${tv.nowMs} ms")
            }
            assertEquals(0, tv.timesMuted, "at step $step")
            assertEquals(1, tv.builds, "at step $step")
            assertEquals(step, tv.step)
        }
    }

    @Test
    fun `silent moments in a film are left alone`() {
        val tv = playing()
        tv.run(100.0) { tv.soundDb = if (tv.nowMs / 1000 % 10 < 7) speechDb else FakeTv.NOTHING_DB }
        assertTrue(tv.builds <= 3, "built ${tv.builds} times")
        assertEquals(0, tv.timesMuted)
    }

    @Test
    fun `a pause does not bring the volume back`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        val lowered = tv.step
        tv.soundDb = null
        tv.run(20.0)
        assertEquals(lowered, tv.step)
    }

    @Test
    fun `whoever turns the volume back up is left alone in that app for the day`() {
        val tv = playing { bypasses = true }
        fun leaveAndComeBack() {
            tv.app = "home"
            tv.soundDb = null
            tv.run(5.0)
            tv.app = "film"
            tv.soundDb = speechDb
            tv.run(10.0)
        }
        tv.run(200.0)
        assertTrue(tv.step < tv.chosen)
        tv.choose(16)
        tv.run(10.0)
        assertEquals(16, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
        repeat(3) {
            leaveAndComeBack()
            assertEquals(16, tv.step, "it must not get quieter with every film")
        }

        // Until the person asks for a fresh start, or until the next day.
        tv.engine.forgetApp("film")
        tv.run(10.0)
        assertTrue(tv.step < 16)
        tv.choose(16)
        tv.run(1.0)
        leaveAndComeBack()
        assertEquals(16, tv.step)
        tv.nowMs += 12 * 3_600_000
        tv.run(10.0)
        assertTrue(tv.step < 16)
    }

    /** A TV that wants to keep its number puts it back in one go. Keys leave the steps in between, however quick somebody is. */
    @Test
    fun `whoever quickly turns the volume back up is not taken for the TV`() {
        for (afterMs in listOf(100, 300, 600)) for (gapMs in listOf(50, 100, 200, 300)) for (presses in 1..3) {
            val tv = playing { bypasses = true }
            tv.run(30.0) {
                val sinceMs = tv.nowMs - tv.setAtMs - afterMs
                if (tv.step < tv.chosen && sinceMs >= 0 && sinceMs % gapMs == 0L && sinceMs / gapMs < presses) tv.pressUp()
            }
            assertEquals(12 + presses, tv.step, "first key after $afterMs ms, then every $gapMs ms")
            tv.app = "other"
            tv.run(30.0)
            assertTrue(tv.step < 12 + presses, "$presses keys, the first one after $afterMs ms, then every $gapMs ms")
        }
    }

    @Test
    fun `a volume key on the home screen says nothing about the film`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertEquals(12, tv.step)
        tv.app = "home"
        tv.soundDb = null
        tv.run(0.05)
        tv.choose(tv.step + 1)
        tv.run(5.0)
        tv.app = "film"
        tv.soundDb = speechDb
        tv.run(10.0)
        assertTrue(tv.step < tv.chosen)
    }

    @Test
    fun `a key that is pressed just when the TV is turned down counts, and the TV is turned down all the same`() {
        fun tv(atMs: Long? = null, questions: Int = 0, key: FakeTv.() -> Unit = {}) = playing { bypasses = true }.apply {
            choose(13)
            run(10.0) {
                if (nowMs != atMs) return@run
                questionsBefore = questions
                duringStep = { key() }
            }
        }
        val atMs = tv().setAtMs
        for (questions in 0..12) {
            assertEquals(9, tv(atMs, questions) { pressDown() }.step, "after $questions questions")
            assertEquals(11, tv(atMs, questions) { pressUp() }.step, "after $questions questions")
        }
    }

    @Test
    fun `without its meter, the guard waits for proof before the volume comes back`() {
        val tv = playing {
            refusesMeter = true
            reports = true
            bypasses = true
        }
        tv.run(10.0)
        assertEquals(12, tv.step)
        // Android says nothing for a while, and then the person pauses the film.
        tv.reports = false
        tv.engine.playersChanged(tv.nowMs)
        tv.run(20.0) { assertEquals(12, tv.step) }
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        tv.reports = true
        tv.soundDb = null
        tv.run(5.0) { assertEquals(12, tv.step) }
        tv.soundDb = speechDb
        tv.run(5.0) { assertEquals(12, tv.step) }
        tv.bypasses = false
        tv.engine.playersChanged(tv.nowMs)
        tv.run(10.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `a missing effect that comes back brings the volume back, also without the meter`() {
        val tv = playing {
            refusesMeter = true
            refusesEffect = true
        }
        tv.run(10.0)
        assertEquals(Coverage.NOT_WORKING, tv.status.coverage)
        assertEquals(12, tv.step)
        tv.refusesEffect = false
        tv.run(35.0)
        assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
        assertEquals(15, tv.step)
    }

    @Test
    fun `a guard that starts again in the middle of such a film leaves the TV turned down`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        tv.restartGuard()
        tv.run(10.0) { assertEquals(12, tv.step) }
        tv.soundDb = null
        tv.run(10.0) { assertEquals(12, tv.step) }
        tv.app = "home"
        tv.run(5.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `turning it further down is no complaint`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        tv.choose(tv.step - 1)
        tv.run(10.0)
        assertEquals(tv.chosen, tv.step)
        tv.app = "other film"
        tv.run(10.0)
        assertTrue(tv.step < tv.chosen)
    }

    @Test
    fun `where Android has no say in the volume it is left alone`() {
        val tv = playing(GuardMemory()) {
            volumePlace = VolumePlace.ELSEWHERE
            bypasses = true
        }
        tv.run(20.0)
        assertFalse(tv.status.volumeLowered)
        tv.bypasses = false
        tv.run(1.0)
        // The volume that Android shows says nothing there, so the limits are those for full volume.
        assertEquals(GuardController.SPEECH_LUFS + SoundProfile.of(tv.status.strength).limiterDb, tv.setting!!.limiterThresholdDb, 0.1)
    }

    @Test
    fun `the limits follow the volume`() {
        val tv = playing()
        tv.run(3.0)
        val before = tv.setting!!.limiterThresholdDb
        tv.choose(10)
        tv.run(0.05)
        assertEquals(before - 10, tv.setting!!.limiterThresholdDb, 0.01)
    }

    @Test
    fun `turning the TV up for quiet voices does not make loud sounds louder`() {
        val tv = playing { soundDb = speechDb - 6 }
        tv.choose(10)
        tv.run(20.0)
        fun loudest() = tv.roomDb(speechDb + 20)
        val before = loudest()
        tv.choose(12)
        tv.run(0.5)
        assertEquals(before, loudest(), 0.3)
        assertEquals(speechDb - 6 + tv.dbOfStep(12), tv.roomDb(speechDb - 6), 0.1, "the voices do get louder")
        tv.choose(17)
        tv.run(0.5)
        assertTrue(loudest() in before + 6..before + 9, "only voices that are quiet count: ${loudest()} after $before")
    }

    /** Before anything is known about the voices, that still says something about them. */
    @Test
    fun `turning the TV up right at the start of a film with quiet voices counts as well`() {
        fun limitDb(chosen: Int): Double {
            val tv = playing { soundDb = null }
            tv.choose(10)
            tv.run(20.0)
            tv.soundDb = speechDb - 6
            tv.run(1.0)
            tv.choose(chosen)
            tv.run(4.0)
            return tv.setting!!.limiterThresholdDb - tv.dbOfStep(tv.step)
        }
        assertEquals(limitDb(10) - 4, limitDb(12), 0.5)
    }

    /** The TV is still turned up for them, and a scream may come before the new guard could find that out. */
    @Test
    fun `a guard that starts in the middle of a film with quiet voices knows about them`() {
        for (quietDb in listOf(-3.0, -6.0)) for (isTurnedUp in listOf(false, true)) {
            val tv = playing { soundDb = speechDb + quietDb }
            tv.choose(10)
            tv.run(if (isTurnedUp) 20.0 else 400.0)
            if (isTurnedUp) tv.choose(13)
            tv.run(1.0)
            fun scream() = tv.roomDb(speechDb + 20)
            val before = scream()
            tv.restartGuard()
            tv.run(3.0)
            assertTrue(scream() in before - 0.8..before + 0.1, "voices at $quietDb dB, just turned up: $isTurnedUp, a scream at ${scream()} instead of $before dB")
        }
    }

    @Test
    fun `nothing that is kept names an app that was forgotten`() {
        val tv = playing { soundDb = speechDb - 6 }
        tv.run(400.0)
        assertTrue("film" in "${tv.saved}")
        tv.app = "home screen"
        tv.soundDb = null
        tv.run(1.0)
        tv.engine.forgetApp("film")
        tv.run(130.0)
        assertFalse("film" in "${tv.saved}", "${tv.saved}")
    }

    /** The guard has turned the loud programme down, and lets go of that only slowly. */
    @Test
    fun `whoever sets the volume after a loud programme finds it as loud ten minutes later`() {
        for ((isPlaying, chosen) in listOf(true to 14, true to 8, false to 14, false to 8)) {
            val tv = playing { soundDb = speechDb + 10 }
            tv.choose(10)
            tv.run(600.0)
            tv.soundDb = speechDb.takeIf { isPlaying }
            // Right after the loud programme, they would mean that one.
            tv.run(if (chosen > 10) 3.0 else 40.0)
            tv.choose(chosen)
            tv.run(1.0)
            tv.soundDb = speechDb
            tv.run(3.0)
            val byEar = tv.roomDb(speechDb)
            tv.run(600.0)
            if (isPlaying) assertEquals(byEar, tv.roomDb(speechDb), 0.5, "step $chosen") else assertEquals(speechDb + tv.volumeDb(chosen), tv.roomDb(speechDb), 2.5, "in the menu, step $chosen")
        }
    }

    @Test
    fun `whoever turns the TV up for steps in the dark does not get the next scream any louder`() {
        for (second in listOf(6, 11, 16, 19)) {
            val tv = playing()
            tv.run(120.0)
            fun screamDb() = tv.roomDb(speechDb + 22)
            val before = screamDb()
            for (now in 0 until 20) {
                if (now == second) tv.choose(18)
                if (now % 4 == 0) {
                    tv.soundDb = speechDb - 20
                    tv.run(0.5)
                }
                tv.soundDb = speechDb - 45
                tv.run(if (now % 4 == 0) 0.5 else 1.0)
            }
            tv.soundDb = speechDb
            tv.run(5.0)
            assertTrue(screamDb() in before - 4..before + 2, "in second $second: ${screamDb()} dB instead of $before")
        }
    }

    @Test
    fun `whoever turns the TV up before a film with a soft opening hears its voices at that volume`() {
        for (waitS in listOf(5.0, 600.0)) {
            val tv = FakeTv(GuardMemory(outputs = known))
            tv.run(5.0)
            tv.choose(18)
            tv.run(waitS)
            tv.soundDb = speechDb - 15
            tv.run(20.0)
            tv.soundDb = speechDb
            tv.run(10.0)
            assertEquals(speechDb + tv.dbOfStep(18), tv.roomDb(speechDb), 1.0, "after $waitS seconds")
        }
    }

    /** The TV gets louder in all these cases, but nobody has asked for that because of quiet voices. */
    @Test
    fun `only the person turns the TV up for quiet voices`() {
        fun limitDb(happens: FakeTv.() -> Unit): Double {
            val tv = playing { soundDb = speechDb - 6 }
            tv.choose(10)
            tv.run(20.0)
            tv.happens()
            tv.run(1.0)
            return tv.setting!!.limiterThresholdDb - tv.dbOfStep(tv.step)
        }
        val untouched = limitDb {}
        assertEquals(untouched, limitDb { repeat(2) { pressMute().also { run(1.0) } } }, 0.2, "mute")
        fun forAWhile(seconds: Double, then: Int) = limitDb {
            soundDb = speechDb
            choose(6)
            run(seconds)
            soundDb = speechDb - 6
            run(20.0)
            choose(then)
        }
        assertEquals(untouched, forAWhile(120.0, then = 9), 0.2, "back up after a loud scene, but not all the way")
        assertEquals(untouched, forAWhile(120.0, then = 10), 0.2, "back up after a loud scene")
        assertEquals(untouched - 2, forAWhile(120.0, then = 11), 0.3, "louder than before")
        assertTrue(forAWhile(1_200.0, then = 10) < untouched - 3, "by then they were used to the lower volume")
        val lowered = limitDb {
            bypasses = true
            run(5.0)
            assertTrue(step < 10, "the guard has turned the TV down")
            bypasses = false
            run(5.0)
            assertEquals(10, step, "and up again")
        }
        assertEquals(untouched, lowered, 0.3, "the guard")
        assertTrue(limitDb { choose(12) } < untouched - 3, "the person")
    }

    @Test
    fun `surround sound that Android halves is as loud to the guard as any other`() {
        fun aboveVoices(halved: Boolean, says: Boolean): Double {
            val tv = playing {
                reports = says
                isHalved = halved
            }
            tv.run(5.0)
            if (says) assertEquals(0.0, tv.status.loudnessDb!!, 0.1)
            return tv.roomDb(speechDb + 20) - tv.roomDb(speechDb)
        }
        val stereo = aboveVoices(halved = false, says = true)
        assertEquals(stereo, aboveVoices(halved = true, says = true), 0.1)
        assertEquals(stereo + 6, aboveVoices(halved = true, says = false), 0.2, "that is what it would be otherwise")
    }

    @Test
    fun `a meter that fails is replaced`() {
        val tv = playing()
        tv.run(3.0)
        tv.killMeter()
        tv.run(0.05)
        assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
        tv.run(0.5)
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
    }

    @Test
    fun `a new meter never vouches for an effect that stayed behind`() {
        val tv = playing()
        tv.run(3.0)
        tv.mixer = 1
        tv.killMeter()
        tv.run(0.5)
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
        assertTrue(tv.effectInPlace)
    }

    @Test
    fun `without a meter the limiter goes on alone`() {
        val tv = playing { refusesMeter = true }
        tv.run(120.0)
        assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
        assertEquals(1, tv.builds)
        assertTrue(tv.meterBuilds in 4..6, "${tv.meterBuilds} attempts")
        assertEquals(tv.chosen, tv.step, "the limiter works, so there is no need to turn down")
        assertEquals(0, tv.timesMuted)
        assertFalse(tv.status.isConfirmed)

        val asking = playing { refusesMeter = true; reports = true }
        asking.run(20.0)
        assertEquals(Coverage.LIMITER_ONLY, asking.status.coverage)
        assertTrue(asking.status.isConfirmed, "Android itself knows where the sound goes")
    }

    @Test
    fun `a meter that keeps failing does not keep interrupting the sound`() {
        val tv = playing()
        tv.run(120.0) { if (tv.nowMs % 2_000 == 0L) tv.killMeter() }
        assertTrue(tv.timesMuted <= 5, "${tv.timesMuted} interruptions")
    }

    @Test
    fun `the output check finds out how an output behaves`() {
        for (place in VolumePlace.entries) for (after in listOf(false, true)) {
            val tv = FakeTv().apply {
                volumePlace = place
                meterAfterEffect = after
            }
            tv.run(4.0)
            assertNull(tv.toneDb, "waits for a quiet moment")
            var loudest = -200.0
            var loweredMs = 0L
            // Behind the effect, the first check only shows that the meter sits there.
            tv.run(if (after) 30.0 else 20.0) {
                tv.toneDb?.let { tone -> loudest = maxOf(loudest, tone + if (place == VolumePlace.ELSEWHERE) 0.0 else tv.dbOfStep(tv.step)) }
                if (tv.step == tv.chosen) return@run
                assertNotNull(tv.toneDb, "the volume only goes down while the tone plays")
                loweredMs += GuardController.TICK_MS
            }
            assertEquals(OutputTraits(place, after, heard = true), tv.saved.outputs["HDMI"], "$place, meter after effect: $after")
            assertTrue(loudest <= OutputCheck.TONE_DB + 0.01, "the tone reaches $loudest dB")
            assertNull(tv.toneDb)
            assertEquals(tv.chosen, tv.step)
            assertEquals(if (place == VolumePlace.ELSEWHERE) 0 else OutputCheck.STEP_MS, loweredMs, "once is enough")
        }
    }

    /** Some TVs lift quiet sound with an effect of their own, or take away the bass. The tone then arrives with a level that fits nowhere, or in the wrong place. */
    @Test
    fun `what the TV itself makes of the tone does not fool the output check`() {
        val changes = listOf<(Double) -> Double>({ -12.0 }) + listOf(6.0, 9.0, 12.0, 15.0, 20.0).flatMap { most -> listOf(-31.0, -24.0).map { goal -> { db: Double -> (goal - db).coerceIn(0.0, most) } } }
        for (change in changes) for (place in listOf(VolumePlace.BEFORE_EFFECT, VolumePlace.AFTER_EFFECT)) for (step in 3..15) {
            val tv = FakeTv(chosenStep = step, loudestStep = 15).apply {
                volumePlace = place
                dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(100.0 * it / 15) }
                addsDb = change
            }
            repeat(3) {
                tv.run(60.0)
                assertEquals(OutputTraits(place, heard = true), tv.saved.outputs["HDMI"], "step $step, a tone of -60 dB gets ${change(-60.0)} dB louder")
                assertEquals(step, tv.step)
                tv.restartGuard()
            }
            // Without its bass, a film is about as loud as before.
            tv.addsDb = { maxOf(0.0, change(it)) }
            tv.soundDb = speechDb
            tv.run(30.0)
            val apartDb = tv.roomDb(speechDb + 22) - tv.roomDb(speechDb)
            assertTrue(apartDb < 6, "$place, step $step, a tone of -60 dB gets ${change(-60.0)} dB louder: a sudden sound is $apartDb dB above speech")
        }
    }

    @Test
    fun `a test tone that is not heard leads to a fresh effect and another try`() {
        val tv = FakeTv()
        tv.run(1.0)
        tv.mixer = 1
        tv.run(45.0)
        assertTrue(tv.effectInPlace)
        assertEquals(OutputTraits(heard = true), tv.saved.outputs["HDMI"])
    }

    @Test
    fun `an output on which the test tone is never heard is tried five times`() {
        val tv = FakeTv()
        var tones = 0
        var before: Double? = null
        tv.run(120.0) {
            if (tv.toneDb != null && before == null) {
                tones++
                tv.mixer++
            }
            before = tv.toneDb
        }
        assertEquals(5, tones)
        assertNull(tv.saved.outputs["HDMI"])
    }

    @Test
    fun `an output that gave no answer is asked again after a restart`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.ELSEWHERE)))).apply { volumePlace = VolumePlace.AFTER_EFFECT }
        tv.run(25.0)
        assertEquals(OutputTraits(VolumePlace.AFTER_EFFECT, heard = true), tv.saved.outputs["HDMI"])
    }

    @Test
    fun `the output check does not give up on someone who is busy with the remote`() {
        val tv = FakeTv()
        repeat(5) {
            tv.run(7.0)
            assertNotNull(tv.toneDb)
            tv.choose(tv.chosen - 1)
            tv.run(0.5)
            assertNull(tv.toneDb)
        }
        tv.run(25.0)
        assertTrue(tv.saved.outputs.getValue("HDMI").heard)
        assertEquals(10, tv.step)
    }

    @Test
    fun `a volume that moves is not somewhere else`() {
        val tv = playing(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.ELSEWHERE, heard = true))))
        tv.run(1.0)
        val before = tv.setting!!.limiterThresholdDb
        tv.choose(10)
        tv.run(0.1)
        assertEquals(before + tv.dbOfStep(10), tv.setting!!.limiterThresholdDb, 0.01)
    }

    @Test
    fun `the output check makes way for a film, for the remote and for standby`() {
        for (disturb in listOf<FakeTv.() -> Unit>({ soundDb = speechDb }, { choose(12) }, { choose(17) }, { pressMute() }, { awake = false })) for (after in listOf(5.2, 7.0, 9.4, 9.8, 10.9)) {
            val tv = FakeTv()
            tv.run(after)
            assertNotNull(tv.toneDb)
            assertEquals(after > 9.5, tv.step < tv.chosen)
            tv.disturb()
            tv.run(0.1)
            assertNull(tv.toneDb)
            assertTrue(tv.saved.outputs.isEmpty())
            if (!tv.muted) assertEquals(tv.chosen, tv.step)
        }
    }

    @Test
    fun `whatever ends the output check, the volume is as it was before`() {
        val ends = mapOf<String, FakeTv.() -> Unit>(
            "mute" to { pressMute(); run(5.0); pressMute(); run(5.0) },
            "mute, then a film" to { pressMute(); run(5.0); soundDb = speechDb; run(5.0); pressMute(); run(5.0) },
            "another output and back" to { output = "Bluetooth"; run(20.0); output = "HDMI"; run(5.0) },
            "the guard dies" to { restartGuard(); run(5.0) },
            "the guard dies, then a film" to { restartGuard(); soundDb = speechDb; run(5.0) },
            "the guard goes" to { engine.stop() },
            "the effect dies" to { killEffect(); run(5.0) },
            "the meter dies" to { killMeter(); run(5.0) },
        )
        // Some versions of Android do not tell a guard that has just started what is on the screen.
        for ((name, end) in ends) for (after in listOf(9.4, 9.6, 10.9)) for (app in listOf("film", null)) {
            val tv = FakeTv().apply { this.app = app }
            tv.run(after)
            tv.end()
            assertEquals(tv.chosen, tv.step, "$name after $after s, on the screen: $app")
        }
    }

    @Test
    fun `a key that is pressed just when the guard tries out the volume counts`() {
        fun tv() = FakeTv().apply { dbOfStep = { 5.0 * (it - FakeTv.LOUDEST_STEP) } }
        val setAtMs = mutableSetOf<Long>()
        tv().apply { run(20.0) { if (timesSet > 0) setAtMs += this.setAtMs } }
        assertTrue(setAtMs.size >= 3, "at the start, in the output check and after it: $setAtMs")
        for (atMs in setAtMs) for (questions in 0..12) for (key in listOf<FakeTv.() -> Unit>(FakeTv::pressDown, FakeTv::pressUp)) {
            val tv = tv()
            tv.run(60.0) {
                if (tv.nowMs == atMs) {
                    tv.questionsBefore = questions
                    tv.duringStep = { tv.key() }
                }
            }
            // Android counts from the step that it has just then. In the room, that one was there as well.
            assertTrue(tv.pressedAtMs > 0 && tv.chosen in listOf(13, 14, 15, 16), "${tv.chosen}")
            assertEquals(tv.chosen, tv.step, "after $questions questions at $atMs")
        }
    }

    /** A receiver at the other end of the cable, for example. */
    @Test
    fun `where the volume comes back by itself, the output check leaves it alone from then on`() {
        for (place in listOf(VolumePlace.BEFORE_EFFECT, VolumePlace.AFTER_EFFECT)) {
            val tv = FakeTv().apply { volumePlace = place }
            var timesLowered = 0
            tv.run(90.0) {
                if (tv.step < tv.chosen) {
                    timesLowered++
                    tv.leaveTurnedDown(tv.chosen)
                }
            }
            assertEquals(1, timesLowered)
            assertEquals(OutputTraits(place, heard = true), tv.saved.outputs["HDMI"])
        }
    }

    @Test
    fun `no test tone plays in standby`() {
        val tv = FakeTv().apply { awake = false }
        tv.run(600.0) { assertNull(tv.toneDb) }
        tv.awake = true
        tv.run(4.0) { assertNull(tv.toneDb, "first the TV gets a moment to wake up") }
        tv.run(20.0)
        assertTrue(tv.saved.outputs.getValue("HDMI").heard)
    }

    /** How often the menus click while somebody walks through them, in milliseconds. */
    private val hurried = 200L to 1_500L
    private val steady = 500L to 3_000L
    private val slow = 1_000L to 9_000L

    private fun FakeTv.browse(seconds: Double, pace: Pair<Long, Long>, random: Random) {
        var next = nowMs + random.nextLong(pace.first, pace.second)
        run(seconds) {
            if (nowMs >= next) {
                clicksMs += nowMs
                next = nowMs + random.nextLong(pace.first, pace.second)
            }
        }
    }

    /** The volume curves of Android 14 for media and for the sounds of its menus on the speakers of a TV. */
    private fun curve(vararg points: Pair<Int, Double>): (Int) -> Double = { step ->
        val at = step * 5
        val (left, right) = points.asList().zipWithNext().firstOrNull { (_, next) -> at <= next.first } ?: points.asList().takeLast(2).let { it[0] to it[1] }
        if (step == 0) Double.NEGATIVE_INFINITY else left.second + (at - left.first) * (right.second - left.second) / (right.first - left.first)
    }

    @Test
    fun `the clicks of a menu never lead to a wrong idea of the output`() {
        val media = curve(1 to -58.0, 20 to -40.0, 60 to -17.0, 100 to 0.0)
        val menus = curve(1 to -24.0, 33 to -18.0, 66 to -12.0, 100 to -6.0)
        var found = 0
        for (place in listOf(VolumePlace.BEFORE_EFFECT, VolumePlace.AFTER_EFFECT)) for (step in listOf(20, 17, 15, 12, 9)) for (pace in listOf(hurried, steady, slow)) repeat(20) { seed ->
            val tv = FakeTv(chosenStep = step).apply {
                volumePlace = place
                dbOfStep = media
                clickDbOfStep = menus
            }
            tv.browse(120.0, pace, Random(seed))
            val traits = tv.saved.outputs["HDMI"]
            assertTrue(traits == null || traits == OutputTraits(heard = false) || traits == OutputTraits(place, heard = true), "$traits instead of $place, step $step, $pace, seed $seed")
            if (traits?.heard == true) found++
        }
        assertTrue(found > 50, "it still finds something out in $found cases")
    }

    @Test
    fun `clicks that have spoiled every try do not leave an output unknown for good`() {
        repeat(20) { seed ->
            val tv = FakeTv(chosenStep = 12).apply { volumePlace = headphones }
            tv.browse(600.0, slow, Random(seed))
            tv.soundDb = speechDb
            tv.run(60.0)
            tv.soundDb = null
            tv.run(60.0)
            assertEquals(OutputTraits(headphones, heard = true), tv.saved.outputs["HDMI"], "seed $seed")
        }
    }

    @Test
    fun `a wrong idea of an output does not outlast the next start`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.AFTER_EFFECT, meterAfterEffect = true, heard = true))))
        tv.run(12.0)
        assertEquals(OutputTraits(VolumePlace.AFTER_EFFECT, meterAfterEffect = true, heard = true), tv.saved.outputs["HDMI"], "one check may be mistaken")
        tv.run(13.0)
        assertEquals(OutputTraits(heard = true), tv.saved.outputs["HDMI"])
        var tones = 0
        tv.run(120.0) { if (tv.toneDb != null) tones++ }
        assertEquals(0, tones, "that is enough for now")
    }

    @Test
    fun `an output that is as it was needs one check after a start`() {
        val tv = FakeTv(GuardMemory(outputs = known))
        var seconds = 0.0
        tv.run(120.0) { if (tv.toneDb != null) seconds += GuardController.TICK_MS / 1000.0 }
        assertEquals(3 * OutputCheck.STEP_MS / 1000.0, seconds, 0.2, "and the volume stays as it is")
    }

    private val headphones = VolumePlace.AFTER_EFFECT

    @Test
    fun `Android's word shows with the first film where the volume sits`() {
        for (step in listOf(16, 14, 10, 6)) {
            val tv = FakeTv(chosenStep = step).apply {
                volumePlace = headphones
                reports = true
                soundDb = speechDb
            }
            val wanted = speechDb + tv.dbOfStep(step)
            tv.run(1.2)
            assertEquals(OutputTraits(headphones), tv.saved.outputs["HDMI"], "step $step")
            var before = tv.roomDb(speechDb)
            assertTrue(before < wanted - 2, "it starts out quieter")
            tv.run(20.0) {
                val now = tv.roomDb(speechDb)
                assertTrue(now < before + 1.5 && now < wanted + 0.1, "step $step: no jump, but $now after $before")
                before = now
            }
            assertTrue(before > wanted - 2, "step $step: $before instead of $wanted")
            // The rest shows as soon as there is a quiet moment.
            tv.soundDb = null
            tv.run(25.0)
            assertEquals(OutputTraits(headphones, heard = true), tv.saved.outputs["HDMI"])
        }
    }

    @Test
    fun `Android's word counts more than what the guard believed about an output`() {
        val wrong = GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.AFTER_EFFECT, heard = true)))
        val tv = playing(wrong) { reports = true }
        assertEquals(15, tv.step)
        tv.choose(10)
        tv.run(3.0)
        assertEquals(VolumePlace.BEFORE_EFFECT, tv.saved.outputs.getValue("HDMI").volumePlace)
        tv.run(10.0)
        val speech = tv.roomDb(speechDb)
        assertTrue(tv.roomDb(speechDb + 22) < speech + 10, "a loud sound is held down again")
    }

    /** The guard can turn the TV down while the answer is on its way. From full volume, that would look like headphones that set it themselves. */
    @Test
    fun `Android's word about the volume belongs to the step that the TV had when it was asked`() {
        for (waitMs in 0L..1_500L step 50) {
            val tv = playing { reports = true }
            tv.choose(FakeTv.LOUDEST_STEP)
            tv.run(20.0)
            tv.app = "news"
            tv.run(waitMs / 1_000.0)
            tv.tunnelled = true
            tv.run(3.0)
            assertEquals(17, tv.step)
            assertEquals(known, tv.saved.outputs, "turned down $waitMs ms after another app came")
        }
    }

    /** Both outputs can have the same step. Then nothing else shows that sound has moved already. */
    @Test
    fun `Android's word about the volume belongs to the output that sound has moved to`() {
        val outputs = known + ("Bluetooth" to OutputTraits(headphones, heard = true))
        val moves = listOf("HDMI" to "Bluetooth", "Bluetooth" to "HDMI")
        for ((from, to) in moves) for ((nameLate) in late) for (waitMs in 0L..1_500L step 50) {
            val tv = FakeTv(GuardMemory(outputs = outputs), chosenStep = 10).apply {
                output = from
                showsMoves = nameLate > 200
                volumePlace = outputs.getValue(from).volumePlace
                reports = true
                soundDb = speechDb
            }
            tv.run(20.0)
            // The guard asks Android whenever another app comes.
            tv.app = "news"
            tv.run(waitMs / 1_000.0)
            tv.nameLateMs = nameLate
            tv.output = to
            tv.volumePlace = outputs.getValue(to).volumePlace
            tv.run(3.0)
            val told = "from $from to $to $waitMs ms after another app came, with the name $nameLate ms late"
            assertEquals(outputs, tv.saved.outputs, told)
            assertEquals(emptySet(), tv.saved.changing, told)
        }
    }

    @Test
    fun `a key pressed during the quick look at the volume does not make it look as if the TV refused it`() {
        val limitDb = GuardController.SPEECH_LUFS + SoundProfile.of(Settings().protection.strength).limiterDb
        val keys = mapOf<String, FakeTv.() -> Unit>("up" to { pressUp() }, "down" to { pressDown() }, "mute" to { pressMute() })
        for ((name, press) in keys) for (questions in 0..20) {
            val tv = FakeTv(chosenStep = 10).apply {
                soundDb = speechDb
                questionsBefore = questions
                duringStep = { press() }
            }
            tv.run(1.0)
            if (tv.muted) tv.pressMute()
            tv.run(1.0)
            assertTrue(tv.ceilingDb() <= limitDb + tv.dbOfStep(tv.step) + 0.01, "$name after $questions questions: ${tv.ceilingDb()} dB at step ${tv.step}")
        }
    }

    @Test
    fun `headphones that say late that they set the volume themselves do not stay too quiet`() {
        for (late in listOf(1.0, 1.6, 3.0, 5.0, 8.0)) {
            val tv = FakeTv(GuardMemory(outputs = known + ("Bluetooth" to OutputTraits(headphones, heard = true))), chosenStep = 12).apply {
                reports = true
                soundDb = speechDb
            }
            tv.run(60.0)
            tv.output = "Bluetooth"
            tv.mixer = 1
            val before = tv.questions
            tv.run(late)
            tv.volumePlace = headphones
            tv.run(30.0)
            assertEquals(speechDb + tv.dbOfStep(12), tv.roomDb(speechDb), 2.0, "$late s late")
            tv.run(600.0)
            assertTrue(tv.questions - before <= 6, "${tv.questions - before} questions")
        }
    }

    /** Android's first answer is about a moment in which they had not said that yet. The second one is no news about them. */
    @Test
    fun `headphones that say late that they set the volume themselves are not taken for ones that sometimes do`() {
        for (lateMs in listOf(1_000, 2_500, 4_000)) for (seconds in listOf(2.0, 5.0, 9.0)) for (pause in listOf(5.0, 20.0, 40.0)) {
            val tv = FakeTv(GuardMemory(outputs = known + ("Bluetooth" to OutputTraits(headphones, heard = true))), chosenStep = 12)
            tv.reports = true
            tv.soundDb = speechDb
            tv.run(20.0)
            tv.output = "Bluetooth"
            val connectedMs = tv.nowMs
            for ((db, s) in listOf(speechDb to seconds, null to pause, speechDb to 60.0)) {
                tv.soundDb = db
                tv.run(s) { if (tv.nowMs - connectedMs >= lateMs) tv.volumePlace = headphones }
            }
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace)
            assertEquals(emptySet(), tv.saved.changing, "$lateMs ms late, a pause of $pause s after $seconds s")
        }
    }

    /** Until the guard notices that headphones set the volume themselves, everything seems too loud, by 16 dB at this step. */
    @Test
    fun `a film that seemed too loud goes on as it was once the guard knows better`() {
        for (says in listOf(false, true)) for (programme in listOf(speechDb, speechDb + 12)) {
            val tv = FakeTv(GuardMemory(outputs = known), chosenStep = 12).apply {
                output = "Bluetooth"
                reports = says
                volumePlace = if (says) VolumePlace.BEFORE_EFFECT else headphones
                soundDb = programme
            }
            // Android's word comes with the first film. These headphones say even later what they can do.
            tv.run(20.0)
            tv.volumePlace = headphones
            tv.run(900.0)
            val before = tv.roomDb(programme)
            assertTrue(before < speechDb + tv.dbOfStep(12) - 8, "so far it is much too quiet")
            assertEquals(says, "film" in tv.saved.gains && tv.saved.gains.getValue("film") < -5, "a guess is nothing to keep")
            tv.soundDb = null
            tv.run(if (says) 10.0 else 60.0)
            tv.soundDb = programme
            tv.run(8.0)
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace)
            // In all that time nobody has touched the volume. So it is only another step that sounds like this from now on.
            val right = tv.roomDb(programme)
            assertEquals(before, right, 3.0)
            assertEquals(speechDb + tv.dbOfStep(tv.step), right, 3.0)
            tv.run(120.0) { assertEquals(right, tv.roomDb(programme), 2.5) }
            assertTrue(tv.saved.gains.getOrDefault("film", 0.0) > speechDb - programme - 2, "${tv.saved.gains}")
        }
    }

    @Test
    fun `an app that was rightly turned down before stays so on such headphones`() {
        for (says in listOf(false, true)) {
            val programme = speechDb + 13
            val tv = FakeTv(GuardMemory(outputs = known), chosenStep = 12).apply {
                reports = says
                soundDb = programme
            }
            tv.run(900.0)
            val before = tv.roomDb(programme)
            assertEquals(speechDb + tv.dbOfStep(12), before, 3.0)
            tv.output = "Bluetooth"
            tv.mixer = 1
            tv.volumePlace = headphones
            // Android says so while it plays. Otherwise that has to wait for a quiet moment.
            if (!says) {
                tv.run(10.0)
                tv.soundDb = null
                tv.run(60.0)
                tv.soundDb = programme
            }
            tv.run(60.0) { if (tv.effectInPlace) assertTrue(tv.roomDb(programme) < before + 1, "${tv.roomDb(programme) - before} dB louder, says $says") }
            assertEquals(headphones, tv.saved.outputs.getValue("Bluetooth").volumePlace)
            assertEquals(before, tv.roomDb(programme), 3.0)
        }
    }

    @Test
    fun `a guess about an output is never taken for knowledge`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("Bluetooth" to OutputTraits())), chosenStep = 12).apply {
            output = "Bluetooth"
            volumePlace = headphones
            soundDb = speechDb
        }
        tv.run(900.0)
        assertEquals(emptyMap(), tv.saved.gains)
    }

    @Test
    fun `a film that seemed too loud on headphones is right on the next output`() {
        val tv = FakeTv(GuardMemory(outputs = known), chosenStep = 12).apply {
            output = "Bluetooth"
            volumePlace = headphones
            soundDb = speechDb
        }
        tv.run(900.0)
        tv.output = "HDMI"
        tv.volumePlace = VolumePlace.BEFORE_EFFECT
        tv.run(8.0)
        assertEquals(speechDb + tv.dbOfStep(12), tv.roomDb(speechDb), 2.0)
    }

    @Test
    fun `at full volume and around a change of the volume, Android's word shows nothing`() {
        val full = FakeTv(chosenStep = FakeTv.LOUDEST_STEP).apply {
            reports = true
            soundDb = speechDb
        }
        full.run(60.0)
        assertNull(full.saved.outputs["HDMI"])
        repeat(300) { seed ->
            val random = Random(seed)
            val place = if (random.nextBoolean()) VolumePlace.BEFORE_EFFECT else headphones
            val tv = FakeTv(chosenStep = random.nextInt(1, FakeTv.LOUDEST_STEP + 1)).apply {
                volumePlace = place
                reports = true
                soundDb = speechDb
            }
            repeat(100) {
                tv.run(random.nextInt(1, 30) * 0.05)
                when (random.nextInt(4)) {
                    0 -> tv.choose(FakeTv.LOUDEST_STEP)
                    1 -> tv.pressMute()
                    2 -> tv.pressUp()
                    3 -> tv.choose(random.nextInt(1, FakeTv.LOUDEST_STEP + 1))
                }
                val traits = tv.saved.outputs["HDMI"]
                assertTrue(traits == null || traits.volumePlace == place, "seed $seed: $traits instead of $place")
            }
        }
    }

    @Test
    fun `a check of one output says nothing about the next one`() {
        val tv = FakeTv()
        tv.run(9.0)
        assertNotNull(tv.toneDb)
        tv.output = "Bluetooth"
        tv.mixer = 1
        tv.volumePlace = headphones
        tv.run(0.1)
        assertNull(tv.toneDb)
        tv.run(40.0)
        assertEquals(mapOf("Bluetooth" to OutputTraits(headphones, heard = true)), tv.saved.outputs)
    }

    @Test
    fun `an output is known after its first quiet moment, also at full volume`() {
        for (place in VolumePlace.entries) for (after in listOf(false, true)) {
            val tv = FakeTv(chosenStep = FakeTv.LOUDEST_STEP).apply {
                volumePlace = place
                meterAfterEffect = after
            }
            tv.run(120.0)
            assertEquals(OutputTraits(place, after, heard = true), tv.saved.outputs["HDMI"])
            tv.run(120.0) { assertNull(tv.toneDb, "that is enough for now") }
        }
    }

    /**
     * With headphones the check leaves the volume alone. At full volume, the tone alone cannot tell where that sits. It makes
     * no difference there, but it does later.
     */
    @Test
    fun `headphones that were at full volume are checked again once they are not`() {
        for (place in listOf(VolumePlace.BEFORE_EFFECT, headphones)) for (after in listOf(false, true)) for (known in listOf(null, VolumePlace.BEFORE_EFFECT, headphones)) {
            // Even if it was clear another time, it is not now.
            val before = known?.let { OutputTraits(it, after, heard = true) }
            val tv = FakeTv(GuardMemory(outputs = before?.let { mapOf("Bluetooth" to it) }.orEmpty()), chosenStep = FakeTv.LOUDEST_STEP).apply {
                output = "Bluetooth"
                volumePlace = place
                meterAfterEffect = after
            }
            tv.run(120.0)
            assertEquals(before ?: OutputTraits(meterAfterEffect = after), tv.saved.outputs["Bluetooth"])
            tv.run(120.0) { assertNull(tv.toneDb, "that is enough for now") }
            tv.choose(10)
            tv.run(60.0)
            assertEquals(OutputTraits(place, after, heard = true), tv.saved.outputs["Bluetooth"])
            assertEquals(0, tv.timesSet)
        }
    }

    @Test
    fun `the sound check goes silent, asks and remembers the answer`() {
        val tv = playing()
        tv.run(1.0)
        tv.engine.startSoundCheck("film", tv.nowMs)
        val steps = mutableListOf<CheckStep?>()
        var silent = 0
        tv.run(12.0) {
            if (steps.lastOrNull() != tv.status.check) steps += tv.status.check
            if (tv.setting!!.trimDb <= GuardController.MUTE_DB) silent++
        }
        assertEquals(CheckStep.entries.toList<CheckStep?>(), steps)
        assertEquals(SoundCheck.SILENT_MS / GuardController.TICK_MS.toDouble(), silent.toDouble(), 1.0)
        assertEquals(1, tv.builds, "silence that the guard made itself is no fault")

        tv.engine.answerSoundCheck(wentQuiet = false)
        tv.run(0.1)
        assertNull(tv.status.check)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        assertEquals(false, tv.saved.goesThrough("film", "HDMI"))
        assertEquals(mapOf("film@HDMI" to false), tv.saved.soundChecks)
    }

    @Test
    fun `a sound check that is repeated counts more than the one before`() {
        for (deaf in listOf(false, true)) {
            val tv = playing { refusesMeter = deaf }
            tv.run(1.0)
            for (wentQuiet in listOf(false, true, false, true)) {
                tv.engine.startSoundCheck("film", tv.nowMs)
                tv.run(1.0)
                tv.engine.answerSoundCheck(wentQuiet)
                tv.run(5.0)
                assertEquals(if (wentQuiet) 15 else 12, tv.step, if (deaf) "without a meter" else "with a meter")
            }
        }
    }

    @Test
    fun `without a meter, what was said about one video does not count for the next one`() {
        val tv = playing {
            refusesMeter = true
            tunnelled = true
        }
        tv.run(10.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        assertEquals(12, tv.step)
        val sound = tv.soundDb
        tv.soundDb = null
        tv.tunnelled = false
        tv.run(5.0)
        assertEquals(12, tv.step, "a pause is no reason to go back up")
        tv.soundDb = sound
        tv.run(5.0)
        assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
        assertEquals(15, tv.step)
    }

    @Test
    fun `big steps of the volume are cushioned on the way back`() {
        val tv = playing { dbOfStep = { step -> if (step == 0) Double.NEGATIVE_INFINITY else if (step < 15) 12.0 * (step - 15) else 1.0 * (step - 20) } }
        tv.bypasses = true
        tv.run(10.0)
        assertTrue(tv.step < tv.chosen)
        tv.bypasses = false
        var loudest = tv.dbOfStep(tv.step)
        tv.run(20.0) {
            // How loud something steady and quiet is in the room.
            val now = tv.dbOfStep(tv.step) + tv.setting!!.trimDb
            assertTrue(now - loudest <= 1.0, "jumps up by ${now - loudest} dB")
            loudest = maxOf(loudest, now)
        }
        assertEquals(tv.chosen, tv.step)
        assertEquals(0.0, tv.setting!!.trimDb, 1e-9)
    }

    /** For the lowest steps of some outputs, Android knows no level at all, and nothing can be heard there. */
    private fun silentBelow(lowest: Int) = { step: Int -> if (step < lowest) Double.NEGATIVE_INFINITY else 2.0 * (step - FakeTv.LOUDEST_STEP) }

    @Test
    fun `for an app that goes past the guard, the TV never gets silent`() {
        for (lowest in 11..15) {
            val tv = playing { dbOfStep = silentBelow(lowest) }
            tv.bypasses = true
            tv.run(10.0)
            assertEquals(maxOf(lowest, 12), tv.step)
            tv.bypasses = false
            tv.run(20.0)
            assertEquals(15, tv.step)
            assertEquals(0.0, tv.setting!!.trimDb, 1e-9)
        }
    }

    @Test
    fun `after a step that is silent, the sound comes back`() {
        val tv = playing(GuardMemory(outputs = known, loweredVolumes = mapOf("HDMI" to LoweredVolume(15, 12)))) {
            dbOfStep = silentBelow(13)
            leaveTurnedDown(12)
        }
        tv.soundDb = null
        tv.run(20.0)
        assertEquals(15, tv.step)
        tv.soundDb = speechDb
        tv.run(20.0)
        assertEquals(0.0, tv.setting!!.trimDb, 1e-9)
    }

    @Test
    fun `an output is measured from the lowest step on that can be heard`() {
        val tv = FakeTv().apply { dbOfStep = silentBelow(12) }
        for (step in listOf(5, 10, 11)) {
            tv.choose(step)
            tv.run(30.0) { assertNull(tv.toneDb, "step $step") }
        }
        tv.choose(12)
        tv.run(30.0)
        assertEquals(known, tv.saved.outputs)
    }

    @Test
    fun `whatever happens, nothing stays silent after such a step`() {
        for (seed in 0 until 150) {
            val random = Random(seed)
            val lowest = random.nextInt(2, 8)
            val tv = FakeTv(if (random.nextBoolean()) GuardMemory(outputs = known) else GuardMemory(), chosenStep = random.nextInt(1, 16)).apply {
                dbOfStep = silentBelow(lowest)
                volumePlace = listOf(VolumePlace.BEFORE_EFFECT, headphones).random(random)
                output = listOf("HDMI", "Bluetooth").random(random)
                reports = random.nextBoolean()
            }
            repeat(25) {
                when (random.nextInt(8)) {
                    0, 1 -> tv.soundDb = speechDb + random.nextDouble(-6.0, 12.0)
                    2 -> tv.soundDb = null
                    3, 4 -> tv.choose(random.nextInt(1, 10))
                    5 -> tv.bypasses = !tv.bypasses
                    6 -> tv.restartGuard { if (random.nextBoolean()) tv.turnDownWithoutGuard() else emptyMap() }
                    7 -> tv.output = listOf("HDMI", "Bluetooth").random(random)
                }
                tv.run(random.nextDouble(0.3, 30.0))
            }
            tv.bypasses = false
            tv.choose(12)
            tv.soundDb = speechDb
            tv.run(60.0)
            assertTrue(tv.setting!!.trimDb > -30, "seed $seed, no level below $lowest: ${tv.setting!!.trimDb} dB")
        }
    }

    @Test
    fun `mute does not make it permanent that the TV was turned down`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        repeat(4) { evening ->
            tv.app = "film"
            tv.soundDb = speechDb
            tv.run(10.0)
            assertEquals(12, tv.step, "evening $evening")
            tv.pressMute()
            tv.run(10.0)
            assertTrue(tv.muted, "the silence belongs to the person")
            tv.pressMute()
            tv.run(10.0)
            assertEquals(12, tv.step)
            tv.soundDb = null
            tv.app = "home"
            tv.run(4.0)
            assertEquals(15, tv.step)
        }
        assertTrue(tv.saved.loweredVolumes.isEmpty())
    }

    @Test
    fun `at the lowest step, the volume key counts and not a mute that looks like it`() {
        val tv = playing { bypasses = true; choose(3) }
        tv.run(10.0)
        assertEquals(1, tv.step)
        for (step in listOf(0, 1)) {
            tv.choose(step)
            tv.run(2.0)
        }
        tv.app = "other"
        tv.bypasses = false
        tv.run(20.0)
        assertEquals(1, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
    }

    @Test
    fun `whoever stops the guard while the TV is muted gets the volume back the next time`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        tv.pressMute()
        tv.run(1.0)
        tv.engine.stop()
        assertTrue(tv.muted)
        assertEquals(LoweredVolume(15, 12), tv.saved.loweredVolumes["HDMI"])
        tv.pressMute()
        tv.bypasses = false
        tv.restartGuard()
        tv.run(5.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `headphones that are muted for a while are not taken for an app that goes its own way`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(headphones, heard = true)))).apply {
            volumePlace = headphones
            soundDb = speechDb
        }
        tv.run(10.0)
        tv.pressMute()
        // The meter goes on hearing what was there before.
        tv.run(0.6)
        tv.run(60.0) { assertEquals(Coverage.READY, tv.status.coverage) }
        tv.pressMute()
        tv.run(5.0) { assertEquals(15, tv.step) }
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
    }

    @Test
    fun `mute in the middle of a step does not silence the TV for good`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        tv.app = "other"
        tv.bypasses = false
        tv.run(0.1)
        assertTrue(tv.step in 12..14, "on its way back up")
        tv.duringStep = { tv.pressMute() }
        tv.run(1.0)
        assertTrue(tv.muted)
        tv.pressMute()
        tv.run(20.0)
        assertEquals(15, tv.step)
        assertEquals(0.0, tv.setting!!.trimDb, 1e-9)
    }

    @Test
    fun `volume up in a moment of silence does not leave the TV almost silent`() {
        for (late in listOf(false, true)) {
            fun stepAfter(key: FakeTv.() -> Unit): Int {
                val tv = playing { happensLate = late }
                tv.run(3.0)
                tv.duringSilence = { tv.key() }
                tv.killEffect()
                tv.run(2.0)
                assertEquals(1, tv.timesMuted)
                return tv.step
            }
            for (presses in 1..3) assertEquals(15, stepAfter { repeat(presses) { pressUp() } }, "$presses presses")
            assertEquals(9, stepAfter { choose(9) }, "a voice assistant sets the step that somebody names")
        }
    }

    @Test
    fun `a click does not turn the TV back up during a film that goes past`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertEquals(12, tv.step)
        val start = tv.nowMs
        tv.run(20.0) {
            if (tv.nowMs - start in setOf(1_000L, 1_600L, 2_200L, 9_000L)) tv.clicksMs += tv.nowMs
            assertEquals(12, tv.step)
        }
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        tv.bypasses = false
        tv.run(4.0)
        assertEquals(Coverage.PROTECTED, tv.status.coverage)
        assertEquals(15, tv.step)
    }

    @Test
    fun `without a meter, a passed sound check counts as well as the word of Android`() {
        for (says in listOf(false, true)) {
            val tv = playing {
                refusesMeter = true
                reports = says
            }
            tv.run(5.0)
            assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
            assertEquals(says, tv.status.isConfirmed)
            tv.engine.startSoundCheck("film", tv.nowMs)
            tv.run(1.0)
            tv.engine.answerSoundCheck(wentQuiet = true)
            tv.run(1.0)
            assertTrue(tv.status.isConfirmed)
            tv.app = "clips"
            tv.run(0.1)
            assertFalse(tv.status.isConfirmed, "that says nothing about another app")
        }
    }

    @Test
    fun `someone who holds an arrow key during such a film does not bring the volume back`() {
        for (gapMs in listOf(150, 350, 700, 1_500)) {
            val tv = playing { bypasses = true }
            tv.run(10.0)
            tv.run(20.0) {
                if (tv.nowMs % gapMs < GuardController.TICK_MS) tv.clicksMs += tv.nowMs
                assertEquals(12, tv.step)
                assertEquals(Coverage.BYPASSED, tv.status.coverage)
            }
        }
    }

    @Test
    fun `the short sounds of its controls do not bring the volume back either`() {
        for ((lastsMs, peakDb) in listOf(100L to 18.0, 250L to 14.0)) for (everyMs in listOf(1_000, 2_000, 5_000)) {
            val tv = playing {
                bypasses = true
                clickLastsMs = lastsMs
                clickPeakDb = peakDb
            }
            tv.run(10.0)
            tv.run(60.0) {
                if (tv.nowMs % everyMs < GuardController.TICK_MS) tv.clicksMs += tv.nowMs
                assertEquals(12, tv.step, "a sound of $lastsMs ms every $everyMs ms")
                assertEquals(Coverage.BYPASSED, tv.status.coverage)
            }
        }
    }

    @Test
    fun `keys that are pressed while a film starts do not hide that it goes past`() {
        for (gapMs in listOf(150, 350, 700, 1_500)) {
            val tv = playing { bypasses = true }
            tv.run(60.0) {
                if (tv.nowMs % gapMs < GuardController.TICK_MS) tv.clicksMs += tv.nowMs
                if (tv.nowMs > 6_000) assertEquals(Coverage.BYPASSED, tv.status.coverage, "a key every $gapMs ms")
            }
            assertEquals(12, tv.step)
        }
    }

    @Test
    fun `a panel that opens over a film that goes past does not turn it back up`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        for (app in listOf("settings", "film", "settings", "film")) {
            tv.app = app
            tv.clicksMs += tv.nowMs + 50
            tv.run(10.0) { assertEquals(12, tv.step) }
        }
    }

    @Test
    fun `a game with long silences between its sounds is left alone in the end`() {
        val tv = playing()
        fun play(seconds: Double, each: () -> Unit) = tv.run(seconds) {
            tv.soundDb = if (tv.nowMs % 7_000 in 5_000..<6_500) speechDb else -200.0
            each()
        }
        var turnedDown = false
        play(60.0) { turnedDown = turnedDown || tv.step < 15 }
        assertTrue(turnedDown, "at first it looks like a film that goes past")
        play(600.0) { assertEquals(15, tv.step) }
    }

    /** The meter shows nothing but clicks then, with nothing at all in between. */
    @Test
    fun `a game with short sounds is left alone when Android says that it goes through the guard`() {
        for (everyMs in listOf(500, 1_000, 2_500)) {
            val tv = playing().apply { reports = true }
            tv.soundDb = FakeTv.NOTHING_DB
            tv.run(60.0) {
                if (tv.nowMs % everyMs == 0L) tv.clicksMs += tv.nowMs
                assertEquals(15, tv.step, "every $everyMs ms")
            }
        }
    }

    @Test
    fun `a film that goes past turns the TV down, whatever the app is called`() {
        for (says in listOf(false, true)) {
            val tv = playing {
                app = null
                bypasses = true
                reports = says
            }
            tv.run(10.0)
            assertEquals(12, tv.step)
            tv.choose(11)
            tv.run(20.0)
            assertEquals(11, tv.step, "the person wants it that way")
            // Another output has a volume of its own.
            tv.output = "Bluetooth"
            tv.run(10.0)
            assertEquals(12, tv.step)
        }
    }

    @Test
    fun `surround sound that is turned off during a film changes nothing about the volume`() {
        for (stillGoesPast in listOf(false, true)) {
            val tv = FakeTv(GuardMemory(outputs = mapOf("HDMI" + FakeTv.SURROUND to OutputTraits(heard = true)))).apply {
                output = "HDMI" + FakeTv.SURROUND
                soundDb = speechDb
                bypasses = true
            }
            tv.run(10.0)
            assertEquals(mapOf("HDMI" to LoweredVolume(15, 12)), tv.saved.loweredVolumes)
            tv.output = "HDMI"
            tv.bypasses = stillGoesPast
            tv.run(20.0)
            assertEquals(if (stillGoesPast) 12 else 15, tv.step, "never turned down twice")
            tv.soundDb = null
            tv.app = "home"
            tv.run(5.0)
            assertEquals(15, tv.step)
            tv.choose(12)
            tv.output = "HDMI" + FakeTv.SURROUND
            tv.run(60.0)
            assertEquals(12, tv.step, "nothing is left over that could turn it up")
        }
    }

    @Test
    fun `nobody claims that the TV is quieter when it may play surround sound as loud as before`() {
        fun words(on: String, change: FakeTv.() -> Unit): String {
            val tv = playing(GuardMemory(outputs = mapOf(on to OutputTraits(heard = true)))) { output = on }
            tv.change()
            tv.run(10.0)
            assertTrue(tv.status.volumeLowered)
            val last = tv.status
            tv.soundDb = null
            tv.run(1.0)
            return last.warning("Films") + troubleWithProtection(tv.status, last, tv.saved, switchedOn = true, app = "Films")
        }
        val claim = "The TV is turned down for now."
        assertFalse(claim in words("HDMI" + FakeTv.SURROUND) { bypasses = true })
        assertEquals(3, words("HDMI") { bypasses = true }.split(claim).size, "both texts say so")
        assertEquals(3, words("HDMI") { refusesEffect = true }.split(claim).size)
        assertFalse(claim in words("HDMI" + FakeTv.SURROUND) { refusesEffect = true }, "without the effect, nothing shows which way it goes")
    }

    @Test
    fun `what is known about one output says nothing about another one`() {
        val tv = playing(GuardMemory(outputs = known, soundChecks = mapOf("film@HDMI" to false))) { refusesMeter = true }
        tv.run(10.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage)
        assertEquals(12, tv.step)
        tv.output = "Bluetooth"
        tv.run(10.0)
        assertEquals(Coverage.LIMITER_ONLY, tv.status.coverage)
        assertEquals(15, tv.step)
        tv.output = "HDMI"
        tv.run(10.0)
        assertEquals(Coverage.BYPASSED, tv.status.coverage, "but it is not forgotten")
        assertEquals(12, tv.step)
    }

    @Test
    fun `an app that came through before may just be silent`() {
        val silent = -200.0
        val checked = GuardMemory(outputs = known, soundChecks = mapOf("film@HDMI" to true))
        for (memory in listOf(GuardMemory(outputs = known), checked)) {
            val tv = playing(memory) { soundDb = silent }
            tv.run(10.0)
            assertEquals(Coverage.BYPASSED, tv.status.coverage, "the TV is turned down to be safe")
            assertEquals(12, tv.step)
            assertEquals(memory == checked, tv.status.isDoubtful)
        }
        val heard = playing()
        heard.run(130.0)
        heard.soundDb = silent
        heard.run(10.0)
        assertTrue(heard.status.isDoubtful, "the guard has heard it for two minutes")

        val asked = playing(checked) { reports = true }
        asked.run(10.0)
        asked.bypasses = true
        asked.engine.playersChanged(asked.nowMs)
        asked.run(10.0)
        assertEquals(Coverage.BYPASSED, asked.status.coverage)
        assertFalse(asked.status.isDoubtful, "Android says that it goes past")
    }

    @Test
    fun `a game that has passed its check is not reported for its silences, but a film that goes past is`() {
        val warnings = Warnings()
        val tv = playing(GuardMemory(outputs = known, soundChecks = mapOf("film@HDMI" to true)))
        fun warned(seconds: Double, soundMs: Int): List<Long> {
            val start = tv.nowMs
            val times = mutableListOf<Long>()
            tv.run(seconds) {
                tv.soundDb = if (tv.nowMs % 9_000 < soundMs) speechDb else -200.0
                if (tv.nowMs > 100 && warnings.isDue(tv.status, tv.nowMs)) times += (tv.nowMs - start) / 1000
            }
            return times
        }
        for (soundMs in listOf(800, 1_300, 1_900)) assertEquals(emptyList(), warned(1_800.0, soundMs), "sounds of $soundMs ms")
        tv.bypasses = true
        assertTrue(warned(300.0, 9_000).single() in 30..45)
    }

    @Test
    fun `after a loud app, speech comes back also at the lowest volume and with a meter behind the effect`() {
        val memory = GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.BEFORE_EFFECT, meterAfterEffect = true, heard = true)))
        for (steps in listOf(15, 25, 100)) {
            val tv = FakeTv(memory, chosenStep = 1, loudestStep = steps)
            tv.dbOfStep = { if (it == 0) Double.NEGATIVE_INFINITY else mediaDb(100.0 * it / steps) }
            tv.meterAfterEffect = true
            tv.soundDb = speechDb + 18
            tv.run(60.0)
            tv.app = "news"
            tv.soundDb = speechDb
            tv.run(120.0)
            assertEquals(speechDb + tv.volumeDb(1), tv.roomDb(speechDb), 1.0, "step 1 of $steps")
        }
    }

    @Test
    fun `going up and straight back down is a choice as well`() {
        for (pause in listOf(0.05, 0.1, 0.2, 1.0)) for (isMuted in listOf(false, true)) {
            val tv = playing { bypasses = true }
            tv.run(10.0)
            assertEquals(12, tv.step)
            if (isMuted) tv.pressMute()
            tv.run(3.0)
            tv.choose(13)
            tv.run(pause)
            tv.choose(12)
            tv.run(1.0)
            tv.bypasses = false
            tv.app = "news"
            tv.run(5.0)
            assertEquals(12, tv.step)
        }
    }

    /** Otherwise the TV would get quieter each time that the guard dies just then. */
    @Test
    fun `whenever the guard turns the TV down, there is a note of that already`() {
        var timesDown = 0
        for (questions in 0..60) {
            val tv = playing { bypasses = true }.apply { reports = true }
            tv.run(10.0) {
                tv.questionsBefore = questions
                tv.duringStep = {
                    if (tv.step < 15) {
                        timesDown++
                        assertEquals(LoweredVolume(15, 12), tv.saved.loweredVolumes["HDMI"], "after $questions questions")
                    }
                }
            }
            assertEquals(12, tv.step)
        }
        assertTrue(timesDown > 0)
    }

    /** They have the same step as the TV had, so it looks as if the TV had not followed. */
    @Test
    fun `headphones that connect just when the TV is turned down do not keep it from coming back up`() {
        for (questions in 0..60) {
            val tv = playing { bypasses = true }.apply { reports = true }
            tv.run(3.0) {
                tv.questionsBefore = questions
                tv.duringStep = { if (tv.step < 15) tv.output = "Bluetooth" }
            }
            tv.duringStep = {}
            tv.output = "HDMI"
            tv.run(5.0)
            tv.bypasses = false
            tv.app = "news"
            tv.run(10.0)
            assertEquals(15, tv.step, "after $questions questions")
        }
    }

    @Test
    fun `letting go leaves the TV as the person set it`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertEquals(LoweredVolume(15, tv.step), tv.saved.loweredVolumes["HDMI"])
        tv.engine.stop()
        assertEquals(tv.chosen, tv.step)
        assertFalse(tv.somethingLeft)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
    }

    @Test
    fun `a volume that was left turned down comes back after a restart`() {
        // Some versions of Android only tell the guard what is on the screen when something new opens.
        for (app in listOf("film", null)) for (forNobody in listOf(true, false)) {
            val lowered = LoweredVolume(15, 12, forNobody)
            fun restarted(change: FakeTv.() -> Unit) = playing(GuardMemory(outputs = known, loweredVolumes = mapOf("HDMI" to lowered))) {
                leaveTurnedDown(12)
                this.app = app
                change()
            }
            val film = restarted {}
            film.run(2.0)
            assertEquals(15, film.step)
            assertTrue(film.saved.loweredVolumes.isEmpty())

            val pause = restarted { soundDb = null }
            pause.run(2.0)
            // It may have been for the sake of what is still on the screen, and just does not play right now.
            val mayGoOn = app == null && !forNobody
            assertEquals(if (mayGoOn) 12 else 15, pause.step)
            pause.soundDb = speechDb
            pause.run(2.0)
            assertEquals(15, pause.step)

            val pastTheGuard = restarted { bypasses = true }
            pastTheGuard.run(20.0) {
                pastTheGuard.soundDb = speechDb.takeUnless { pastTheGuard.nowMs in 5_000..8_000 || pastTheGuard.nowMs in 12_000..13_000 }
                assertEquals(12, pastTheGuard.step)
            }
        }
    }

    @Test
    fun `whoever has turned the TV up again before a film begins has not said anything about that film`() {
        val tv = FakeTv(GuardMemory(outputs = known, loweredVolumes = mapOf("HDMI" to LoweredVolume(15, 12, forNobody = true)))).apply { leaveTurnedDown(12) }
        tv.run(0.3)
        tv.choose(14)
        tv.run(2.0)
        tv.soundDb = speechDb
        tv.bypasses = true
        tv.run(10.0)
        assertEquals(11, tv.step)
    }

    @Test
    fun `sound comes back even when the guard dies in a moment of silence`() {
        val tv = playing()
        tv.run(5.0)
        tv.diesWhileBuilding = true
        tv.killEffect()
        tv.run(1.5) { if (tv.muted) assertEquals(mapOf("HDMI" to 15), tv.owed.steps) }
        assertEquals(1, tv.timesMuted)
        assertFalse(tv.muted)
        assertEquals(15, tv.step)
        assertTrue(tv.effectInPlace)
        assertEquals(OwedSound(), tv.owed)
    }

    @Test
    fun `while the guard is gone the TV is turned down`() {
        val tv = playing()
        tv.run(5.0)
        tv.restartGuard {
            tv.turnDownWithoutGuard().also {
                assertEquals(mapOf("HDMI" to LoweredVolume(15, 12, forNobody = true)), it)
                assertEquals(12, tv.step)
                assertEquals(it, tv.turnDownWithoutGuard(it), "once is enough")
            }
        }
        tv.run(5.0)
        assertEquals(15, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
    }

    /** The rest of the app may end right then as well. */
    @Test
    fun `when the TV is turned down without the guard, the note of that comes first`() {
        val tv = playing()
        tv.run(5.0)
        val notes = mutableListOf<Pair<Int, Map<String, LoweredVolume>>>()
        tv.restartGuard { tv.turnDownWithoutGuard { notes += tv.step to it } }
        assertEquals(listOf(15 to mapOf("HDMI" to LoweredVolume(15, 12, forNobody = true))), notes)
        assertEquals(12, tv.step)
    }

    /** Then there is nothing to bring back later, and the next try may work. */
    @Test
    fun `a TV that cannot be turned down without the guard gets no note of it`() {
        val tv = playing { volumePlace = VolumePlace.ELSEWHERE }
        tv.run(5.0)
        tv.restartGuard { tv.turnDownWithoutGuard().also { assertEquals(emptyMap(), it) } }
        assertEquals(15, tv.step)
    }

    /** The guard can be gone for days. Somebody may turn the TV up again in the meantime, and later down to the very same step. */
    @Test
    fun `what somebody chooses while the guard is gone counts`() {
        for (isPlaying in listOf(true, false)) for (chosen in listOf(listOf(15, 12), listOf(12), listOf(9, 12), listOf(20, 15), listOf(14), listOf(0, 12), listOf(20, 0))) {
            val tv = playing()
            tv.run(5.0)
            tv.restartGuard {
                chosen.fold(tv.turnDownWithoutGuard()) { note, step ->
                    tv.choose(step)
                    tv.leaveAsChosen(note)
                }
            }
            if (!isPlaying) tv.soundDb = null
            tv.run(10.0)
            // Nobody can tell a TV that is muted for a while from one whose volume went to 0, so that is no choice.
            val expected = when (chosen) {
                listOf(12), listOf(0, 12) -> 15
                else -> chosen.last()
            }
            assertEquals(expected, tv.step, "$chosen, playing: $isPlaying")
            assertTrue(tv.saved.loweredVolumes.isEmpty() || tv.muted)
        }
    }

    /** For a moment, their step comes with the name of the TV, and the app may look right then. */
    @Test
    fun `headphones that connect while the guard is gone do not count as a new volume for the TV`() {
        val note = mapOf("HDMI" to LoweredVolume(15, 12, forNobody = true))
        for (connectAfter in 0..4) for (nameIsLate in listOf(true, false)) {
            var looks = 0
            val volume = object : MediaVolume {
                private fun areConnected() = ++looks > connectAfter
                override val output get() = if (areConnected() && !nameIsLate) "Bluetooth" else "HDMI"
                override val isMoving get() = areConnected() && nameIsLate
                override val step get() = if (areConnected()) 7 else 12
                override fun dbOf(step: Int) = 2.0 * (step - 15)
                override fun dbAnyway(step: Int) = 0.0
                override fun othersDb() = 0.0
                override fun set(step: Int) = error("it only looks")
            }
            assertEquals(note, leaveAsChosen(volume, note, own = emptyMap()), "after $connectAfter looks, the name comes late: $nameIsLate")
        }
    }

    @Test
    fun `while the guard is gone, the note that was written last says what nobody has chosen`() {
        val note = LoweredVolume(12, 9, forNobody = true)
        val lastStep = mapOf(
            null to 9,
            // This guard has come later, and it has turned the TV further down.
            LoweredVolume(12, 5) to 5,
            // This one was there before, and then the TV was turned further down without it.
            LoweredVolume(15, 12) to 9,
            LoweredVolume(12, 1) to 1,
        )
        for ((own, untouched) in lastStep) for (step in 0..FakeTv.LOUDEST_STEP) {
            val volume = object : MediaVolume {
                override val output = "HDMI"
                override val isMoving = false
                override val step = step
                override fun dbOf(step: Int) = 2.0 * (step - 15)
                override fun dbAnyway(step: Int) = 0.0
                override fun othersDb() = 0.0
                override fun set(step: Int) = error("it only looks")
            }
            val left = leaveAsChosen(volume, mapOf("HDMI" to note), if (own == null) emptyMap() else mapOf("HDMI" to own))
            // Step 0 can be a mute. Next to step 1, it may just as well be a choice.
            val isChosen = step != untouched && (step > 0 || untouched == 1)
            val expected = if (isChosen) maxOf(1, step).let { LoweredVolume(it, it, forNobody = true) } else note
            assertEquals(mapOf("HDMI" to expected), left, "step $step, the guard has noted $own")
        }
    }

    @Test
    fun `whoever turns the TV to 0 and back to 1 while the guard is gone gets 1`() {
        for (chosen in 2..4) {
            val tv = playing { choose(chosen) }
            tv.run(5.0)
            tv.restartGuard {
                listOf(0, 1).fold(tv.turnDownWithoutGuard()) { note, step ->
                    tv.choose(step)
                    tv.leaveAsChosen(note)
                }
            }
            tv.run(10.0)
            assertEquals(1, tv.step, "from $chosen")
        }
    }

    @Test
    fun `what a guard has turned down that has died again is nobody's choice`() {
        // It dies before anyone has told it that the TV was turned down already.
        val tv = playing { bypasses = true }.apply { reports = true }
        tv.tellsLateMs = 5_000
        lateinit var note: Map<String, LoweredVolume>
        tv.restartGuard { tv.turnDownWithoutGuard().also { note = it } }
        tv.run(3.0)
        assertEquals(9, tv.step)
        tv.restartGuard { tv.leaveAsChosen(note).also { assertEquals(note, it) } }
        tv.app = "news"
        tv.bypasses = false
        tv.run(10.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `the TV does not stay silent when the guard dies in a moment of silence and does not come back`() {
        val tv = playing()
        tv.run(5.0)
        tv.killEffect()
        tv.duringSilence = {
            assertEquals(mapOf("HDMI" to LoweredVolume(15, 12, forNobody = true)), tv.turnDownWithoutGuard())
            assertFalse(tv.muted)
            assertEquals(12, tv.step)
        }
        tv.run(1.2)
        assertEquals(1, tv.timesMuted)
    }

    @Test
    fun `headphones that connect while the guard dies do not get the volume of the TV`() {
        for (wasMuted in listOf(false, true)) {
            val tv = playing { nameLateMs = 200 }
            tv.output = "Bluetooth"
            tv.run(1.0)
            tv.choose(4)
            tv.run(3.0)
            tv.output = "HDMI"
            tv.run(3.0)
            var hasDied = false
            val diesNow = {
                hasDied = true
                tv.output = "Bluetooth"
                val lowered = tv.turnDownWithoutGuard()
                assertFalse(tv.muted)
                assertTrue(tv.step in 1..3, "the headphones were at 4 and are at ${tv.step}")
                assertTrue("HDMI" !in lowered, "the TV was not turned down")
            }
            if (wasMuted) {
                tv.killEffect()
                tv.duringSilence = diesNow
                tv.run(1.2)
            } else {
                diesNow()
            }
            assertTrue(hasDied)
        }
    }

    @Test
    fun `a key that is pressed just when the TV is turned down without the guard counts`() {
        for (questions in 0..5) {
            for ((key, step) in listOf<Pair<FakeTv.() -> Unit, Int>>(FakeTv::pressDown to 14, FakeTv::pressUp to 16)) {
                val tv = playing()
                tv.run(5.0)
                var before = 0
                tv.restartGuard {
                    tv.questionsBefore = questions
                    tv.duringStep = {
                        before = tv.step
                        tv.key()
                    }
                    tv.turnDownWithoutGuard()
                }
                tv.run(5.0)
                // Whoever presses it after that has heard how loud the TV is then.
                assertEquals(if (before == 15) step else step - 3, tv.step, "after $questions questions")
            }
        }
    }

    /** Storage can be slow just then. */
    @Test
    fun `whatever happens while the note of a lower volume is being written counts`() {
        for ((happens, step) in listOf<Pair<FakeTv.() -> Unit, Int>>({ tv: FakeTv -> tv.output = "Bluetooth" } to 4, FakeTv::pressDown to 14, FakeTv::pressMute to 15)) {
            val tv = playing()
            tv.output = "Bluetooth"
            tv.run(1.0)
            tv.choose(4)
            tv.run(3.0)
            tv.output = "HDMI"
            tv.run(5.0)
            var notes = 0
            tv.restartGuard { tv.turnDownWithoutGuard { if (notes++ == 0) tv.happens() } }
            tv.run(20.0)
            assertEquals(step, tv.step)
            assertEquals(step == 15, tv.muted)
        }
    }

    @Test
    fun `a TV that is turned down already is not turned down twice`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertEquals(12, tv.step)
        val before = tv.saved.loweredVolumes
        tv.restartGuard { tv.turnDownWithoutGuard().also { assertEquals(before, it) } }
        assertEquals(12, tv.step)
        tv.bypasses = false
        tv.run(10.0)
        assertEquals(15, tv.step)
    }

    /** The guard knows how loud the TV was before it turned it down, but not that somebody has changed the volume since then. */
    @Test
    fun `what somebody chooses just when the guard dies counts, also when the TV is turned down already`() {
        for (lateMs in listOf(0L, 100, 300)) for ((first, chosen) in listOf(15 to 13, 15 to 10, 15 to 18, 4 to 3, 4 to 2)) {
            val tv = playing { bypasses = true }
            tv.choose(first)
            tv.run(60.0)
            assertTrue(tv.step < first)
            tv.choose(chosen)
            tv.tellsLateMs = lateMs
            tv.restartGuard { tv.turnDownWithoutGuard() }
            tv.bypasses = false
            tv.run(60.0)
            assertEquals(chosen, tv.step, "from $first, told after $lateMs ms")
            assertTrue(tv.saved.loweredVolumes.isEmpty())
        }
    }

    @Test
    fun `however late the guard hears that the TV was turned down, it ends up where it was, and is turned down when that is needed`() {
        for (lateMs in listOf(0L, 100, 300, 1_000, 4_000)) for (isTurnedUp in listOf(false, true)) for (says in listOf(false, true)) {
            // With Android's word, the guard may turn the TV further down before it hears of that.
            val tv = playing { bypasses = true }.apply { reports = says }
            tv.run(10.0)
            assertEquals(12, tv.step)
            // A new guard does not know that somebody wants it that way, and turns the TV down once more.
            if (isTurnedUp) tv.choose(15)
            tv.run(5.0)
            tv.tellsLateMs = lateMs
            tv.restartGuard { tv.turnDownWithoutGuard() }
            if (!isTurnedUp) tv.bypasses = false
            tv.run(10.0)
            tv.bypasses = false
            tv.app = "news"
            tv.run(10.0)
            assertEquals(15, tv.step, "told after $lateMs ms, turned up: $isTurnedUp, says $says")
            // The rest of the app may have had an accident as well, and then says it again.
            tv.engine.takeOver(mapOf("HDMI" to LoweredVolume(15, 12, forNobody = isTurnedUp)))
            tv.run(1.0)
            tv.bypasses = true
            tv.run(10.0)
            assertEquals(12, tv.step, "told after $lateMs ms, turned up: $isTurnedUp, says $says")
        }
    }

    /** Nobody has told the guard yet that the TV was turned down from 15 to 12 before it has started. */
    @Test
    fun `news that come late do not count for more than what somebody has chosen in the meantime`() {
        for (isPast in listOf(true, false)) for (pauseS in listOf(0.1, 0.4)) for (steps in listOf(listOf(13, 12), listOf(11, 12), listOf(14), listOf(10))) for (isBefore in listOf(true, false)) {
            // Only a look each minute can tell what somebody has chosen before the guard has started.
            if (isBefore && steps.last() == 12) continue
            val tv = playing { bypasses = isPast }.apply { reports = true }
            fun choose() = steps.forEach {
                tv.choose(it)
                tv.run(pauseS)
            }
            tv.tellsLateMs = 3_000
            tv.restartGuard { tv.turnDownWithoutGuard().also { if (isBefore) tv.choose(steps.last()) } }
            tv.run(0.5)
            if (!isBefore) choose()
            tv.run(10.0)
            tv.app = "news"
            tv.bypasses = false
            tv.run(10.0)
            assertEquals(steps.last(), tv.step, "$steps before the start: $isBefore, an app goes past the guard: $isPast, $pauseS s between")
        }
    }

    @Test
    fun `news that come late bring back what nobody has chosen`() {
        // Somebody mutes the TV for a moment before the guard hears of anything.
        val muted = playing().apply { tellsLateMs = 3_000 }
        muted.restartGuard { muted.turnDownWithoutGuard() }
        repeat(2) {
            muted.run(0.5)
            muted.pressMute()
        }
        muted.run(10.0)
        assertEquals(15, muted.step)

        // The guard turns the TV further down before it hears of anything. Then the TV is muted for a moment, or somebody uses headphones.
        for (isMuted in listOf(true, false)) {
            val further = playing { bypasses = true }.apply { reports = true }
            further.tellsLateMs = 3_000
            further.restartGuard { further.turnDownWithoutGuard() }
            further.run(2.0)
            assertEquals(9, further.step)
            if (isMuted) further.pressMute() else further.output = "Bluetooth"
            further.run(3.0)
            if (isMuted) further.pressMute() else further.output = "HDMI"
            further.run(3.0)
            further.app = "news"
            further.bypasses = false
            further.run(10.0)
            assertEquals(15, further.step, "muted: $isMuted")
        }

        // A guard turns the TV further down, and dies before anyone has told it. The next one is told.
        val diedAgain = playing { bypasses = true }.apply { reports = true }
        diedAgain.tellsLateMs = 3_000
        diedAgain.restartGuard { diedAgain.turnDownWithoutGuard() }
        diedAgain.run(2.0)
        assertEquals(9, diedAgain.step)
        diedAgain.restartGuard()
        diedAgain.run(10.0)
        diedAgain.app = "news"
        diedAgain.bypasses = false
        diedAgain.run(10.0)
        assertEquals(15, diedAgain.step)

        // The note of the guard is older than what somebody has chosen, and by chance it begins where the new one ends.
        val turnedUp = playing { bypasses = true }
        turnedUp.run(10.0)
        assertEquals(LoweredVolume(15, 12), turnedUp.saved.loweredVolumes["HDMI"])
        turnedUp.bypasses = false
        turnedUp.restartGuard {
            turnedUp.choose(18)
            turnedUp.turnDownWithoutGuard().also { assertEquals(mapOf("HDMI" to LoweredVolume(18, 15, forNobody = true)), it) }
        }
        turnedUp.run(10.0)
        assertEquals(18, turnedUp.step)
    }

    @Test
    fun `headphones that connect in a moment of silence do not get the volume of the TV`() {
        for (late in listOf(false, true)) for (nameLate in listOf(0L, 50, 100, 200)) {
            val tv = playing { happensLate = late }
            tv.output = "Bluetooth"
            tv.run(1.0)
            tv.choose(4)
            tv.run(3.0)
            tv.output = "HDMI"
            tv.run(5.0)
            tv.nameLateMs = nameLate
            tv.killEffect()
            tv.duringSilence = { tv.output = "Bluetooth" }
            tv.run(3.0)
            assertFalse(tv.muted)
            assertEquals(4, tv.step)
            tv.output = "HDMI"
            tv.run(3.0)
            assertEquals(15, tv.step)
        }
    }

    @Test
    fun `headphones that connect and leave in a moment of silence do not leave their volume to the TV`() {
        for ((nameLate, volumeLate) in late) {
            val tv = playing()
            tv.choose(4)
            tv.run(3.0)
            tv.nameLateMs = nameLate
            tv.volumeLateMs = volumeLate
            tv.output = "Bluetooth"
            tv.duringSilence = { tv.output = "HDMI" }
            tv.run(3.0)
            assertEquals("HDMI", tv.output)
            assertEquals(4, tv.step, "names $nameLate ms late, volumes $volumeLate ms late")
        }
    }

    @Test
    fun `headphones that come or go while the TV is turned down do not keep it turned down`() {
        for ((nameLate, volumeLate) in late) for (alsoThere in listOf(false, true)) for (isNew in listOf(false, true)) {
            val tv = playing(GuardMemory(outputs = known + ("Bluetooth" to OutputTraits(heard = true))))
            tv.output = "Bluetooth"
            tv.run(2.0)
            tv.choose(9)
            tv.run(2.0)
            tv.output = "HDMI"
            tv.run(2.0)
            tv.nameLateMs = nameLate
            tv.volumeLateMs = volumeLate
            repeat(4) {
                if (isNew) tv.restartGuard()
                tv.bypasses = true
                tv.run(10.0)
                assertEquals(12, tv.step)
                tv.output = "Bluetooth"
                tv.bypasses = alsoThere
                tv.run(10.0)
                assertEquals(if (alsoThere) 6 else 9, tv.step)
                tv.output = "HDMI"
                tv.bypasses = true
                tv.run(10.0)
                assertEquals(12, tv.step, "names $nameLate ms late, volumes $volumeLate ms late")
                tv.bypasses = false
                tv.run(10.0)
                assertEquals(15, tv.step)
                tv.output = "Bluetooth"
                tv.run(10.0)
                assertEquals(9, tv.step)
                tv.output = "HDMI"
                tv.run(1.0)
            }
        }
    }

    @Test
    fun `headphones that connect just when the volume would come back do not keep the TV turned down`() {
        for ((nameLate, volumeLate) in late) {
            fun tv(connectAtMs: Long?) = playing { bypasses = true }.apply {
                run(10.0)
                assertEquals(12, step)
                bypasses = false
                nameLateMs = nameLate
                volumeLateMs = volumeLate
                run(10.0) { if (nowMs == connectAtMs) duringStep = { output = "Bluetooth" } }
            }
            val tv = tv(connectAtMs = tv(connectAtMs = null).setAtMs)
            assertEquals("Bluetooth", tv.output)
            assertEquals(15, tv.step)
            tv.output = "HDMI"
            tv.run(10.0)
            assertEquals(15, tv.step, "names $nameLate ms late, volumes $volumeLate ms late")
        }
    }

    @Test
    fun `headphones that connect just when a soundbar would be turned down do not keep that from happening later`() {
        for ((nameLate, volumeLate) in late) {
            fun tv(connectAtMs: Long?) = playing { soundbar = Soundbar.HEARS_NOTHING }.apply {
                bypasses = true
                nameLateMs = nameLate
                volumeLateMs = volumeLate
                run(10.0) { if (nowMs == connectAtMs) duringStep = { output = "Bluetooth" } }
            }
            val tv = tv(connectAtMs = tv(connectAtMs = null).setAtMs)
            assertEquals("Bluetooth", tv.output)
            tv.output = "HDMI"
            assertEquals(15, tv.step, "not turned down yet")
            tv.run(10.0)
            assertEquals(12, tv.step, "names $nameLate ms late, volumes $volumeLate ms late")
        }
    }

    @Test
    fun `headphones that connect while the guard tries whether it can change the volume do not make it believe that it cannot`() {
        for (nameLate in listOf(0L, 50, 100, 200, 900)) {
            val tv = FakeTv(chosenStep = 10).apply {
                nameLateMs = nameLate
                output = "Bluetooth"
                soundDb = speechDb
            }
            tv.run(5.0)
            tv.output = "HDMI"
            tv.run(10.0)
            assertTrue(tv.roomDb(speechDb + 20) < tv.roomDb(speechDb) + 6, "names $nameLate ms late")
        }
    }

    @Test
    fun `no check begins while headphones connect`() {
        fun tv(connectAtMs: Long?) = FakeTv().apply {
            output = "Bluetooth"
            run(1.0)
            choose(9)
            run(1.0)
            output = "HDMI"
            nameLateMs = 200
            while (toneDb == null && nowMs < 20_000) run(0.05) { if (nowMs + GuardController.TICK_MS == connectAtMs) output = "Bluetooth" }
        }
        val startsMs = tv(connectAtMs = null).nowMs
        assertTrue(tv(connectAtMs = startsMs).nowMs > startsMs + 200)
    }

    @Test
    fun `headphones say nothing about the volume of the output before them`() {
        for ((nameLate, volumeLate) in late) {
            val tv = playing(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.ELSEWHERE, heard = true), "Bluetooth" to OutputTraits(heard = true))))
            tv.nameLateMs = nameLate
            tv.volumeLateMs = volumeLate
            repeat(2) {
                tv.volumePlace = VolumePlace.ELSEWHERE
                tv.run(5.0)
                tv.output = "Bluetooth"
                tv.volumePlace = VolumePlace.BEFORE_EFFECT
                tv.choose(8)
                tv.run(5.0)
                tv.output = "HDMI"
            }
            assertEquals(VolumePlace.ELSEWHERE, tv.saved.outputs["HDMI"]?.volumePlace, "names $nameLate ms late, volumes $volumeLate ms late")
        }
    }

    @Test
    fun `headphones that connect during a check of the output do not keep the TV turned down`() {
        for ((nameLate, volumeLate) in late) for (atMs in 0L..9_000L step 50) {
            val tv = FakeTv()
            tv.output = "Bluetooth"
            tv.run(1.0)
            tv.choose(9)
            tv.run(1.0)
            tv.output = "HDMI"
            tv.run(4.0)
            tv.nameLateMs = nameLate
            tv.volumeLateMs = volumeLate
            tv.run(atMs / 1000.0)
            tv.output = "Bluetooth"
            tv.run(3.0)
            assertEquals(9, tv.step)
            tv.output = "HDMI"
            tv.run(3.0)
            assertEquals(15, tv.step, "names $nameLate ms late, volumes $volumeLate ms late, after $atMs ms")
        }
    }

    @Test
    fun `levels that suit an app are kept`() {
        val tv = playing()
        tv.soundDb = speechDb + 12
        tv.run(200.0)
        val gain = assertNotNull(tv.saved.gains["film"])
        assertTrue(gain < -5, "$gain dB")
        val next = playing(tv.saved)
        next.run(0.2)
        assertTrue(next.setting!!.inputGainDb < -5, "starts with ${next.setting!!.inputGainDb} dB")
    }

    /** Throws everything at the guard that can happen on a TV. The checks in [FakeTv.run] have to hold all the time. */
    @Test
    fun `whatever happens, the volume never ends up above the choice of the person`() {
        for (seed in 0 until 150) {
            val random = Random(seed)
            val tv = FakeTv(chosenStep = random.nextInt(1, 21))
            val place = VolumePlace.entries.random(random)
            tv.volumePlace = place
            // Headphones can set their volume themselves one time and leave it to Android the next time.
            tv.onMove = { tv.volumePlace = if (it == "Bluetooth") listOf(VolumePlace.BEFORE_EFFECT, VolumePlace.AFTER_EFFECT).random(random) else place }
            if (random.nextBoolean()) tv.dbAnyway = { listOf(-17.0, -8.5, -5.7).getOrElse(it - 1) { 0.0 } }
            tv.meterAfterEffect = random.nextInt(4) == 0
            tv.diesQuietly = random.nextBoolean()
            tv.reports = random.nextBoolean()
            tv.happensLate = random.nextBoolean()
            tv.tellsLateMs = listOf(0L, 50, 250, 700)[seed % 4]
            repeat(25) {
                when (random.nextInt(26)) {
                    0 -> tv.soundDb = null
                    1, 2, 3 -> tv.soundDb = speechDb + random.nextDouble(-15.0, 20.0)
                    4 -> tv.choose(random.nextInt(0, 21))
                    5 -> tv.choose(tv.step + random.nextInt(-2, 3))
                    6 -> tv.killEffect()
                    7 -> tv.killMeter()
                    8 -> tv.app = listOf("film", "clips", "news", null).random(random)
                    9 -> tv.bypasses = !tv.bypasses
                    10 -> {
                        tv.nameLateMs = listOf(0L, 0L, 50L, 100L, 200L).random(random)
                        tv.volumeLateMs = if (tv.nameLateMs == 0L) listOf(0L, 50L, 100L).random(random) else 0
                        tv.output = listOf("HDMI", "Bluetooth").random(random)
                        tv.mixer = random.nextInt(3)
                    }
                    11 -> tv.refusesEffect = random.nextInt(3) == 0
                    12 -> tv.restartGuard()
                    13 -> tv.diesWhileBuilding = true
                    14 -> tv.duringSilence = {
                        tv.volumeLateMs = 0
                        tv.output = listOf("HDMI", "Bluetooth").random(random)
                    }
                    15 -> {
                        tv.volumeLateMs = 0
                        val keys = random.nextInt(4)
                        // A new guard reads all notes before its first look. It only hears later of what happens right then.
                        if (keys > 0) tv.tellsLateMs = 0
                        tv.restartGuard {
                            (1..keys).fold(tv.turnDownWithoutGuard()) { noted, _ ->
                                if (random.nextBoolean() || tv.step <= 1) tv.pressUp() else tv.pressDown()
                                tv.lookWithoutGuard(noted)
                            }
                        }
                    }
                    16 -> tv.reports = !tv.reports
                    17 -> tv.tunnelled = !tv.tunnelled
                    18 -> tv.mixer = random.nextInt(3)
                    19 -> tv.engine.playersChanged(tv.nowMs)
                    20 -> tv.pressMute()
                    21 -> {
                        tv.questionsBefore = random.nextInt(12)
                        tv.duringStep = listOf(
                            { tv.pressMute() },
                            { tv.pressUp() },
                            { tv.pressDown() },
                            { tv.output = listOf("HDMI", "Bluetooth").random(random) },
                        ).random(random)
                    }
                    22 -> tv.duringSilence = { tv.pressUp() }
                    23 -> tv.output = if (tv.output.endsWith(FakeTv.SURROUND)) "HDMI" else "HDMI" + FakeTv.SURROUND
                    24 -> tv.awake = !tv.awake
                    25 -> tv.isInput = !tv.isInput
                }
                tv.run(random.nextDouble(0.05, 8.0))
                // Nobody presses two keys within 50 ms, and the guard would never see the first one.
                if (tv.pressedAtMs == tv.nowMs) tv.run(0.05)
            }
            tv.refusesEffect = false
            tv.diesWhileBuilding = false
            tv.duringSilence = {}
            tv.duringStep = {}
            tv.bypasses = false
            tv.isInput = false
            tv.tunnelled = false
            tv.awake = true
            tv.app = "calm"
            tv.soundDb = speechDb
            for (output in listOf("Bluetooth", "HDMI")) {
                tv.output = output
                tv.run(0.5)
                tv.choose(maxOf(3, tv.chosen))
                // A meter that has died several times in a row comes back after a minute.
                while (!tv.status.meterWorks) tv.run(1.0)
                tv.run(30.0)
                // When the guard has just found out that it was wrong about this output, it goes to the step that sounds the same.
                tv.choose(maxOf(3, tv.chosen))
                tv.run(45.0)
                assertEquals(Coverage.PROTECTED, tv.status.coverage, "seed $seed")
                assertEquals(tv.chosen, tv.step, "seed $seed")
                assertFalse(tv.muted, "seed $seed")
            }
            val limit = GuardController.SPEECH_LUFS + SoundProfile.of(Settings().protection.strength).limiterDb
            assertTrue(tv.ceilingDb() <= limit + tv.dbOfStep(tv.step) + 0.01, "seed $seed: ${tv.ceilingDb()} dB")
            // Without a guard that holds something down, the volume has to do that, if the TV lets it. The guard may not have
            // found out yet that this output sets its volume itself, and that Android helps it at the lowest steps.
            val volumeDb = if (tv.saved.outputs["HDMI"]?.volumePlace == place) tv::volumeDb else tv.dbOfStep
            val wantedDb = volumeDb(tv.chosen) + (tv.saved.held["HDMI"]?.at(tv.chosen, volumeDb) ?: 0.0)
            tv.engine.stop()
            val lowest = (1..tv.chosen).first { it == tv.chosen || volumeDb(it) >= wantedDb - 0.01 }
            assertEquals(if (place == VolumePlace.ELSEWHERE) tv.chosen else lowest, tv.step, "seed $seed: $wantedDb dB")
            assertFalse(tv.somethingLeft, "seed $seed")
        }
    }
}
