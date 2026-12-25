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
        for (loudSceneS in listOf(0.0, 10.0)) for (isChosen in listOf(false, true)) {
            val controller = GuardController()
            // Android does not turn the sound down here, but the guard thinks so.
            fun wrongly(seconds: Double, fromMs: Long, rmsDb: Double) = controller.run(seconds, fromMs) { Moment(it, protection(), rmsDb = rmsDb, volumeDb = -16.0) }
            assertTrue(wrongly(600.0, 0, speechDb).inputGainDb < -12)
            if (loudSceneS > 0) assertTrue(wrongly(loudSceneS, 600_000, speechDb + 8).inputGainDb < -16)
            if (isChosen) {
                wrongly(4.0, 610_000, speechDb - 8)
                controller.volumeChosen(2.0, 2.0, isPlaying = true)
            }
            controller.correctLoudness(16.0)
            val right = controller.run(5.0, fromMs = 614_000) { Moment(it, protection(), rmsDb = speechDb) }
            assertEquals(0.0, right.inputGainDb, 0.5, "after a loud scene of $loudSceneS s, set by ear: $isChosen")
            val softly = controller.run(60.0, fromMs = 619_000) { Moment(it, protection(), rmsDb = speechDb - 8) }
            assertEquals(0.0, softly.inputGainDb, 0.5, "and so it stays, set by ear: $isChosen")
        }
    }

    @Test
    fun `a loud app keeps its gain on a new output, also when another app was on first`() {
        val controller = GuardController(mutableMapOf("loud" to -13.0))
        // Android does not turn the sound down here, but the guard thinks so.
        fun wrongly(app: String, seconds: Double, fromMs: Long, rmsDb: Double) =
            controller.run(seconds, fromMs) { Moment(it, protection(), app, rmsDb = rmsDb, volumeDb = -16.0, output = "headphones", isVolumeCertain = false) }
        wrongly("home", 5.0, 0, speechDb)
        wrongly("loud", 1.0, 5_000, speechDb + 13)
        controller.correctLoudness(16.0)
        val gains = (0 until 200).map { controller.tick(Moment(6_000 + it * 50L, protection(), "loud", rmsDb = speechDb + 13, output = "headphones")).inputGainDb }
        assertTrue(gains.max() < -11, "${gains.max()}")
    }

    /** Otherwise the gain would come back within seconds when somebody turns the TV up to make up for it. */
    @Test
    fun `while it is only a guess how loud everything is, nothing is levelled, but limits and loud events still count`() {
        val controller = GuardController()
        fun guessing(seconds: Double, fromMs: Long, rmsDb: Double) =
            controller.run(seconds, fromMs) { Moment(it, protection(), rmsDb = rmsDb, volumeDb = -16.0, isVolumeCertain = false) }
        val normal = guessing(10.0, 0, speechDb - 16)
        assertEquals(0.0, normal.trimDb, 1e-9)
        val loud = guessing(600.0, 10_000, speechDb)
        assertEquals(0.0, loud.inputGainDb, 1e-9)
        assertTrue(loud.trimDb < -2)
        assertEquals(normal.limiterThresholdDb, loud.limiterThresholdDb, 1e-9)
        assertEquals(GuardController().tick(Moment(0, protection(), rmsDb = speechDb)).limiterThresholdDb - 16, loud.limiterThresholdDb, 1e-9)
    }

    @Test
    fun `a tone that has to get through only lifts the limits that are in its way`() {
        val setting = GuardController().run(1.0) { Moment(it, protection(), rmsDb = speechDb - 30, volumeDb = -30.0) }
        val faint = setting.lettingThrough(-80.0, trimDb = -12.0)
        assertEquals(setting.copy(inputGainDb = 0.0, trimDb = -12.0), faint)
        val louder = setting.lettingThrough(-40.0, trimDb = 0.0)
        assertTrue(louder.limiterThresholdDb >= -30 && louder.bands.all { it.thresholdDb >= -30 })
        assertTrue(louder.limiterThresholdDb <= maxOf(setting.limiterThresholdDb, -30.0))
        assertEquals(setting.bands.map { it.copy(thresholdDb = 0.0) }, louder.bands.map { it.copy(thresholdDb = 0.0) })
    }

    /** After a loud programme, the gain only comes back slowly. Whoever sets the volume in the meantime does not want both. */
    @Test
    fun `a programme that somebody has set by ear does not become louder by itself`() {
        val choices = listOf("nothing", "in the menu", "in the loud programme", "up", "down", "up and down again", "up, and down for something loud", "up, but in another app", "up before another app", "before another app can be heard")
        for (speech in listOf(false, true)) for (chosen in choices) {
            val sofa = Sofa(speech = speech)
            sofa.hear(400.0, speechDb + 12)
            // Sometimes Android does not know how much that is.
            if (chosen == "in the loud programme") for (byDb in listOf(8.0, Double.NaN, Double.POSITIVE_INFINITY, -4.0)) sofa.press(byDb)
            val before = sofa.hear(3.0, speechDb)
            when (chosen) {
                "in the menu" -> sofa.press(8.0, isPlaying = false)
                "up" -> repeat(4) { sofa.press(2.0) }
                "down" -> sofa.press(-4.0)
                "up and down again" -> {
                    sofa.press(8.0)
                    sofa.hear(60.0, speechDb)
                    sofa.press(-4.0)
                }
                "up, and down for something loud" -> {
                    sofa.press(8.0)
                    sofa.hear(60.0, speechDb + 12)
                    sofa.press(-4.0)
                }
                "up before another app", "before another app can be heard" -> {
                    // That one was too loud as well another time.
                    sofa.hear(400.0, speechDb + 12, app = "news")
                    sofa.hear(20.0, speechDb)
                    if (chosen == "before another app can be heard") sofa.hear(1.0, -100.0, app = "news")
                    sofa.press(8.0)
                }
                "up, but in another app" -> {
                    sofa.hear(20.0, speechDb, app = "news")
                    sofa.press(8.0)
                }
            }
            val after = sofa.hear(300.0, speechDb, app = if ("before another app" in chosen) "news" else "TV")
            val name = "$chosen, somebody speaks: $speech, $before dB at first"
            assertTrue(before < -5, name)
            when (chosen) {
                "up" -> assertEquals(before + 8, after, 1.0, name)
                "down" -> assertEquals(before - 4, after, 1.0, name)
                "up and down again", "up, and down for something loud" -> assertEquals(before + 4, after, 1.0, name)
                // The gain comes back, to the volume that they have now.
                "in the loud programme" -> assertEquals(4.0, after, 2.1, name)
                "in the menu", "up, but in another app", "before another app can be heard" -> assertEquals(8.0, after, 2.1, name)
                // What they have made up for was the other app's. But when somebody speaks, its gain was back before that.
                "up before another app" -> assertEquals(if (speech) 8.0 else 0.0, after, 2.1, name)
                "nothing" -> assertEquals(0.0, after, 2.1, name)
            }
        }
    }

    @Test
    fun `whoever turns the TV up for a quieter video hears the next loud one and a sudden sound no louder than before`() {
        for (apps in listOf("clips" to "clips", "clips" to "news")) for (meterAfterEffect in listOf(false, true)) {
            val sofa = Sofa(meterAfterEffect)
            val loud = sofa.hear(400.0, speechDb + 12, apps.first)
            val voices = sofa.hear(3.0, speechDb, apps.first)
            val scream = sofa.now(speechDb + 22)
            repeat(4) { sofa.press(2.0) }
            assertEquals(voices + 8, sofa.now(speechDb), 1.0, "the voices come up")
            assertTrue(sofa.now(speechDb + 22) < scream + 1, "a scream right after that: ${sofa.now(speechDb + 22)} dB, and $scream before")
            assertEquals(voices + 8, sofa.hear(60.0, speechDb, apps.first), 1.0)
            for (app in listOf(apps.second, "home", apps.second)) {
                assertEquals(loud, sofa.hear(400.0, speechDb + 12, app), 1.0, "$apps, meter behind the effect: $meterAfterEffect")
                assertTrue(sofa.now(speechDb + 22) < loud + 6)
            }
            assertEquals(voices + 8, sofa.hear(3.0, speechDb, apps.first), 1.0, "and the quieter one is as they have set it")
        }
    }

    /** Right after something loud, the gain is lower than the one that the app has earned, and quiet voices do not bring it back at once. */
    @Test
    fun `quiet voices after something loud do not become louder by themselves either, once somebody has set them by ear`() {
        for (loudS in listOf(20.0, 100.0, 600.0)) for (isAgain in listOf(false, true)) for (voicesDb in listOf(-5.0, -8.0, -12.0)) {
            val sofa = Sofa()
            fun setByEar(db: Double) {
                sofa.hear(4.0, db)
                while (sofa.now(db) < -1) {
                    sofa.press(2.0)
                    sofa.hear(0.3, db)
                }
            }
            if (isAgain) {
                sofa.hear(600.0, speechDb + 12)
                setByEar(speechDb)
                sofa.hear(60.0, speechDb)
            }
            val loud = sofa.hear(loudS, speechDb + 12)
            setByEar(speechDb + voicesDb)
            val name = "voices at $voicesDb dB after $loudS loud seconds, not for the first time: $isAgain"
            val chosen = sofa.now(speechDb + voicesDb)
            val later = List(30) { sofa.hear(10.0, speechDb + voicesDb) }
            assertTrue(later.max() < chosen + 1.5, "$name: up to ${later.max()} dB instead of $chosen")
            assertTrue(sofa.hear(20.0, speechDb + 12) < loud - voicesDb + 1.5, "$name: something loud after that at ${sofa.now(speechDb + 12)} instead of $loud dB")
        }
    }

    @Test
    fun `whatever is held, turning the TV down makes everything quieter by as much`() {
        val sofa = Sofa()
        sofa.hear(400.0, speechDb + 12)
        val voices = sofa.hear(3.0, speechDb)
        for ((n, byDb) in listOf(6.0, -2.0, 4.0, -8.0, -4.0, 6.0).withIndex()) {
            val before = sofa.now(speechDb)
            sofa.press(byDb)
            assertEquals(before + byDb, sofa.now(speechDb), 1.0, "press ${n + 1}")
            assertEquals(before + byDb, sofa.hear(20.0, speechDb), 1.0, "after press ${n + 1}")
        }
        assertEquals(voices + 2, sofa.now(speechDb), 1.0)
    }

    /** Only a gain that was turned down for something loud is worth making up for. Once that is done, voices can be lifted as before. */
    @Test
    fun `a key in a quiet moment does not keep quiet voices from being lifted`() {
        for (loudDb in listOf(0, 12)) {
            val sofa = Sofa(speech = true, liftDb = 6.0)
            sofa.hear(400.0, speechDb + loudDb)
            val before = sofa.hear(4.0, speechDb - 8)
            sofa.press(loudDb + 2.0)
            assertEquals(before + loudDb + 2 + 6, sofa.hear(60.0, speechDb - 8), 1.0, "after sound at $loudDb dB")
        }
    }

    /** What is held belongs to the volume, so there is still enough to judge by. */
    @Test
    fun `however much is held, a meter behind the effect goes on listening`() {
        val controller = GuardController()
        controller.hold(-24.0)
        controller.run(5.0) { Moment(it, protection(softenDb = 10.0), rmsDb = speechDb - 34, meterAfterEffect = true) }
        assertEquals(0.0, controller.momentDb!!, 1.0)
    }

    @Test
    fun `a volume that somebody has set while the protection was off says nothing about the gain from before`() {
        val sofa = Sofa()
        sofa.hear(400.0, speechDb + 12)
        assertTrue(sofa.hear(3.0, speechDb) < -8)
        sofa.isOn = false
        assertEquals(0.0, sofa.hear(3.0, speechDb), 1.0)
        sofa.press(-2.0)
        sofa.hear(3.0, speechDb)
        sofa.isOn = true
        assertEquals(-2.0, sofa.hear(300.0, speechDb), 2.1)
    }

    /**
     * Somebody with a remote control. All that they hear is in dB, relative to normal speech at the volume from the start. The
     * limits take a little more off voices that are louder, and so these numbers are only right to within a decibel.
     */
    private inner class Sofa(private val meterAfterEffect: Boolean = false, private val speech: Boolean = false, private val liftDb: Double = 0.0) {
        private val controller = GuardController()
        private var nowMs = 0L
        private var volumeDb = -30.0
        private val normalDb = GuardController().tick(Moment(0, protection(), rmsDb = speechDb + volumeDb, volumeDb = volumeDb)).levelBehindLimiter(speechDb + volumeDb)
        private lateinit var setting: EffectSetting
        private var shown = speechDb
        private var app = "TV"
        var isOn = true

        fun press(byDb: Double, isPlaying: Boolean = true) {
            if (byDb.isFinite()) volumeDb += byDb
            controller.volumeChosen(byDb, maxOf(0.0, byDb), isPlaying)
            step(shown)
        }

        private fun step(rmsDb: Double) {
            shown = rmsDb
            val arrives = rmsDb + volumeDb
            val atMeter = if (meterAfterEffect && nowMs > 0) setting.levelBehindLimiter(arrives) + setting.trimDb else arrives
            val protection = protection(liftDb = liftDb).copy(enabled = isOn)
            setting = controller.tick(Moment(nowMs, protection, app, rmsDb = atMeter, volumeDb = volumeDb, speech = speech, meterAfterEffect = meterAfterEffect))
            nowMs += GuardController.TICK_MS
        }

        fun hear(seconds: Double, rmsDb: Double, app: String = "TV"): Double {
            this.app = app
            repeat((seconds * 1000 / GuardController.TICK_MS).toInt()) { step(rmsDb) }
            return now(rmsDb)
        }

        fun now(rmsDb: Double) = setting.levelBehindLimiter(rmsDb + volumeDb) + setting.trimDb - normalDb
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
    fun `before a sound that is known, the TV is turned down by what the limiter would leave of it`() {
        fun trim(expectedDb: Double?, soften: Double = 0.0, strength: Strength = Strength.STANDARD) =
            GuardController().run(3.0) { Moment(it, protection(strength, softenDb = soften), rmsDb = speechDb, expectedDb = expectedDb) }.trimDb
        assertEquals(-4.8, trim(18.0), 0.3)
        assertEquals(-4.8, trim(18.0, strength = Strength.GENTLE), 0.8, "a gentle limiter leaves 3 dB more, and so it should be")
        assertEquals(trim(18.0) - 8, trim(18.0, soften = 8.0), 1e-9)
        for (nothing in listOf(null, 0.0, -20.0, Double.NEGATIVE_INFINITY, Double.NaN)) assertEquals(0.0, trim(nothing), 1e-9)
        assertTrue(trim(Double.POSITIVE_INFINITY) in -15.0..0.0)
    }

    @Test
    fun `before a sound that is known, the TV is turned down fast, and it comes back gently`() {
        val controller = GuardController()
        fun trimAfter(ms: Long, expectedDb: Double?) = controller.tick(Moment(ms, protection(), rmsDb = speechDb, expectedDb = expectedDb)).trimDb
        for (ms in 0L..1_000L step 50) trimAfter(ms, null)
        for (ms in 1_050L..1_150L step 50) trimAfter(ms, 18.0)
        assertTrue(trimAfter(1_200, 18.0) < -4.5, "ready within 150 ms")
        assertTrue(trimAfter(1_250, null) < -4, "no jump back")
        for (ms in 1_300L..2_200L step 50) trimAfter(ms, null)
        assertEquals(0.0, trimAfter(2_250, null), 1e-9)
    }

    @Test
    fun `a new sound that is known is not turned down twice`() {
        val controller = GuardController()
        controller.newSound(0)
        assertEquals(-6.0, controller.run(1.0) { Moment(it, protection(), rmsDb = speechDb, expectedDb = 18.0) }.trimDb, 1e-9)
    }

    /** Two guards get the same random situations, and only one of them believes to know what is about to come. */
    @Test
    fun `whatever a guard expects, it is never louder than one that expects nothing`() {
        var quieter = 0
        for (seed in 0 until 150) {
            val random = Random(seed)
            val knowing = GuardController()
            val other = GuardController()
            var now = 0L
            var protection = protection()
            var expectedDb: Double? = null
            var rmsDb = speechDb
            var volumeDb = 0.0
            repeat(1_500) {
                now += random.nextLong(20, 120)
                if (random.nextInt(60) == 0) {
                    protection = protection(
                        Strength.entries.random(random),
                        extraCareDb = random.nextDouble(0.0, 12.0),
                        softenDb = random.nextDouble(0.0, 30.0),
                        liftDb = random.nextDouble(0.0, 8.0),
                        enabled = random.nextInt(9) > 0,
                        mute = random.nextInt(9) == 0,
                    )
                }
                if (random.nextInt(20) == 0) {
                    expectedDb = listOf(null, null, random.nextDouble(-40.0, 60.0), Double.NaN, Double.POSITIVE_INFINITY, -100.0).random(random)
                }
                if (random.nextInt(30) == 0) rmsDb = speechDb + random.nextDouble(-30.0, 25.0)
                if (random.nextInt(200) == 0) volumeDb = random.nextDouble(-40.0, 0.0)
                val moment = Moment(
                    now,
                    protection,
                    app = listOf("a", "b").random(random),
                    isAd = random.nextInt(5) == 0,
                    rmsDb = (rmsDb + volumeDb).takeIf { random.nextInt(20) > 0 },
                    channels = listOf(1, 2, 6).random(random),
                    volumeDb = volumeDb,
                    speech = random.nextBoolean(),
                )
                if (random.nextInt(100) == 0) listOf(knowing, other).forEach { it.newSound(now) }
                val expected = knowing.tick(moment.copy(expectedDb = expectedDb))
                val alone = other.tick(moment)
                assertTrue(expected.trimDb <= alone.trimDb + 1e-9, "seed $seed: ${expected.trimDb} instead of ${alone.trimDb} dB")
                assertEquals(alone, expected.copy(trimDb = alone.trimDb), "seed $seed")
                if (expected.trimDb < alone.trimDb) quieter++
            }
        }
        assertTrue(quieter > 5_000, "the expectation made a difference only $quieter times")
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
    fun `in a film with quiet voices everything is held down by as much more`() {
        val normal = GuardController().run(1.0) { Moment(it, protection(), rmsDb = speechDb) }
        val quiet = GuardController(usual = UsualLoudness(-4.0)).run(1.0) { Moment(it, protection(), rmsDb = speechDb - 4) }
        assertEquals(normal.limiterThresholdDb - 4, quiet.limiterThresholdDb, 0.05)
        normal.bands.zip(quiet.bands) { one, other -> assertEquals(one.thresholdDb - 4, other.thresholdDb, 0.05) }
        assertEquals(0.0, quiet.trimDb + quiet.inputGainDb, 1e-9, "the voices keep their level")
    }

    @Test
    fun `lifted voices are no longer as quiet, and the limits go up with them`() {
        val controller = GuardController(usual = UsualLoudness(-6.0))
        val lifted = controller.run(15.0) { Moment(it, protection(liftDb = 4.0), rmsDb = speechDb - 6, speech = true) }
        assertEquals(4.0, lifted.inputGainDb, 0.1)
        assertEquals(GuardController.SPEECH_LUFS - 2 + SoundProfile.of(Strength.STANDARD).limiterDb, lifted.limiterThresholdDb, 0.1)
    }

    @Test
    fun `only programmes say how loud speech is`() {
        fun limit(change: (Moment) -> Moment) = GuardController().run(300.0) { change(Moment(it, protection(), rmsDb = speechDb - 6)) }.limiterThresholdDb
        val usual = GuardController.SPEECH_LUFS + SoundProfile.of(Strength.STANDARD).limiterDb
        assertEquals(usual - 6, limit { it }, 0.1)
        assertEquals(usual, limit { it.copy(isAd = true) }, "an advertisement")
        assertEquals(usual, limit { it.copy(playing = false) }, "clicks in a menu")
        assertEquals(usual, limit { it.copy(rmsDb = null) }, "nothing is known")
    }

    @Test
    fun `with a meter behind the effect, limits that went down for quiet voices come back up as well`() {
        for (strength in Strength.entries) for (careDb in listOf(0.0, 3.0, 6.0, 12.0)) {
            val controller = GuardController()
            var told = EffectSetting(emptyList(), GuardController.OPEN_THRESHOLD_DB, 0.0, 0.0)
            var now = 0L
            fun limitAfter(level: Double): Double {
                repeat(10 * 60 * 20) {
                    now += GuardController.TICK_MS
                    told = controller.tick(Moment(now, protection(strength, careDb), rmsDb = told.levelBehindLimiter(level) + told.trimDb, meterAfterEffect = true))
                }
                return told.limiterThresholdDb
            }
            val before = limitAfter(speechDb)
            val quiet = limitAfter(speechDb - 6)
            assertTrue(quiet <= before && (careDb > 0 || quiet < before - 3), "$strength with $careDb dB of extra care: $quiet after $before")
            assertEquals(before, limitAfter(speechDb), 1.0, "$strength with $careDb dB of extra care")
        }
    }

    /** Two guards get the same random situations, and only one of them pays attention to quiet voices. */
    @Test
    fun `attention to quiet voices never raises a limit`() {
        var lower = 0
        for (seed in 0 until 100) {
            val random = Random(seed)
            val attentive = GuardController(usual = UsualLoudness(random.nextDouble(UsualLoudness.LOWEST_DB, 0.0)))
            val other = GuardController()
            var now = 0L
            var protection = protection()
            var rmsDb = speechDb
            var volumeDb = 0.0
            repeat(1_500) {
                now += random.nextLong(20, 120)
                if (random.nextInt(60) == 0) {
                    protection = protection(Strength.entries.random(random), extraCareDb = random.nextDouble(0.0, 12.0), liftDb = random.nextDouble(0.0, 8.0), enabled = random.nextInt(9) > 0)
                }
                if (random.nextInt(30) == 0) rmsDb = speechDb + random.nextDouble(-20.0, 10.0)
                if (random.nextInt(200) == 0) volumeDb = random.nextDouble(-40.0, 0.0)
                if (random.nextInt(200) == 0) random.nextDouble(0.0, 6.0).let { attentive.volumeChosen(it, it, isPlaying = random.nextBoolean()) }
                val moment = Moment(now, protection, rmsDb = (rmsDb + volumeDb).takeIf { random.nextInt(20) > 0 }, volumeDb = volumeDb, speech = random.nextBoolean())
                val setting = attentive.tick(moment)
                val without = other.tick(moment.copy(playing = false))
                assertTrue(setting.limiterThresholdDb <= without.limiterThresholdDb + 1e-9, "seed $seed: ${setting.limiterThresholdDb} instead of ${without.limiterThresholdDb} dB")
                setting.bands.zip(without.bands) { one, two -> assertTrue(one.thresholdDb <= two.thresholdDb + 1e-9, "seed $seed") }
                if (setting.limiterThresholdDb < without.limiterThresholdDb - 1) lower++
            }
        }
        assertTrue(lower > 20_000, "it made a difference only $lower times")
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
            if (random.nextInt(50) == 0) controller.volumeChosen(odd.random(random), odd.random(random), random.nextBoolean())
            if (random.nextInt(50) == 0) controller.hold(odd.random(random))
            assertTrue(controller.heldDb in -300.0..0.0, "${controller.heldDb} dB are held")
            val setting = controller.tick(Moment(now, protection, listOf("a", "b", null).random(random), random.nextBoolean(), odd.random(random), random.nextBoolean(), listOf(1, 2, 6).random(random), odd.random(random), random.nextBoolean(), odd.random(random)))
            assertTrue(setting.trimDb in GuardController.MUTE_DB..0.0, "trim ${setting.trimDb}")
            assertTrue(setting.inputGainDb in Leveller.LOWEST_GAIN_DB..8.0, "gain ${setting.inputGainDb}")
            assertTrue(setting.limiterThresholdDb in -120.0..GuardController.OPEN_THRESHOLD_DB, "limiter ${setting.limiterThresholdDb}")
            assertTrue(setting.bands.all { it.thresholdDb in -120.0..GuardController.OPEN_THRESHOLD_DB })
        }
    }
}
