package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.Settings
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuardEngineTest {
    /** Speech at its usual level, as the meter shows it. */
    private val speechDb = GuardController.SPEECH_LUFS - 2.5
    private val known = mapOf("HDMI" to OutputTraits(heard = true))

    private fun playing(memory: GuardMemory = GuardMemory(outputs = known), change: FakeTv.() -> Unit = {}) = FakeTv(memory).apply {
        soundDb = speechDb
        change()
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
    fun `whoever turns the volume back up is left alone in that app`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertTrue(tv.step < tv.chosen)
        tv.choose(16)
        tv.run(10.0)
        assertEquals(16, tv.step)
        assertEquals(setOf("film"), tv.saved.leaveVolumeAlone)
        assertTrue(tv.saved.loweredVolumes.isEmpty())

        val later = playing(tv.saved) { bypasses = true }
        later.run(10.0)
        assertEquals(later.chosen, later.step)

        // Until the person asks for a fresh start.
        later.engine.forgetApp("film")
        later.run(10.0)
        assertTrue(later.step < later.chosen)
        assertTrue(later.saved.leaveVolumeAlone.isEmpty())
    }

    @Test
    fun `turning it further down is no complaint`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        tv.choose(tv.step - 1)
        tv.run(10.0)
        assertEquals(tv.chosen, tv.step)
        assertTrue(tv.saved.leaveVolumeAlone.isEmpty())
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
        assertEquals(GuardController.SPEECH_LUFS + SoundProfile.of(tv.status.strength).limiterDb, tv.setting!!.limiterThresholdDb, 0.01)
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
            tv.run(10.0) { tv.toneDb?.let { tone -> loudest = maxOf(loudest, tone + if (place == VolumePlace.ELSEWHERE) 0.0 else tv.dbOfStep(tv.step)) } }
            assertEquals(OutputTraits(place, after, heard = true), tv.saved.outputs["HDMI"], "$place, meter after effect: $after")
            assertTrue(loudest <= OutputCheck.TONE_DB + 0.01, "the tone reaches $loudest dB")
            assertNull(tv.toneDb)
            assertEquals(tv.chosen, tv.step)
        }
    }

    @Test
    fun `a test tone that is not heard leads to a fresh effect and another try`() {
        val tv = FakeTv()
        tv.run(1.0)
        tv.mixer = 1
        tv.run(30.0)
        assertTrue(tv.effectInPlace)
        assertEquals(OutputTraits(heard = true), tv.saved.outputs["HDMI"])
    }

    @Test
    fun `an output on which the test tone is never heard is tried three times`() {
        val tv = FakeTv()
        var tones = 0
        var before: Double? = null
        tv.run(60.0) {
            if (tv.toneDb != null && before == null) {
                tones++
                tv.mixer++
            }
            before = tv.toneDb
        }
        assertEquals(3, tones)
        assertEquals(OutputTraits(heard = false), tv.saved.outputs["HDMI"])
        assertEquals(tv.chosen, tv.step)
    }

    @Test
    fun `an output that gave no answer is asked again after a restart`() {
        val tv = FakeTv(GuardMemory(outputs = mapOf("HDMI" to OutputTraits(VolumePlace.ELSEWHERE)))).apply { volumePlace = VolumePlace.AFTER_EFFECT }
        tv.run(15.0)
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
        tv.run(15.0)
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
    fun `the output check makes way for a film and for the remote`() {
        for (disturb in listOf<FakeTv.() -> Unit>({ soundDb = speechDb }, { choose(12) }, { choose(17) })) for (after in listOf(6.0, 7.0, 10.5)) {
            val tv = FakeTv()
            tv.run(after)
            assertNotNull(tv.toneDb)
            tv.disturb()
            tv.run(0.1)
            assertNull(tv.toneDb)
            assertEquals(tv.chosen, tv.step)
            assertTrue(tv.saved.outputs.isEmpty())
        }
    }

    @Test
    fun `an output that goes away during the check gets its volume back later`() {
        val tv = FakeTv()
        tv.run(10.0)
        assertTrue(tv.step < tv.chosen)
        tv.output = "Bluetooth"
        tv.run(1.0)
        assertEquals(15, tv.step)
        tv.output = "HDMI"
        tv.run(3.0)
        assertEquals(15, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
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
        val tv = playing(GuardMemory(outputs = known, loweredVolumes = mapOf("HDMI" to LoweredVolume(15, 12)))) { leaveTurnedDown(12) }
        tv.run(5.0)
        assertEquals(15, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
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
                assertEquals(mapOf("HDMI" to LoweredVolume(15, 12)), it)
                assertEquals(12, tv.step)
                assertEquals(it, tv.turnDownWithoutGuard(it), "once is enough")
            }
        }
        tv.run(5.0)
        assertEquals(15, tv.step)
        assertTrue(tv.saved.loweredVolumes.isEmpty())
    }

    @Test
    fun `the TV does not stay silent when the guard dies in a moment of silence and does not come back`() {
        val tv = playing()
        tv.run(5.0)
        tv.killEffect()
        tv.duringSilence = {
            assertEquals(mapOf("HDMI" to LoweredVolume(15, 12)), tv.turnDownWithoutGuard())
            assertFalse(tv.muted)
            assertEquals(12, tv.step)
        }
        tv.run(1.2)
        assertEquals(1, tv.timesMuted)
    }

    @Test
    fun `a TV that is turned down already is not turned down twice`() {
        val tv = playing { bypasses = true }
        tv.run(10.0)
        assertEquals(12, tv.step)
        tv.restartGuard { tv.turnDownWithoutGuard().also { assertTrue(it.isEmpty()) } }
        assertEquals(12, tv.step)
        tv.bypasses = false
        tv.run(10.0)
        assertEquals(15, tv.step)
    }

    @Test
    fun `headphones that connect in a moment of silence do not get the volume of the TV`() {
        val tv = playing()
        tv.output = "Bluetooth"
        tv.run(1.0)
        tv.choose(4)
        tv.run(3.0)
        tv.output = "HDMI"
        tv.run(5.0)
        tv.killEffect()
        tv.duringSilence = { tv.output = "Bluetooth" }
        tv.run(3.0)
        assertFalse(tv.muted)
        assertEquals(4, tv.step)
        tv.output = "HDMI"
        tv.run(3.0)
        assertEquals(15, tv.step)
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
            tv.volumePlace = VolumePlace.entries.random(random)
            tv.meterAfterEffect = random.nextInt(4) == 0
            tv.diesQuietly = random.nextBoolean()
            tv.reports = random.nextBoolean()
            repeat(25) {
                when (random.nextInt(20)) {
                    0 -> tv.soundDb = null
                    1, 2, 3 -> tv.soundDb = speechDb + random.nextDouble(-15.0, 20.0)
                    4 -> tv.choose(random.nextInt(0, 21))
                    5 -> tv.choose(tv.step + random.nextInt(-2, 3))
                    6 -> tv.killEffect()
                    7 -> tv.killMeter()
                    8 -> tv.app = listOf("film", "clips", "news", null).random(random)
                    9 -> tv.bypasses = !tv.bypasses
                    10 -> {
                        tv.output = listOf("HDMI", "Bluetooth").random(random)
                        tv.mixer = random.nextInt(3)
                    }
                    11 -> tv.refusesEffect = random.nextInt(3) == 0
                    12 -> tv.restartGuard()
                    13 -> tv.diesWhileBuilding = true
                    14 -> tv.duringSilence = { tv.output = listOf("HDMI", "Bluetooth").random(random) }
                    15 -> tv.restartGuard { tv.turnDownWithoutGuard() }
                    16 -> tv.reports = !tv.reports
                    17 -> tv.tunnelled = !tv.tunnelled
                    18 -> tv.mixer = random.nextInt(3)
                    19 -> tv.engine.playersChanged(tv.nowMs)
                }
                tv.run(random.nextDouble(0.05, 8.0))
            }
            tv.refusesEffect = false
            tv.diesWhileBuilding = false
            tv.duringSilence = {}
            tv.bypasses = false
            tv.tunnelled = false
            tv.app = "calm"
            tv.soundDb = speechDb
            for (output in listOf("Bluetooth", "HDMI")) {
                tv.output = output
                tv.run(0.5)
                tv.choose(maxOf(3, tv.chosen))
                tv.run(75.0)
                assertEquals(Coverage.PROTECTED, tv.status.coverage, "seed $seed")
                assertEquals(tv.chosen, tv.step, "seed $seed")
                assertFalse(tv.muted, "seed $seed")
            }
            val limit = GuardController.SPEECH_LUFS + SoundProfile.of(Settings().protection.strength).limiterDb
            assertTrue(tv.ceilingDb() <= limit + tv.dbOfStep(tv.step) + 0.01, "seed $seed: ${tv.ceilingDb()} dB")
            tv.engine.stop()
            assertEquals(tv.chosen, tv.step, "seed $seed")
            assertFalse(tv.somethingLeft, "seed $seed")
        }
    }
}
