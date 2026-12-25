package com.danielpetty.accessibilitv.core.guard

import com.danielpetty.accessibilitv.core.settings.ActiveProtection
import com.danielpetty.accessibilitv.core.settings.Strength
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GuardControllerTest {
    private val speechDb = GuardController.SPEECH_LUFS - 2.5

    private fun GuardController.run(seconds: Double, fromMs: Long = 0, moment: (Long) -> Moment): EffectSetting {
        var last: EffectSetting? = null
        var now = fromMs
        while (now < fromMs + seconds * 1000) {
            last = tick(moment(now))
            now += GuardController.TICK_MS
        }
        return last!!
    }

    @Test
    fun `more protection takes effect at once and less only gradually`() {
        val controller = GuardController()
        val before = controller.run(1.0) { Moment(it, protection(Strength.GENTLE), rmsDb = speechDb) }
        val firmer = controller.tick(Moment(1_000, protection(Strength.STRONG), rmsDb = speechDb))
        val difference = SoundProfile.of(Strength.GENTLE).limiterDb - SoundProfile.of(Strength.STRONG).limiterDb
        assertEquals(before.limiterThresholdDb - difference, firmer.limiterThresholdDb, 1e-9)
        val soon = controller.tick(Moment(1_050, protection(Strength.GENTLE), rmsDb = speechDb))
        assertEquals(firmer.limiterThresholdDb + 0.3, soon.limiterThresholdDb, 1e-9)
        val later = controller.run(2.0, fromMs = 1_100) { Moment(it, protection(Strength.GENTLE), rmsDb = speechDb) }
        assertEquals(before.limiterThresholdDb, later.limiterThresholdDb, 1e-9)
    }

    @Test
    fun `switching off leaves the effect in place without doing anything`() {
        val off = GuardController().run(1.0) { Moment(it, protection(enabled = false, softenDb = 9.0), rmsDb = -5.0) }
        assertTrue(off.bands.all { it.thresholdDb == GuardController.OPEN_THRESHOLD_DB } && off.limiterThresholdDb == GuardController.OPEN_THRESHOLD_DB)
        assertEquals(0.0, off.inputGainDb)
        assertEquals(0.0, off.trimDb)
    }

    @Test
    fun `thresholds follow the volume at once`() {
        val controller = GuardController()
        val loud = controller.run(1.0) { Moment(it, protection(), rmsDb = speechDb) }
        val quiet = controller.tick(Moment(1_000, protection(), rmsDb = speechDb - 20, volumeDb = -20.0))
        assertEquals(loud.limiterThresholdDb - 20, quiet.limiterThresholdDb, 1e-9)
        assertEquals(loud.bands.map { it.thresholdDb - 20 }, quiet.bands.map { it.thresholdDb })
        val loudAgain = controller.tick(Moment(1_050, protection(), rmsDb = speechDb, volumeDb = 0.0))
        assertEquals(loud.limiterThresholdDb, loudAgain.limiterThresholdDb, 1e-9)
    }

    @Test
    fun `a change of volume is not mistaken for a loud programme`() {
        val controller = GuardController()
        val setting = controller.run(20.0) {
            val volume = if (it < 10_000) -30.0 else 0.0
            Moment(it, protection(), rmsDb = speechDb + volume, volumeDb = volume)
        }
        assertEquals(0.0, setting.inputGainDb, 0.1)
    }

    @Test
    fun `sound that was quieter than it seemed is put right, also when that turns out in a loud scene`() {
        for (loudSceneS in listOf(0.0, 10.0)) {
            val controller = GuardController()
            // Android does not turn the sound down here, but the guard thinks so.
            fun wrongly(seconds: Double, fromMs: Long, rmsDb: Double) = controller.run(seconds, fromMs) { Moment(it, protection(), rmsDb = rmsDb, volumeDb = -16.0) }
            assertTrue(wrongly(600.0, 0, speechDb).inputGainDb < -12)
            if (loudSceneS > 0) assertTrue(wrongly(loudSceneS, 600_000, speechDb + 8).inputGainDb < -16)
            controller.correctLoudness(16.0)
            val right = controller.run(5.0, fromMs = 610_000) { Moment(it, protection(), rmsDb = speechDb) }
            assertEquals(0.0, right.inputGainDb, 0.5, "after a loud scene of $loudSceneS s")
        }
    }

    @Test
    fun `sound that was louder than it seemed is no longer raised`() {
        val controller = GuardController()
        val lifting = protection().copy(liftDb = 6.0)
        assertTrue(controller.run(30.0) { Moment(it, lifting, rmsDb = speechDb - 16, speech = true) }.inputGainDb > 5)
        controller.correctLoudness(-16.0)
        assertEquals(0.0, controller.tick(Moment(30_000, lifting, rmsDb = speechDb - 16, volumeDb = -16.0, speech = true)).inputGainDb, 1e-9)
    }

    @Test
    fun `new sound starts quieter and comes up once it has been heard`() {
        val controller = GuardController()
        controller.run(1.0) { Moment(it, protection(), rmsDb = speechDb) }
        controller.newSound(1_000)
        assertEquals(-6.0, controller.run(1.0, fromMs = 1_000) { Moment(it, protection(), rmsDb = speechDb) }.trimDb, 1e-9)
        assertEquals(0.0, controller.run(2.0, fromMs = 2_000) { Moment(it, protection(), rmsDb = speechDb) }.trimDb, 1e-9)
    }

    @Test
    fun `a learned sound is turned down on top of what is asked for, up to a limit`() {
        fun trim(soften: Double, learned: Double) =
            GuardController().run(3.0) { Moment(it, protection(softenDb = soften), rmsDb = speechDb, learnedDuckDb = learned) }.trimDb
        assertEquals(-12.0, trim(4.0, 8.0), 1e-9)
        assertEquals(-30.0, trim(20.0, 100.0), 1e-9)
        assertEquals(-4.0, trim(4.0, Double.NaN), 1e-9)
        assertEquals(-4.0, trim(4.0, -20.0), 1e-9)
    }

    @Test
    fun `each app comes back at the gain that suited it`() {
        val known = mutableMapOf<String, Double>()
        val loud = GuardController(known).run(60.0) { Moment(it, protection(), app = "loud", rmsDb = speechDb + 12) }
        assertEquals(-12.0, loud.inputGainDb, 2.1)
        assertTrue(known.getValue("loud") < -1, "the loud app earned ${known["loud"]}")
        val controller = GuardController(known.toMutableMap())
        controller.tick(Moment(0, protection(), app = "loud"))
        assertTrue(controller.run(1.0, fromMs = 50) { Moment(it, protection(), app = "loud") }.inputGainDb < -1)
    }

    @Test
    fun `an advertisement does not change what the programme earned`() {
        val known = mutableMapOf<String, Double>()
        val controller = GuardController(known)
        controller.run(5.0) { Moment(it, protection(), app = "app", rmsDb = speechDb) }
        controller.run(60.0, fromMs = 5_000) { Moment(it, protection(), app = "app", isAd = true, rmsDb = speechDb + 12) }
        assertEquals(0.0, known.getValue("app"), 1e-9)
    }

    @Test
    fun `without a reading the gain stays where it is`() {
        val controller = GuardController()
        val before = controller.run(20.0) { Moment(it, protection(), rmsDb = speechDb + 12) }
        val after = controller.run(60.0, fromMs = 20_000) { Moment(it, protection()) }
        assertEquals(before.inputGainDb, after.inputGainDb, 1e-9)
    }

    @Test
    fun `a meter that fails during a loud sound does not leave everything turned down`() {
        val controller = GuardController()
        controller.run(5.0) { Moment(it, protection(), rmsDb = speechDb) }
        val during = controller.run(1.0, fromMs = 5_000) { Moment(it, protection(), rmsDb = speechDb + 20) }
        assertTrue(during.trimDb < -1, "the loud sound is turned down by ${-during.trimDb} dB")
        assertEquals(0.0, controller.run(3.0, fromMs = 6_000) { Moment(it, protection(), rmsDb = null) }.trimDb, 1e-9)
    }

    @Test
    fun `whatever comes in, the effect only ever gets finite and limited values`() {
        val odd = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -200.0, -30.0, 0.0, 40.0)
        val random = Random(4)
        val controller = GuardController()
        var now = 0L
        repeat(20_000) {
            now += random.nextLong(-100, 500)
            val protection = ActiveProtection(random.nextBoolean(), Strength.entries.random(random), random.nextDouble(0.0, 12.0), random.nextDouble(0.0, 30.0), random.nextDouble(0.0, 8.0), random.nextInt(9) == 0)
            if (random.nextInt(50) == 0) controller.newSound(now)
            val setting = controller.tick(Moment(now, protection, listOf("a", "b", null).random(random), random.nextBoolean(), odd.random(random), random.nextBoolean(), listOf(1, 2, 6).random(random), odd.random(random), random.nextBoolean(), odd.random(random)))
            assertTrue(setting.trimDb in GuardController.MUTE_DB..0.0, "trim ${setting.trimDb}")
            assertTrue(setting.inputGainDb in Leveller.LOWEST_GAIN_DB..8.0, "gain ${setting.inputGainDb}")
            assertTrue(setting.limiterThresholdDb in -120.0..GuardController.OPEN_THRESHOLD_DB, "limiter ${setting.limiterThresholdDb}")
            assertTrue(setting.bands.all { it.thresholdDb in -120.0..GuardController.OPEN_THRESHOLD_DB })
        }
    }
}
